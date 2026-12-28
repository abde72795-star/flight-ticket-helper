#!/usr/bin/env bash
set -euo pipefail

APK_DIR="app/build/outputs/apk/preview"
mapfile -t APKS < <(find "$APK_DIR" -maxdepth 1 -type f -name '*.apk' -print | sort)
if (( ${#APKS[@]} == 0 )); then
  echo "No preview APK was produced in $APK_DIR" >&2
  exit 1
fi

BUILD_TOOLS="$(ls -d "${ANDROID_HOME:?}"/build-tools/* | sort -V | tail -1)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

for apk in "${APKS[@]}"; do
  echo "Inspecting $apk"
  listing="$(unzip -Z1 "$apk")"

  if ! grep -Fxq 'lib/arm64-v8a/libkodomo_ppocr_ncnn.so' <<<"$listing"; then
    echo "The arm64 NCNN JNI runtime is missing from $apk" >&2
    exit 1
  fi

  unexpected_abi="$(grep -E '^lib/(armeabi-v7a|x86|x86_64|riscv64)/' <<<"$listing" || true)"
  if [[ -n "$unexpected_abi" ]]; then
    echo "Non-arm64 native libraries were found in $apk:" >&2
    echo "$unexpected_abi" >&2
    exit 1
  fi

  ocr_weights="$(grep -Ei '(^|/)(inference\.onnx|manga_(det|rec)\.onnx|PP_OCRv5_mobile_(det|rec)\.ncnn\.(param|bin))$' <<<"$listing" || true)"
  if [[ -n "$ocr_weights" ]]; then
    echo "OCR detector/recogniser weights must not be packaged in the APK:" >&2
    echo "$ocr_weights" >&2
    exit 1
  fi

  for lib in libonnxruntime.so libonnxruntime4j_jni.so; do
    if ! grep -Fxq "lib/arm64-v8a/$lib" <<<"$listing"; then
      echo "$lib is missing from $apk" >&2
      exit 1
    fi
  done

  manifest="$("$BUILD_TOOLS/aapt2" dump xmltree --file AndroidManifest.xml "$apk")"
  if grep -q 'ai.onnxruntime.TelemetryInitializer' <<<"$manifest"; then
    echo "The ONNX Runtime telemetry provider is still in the manifest of $apk" >&2
    exit 1
  fi

  # For the log only: whether the native library has the method the telemetry client could not find.
  unzip -o -q "$apk" lib/arm64-v8a/libonnxruntime.so -d "$work"
  echo "Telemetry JNI symbols in libonnxruntime.so:"
  nm -D --defined-only "$work/lib/arm64-v8a/libonnxruntime.so" | grep -i 'Java_ai_onnxruntime_telemetry' || echo "  (none exported)"

  "$BUILD_TOOLS/apksigner" verify --print-certs "$apk" | grep -i 'SHA-256'

  echo "APK checks passed: arm64 JNI present; no OCR model weights bundled."
done
