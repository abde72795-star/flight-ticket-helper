#!/usr/bin/env bash
set -euo pipefail

APK_ROOT="app/build/outputs/apk"
mapfile -t APKS < <(find "$APK_ROOT" -type f -name '*.apk' -path '*/preview/*' -print | sort)
if (( ${#APKS[@]} == 0 )); then
  echo "No preview APK was produced under $APK_ROOT" >&2
  find "$APK_ROOT" -maxdepth 5 -type f -name '*.apk' -print >&2 || true
  exit 1
fi

for apk in "${APKS[@]}"; do
  echo "Inspecting $apk"
  listing="$(unzip -Z1 "$apk")"

  unexpected_abi="$(grep -E '^lib/(armeabi-v7a|x86|x86_64|riscv64)/' <<<"$listing" || true)"
  if [[ -n "$unexpected_abi" ]]; then
    echo "Non-arm64 native libraries were found in $apk:" >&2
    echo "$unexpected_abi" >&2
    exit 1
  fi

  local_ocr_runtime="$(grep -Ei '^lib/[^/]*(mlkit|onnxruntime|opencv|paddle|ppocr|ncnn)[^/]*\.so$' <<<"$listing" || true)"
  if [[ -n "$local_ocr_runtime" ]]; then
    echo "A local OCR runtime is still packaged in $apk:" >&2
    echo "$local_ocr_runtime" >&2
    exit 1
  fi

  local_ocr_models="$(grep -Ei '(^|/)([^/]+\.(onnx|tflite)|[^/]+\.ncnn\.(param|bin)|ocr-model-manifest\.json)$' <<<"$listing" || true)"
  if [[ -n "$local_ocr_models" ]]; then
    echo "Local OCR model files are still packaged in $apk:" >&2
    echo "$local_ocr_models" >&2
    exit 1
  fi

  echo "APK checks passed: arm64-only policy respected; no local OCR runtime or models bundled."
done
