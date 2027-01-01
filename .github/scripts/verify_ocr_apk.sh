#!/usr/bin/env bash
set -euo pipefail

SOURCE_ROOT="app/src/main/java"
APK_ROOT="app/build/outputs/apk"

# Fail the build if a local OCR recogniser or its runtime is reintroduced.
if grep -R -n -E '^(import[[:space:]]+)(com\.google\.mlkit\.vision\.text|ai\.onnxruntime|org\.opencv)' "$SOURCE_ROOT"; then
  echo "A local OCR runtime import remains in the application source." >&2
  exit 1
fi
if grep -R -n -E 'class[[:space:]]+(MlKitOcrEngine|PaddleOcrEngine|NcnnPaddleOcrEngine|AscentAutoOcrEngine|FallbackOcrEngine)' "$SOURCE_ROOT"; then
  echo "A local OCR recogniser implementation remains in the application source." >&2
  exit 1
fi
if grep -n -Ei 'text-recognition|onnxruntime|opencv|paddleocr|ncnn' app/build.gradle.kts gradle/libs.versions.toml; then
  echo "A local OCR dependency remains in the Android build." >&2
  exit 1
fi
test -f "$SOURCE_ROOT/eu/kanade/tachiyomi/ui/reader/translate/ChromiumLensOcrEngine.kt"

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

  local_ocr_runtime="$(grep -Ei '^lib/[^/]*(ocr|onnxruntime|opencv|paddle|ppocr|ncnn)[^/]*\.so <<<"$listing" || true)"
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

  echo "APK checks passed: Chromium Lens source present; no local OCR runtime or model bundled."
done
 <<<"$listing" || true)"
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

  echo "APK checks passed: Chromium Lens source present; no local OCR runtime or model bundled."
done
