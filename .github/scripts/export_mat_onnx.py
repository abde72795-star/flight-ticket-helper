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

    # token2feature's upstream x_size tuple remains symbolic in the legacy
    # TorchScript ONNX graph, so the following convolution sees a kernel with
    # unknown shape. This model is the fixed square Places512 variant: derive
    # the side from the statically traced token count N and materialize it as
    # a Python integer before reshape. The same function is used for feature
    # tensors and attention masks, all of which have square spatial grids.
    import re
    token_start = mat_source.find("def token2feature(")
    if token_start < 0:
        raise RuntimeError("MAT token2feature() function was not found")
    token_end = mat_source.find("\ndef ", token_start + 1)
    if token_end < 0:
        token_end = len(mat_source)
    token_body = mat_source[token_start:token_end]
    # Match the exact reshape statement while keeping the source indentation.
    token_pattern = r'(?m)^([ \t]*)x\s*=\s*x\.permute\(0,\s*2,\s*1\)\.reshape\(B,\s*C,\s*h,\s*w\)\s*$'
    token_replacement = (
        r'\1side = int(N ** 0.5)' + "\n" +
        r'\1if side * side != N:' + "\n" +
        r'\1    raise RuntimeError("MAT Places512 token grid is not square")' + "\n" +
        r'\1x = x.permute(0, 2, 1).reshape(B, C, side, side)'
    )
    token_body, replacements = re.subn(token_pattern, token_replacement, token_body, count=1)
    if replacements != 1:
        raise RuntimeError("MAT token2feature reshape expression was not found exactly once")
    mat_source = mat_source[:token_start] + token_body + mat_source[token_end:]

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
    # Use the torch.export/Dynamo ONNX path. The legacy TorchScript exporter
    # loses the static MAT feature-map dimensions after token2feature() reshape,
    # causing downstream convolution kernels to become unknown. Dynamo captures
    # the fixed 512x512 program with shape constraints instead of relying on the
    # legacy tracer's incomplete TensorType propagation.
    torch.onnx.export(
        wrapper, (image, mask), str(output),
        input_names=["image", "hole_mask"], output_names=["inpainted"],
        # PyTorch 2.7's Dynamo exporter emits opset 20 natively. Requesting
        # opset 18 triggers ONNXScript's version-conversion pass, which currently
        # cannot convert MAT's local ONNX functions. Keep the native opset and
        # avoid that unnecessary conversion step.
        opset_version=20,
        dynamo=True,
        fallback=False,
        optimize=False,
        external_data=False,
        verify=False,
        report=True,
        dump_exported_program=True,
        artifacts_dir=str(output.parent / "mat-export-diagnostics"),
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
    result = session.run(None, {"image": image.numpy(), "hole_mask": mask.numpy()})[0]
    assert result.shape == (1, 3, 512, 512), result.shape
    assert (result == result).all(), "MAT output contains NaN"
    print("MAT ONNX inference passed: min", result.min(), "max", result.max())

if __name__ == "__main__":
    main()
