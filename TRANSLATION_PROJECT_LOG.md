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


## Additional OCR and translation accuracy investigation — 2026-12-10

### User-reported symptoms
- OCR diagnostics can show many raw lines but substantially fewer grouped/translated blocks (example: 41 raw detections and 21 grouped blocks).
- Text on the same page may be omitted, especially close/overlapping captions or article-like paragraphs.
- Translation quality appears better with 8 items than with 60–90 items per provider request.
- OpenCV sometimes leaves source lettering visible or paints over artwork without a convincing reconstruction.
- Requested investigation: OCR zoom/resolution from the start, precise erase masks, complete per-item translation, and smaller sequential batches.

### Findings from code inspection
- The previous change did **not** modify OpenCV, OCR detector resolution, or translation batching. This is explicitly recorded; no claim of prior completion.
- OpenCV already has a text-stroke pipeline in `TextEraser.kt`: grayscale, top-hat/black-hat, Otsu plus adaptive threshold, connected-component outline rejection, OCR-outline clipping, dilation, and Telea inpainting. This is existing code, not a new change in the Hayai branch.
- OpenCV's mask is clipped to the OCR geometry. This protects nearby artwork, but means an OCR outline that is too tight/incomplete can also prevent removal of real letter pixels. It needs visual regression tests before changing the guard.
- OCR is processed in 1500 px vertical strips with 200 px overlap. Paddle detector input is resized to a model-specific maximum side (1280 px for the tiny-quick profile; 960 px for Manga V6). Recognition crops are normalized to 48 px high. There is no new high-resolution tile/zoom pass at the beginning of detection in this change.
- OCR diagnostics previously showed RAW and GROUPED counts only. The difference between grouped, post-filter, language-gated and translated counts was not exposed, so a 41-to-21 change could not be diagnosed reliably from the report alone.
- Translation batching already chunks requests by the selected batch size and maps replies back to their original indexes. Google/DeepL web routes use per-item marker tokens when joining multiple strings; AI replies use indexed JSON items. The parser rejects malformed or wrong-length AI arrays. Inserting commas between every word is **not** accepted: it damages punctuation and grammar and does not solve item-boundary preservation. Keep each OCR block as its own item and preserve its internal sentence punctuation.
- Page rendering retries blank translations; incomplete null results cause the page translation to fail instead of being silently rendered as complete. Provider routes that substitute the original text for a missing response still require provider-specific verification.

### Changes implemented in this follow-up
| Item | Status | Notes |
|---|---|---|
| Fresh-install translation batch default | Implemented | Default changed from 90 to 10. Existing persisted user choices are intentionally not silently overwritten. |
| Batch selector | Implemented | First preset changed from 8 to 10; other presets remain 20, 60, 90. |
| OCR diagnostics stage counts | Implemented, build pending | Report now records RAW, GROUPED, FILTERED, LANGUAGE GATE and final non-empty translation counts, including missing indexes. |
| OpenCV algorithm change | Not implemented | Existing pipeline inspected; changing it without page-image regression evidence risks erasing line art. |
| OCR high-resolution/zoom-first pass | Not implemented | Requires controlled comparison of detector recall, CPU time and memory on representative full-height pages. |
| Automatic comma insertion between words | Rejected | Keep block boundaries as structured items; do not inject punctuation into OCR text. |

### Next validation required
1. Run the same source page through current OCR and compare RAW → GROUPED → FILTERED → LANGUAGE GATE → TRANSLATION counts.
2. Confirm every selected block index has exactly one non-empty translated result; test a provider returning a short array, blank item, reordered items, and a failed request.
3. Compare batch sizes 8/10 versus 60/90 on the same OCR text and provider, measuring latency and semantic accuracy; 10 is the safer default, not a proven universal optimum.
4. Compare detector recall at current resolution against tiled/high-resolution detection, with memory and elapsed-time measurements on the target Android device.
5. Test OpenCV and Hayai on white bubbles, text over line art, screentone, gradients, and tightly adjacent text. Inspect both residual lettering and collateral artwork damage.

