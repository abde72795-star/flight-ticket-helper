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
mkdir -p "$DEPS_DIR"
curl -fL --retry 3 "https://github.com/Tencent/ncnn/releases/download/20261020/ncnn-20261020-android-vulkan.zip" -o "$RUNNER_TEMP/ncnn-android.zip"
unzip -q -o "$RUNNER_TEMP/ncnn-android.zip" -d "$DEPS_DIR"
curl -fL --retry 3 "https://github.com/nihui/opencv-mobile/releases/download/v38/opencv-mobile-4.14.0-android.zip" -o "$RUNNER_TEMP/opencv-mobile-android.zip"
unzip -q -o "$RUNNER_TEMP/opencv-mobile-android.zip" -d "$DEPS_DIR"

# Fail early unless both native archives contain the ABI that this project ships.
# NCNN installs its public headers under include/ncnn (not include/).
TARGET_ABI="${ANDROID_ABI:-arm64-v8a}"
NCNN_CONFIG="$(find "$DEPS_DIR" -type f -iname ncnnConfig.cmake | grep "/${TARGET_ABI}/lib/cmake/ncnn/" | head -n 1 || true)"
OPENCV_CONFIG="$(find "$DEPS_DIR" -type f -name OpenCVConfig.cmake | grep "/abi-${TARGET_ABI}/OpenCVConfig.cmake$" | head -n 1 || true)"
NCNN_HEADER="$(find "$DEPS_DIR" -type f \( -path "*/include/ncnn/net.h" -o -path "*/include/net.h" \) | head -n 1 || true)"
OPENCV_HEADER="$(find "$DEPS_DIR" -type f -path "*/include/opencv2/core.hpp" | head -n 1 || true)"
if [[ -z "$NCNN_CONFIG" || -z "$OPENCV_CONFIG" || -z "$NCNN_HEADER" || -z "$OPENCV_HEADER" ]]; then
  echo "NCNN/OpenCV Android archives are incomplete or have an unsupported layout." >&2
  echo "Target Android ABI: $TARGET_ABI" >&2
  echo "NCNN config: ${NCNN_CONFIG:-missing}" >&2
  echo "OpenCV config: ${OPENCV_CONFIG:-missing}" >&2
  echo "NCNN header: ${NCNN_HEADER:-missing}" >&2
  echo "OpenCV header: ${OPENCV_HEADER:-missing}" >&2
  exit 1
fi
printf 'Native dependency preflight passed.\\nNCNN: %s\\nOpenCV: %s\\n' "$NCNN_CONFIG" "$OPENCV_CONFIG"

# OCR model weights are downloaded by the app to app-private storage on first use.
# The APK contains the NCNN/OpenCV runtime and dictionary, not detector/recogniser weight files.
curl -fL --retry 3 "https://raw.githubusercontent.com/nihui/ncnn-android-ppocrv5/671ac4a/app/src/main/jni/ppocrv5_dict.h" -o "$JNI_DIR/ppocrv5_dict.h"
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
test -s "$JNI_DIR/ppocrv5_dict.h"
echo "NCNN/OpenCV runtimes and Hayai Inpaint Nano ready. OCR weights are downloaded at runtime."
