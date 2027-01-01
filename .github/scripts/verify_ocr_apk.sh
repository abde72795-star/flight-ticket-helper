#!/usr/bin/env bash
set -euo pipefail

APK_ROOT="app/build/outputs/apk"
mapfile -t APKS < <(find "$APK_ROOT" -type f -name '*.apk' -path '*/preview/*' -print | sort)
if (( ${#APKS[@]} == 0 )); then
  echo "No preview APK was produced under $APK_ROOT" >&2
  find "$APK_ROOT" -maxdepth 4 -type f -name '*.apk' -print >&2 || true
  exit 1
fi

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

  echo "APK checks passed: arm64 JNI present; no OCR model weights bundled."
done
