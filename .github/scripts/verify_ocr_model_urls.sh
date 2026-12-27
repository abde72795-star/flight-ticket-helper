#!/usr/bin/env bash
set -euo pipefail

# Check availability only. Never download OCR weights in CI or put them in the APK.
check_url() {
  local url="$1"
  echo "Checking OCR model: $url"
  curl --fail --silent --show-error --location --head --retry 3 --retry-delay 2 "$url" >/dev/null
}

hf_main() {
  printf 'https://huggingface.co/%s/resolve/main/%s' "$1" "$2"
}

# PP-OCRv5 detector and multilingual recogniser heads. Each recogniser requires its
# ONNX graph and inference.yml character dictionary at runtime.
check_url "$(hf_main PaddlePaddle/PP-OCRv5_mobile_det_onnx inference.onnx)"
for repo_name in \
  PP-OCRv5_mobile_rec_onnx \
  latin_PP-OCRv5_mobile_rec_onnx \
  arabic_PP-OCRv5_mobile_rec_onnx \
  eslav_PP-OCRv5_mobile_rec_onnx \
  cyrillic_PP-OCRv5_mobile_rec_onnx \
  korean_PP-OCRv5_mobile_rec_onnx \
  devanagari_PP-OCRv5_mobile_rec_onnx \
  th_PP-OCRv5_mobile_rec_onnx \
  el_PP-OCRv5_mobile_rec_onnx \
  ta_PP-OCRv5_mobile_rec_onnx \
  te_PP-OCRv5_mobile_rec_onnx \
  en_PP-OCRv5_mobile_rec_onnx; do
  check_url "$(hf_main "PaddlePaddle/$repo_name" inference.onnx)"
  check_url "$(hf_main "PaddlePaddle/$repo_name" inference.yml)"
done

# PP-OCRv6 Tiny and Small are the Auto quick/accurate lookahead pair.
check_url "$(hf_main PaddlePaddle/PP-OCRv6_tiny_det_onnx inference.onnx)"
check_url "$(hf_main PaddlePaddle/PP-OCRv6_tiny_rec_onnx inference.onnx)"
check_url "$(hf_main PaddlePaddle/PP-OCRv6_tiny_rec_onnx inference.yml)"
check_url "$(hf_main PaddlePaddle/PP-OCRv6_small_det_onnx inference.onnx)"
check_url "$(hf_main PaddlePaddle/PP-OCRv6_small_rec_onnx inference.onnx)"
check_url "$(hf_main PaddlePaddle/PP-OCRv6_small_rec_onnx inference.yml)"

# Pinned FP32 Manga mirror for ONNX Runtime's CPU execution provider.
manga_base="https://huggingface.co/neavo/PP-OCRv6-Manga/resolve/851eb0e"
check_url "$manga_base/det/manga_det.onnx"
check_url "$manga_base/rec/manga_rec.onnx"
check_url "$manga_base/ppocrv6_dict.txt"

# NCNN model files are downloaded by the app on first use, never bundled.
ncnn_base="https://raw.githubusercontent.com/nihui/ncnn-android-ppocrv5/671ac4a/app/src/main/assets"
for file in \
  PP_OCRv5_mobile_det.ncnn.param \
  PP_OCRv5_mobile_det.ncnn.bin \
  PP_OCRv5_mobile_rec.ncnn.param \
  PP_OCRv5_mobile_rec.ncnn.bin; do
  check_url "$ncnn_base/$file"
done

# The pinned registry: size and SHA-256 must match what the server holds at that revision.
# ONNX weights are compared through response headers only; the small dictionaries are hashed.
python3 - <<'PY'
import hashlib, re, urllib.request

source = open("app/src/main/java/eu/kanade/tachiyomi/ui/reader/translate/AscentModelRegistry.kt").read()
rows = re.findall(r'Pinned\(\s*"([^"]+)",\s*"([^"]+)",\s*"([0-9a-f]{40})",\s*([0-9_]+)L,\s*"([0-9a-f]{64})",', source)
assert len(rows) == 23, len(rows)

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None

opener = urllib.request.build_opener(NoRedirect)
for repo, name, revision, size, sha in rows:
    url = f"https://huggingface.co/{repo}/resolve/{revision}/{name}"
    if name.endswith(".onnx"):
        try:
            headers = opener.open(urllib.request.Request(url, method="HEAD")).headers
        except urllib.error.HTTPError as error:
            headers = error.headers
        actual = (headers.get("x-linked-etag", "").strip('"'), int(headers.get("x-linked-size", 0)))
    else:
        data = urllib.request.urlopen(url).read()
        actual = (hashlib.sha256(data).hexdigest(), len(data))
    assert actual == (sha, int(size.replace("_", ""))), (url, actual)
print("Pinned registry verified.")
PY

echo "OCR model URL preflight passed. No OCR model weights were downloaded or packaged."
