#!/usr/bin/env bash
set -euo pipefail

APK_DIR="app/build/outputs/apk/preview"
mapfile -t APKS < <(find "$APK_DIR" -maxdepth 1 -type f -name '*.apk' -print | sort)
if (( ${#APKS[@]} == 0 )); then
  echo "No preview APK was produced in $APK_DIR" >&2
  exit 1
fi

for apk in "${APKS[@]}"; do
  echo "Inspecting $apk"
  listing="$(unzip -Z1 "$apk")"

  legacy_ocr_native="$(grep -Ei '^lib/[^/]+/lib(opencv[^/]*|ncnn[^/]*|kodomo_ppocr_ncnn)\.so$' <<<"$listing" || true)"
  if [[ -n "$legacy_ocr_native" ]]; then
    echo "Removed OpenCV/NCNN native libraries are still packaged in $apk:" >&2
    echo "$legacy_ocr_native" >&2
    exit 1
  fi

  unexpected_abi="$(grep -E '^lib/(armeabi-v7a|x86|x86_64|riscv64)/' <<<"$listing" || true)"
  if [[ -n "$unexpected_abi" ]]; then
    echo "Non-arm64 native libraries were found in $apk:" >&2
    echo "$unexpected_abi" >&2
    exit 1
  fi

  ocr_weights="$(grep -Ei '(^|/)(inference\.onnx|manga_(det|rec)\.onnx)$' <<<"$listing" || true)"
  if [[ -n "$ocr_weights" ]]; then
    echo "OCR detector/recogniser weights must not be packaged in the APK:" >&2
    echo "$ocr_weights" >&2
    exit 1
  fi

  echo "APK checks passed: arm64-only ABI; no OpenCV/NCNN runtime or OCR model weights bundled."
done
