#!/usr/bin/env bash
set -euo pipefail
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"
SDKMANAGER="$(find "$SDK_ROOT/cmdline-tools" -type f -name sdkmanager 2>/dev/null | sort -V | tail -n 1)"
if [[ -z "$SDKMANAGER" ]]; then
  SDKMANAGER="$(command -v sdkmanager || true)"
fi
if [[ -z "$SDKMANAGER" ]]; then
  echo "Android sdkmanager was not found under $SDK_ROOT" >&2
  exit 1
fi
yes | "$SDKMANAGER" --licenses >/dev/null || true
"$SDKMANAGER" --install "ndk;30.0.16248370" "cmake;3.31.5"
JNI_DIR="app/src/main/jni"
DEPS_DIR="$JNI_DIR/third_party"
ASSET_DIR="app/src/main/ocrAssets/ppocrv5_ncnn"
PADDLE_ASSET_DIR="app/src/main/ocrAssets/paddle/models"
mkdir -p "$DEPS_DIR" "$ASSET_DIR" "$PADDLE_ASSET_DIR/v5det" "$PADDLE_ASSET_DIR/v5rec"
curl -fL --retry 3 "https://github.com/Tencent/ncnn/releases/download/20261020/ncnn-20261020-android-vulkan.zip" -o "$RUNNER_TEMP/ncnn-android.zip"
unzip -q -o "$RUNNER_TEMP/ncnn-android.zip" -d "$DEPS_DIR"
curl -fL --retry 3 "https://github.com/nihui/opencv-mobile/releases/download/v38/opencv-mobile-4.14.0-android.zip" -o "$RUNNER_TEMP/opencv-mobile-android.zip"
unzip -q -o "$RUNNER_TEMP/opencv-mobile-android.zip" -d "$DEPS_DIR"
MODEL_BASE="https://raw.githubusercontent.com/nihui/ncnn-android-ppocrv5/671ac4a/app/src/main/assets"
for MODEL in PP_OCRv5_mobile_det.ncnn.param PP_OCRv5_mobile_det.ncnn.bin PP_OCRv5_mobile_rec.ncnn.param PP_OCRv5_mobile_rec.ncnn.bin; do
  curl -fL --retry 3 "$MODEL_BASE/$MODEL" -o "$ASSET_DIR/$MODEL"
done
curl -fL --retry 3 "https://raw.githubusercontent.com/nihui/ncnn-android-ppocrv5/671ac4a/app/src/main/jni/ppocrv5_dict.h" -o "$JNI_DIR/ppocrv5_dict.h"
# Bundle PP-OCRv5 ONNX too, so all new engines work offline after installing the APK.
curl -fL --retry 3 "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx" -o "$PADDLE_ASSET_DIR/v5det/inference.onnx"
curl -fL --retry 3 "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx" -o "$PADDLE_ASSET_DIR/v5rec/inference.onnx"
curl -fL --retry 3 "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.yml" -o "$PADDLE_ASSET_DIR/v5rec/inference.yml"
# Hayai Inpaint Nano (Apache-2.0) is built into the APK, so restoring the background never needs a download.
HAYAI_DIR="app/src/main/ocrAssets/hayai"
HAYAI_BASE="https://huggingface.co/JustANormalTinkerer/hayai-inpaint-nano/resolve"
mkdir -p "$HAYAI_DIR"
curl -fL --retry 3 "$HAYAI_BASE/85164ed9a23febf7d17ac8a303b89acf78262764/hayai_inpaint_nano_512.onnx" -o "$HAYAI_DIR/hayai_inpaint_nano_512.onnx" \
  || curl -fL --retry 3 "$HAYAI_BASE/main/hayai_inpaint_nano_512.onnx" -o "$HAYAI_DIR/hayai_inpaint_nano_512.onnx"
test -s "$HAYAI_DIR/hayai_inpaint_nano_512.onnx"
sha256sum "$HAYAI_DIR/hayai_inpaint_nano_512.onnx"
# English word list (Google 20k by frequency) for repairing look-alike letters OCR misreads (G/S, D/O, H/Y).
WORDS_DIR="app/src/main/ocrAssets/ocrfix"
mkdir -p "$WORDS_DIR"
curl -fL --retry 3 "https://raw.githubusercontent.com/first20hours/google-10000-english/master/20k.txt" -o "$WORDS_DIR/en_words.txt"
test "$(wc -l < "$WORDS_DIR/en_words.txt")" -gt 15000
test -s "$PADDLE_ASSET_DIR/v5det/inference.onnx"
test -s "$PADDLE_ASSET_DIR/v5rec/inference.onnx"
test -s "$ASSET_DIR/PP_OCRv5_mobile_det.ncnn.bin"
test -s "$ASSET_DIR/PP_OCRv5_mobile_rec.ncnn.bin"
test -s "$JNI_DIR/ppocrv5_dict.h"
echo "NCNN/OpenCV, PP-OCRv5 Mobile and Hayai Inpaint Nano models ready."
