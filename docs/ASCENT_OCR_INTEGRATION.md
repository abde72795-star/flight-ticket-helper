# Ascent OCR integration — implementation and verification ledger

Target baseline: `2f69b4c39663fd1d445c8fc073856ae1625a3c08` (Actions run 51464454258).
Working branch: `claude/ascent-speed-logic-2` (repair base `eb182728f84c701a754d7cc8b2cfe4ffd11faba1`).

This document distinguishes implemented changes from checks that have not yet run. A committed change is not considered verified until the matching test/build job passes.

## Ascent evidence used

The Checkmate DEX/source evidence is obfuscated and is not a full source reconstruction:

- `p000_znh.java.part01.txt`: the page controller checks the `mlkit=first` preference. It treats a closed recogniser as a lifecycle condition; a general ML Kit recognition failure marks ML Kit unavailable for the process and causes PP-OCR routing. The optional-module error has a special path and is not treated identically to a permanent runtime failure.
- `p000_n9i.java.part01.txt`: recognisers are stored under app-private `files/ocr-models`; the inspected manager keeps at most two recogniser sessions, closes evicted sessions, offers a quick/small recogniser before the main recogniser when enabled, and uses exponential model-load retry delays beginning at 30 seconds and capped at 600 seconds.
- `p000_n9i.java.part01.txt`: its memory policy uses 700,000 pixels on 32-bit or devices below 5 GiB RAM, and 2,000,000 pixels otherwise. On out-of-memory it releases all resident recognisers, requests GC and asks the caller to read again later.
- `p000_g9i.java.part01.txt`: the PP path logs detector, box, recogniser and total recognition timings. `p000_f9i.java.part01.txt` records the small-recogniser contribution before the main recogniser output is selected.
- `p000_woh.java.part01.txt`: the reader contains the broader OCR/translation, region, grouping and reading-order flow; the source explicitly asks the user to choose a text language when it cannot infer one.

The inspected source is evidence for behaviour, not a complete recoverable specification of every Ascent model URL, private profile or language alias. This branch implements the evidenced flow with the PP models already used by the app; it does not claim byte-for-byte source recovery.

## Changes implemented and committed on this branch

### 1. Mixed Auto recognition

- Added `UncoveredOcrEngine` and a PP-OCRv5 `recogniseUncovered` path.
- Auto's whole-page mixed route keeps ML Kit's results and asks PP-OCR to read only detector boxes not covered by ML Kit. CJK language tags (`ja`/`zh`) or CJK script detected from ML Kit select the pinned FP32 PP-OCRv6 Manga model; the PP-OCRv5 multilingual family is used for other scripts.
- If the PP partial pass fails, Auto falls back to the full-page PP path. If both ML Kit and a successful PP detector return no text, Auto performs one full-page PP verification rather than declaring a blank page.
- A closed ML Kit recogniser is not marked permanently unavailable. An optional-module exception uses PP-OCR for the current page but allows a later ML Kit retry. Other ML Kit runtime/recognition exceptions switch the process to PP-OCR.
- Added unit tests for mixed result retention, optional-module retry and permanent-failure fallback.

### 2. Quick-to-accurate Auto lookahead

- Auto lookahead pages run PP-OCRv6 Tiny Quick first.
- PP-OCRv6 Small then recognises only regions not covered by the quick result; the quick result is retained.
- If the Small partial pass is unavailable, or both passes return no usable text, the Auto engine receives an accurate whole-page retry.
- Manual OCR engine selections are not replaced by the Quick/Small sequence. The special lookahead route is gated to the Auto mode.
- The reader's existing visible-page/scan scheduling and page cache key structure are preserved.
- Balanced/Careful page scheduling uses the PP detector in native-resolution strips, forms padded ROIs and sends each crop to the selected engine. For `ML_PLUS_PP`, the selected engine is Auto: ML Kit reads the crop first and PP-OCR recovers only uncertain/uncovered parts. Fastest keeps its single-pass route.
- Supplemental text is removed only when an existing OCR block covers at least 90% of its detector box, matching the uncovered-region test and avoiding loss of partially uncovered text.

### 3. Recogniser lifecycle, loading and memory

- All ONNX Paddle profiles now share one process-wide access-ordered session registry, capped at two resident sessions across Tiny Quick, Small, V5, Manga and other Paddle profiles. Evicted sessions are closed.
- A native ONNX runtime linkage failure is remembered for the process. Model preparation/load failures release cached sessions and are backed off exponentially.
- Android `ComponentCallbacks2` pressure events (`onLowMemory`, background and critical `onTrimMemory`) release the process-wide Paddle ONNX cache only after the current OCR call releases its mutex.
- NCNN native weights are also released on Android memory-pressure events; native inference and `nativeClose()` share a monitor so a page cannot lose its model during inference.
- Downloaded dictionaries are parsed and checked for a minimum symbol count before being cached; corrupt files are removed and use the same bounded retry schedule.
- OCR model downloads use a temporary `.part` file, require a non-trivial file length, then publish the final file only after the transfer succeeds.
- ONNX and NCNN OCR weights are downloaded on first use into app-private storage. The APK build script downloads native NCNN/OpenCV runtimes and the character dictionary, not detector/recogniser weight files.
- OOM recovery releases the shared recogniser cache, requests GC and retries the page once. A second OOM becomes an explicit page translation exception rather than a false blank page.
- Detector tensors, region crops and manual selections use the Ascent RAM-tiered pixel limits (700k / 2M).

### 4. Language and script routing

- Corrected PP-OCRv5 language-family selection against Paddle's published 106-language table, including explicit script subtags and Paddle's legacy labels (`korean`, `japan`, `ch`, `chinese_cht`, `rs_latin`, `rs_cyrillic`).
- Added tests for Latin, Arabic, Cyrillic, East Slavic, Devanagari, Greek, Thai, Tamil, Telugu, Korean, English, legacy aliases and ambiguous script subtags.
- Updated ML Kit result selection so unsupported-script hallucinations (for example Arabic or Cyrillic text emitted by the Latin recogniser) do not falsely cover a box and prevent PP-OCR recovery.

### 5. Diagnostics

- Region tracing records detector strips, overlapping/deferred boxes, ROI bounds, recogniser dispatch, empty/failed reads, unresolved candidates, recoveries and full-page fallback reasons. `recogniser=not-run` in a detector-only event means coordinates were produced for the next crop stage, not that a recognition attempt failed.
- Reports trace RAW -> GROUPED -> SELECTED OCR -> TRANSLATION INPUT -> TRANSLATION OUTPUT -> FINAL OVERLAY PLAN -> FINAL RENDER. Closer Look records empty/error/fallback status and whether the original reading was retained. Clipboard truncation preserves both the beginning and the final tail.

### 6. Repairs added for the reported OCR failures

- Long text no longer bypasses recognition confidence and geometric checks. A conservative clipped-Latin pattern (multiple orphan one-letter tokens in a long line) is rejected only when confidence is weak/unknown.
- Supported standalone digits such as `2` and `6` are eligible for the bounded short-text confidence floor rather than being unconditionally rejected by a two-letter minimum.
- PP-detected ROIs that produce empty or symbol-only recognition are retried using the configured local fallback recogniser on an expanded crop; coordinates and corners are mapped back into the original page.
- Region crops are scaled during bitmap creation, avoiding a full-resolution temporary bitmap before the device pixel budget is applied.
- Explicitly different speech balloons are no longer merged merely because two lines are geometrically close; geometry is used as a fallback only when balloon ownership is unknown.

## User-weight packaging decision

The app APK must not embed OCR detector or recogniser model weights. The current implementation obtains PP-OCRv5 ONNX/NCNN and other PP model files at runtime, stores them privately, and reuses them. The ML Kit client remains an Android dependency and may obtain its own optional recogniser module through Google Play services; this is separate from the Paddle model files.

## Verification status

Implemented/committed:
- [x] Mixed ML Kit + uncovered PP-OCR flow, with script-selected FP32 Manga recognition for Japanese/Chinese pages.
- [x] Quick Tiny → Small uncovered-region recovery for Auto lookahead.
- [x] Two-session process-wide LRU.
- [x] Model-download atomic publish and retry backoff.
- [x] OOM release/GC/one-retry policy.
- [x] RAM-tiered input/crop budgets.
- [x] Runtime NCNN weight download and path-based native loading.
- [x] Android memory-pressure release for both ONNX and NCNN model sessions.
- [x] Dictionary integrity checks and bounded re-download backoff.
- [x] Paddle legacy language aliases and FP32 pinned Manga mirror.
- [x] Language/script and mixed-engine unit tests added.
- [x] Auto routing diagnostics added, including region-locator model and timing data.
- [x] New-installation Auto default and legacy `auto` migration; explicit manual engine settings preserved.
- [x] Manual OCR modes remain authoritative: region location never silently substitutes a different recognition engine.

Not yet verified:
- [ ] Run `spotlessCheck`, Kotlin compilation, the complete unit-test suite and SQLDelight migration verification on this exact branch head.
- [ ] Build the native NCNN C++ library for arm64-v8a and confirm JNI symbol/signature compatibility.
- [ ] Verify OpenCV/NCNN package config discovery and every runtime model URL in CI.
- [ ] Validate all model URLs and actual downloaded model contents from an Android runtime; ONNX Runtime session creation is the final compatibility check.
- [ ] Confirm APK contents contain native runtimes but no OCR detector/recogniser weight files.
- [ ] Run a clean preview APK build and inspect the resulting artifact.

Code changes are not considered verified until the matching branch build, Kotlin compile, complete unit tests, SQLDelight check, native ABI checks and APK-content checks pass. Device-only quality still requires exercising short dialogue, standalone digits, close neighbouring balloons, vertical CJK and long webtoon pages.

## References

- Ascent extraction source files: `Ascent_Engine_Extraction/source/p000_znh.java.part01.txt`, `p000_n9i.java.part01.txt`, `p000_woh.java.part01.txt`, `p000_e9i.java.part01.txt`, `p000_f9i.java.part01.txt`, `p000_g9i.java.part01.txt`.
- PaddleOCR PP-OCRv5 multilingual model families: https://www.paddleocr.ai/latest/en/version3.x/algorithm/PP-OCRv5/PP-OCRv5_multi_languages.html
