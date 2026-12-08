#!/usr/bin/env python3
"""Export the official MAT Places512 checkpoint to a fixed-shape Android ONNX graph.

The exported graph accepts RGB in [-1, 1] and a hole mask (1 = erase).
The wrapper converts the mask to MAT's convention (1 = known pixel).
"""
from pathlib import Path
import argparse
import sys

import onnx
import torch
from safetensors.torch import load_file

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--mat-root", required=True)
    parser.add_argument("--checkpoint", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    mat_root = Path(args.mat_root).resolve()
    sys.path.insert(0, str(mat_root))
    # StyleGAN2's grouped-convolution helper asserts that groups is a Python int.
    # During ONNX tracing PyTorch 2.2 exposes the static batch dimension as SymInt;
    # materialize the fixed batch=1 dimensions before importing the upstream module.
    basic_module = mat_root / "networks" / "basic_module.py"
    source = basic_module.read_text()
    old_shape = "        batch, in_channels, height, width = x.shape"
    new_shape = "        batch, in_channels, height, width = (int(v) for v in x.shape)"
    if old_shape not in source:
        raise RuntimeError("MAT exporter compatibility patch target changed")
    source = source.replace(old_shape, new_shape)
    old_batch_conv = """        weight = weight.view(batch * self.out_channels, in_channels, self.kernel_size, self.kernel_size)
        x = x.view(1, batch * in_channels, height, width)
        x = conv2d_resample.conv2d_resample(x=x, w=weight, f=self.resample_filter, up=self.up, down=self.down,
                                            padding=self.padding, groups=batch)
        out = x.view(batch, self.out_channels, *x.shape[2:])"""
    new_batch_conv = """        weight = weight.view(batch * self.out_channels, in_channels, self.kernel_size, self.kernel_size)
        if batch == 1:
            # Android and this ONNX graph use batch=1. Avoid the redundant grouped-conv
            # reshape so the legacy exporter keeps static channel/kernel dimensions.
            out = conv2d_resample.conv2d_resample(x=x, w=weight, f=self.resample_filter, up=self.up, down=self.down,
                                                  padding=self.padding, groups=1)
        else:
            x = x.view(1, batch * in_channels, height, width)
            x = conv2d_resample.conv2d_resample(x=x, w=weight, f=self.resample_filter, up=self.up, down=self.down,
                                                padding=self.padding, groups=batch)
            out = x.view(batch, self.out_channels, *x.shape[2:])"""
    if old_batch_conv not in source:
        raise RuntimeError("MAT batch-one convolution patch target changed")
    source = source.replace(old_batch_conv, new_batch_conv, 1)
    basic_module.write_text(source)
    # Materialize the padded feature-map dimensions in the reference upfirdn2d path.
    # Otherwise the legacy exporter leaves a dynamic Slice before grouped convolution,
    # and ONNX cannot infer the convolution kernel shape for this fixed 512px graph.
    upfirdn = mat_root / "torch_utils" / "ops" / "upfirdn2d.py"
    upfirdn_source = upfirdn.read_text()
    old_dims = "    batch_size, num_channels, in_height, in_width = x.shape"
    new_dims = "    batch_size, num_channels, in_height, in_width = (int(v) for v in x.shape)"
    if old_dims not in upfirdn_source:
        raise RuntimeError("MAT upfirdn2d shape patch target changed")
    upfirdn_source = upfirdn_source.replace(old_dims, new_dims, 1)
    old_slice = "x = x[:, :, max(-pady0, 0) : x.shape[2] - max(-pady1, 0), max(-padx0, 0) : x.shape[3] - max(-padx1, 0)]"
    new_slice = """crop_top = max(-pady0, 0)
    crop_left = max(-padx0, 0)
    crop_height = int(in_height) * upy + max(pady0, 0) + max(pady1, 0) - crop_top - max(-pady1, 0)
    crop_width = int(in_width) * upx + max(padx0, 0) + max(padx1, 0) - crop_left - max(-padx1, 0)
    x = torch.narrow(torch.narrow(x, 2, crop_top, crop_height), 3, crop_left, crop_width)
    x = x.reshape(batch_size, num_channels, crop_height, crop_width)"""
    if old_slice not in upfirdn_source:
        raise RuntimeError("MAT upfirdn2d export patch target changed")
    upfirdn.write_text(upfirdn_source.replace(old_slice, new_slice, 1))
    # The MAT checkpoint and Android graph are fixed to 512x512. Always use the
    # precomputed Swin attention masks for that resolution; tracing the dynamic-size
    # calculate_mask() branch emits tensor index_put/scatter operations that legacy
    # ONNX export cannot shape-infer.
    mat_network = mat_root / "networks" / "mat.py"
    mat_source = mat_network.read_text()
    import re
    # MAT's fixed 512px graph uses static feature maps at every stage. Convert shape
    # tuples to Python ints so legacy ONNX tracing does not turn reshapes into unknown
    # dimensions before the following convolutions.
    mat_source = re.sub(
        r"(?m)^(\s*)([A-Za-z_]\w*(?:\s*,\s*[A-Za-z_]\w*){1,3})\s*=\s*x\.shape\s*$",
        lambda match: f"{match.group(1)}{match.group(2)} = (int(v) for v in x.shape)",
        mat_source,
    )
    mat_source = re.sub(
        r"(?m)^(\s*)([A-Za-z_]\w*(?:\s*,\s*[A-Za-z_]\w*){1,3})\s*=\s*x_size\s*$",
        lambda match: f"{match.group(1)}{match.group(2)} = tuple(int(v) for v in x_size)",
        mat_source,
    )
    # The corrected regex above has already frozen the B/N/C and h/w assignments
    # in token2feature(), and B/C/H/W in feature2token(). Assert both targets so
    # upstream source drift fails with a precise diagnostic rather than silently
    # exporting a dynamic graph.
    if "B, N, C = (int(v) for v in x.shape)" not in mat_source:
        raise RuntimeError("MAT token2feature batch/channel dimensions were not frozen")
    if "h, w = tuple(int(v) for v in x_size)" not in mat_source:
        raise RuntimeError("MAT token2feature spatial dimensions were not frozen")
    if "B, C, H, W = (int(v) for v in x.shape)" not in mat_source:
        raise RuntimeError("MAT feature2token dimensions were not frozen")

    # feature2token() receives a fixed 512px feature map. The upstream
    # x.view(B, C, -1) asks the legacy exporter to infer the flattened spatial
    # dimension after a permute/contiguous boundary; at that point TensorType
    # can be unshaped (sizes=None), even though H and W were frozen above.
    # Spell out H*W from the statically materialized dimensions instead.
    # The shape-freezing regex above already rewrites B,C,H,W = x.shape.
    # Patch the flatten operation independently of upstream whitespace/comments.
    import re
    feature_start = mat_source.find("def feature2token(")
    if feature_start < 0:
        raise RuntimeError("MAT feature2token() function was not found")
    next_function = mat_source.find("\ndef ", feature_start + 1)
    if next_function < 0:
        next_function = len(mat_source)
    feature_body = mat_source[feature_start:next_function]
    feature_body, replacements = re.subn(
        r"\.view\(\s*B\s*,\s*C\s*,\s*-1\s*\)",
        ".reshape(B, C, H * W)",
        feature_body,
        count=1,
    )
    if replacements != 1:
        raise RuntimeError("MAT feature2token flatten expression was not found exactly once")
    mat_source = mat_source[:feature_start] + feature_body + mat_source[next_function:]

    old_attention = """        if self.input_resolution == x_size:
            attn_windows, mask_windows = self.attn(x_windows, mask_windows, mask=self.attn_mask)  # nW*B, window_size*window_size, C
        else:
            attn_windows, mask_windows = self.attn(x_windows, mask_windows, mask=self.calculate_mask(x_size).to(x.device))  # nW*B, window_size*window_size, C"""
    new_attention = """        # Fixed 512x512 ONNX export: use the registered precomputed attention mask.
        attn_windows, mask_windows = self.attn(x_windows, mask_windows, mask=self.attn_mask)"""
    if old_attention not in mat_source:
        raise RuntimeError("MAT fixed-resolution attention-mask patch target changed")
    mat_network.write_text(mat_source.replace(old_attention, new_attention, 1))
    from networks.mat import Generator

    torch.manual_seed(20261208)
    torch.set_num_threads(4)
    generator = Generator(z_dim=512, c_dim=0, w_dim=512, img_resolution=512, img_channels=3)
    state = load_file(args.checkpoint, device="cpu")
    for prefix in ("G_ema.", "module.", "module.G_ema."):
        if state and all(key.startswith(prefix) for key in state):
            state = {key[len(prefix):]: value for key, value in state.items()}
    missing, unexpected = generator.load_state_dict(state, strict=False)
    # The public FP16 mirror intentionally omits StyleGAN noise buffers/strengths.
    # The upstream architecture initializes every omitted noise_strength to zero, so
    # these buffers are inert with noise_mode="const" and are safe to retain as defaults.
    allowed_missing = [key for key in missing if key.endswith(".noise_strength") or key.endswith(".noise_const")]
    unexpected_state = [key for key in unexpected]
    if len(allowed_missing) != len(missing) or unexpected_state:
        raise RuntimeError(
            f"MAT checkpoint mismatch: missing={len(missing)} unexpected={len(unexpected)}; "
            f"missing sample={missing[:8]}, unexpected sample={unexpected_state[:8]}"
        )
    generator.eval().requires_grad_(False)

    class AndroidMat(torch.nn.Module):
        def __init__(self, model):
            super().__init__()
            self.model = model
        def forward(self, image, hole_mask):
            known_mask = 1.0 - hole_mask
            latent = torch.zeros((1, 512), dtype=image.dtype, device=image.device)
            return self.model(image, known_mask, latent, None, truncation_psi=0.5, noise_mode="const")

    wrapper = AndroidMat(generator).eval()
    image = torch.zeros((1, 3, 512, 512), dtype=torch.float32)
    mask = torch.zeros((1, 1, 512, 512), dtype=torch.float32)
    mask[:, :, 160:352, 144:368] = 1
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    # The legacy TorchScript exporter can lose dimensions after MAT's
    # token2feature() reshape. Build a concrete TensorType from the known fixed
    # output shape rather than inheriting an incomplete symbolic type from the
    # transposed input (which still carries unknown dimensions).
    from torch.onnx import register_custom_op_symbolic
    from torch.onnx.symbolic_helper import parse_args

    @parse_args("v", "is")
    def reshape_with_static_type(g, tensor, shape):
        shape = [int(dimension) for dimension in shape]
        # PyTorch legitimately represents reshape(..., -1) when one dimension
        # is inferred from the input element count. Resolve that dimension here
        # from the traced input TensorType rather than rejecting valid MAT ops.
        if shape.count(-1) > 1 or any(dimension == 0 or dimension < -1 for dimension in shape):
            raise RuntimeError(f"MAT ONNX reshape has an invalid target shape: {shape}")
        if -1 in shape:
            input_sizes = tensor.type().sizes()
            # This Android wrapper exports a strictly fixed batch of one. A few
            # MAT permute/contiguous paths lose all TensorType dimensions in the
            # legacy exporter even though the reshape target retains every
            # spatial/channel dimension. In that specific case, resolve only a
            # leading inferred dimension as the fixed batch; ONNX Runtime session
            # validation below still checks that the resulting graph is valid.
            if shape == [4, -1, 6, 30] and (
                input_sizes is None
                or any(dimension is None or dimension <= 0 for dimension in input_sizes)
            ):
                # MAT Places512 attention: 512px input -> 16x16 tokens.
                # The traced attention tensor has 4 heads and 180 channels
                # (6 * 30); this exact reshape therefore has 256 tokens.
                # Keep this exception deliberately narrow: never guess an
                # arbitrary unknown dimension from a partially known graph.
                shape[1] = 16 * 16
            elif shape[0] == -1 and (
                input_sizes is None
                or any(dimension is None or dimension <= 0 for dimension in input_sizes)
            ):
                shape[0] = 1
            else:
                if input_sizes is None or any(dimension is None or dimension <= 0 for dimension in input_sizes):
                    raise RuntimeError(
                        f"Cannot infer MAT ONNX reshape {shape}: input dimensions are not static "
                        f"(input={input_sizes})"
                    )
                input_elements = 1
                for dimension in input_sizes:
                    input_elements *= int(dimension)
                known_elements = 1
                for dimension in shape:
                    if dimension != -1:
                        known_elements *= dimension
                if known_elements == 0 or input_elements % known_elements:
                    raise RuntimeError(
                        f"Cannot infer MAT ONNX reshape {shape}: input elements={input_elements}"
                    )
                shape[shape.index(-1)] = input_elements // known_elements
        if any(dimension <= 0 for dimension in shape):
            raise RuntimeError(f"MAT ONNX reshape is not fully static after inference: {shape}")
        shape_tensor = g.op(
            "Constant",
            value_t=torch.tensor(shape, dtype=torch.long),
        )
        result = g.op("Reshape", tensor, shape_tensor)
        # Start from an unshaped TensorType. Inheriting tensor.type() or relying
        # on create_from_tensor() did not survive the legacy exporter shape pass
        # in the previous runs; explicitly attach the concrete output dimensions.
        concrete_type = torch._C.TensorType.get().with_sizes(shape)
        result.setType(concrete_type)
        actual_sizes = result.type().sizes()
        if actual_sizes is None or tuple(actual_sizes) != tuple(shape):
            raise RuntimeError(
                f"MAT ONNX reshape type assignment failed: expected={shape}, actual={actual_sizes}"
            )
        print(f"MAT_STATIC_RESHAPE shape={shape} input={tensor.type().sizes()} output={actual_sizes}")
        return result

    register_custom_op_symbolic("aten::reshape", reshape_with_static_type, 17)
    register_custom_op_symbolic("aten::view", reshape_with_static_type, 17)

    torch.onnx.export(
        wrapper, (image, mask), str(output),
        input_names=["image", "hole_mask"], output_names=["inpainted"],
        opset_version=17, do_constant_folding=True,
        dynamic_axes=None, export_params=True,
    )
    graph = onnx.load(str(output), load_external_data=True)
    onnx.checker.check_model(graph)
    print("MAT ONNX exported:", output.stat().st_size, "bytes")
    print("Inputs:", [(x.name, [d.dim_value for d in x.type.tensor_type.shape.dim]) for x in graph.graph.input])
    print("Outputs:", [(x.name, [d.dim_value for d in x.type.tensor_type.shape.dim]) for x in graph.graph.output])

    import onnxruntime as ort
    options = ort.SessionOptions()
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    options.enable_mem_pattern = False
    session = ort.InferenceSession(str(output), sess_options=options, providers=["CPUExecutionProvider"])
    assert len(session.get_inputs()) == 2, [(x.name, x.shape) for x in session.get_inputs()]
    assert len(session.get_outputs()) == 1, [(x.name, x.shape) for x in session.get_outputs()]
    print("MAT ONNX session created; inputs:", [(x.name, x.shape) for x in session.get_inputs()])
    print("MAT ONNX output:", [(x.name, x.shape) for x in session.get_outputs()])
    print("Full inference is reserved for Android device testing because MAT is memory-intensive.")

if __name__ == "__main__":
    main()
