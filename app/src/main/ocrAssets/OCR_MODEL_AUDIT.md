# OCR model audit

Reviewed against the model cards and the Android implementation used by this branch.

## Existing engines and intended use

| Engine/profile | Model components | Appropriate use | Important limits |
|---|---|---|---|
| PP-OCRv6 Tiny (ONNX) | PP-OCRv6 tiny detector + language-selected recognizer | Lightweight general printed text; language-specific recognition is selected by source language | Not the manga-specialised profile; tiny is not the preferred Japanese vertical-text path |
| PP-OCRv5 Mobile (ONNX) | PP-OCRv5 mobile detector + language-selected recognizer | Multilingual text, handwriting, rotated/vertical lines; includes an Arabic/Persian/Urdu-family recognizer | General mobile model, not a guarantee for heavily distorted or decorative lettering |
| PP-OCRv6 Manga (ONNX FP32) | `neavo/PP-OCRv6-Manga` pinned revision `851eb0e`; `det/manga_det.onnx` + `rec/manga_rec.onnx` + dictionary | Japanese and Chinese manga/manhua/webtoon text, including vertical columns | CPU-compatible FP32; not an Arabic recognizer; published SFX results remain materially weaker than ordinary text |
| PP-OCRv5 Mobile (NCNN) | nihui Android NCNN detector/recognizer assets | Local CPU inference on supported native ABI | Current native dictionary/model package is not the language-specific Arabic ONNX recognizer |
| Google ML Kit | Latin, Chinese, Japanese and Korean recognizers | Existing bundled manual engine | Not manga-specialised; retry preprocessing is heuristic, not a trained style model |

## Runtime and compatibility

- ONNX models are loaded by `com.microsoft.onnxruntime:onnxruntime-android:1.32.0`.
- Current ONNX sessions set two intra-op CPU threads. This implementation does not configure NNAPI or a GPU execution provider.
- NCNN is built for the app native Android target. Current JNI initialisation passes `use_fp16=false` and `use_gpu=false`; this path is CPU inference, not Vulkan GPU inference.
- The build workflow downloads only native NCNN/OpenCV runtime dependencies and the NCNN character dictionary. It does not package OCR detector or recogniser weight files.
- PP-OCRv5 NCNN model files are fetched on first use into `files/ocr-models/ppocrv5-ncnn`; ONNX models are fetched on first use into their engine-specific `files/paddle_ocr_*` directories. Both paths download to `.part`, verify a minimum file size, and publish only after a successful download.
- Model weights are not embedded in the APK. Once downloaded, they are reused from app-private storage for offline inference.
- The Manga model is pinned to the verified FP32 mirror commit `851eb0e`, synced from Kellenok PP-OCRv6 Manga v0.3. The PP-OCRv5/v6 Tiny/Small repositories currently resolve `main`; their actual repo/file presence has been checked, but the content can change upstream until per-file SHA-256 pins are added.

## Licensing and attribution

- PaddlePaddle PP-OCRv5 and PP-OCRv6 model cards declare Apache-2.0.
- The `neavo/PP-OCRv6-Manga` mirror declares Apache-2.0 and identifies its pinned Kellenok v0.3 source commit.
- The PP-OCRv5 NCNN adaptation is attributed to `nihui/ncnn-android-ppocrv5`; its README identifies the model family as Apache-2.0, NCNN as BSD-3-Clause, and opencv-mobile as Apache-2.0.
- Preserve upstream attribution and license notices when redistributing the APK.

## Selection decision

No OCR model weights are packaged in the APK. The existing set provides multilingual mobile OCR, Arabic recognition, manga-specific Japanese/Chinese recognition, NCNN local inference, and ML Kit; weights are downloaded on demand by the corresponding engine. Adding another large recognizer before measuring it on actual manga pages would increase download/APK/storage/RAM cost without evidence of improved accuracy.

The accuracy work in this pass is selective same-engine recovery for empty or weak-confidence results, plus detector connected-component changes that preserve thin diagonal strokes. It does not silently override manual OCR engine selection or run every model on every page.

## Upstream references

- https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx
- https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/en_PP-OCRv5_mobile_rec_onnx
- https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx
- https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx
- https://huggingface.co/neavo/PP-OCRv6-Manga/tree/851eb0e
- https://github.com/nihui/ncnn-android-ppocrv5
