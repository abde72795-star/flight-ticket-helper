# Translation project — permanent implementation log

## Reference baseline

- Repository: `abde72795-star/flight-ticket-helper`
- Untouched reference branch: `claude/spec-six-items`
- Reference Actions run: [48414643847](https://github.com/abde72795-star/flight-ticket-helper/actions/runs/48414643847)
- Reference commit: `1eda5252340f8c95df5a491053eb69e7ca69c705`
- Work branch: `fix/hayai-nano-feather-erase`
- Rule: do not rewrite, remove, or silently alter prior Claude changes. This work is isolated in a new branch based on the successful reference commit.

## Accepted requirements — preserved from the six-point specification

1. OCR geometry: preserve each text block's exact outline and angle through ML Kit/Paddle detection, grouping, strips, rescaled retries, and cache. Later stages must not re-read the source image to guess geometry.
2. Geometry pairing: every translation remains paired with its original outline and angle in translated/stored block data.
3. Bounded erasing: flat fill, OpenCV, and neural inpainting operate only inside the OCR outline, respecting the original text angle; do not erase the whole speech bubble.
4. RTL layout: Arabic and other RTL targets render horizontally in RTL direction using stored geometry; do not rotate the Arabic text with the source lettering.
5. Fit policy: do not shrink translated text below a readable floor; expand the available translated region around the original text when it does not fit.
6. Look-ahead/retranslation: process pages in fixed pairs (1–2, 3–4, …) to chapter end; finish each pair before moving on; skip blank pages before OCR and do not re-read them; reuse pretranslated pages when reached; retranslate only the current page with exhaustive OCR and fresh erasing; reader-window changes must not invalidate the chapter.

These six requirements are inherited constraints, not evidence that each has been independently re-tested by this change.

## Accepted change request — 2026-12-10

- Remove the LaMa restoration backend and its user-facing model label/selection.
- Use Hayai Inpaint Nano as the neural restoration backend; keep OpenCV as the local fallback.
- Keep translation engines, translation payload/data flow, OCR engine choices, stored text geometry, Arabic rendering, and the six accepted requirements unchanged.
- Improve the restored patch boundary: no opaque rectangular fog. Blend from full restoration in the interior to the original image through a smooth, gradual edge transition.
- Keep model download user-initiated from the in-app control; do not bundle the model into the APK.
- Keep all changes isolated from the Claude reference branch and preserve its successful commit.

## Implementation ledger

| Item | Status | Evidence / notes |
|---|---|---|
| New isolated branch from successful reference commit | Implemented | `fix/hayai-nano-feather-erase` |
| Replace LaMa enum/visible label with Hayai Nano | Implemented | `InpaintModel.kt`, `TranslationExperienceWindow.kt` |
| Preserve OpenCV fallback | Preserved | Existing fallback path remains in `PageTranslationService.kt` |
| Hayai ONNX tensor contract | Implemented, CI pending | `img` + `hole_mask` inputs, `rgb_comp` output |
| Smooth feathered OCR-mask compositing | Implemented, device visual test pending | Smoothstep alpha from a chamfer distance field; source pixels remain unchanged outside mask |
| Remove obsolete local LaMa weights | Implemented in migration code, device verification pending | Only `filesDir/lama/lama-manga.onnx` and its checksum marker are targeted |
| CI model contract/inference check | Implemented, run pending | `.github/workflows/translation-branch-build.yml` |
| Feather regression tests | Added, run pending | `HayaiFeatherTest.kt` |
| Translation behaviour and six inherited requirements | Preserved by scope; regression suite pending | No translator, OCR selection, geometry, or page scheduling code intentionally changed |

## Model facts and limits

- Model: [Hayai Inpaint Nano](https://huggingface.co/JustANormalTinkerer/hayai-inpaint-nano)
- ONNX artifact: `hayai_inpaint_nano_512.onnx`, approximately 9.2 MB, Apache-2.0.
- Expected contract: `img` = RGB float tensor [1,3,512,512] in [0,1]; `hole_mask` = binary float tensor [1,1,512,512]; `rgb_comp` = composited RGB output.
- The model card reports roughly 390 ms per 512×512 region on four CPU threads; this is the publisher's benchmark, not a measurement on the user's handset.
- It is trained for local text/SFX restoration, but it cannot invent missing character anatomy when a large area has no surrounding visual evidence.

## Test and release log

- Reference build `48414643847`: success before this change.
- Current work branch: awaiting GitHub Actions compile, unit tests, model validation, and preview APK.
- Do not label the new version tested/successful until the new workflow run completes.
- After CI, perform a visual comparison on the user's actual manga page: white bubble, text over line art, patterned screentone, and text near neighboring lettering.
- Any failure must be recorded here with the run URL, failing task, diagnosis, and fix commit.
