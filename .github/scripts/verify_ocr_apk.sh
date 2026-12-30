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

  # Assert the replacement local OCR stack is actually packaged. A successful APK
  # assembly alone does not prove that ML Kit and ONNX JNI runtimes survived packaging.
  required_native=(
    "lib/arm64-v8a/libonnxruntime.so"
    "lib/arm64-v8a/libonnxruntime4j_jni.so"
    "lib/arm64-v8a/libmlkit_google_ocr_pipeline.so"
    "lib/arm64-v8a/liblanguage_id_l2c_jni.so"
  )
  for native_library in "${required_native[@]}"; do
    if ! grep -Fxq "$native_library" <<<"$listing"; then
      echo "Required local OCR runtime is missing from $apk: $native_library" >&2
      exit 1
    fi
  done

  if ! grep -Fxq 'assets/ocr-model-manifest.json' <<<"$listing"; then
    echo "The OCR model manifest is missing from $apk" >&2
    exit 1
  fi
  if ! grep -q '^assets/mlkit-google-ocr-models/' <<<"$listing"; then
    echo "Bundled ML Kit OCR model assets are missing from $apk" >&2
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
