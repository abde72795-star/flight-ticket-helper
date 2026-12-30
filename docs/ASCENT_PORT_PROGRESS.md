# Ascent faithful port — progress

## Fixed baseline
- Shinpo repository: `abde72795-star/flight-ticket-helper`
- Base workflow: [52433512628](https://github.com/abde72795-star/flight-ticket-helper/actions/runs/52433512628)
- Base commit: `bf09378db3f483b2ee93d3db18383e9c98759b25`
- Isolated work branch: `codex/ascent-faithful-port-2026-12-30`
- Ascent repository: `abde72795-star/dex`
- Ascent source branch: `ascent-diagnostic-experiment`

Claude branches are not modified, merged, or used as a base.

## Source files verified
All hashes identify the files fetched from `dex/ascent-diagnostic-experiment`.

| Component | Source path | Blob SHA |
|---|---|---|
| PageTranslation | `diagnostic-output/reader-source/smali_classes4/com/rlmobile/ascent/reader/app/ui/reader/PageTranslation.smali` | `041c18b2faa412270ae2f305d3d1330c55db9595` |
| AheadFetches | `diagnostic-output/reader-source/smali_classes4/com/rlmobile/ascent/reader/app/ui/reader/AheadFetches.smali` | `a9d70d59a7782a54407d7a21b26b671d94a3735e` |
| PageRetries | `diagnostic-output/reader-source/smali_classes4/com/rlmobile/ascent/reader/app/ui/reader/loader/PageRetries.smali` | `f05790f0ca1d33df426838b6cdd002c801db79dc` |
| DecodeService | `diagnostic-output/reader-source/smali_classes4/com/rm/browser/ocr/decode/DecodeService.smali` | `51b2c8be3baa102ce8d7e7885c7e2b222eb44882` |
| a5p | `diagnostic-output/reader-source/smali_classes4/a5p.smali` | `c8a6280d75345112cbe3828422dabe1baf90acf5` |
| p4p | `diagnostic-output/reader-source/smali_classes4/p4p.smali` | `c8dc2593a581fac23f22d5f58599949b1e454548` |
| woh | `diagnostic-output/reader-source/smali_classes4/woh.smali` | `808937de3b317b891445fe731c62e70e42c21782` |
| znh | `diagnostic-output/reader-source/smali_classes4/znh.smali` | `93d12c82bce9b754e5e0e903fb16b1252ad17a0f` |
| n9i | `diagnostic-output/reader-source/smali_classes4/n9i.smali` | `71c7ce47cda9622447470f1d98f5d849a19bc474` |
| a9i | `diagnostic-output/reader-source/smali_classes4/a9i.smali` | `2e2e3def57aa29ad98feb0a0f8c67ad528e6e256` |
| gbc | `diagnostic-output/reader-source/smali_classes4/gbc.smali` | `1023383c5ce89b9642e385f354208d7ad117b46f` |
| csb | `diagnostic-output/reader-source/smali_classes4/csb.smali` | `4cf94bab05f4036549cfbc47e1db7320a724e22f` |

## First Kotlin ports
Added under `app/src/main/java/eu/kanade/tachiyomi/ui/reader/translate/ascent/`:
- `AscentAheadFetches`: `below`, `pageOf`, `readyRun`, `toAsk`, `toLetGo`.
- `AscentPageRetries`: synchronized retry-state map, monotonic time source, retry reservation, permanent failure and reset semantics.

The PageRetries Smali delay array is `0x7d0`, `0x1770`, `0x3a98`: **2,000 / 6,000 / 15,000 ms**. A prose note saying 3,000 ms for the first delay is contradicted by these actual source literals; the code port follows Smali.

Unit tests cover bounds, strip-key identity, contiguous ready prefix, pending request calculation, cancellation candidates, retry schedule, exhausted attempts and reset.

## Integration safeguards
- Existing Shinpo translation providers are untouched.
- No existing OCR/rendering files are deleted or replaced in this first stage.
- PageTranslation lifecycle and reader callbacks will be ported only after the exact ReaderHost contract and Shinpo ReaderPage mapping are documented.
- Compilation, behavioral parity and on-device validation remain separate acceptance gates.

## Remaining engine work
The engine is not complete. Pending components include the full PageTranslation state machine and interface adapter; a5p page/strip processing; p4p and DecodeService IPC, cache and memory limits; the full woh controller and all coroutine/helpers; znh routing; n9i/ONNX session lifecycle; a9i registry plus model download/checksum flow; gbc background repair; csb text layout and rendering; then end-to-end parity and Android runtime tests.


## Second faithful Kotlin port: p4p region decoder

Added `AscentRegionDecoder.kt` and `AscentRegionDecoderTest.kt`.

Source inspected in both decompiled Java and Smali:
- `Ascent_Engine_Extraction/source/p000_p4p.java.part01.txt`
- `diagnostic-output/reader-source/smali_classes4/p4p.smali`
- Source Smali blob SHA: `c8dc2593a581fac23f22d5f58599949b1e454548`

The implementation preserves the original region decode, vertical-offset correction, one-time full-image fallback cache, bounds checks, and disposal. Synchronization around decode/close prevents a close race. The previous `RegionPageDecoder` is untouched until its callers can be redirected safely.

Tests cover requested pixel coordinates, out-of-bounds rejection, and idempotent close. Offset-correction behavior is not claimed as runtime-tested; it requires a fixture capable of reproducing the platform decoder's shifted-region response.


## Third faithful Kotlin port: PageTranslation policy

Added `AscentPageTranslationPolicy.kt` and its unit tests, based on the decompiled PageTranslation source. Confirmed constants and formulas:
- Core group: 4 pages
- Context: 1 page on each side
- Follow-up pages: 8
- Ahead pages: `aheadTier * 2 + 8`
- Next chapter pages: `aheadTier + 4`
- Main page cache: 16 MiB base
- Partial cache: 12 MiB base
- Cache multiplier: `1 shl clamp(phoneTier, 0, 2)` (1x, 2x or 4x)
- Tall-page predicate: positive width and height strictly greater than four times width

This file contains the source-backed policy only; the PageTranslation lifecycle and asynchronous state machine still need to be ported and wired to ReaderViewModel.


## Fourth faithful Kotlin port: a5p slice geometry

Added `AscentSliceGeometry.kt` and unit tests, based on the Smali bodies of a5p.d() and a5p.k() (source blob SHA `c8a6280d75345112cbe3828422dabe1baf90acf5`).

- The split condition is strict: height > 4 × width.
- Slice count is max(ceil(height / (width × 2.5)), 2).
- Intermediate vertical boundaries are proportional and rounded down to even coordinates.
- The first and final edges remain 0 and the original image height.
- Split keys append `#index/count`; a single slice retains the original key.

Subsequent inspection of the complete ascent-decompiled-output DEX tree recovered nnj.smali. AscentImageDimensions now covers source PNG IHDR bounds, JPEG marker traversal, all three WebP families (VP8, VP8L packed fields, VP8X 24-bit canvas), and the Android bounds-decode fallback. The JPEG and VP8L branches have direct regression fixtures; parser/device parity still requires the final test gate.


## Build workflow correction

The requested baseline run `52433512628` was produced by `translation-branch-build.yml`, not generic `build_push.yml`. The isolated branch is now included in that exact workflow's branch filters and removed from the generic CI filter to avoid duplicate competing builds. This workflow formats inherited source with `spotlessApply`, checks it, compiles, tests and packages the preview APK.

## p4p close semantics correction

A second review of the actual `p4p.close()` Smali showed that the region decoder is recycled but not nulled/guarded; a subsequent decode attempts region decoding, catches the recycled-decoder failure, and can still use the full-image fallback. The Kotlin port therefore no longer rejects every post-close request. The regression test verifies the source-compatible full-image fallback after close.

## Test-source syntax correction

The first generated test draft escaped Kotlin backtick identifiers instead of emitting actual backticks. All affected test files and this report were normalized before the next build; the corrected syntax is what this branch commit contains.


## Fifth faithful Kotlin port: reading priority and strip progress

Added `AscentTurns`, `AscentScreenDistance`, and `AscentStripProgress`, with tests.

- `AscentTurns` ports the source ReentrantLock/Condition priority gate: minimum reading distance wins; waiters re-evaluate every 250 ms; inactive waiters remove themselves and signal the queue.
- `AscentScreenDistance` ports the asymmetric page/screen distance formulas and 10,000-half-step cap.
- `AscentStripProgress` ports `readingAt`, `wanted`, and `soFar`: the `-2.0f` lookahead sentinel, updating the requested next position, yielding to nearer readers, storing partial bytes through an injected cache callback, and invalidating the owner page only for non-lookahead work.

These primitives are not yet wired to ReaderViewModel. They become the exact building blocks for the remaining PageTranslation lifecycle and PageTranslator adapter.


## Sixth faithful Kotlin port: PageTranslation.strip group planner

Added `AscentStripPlanner` and boundary/continuity tests, mapped directly from the `PageTranslation.strip()` body.

The planner preserves:
- Chapter groups of four pages, with one context page on each side.
- Identity lookup of the current ReaderPage.
- Contiguous-ready expansion left and right from the requested page; a missing page stops expansion in that direction.
- The source's minimum-two-image gate, with the tall-page exception.
- Exact `want`, `coreFrom`, `coreTo`, `moreAbove`, and `moreBelow` calculations passed to `translateStrip`.
- Up to eight additional follow-up pages, only when the initial right-side context is fully contiguous.

Key creation is injected as a callback until the exact Shinpo page identity/delimiter adapter is connected; the planner does not invent a cache-key format.


## Seventh faithful Kotlin port: a9i original model registry

Added `AscentOcrModelRegistry.kt` with a source-complete registry based on the exact `a9i.<clinit>()` body. It includes the detector, all ten recognizer families and their dictionaries, plus the Quick model and dictionary:
- 23 original model files, each with exact filename, expected byte size, immutable revision URL and SHA-256.
- Arabic recognizer retains the source `reverseOutput=true` flag.
- The source language map maps both Chinese and Japanese to the same Han recognizer descriptor; AUTO is not a recognizer entry and must be resolved by the OCR route before lookup.
- Sizes remain hex literals from Smali, avoiding lossy transcription.

Unit tests assert the file count, pinned URLs, SHA-256 shape, unique filenames, Han aliasing and Arabic output flag. Download/session lifecycle remains separate: a9i defines descriptors; n9i/u9i/iqi own loading and verification.


## Eighth faithful Kotlin port: n9i session lifecycle and device profile

Added `AscentPaddleEngineManager.kt` and unit tests from the actual n9i Smali methods `b()`, `j()`, `h()`, and `onTrimMemory()`:
- Reuses a matching session and promotes it to most-recently-used.
- Closes the old session for the same script when its model/profile key changes.
- Keeps at most two sessions and closes the oldest first.
- Normal initialization failures use per-key exponential backoff: 30 seconds initially, doubling to 600 seconds.
- ONNX Runtime `LinkageError` marks the runtime unavailable for the process and prevents repeat initialization attempts.
- Device profile: weak tier is 32-bit or total memory below 5 GiB; default pixel budget 700,000 vs 2,000,000; `block` defaults off on weak devices and on otherwise; `spin` defaults on. Source property overrides and device-derived lines/threads are passed explicitly.
- Memory release thresholds mirror the source: trim >=40, level 15, or level 10 after more than 30 seconds idle; low-memory callback releases too.

The factory remains injected because Ascent's concrete `b2k`/ONNX session creation and `u9i` model-file verification are separate source components. This port does not claim the real ONNX session factory or model downloader has been migrated.


## Registry/session test-source correction

Moved the SHA-256 pattern initialization before the model descriptors so descriptor validation cannot read an uninitialized object field. Normalized test backticks and corrected the final backoff assertion to the 600,000 ms cap.


## Ninth faithful Kotlin port: DecodeService encoded-image store

Added `AscentDecodeImageStore.kt` and Robolectric tests from DecodeService TX1/TX2/TX3 and its `xq6` entry behavior:
- Validates encoded payload size up to 32 MiB and checks decoded bounds before registration.
- Generates non-zero random 64-bit image IDs.
- Access-ordered LRU: at most 8 entries and 96 MiB combined encoded bytes; eviction closes the per-image decoder and adjusts accounting.
- TX2 decode supports full image or clipped region, clamps sample size to 1..1024, uses ARGB_8888 and sRGB, lazily creates one BitmapRegionDecoder per stored image, and rejects output above 16,000,000 pixels.
- TX3 release decrements memory accounting and closes that image's decoder.
- Store shutdown closes all remaining decoders.

The core keeps status codes 0..4 aligned with the Binder protocol. SharedMemory parcel marshalling and the Binder client/service wrapper are still a separate integration commit; this core does not claim those IPC endpoints are complete.


## DecodeService response-code parity correction

Separated invalid/out-of-bounds regions and unavailable region decoders (wire status 3) from valid-region decode failures (wire status 1), and preserved decoder-state failure as status 2. The region status test now asserts the original status value.


## Tenth faithful Kotlin port: DecodeService Binder and SharedMemory IPC

Added:
- `AscentDecodeService`: non-exported Android Service implementing the source Binder transaction IDs (1=store, 2=decode, 3=release).
- `AscentDecodeBinderClient`: SharedMemory input/output mapping, protected read-only descriptors, exact TX1/TX2/TX3 parcel field order, and ARGB_8888 reconstruction.
- Manifest registration as an internal service.
- Robolectric tests covering full-image and region transactions, output pixels, release and missing-id status.

The service uses the already ported DecodeService image store; p4p remains a separate decoder. The client is a synchronous Binder transport and must be called from an IO dispatcher. Reader lifecycle binding and replacement of the original Ascent-side `opc/adi` call sites are not yet wired.


## Binder client resource correction

The transaction client now recycles every reply Parcel after parsing, including non-success status responses and SharedMemory decode responses. Test assertions import Kotest's matcher explicitly. This avoids retaining Binder reply buffers across repeated page-region requests.


## Eleventh faithful Kotlin port: znh OCR route policy

Added `AscentOcrRoutingPolicy.kt` and tests from the znh Smali state machine:
- Initial ML Kit/Paddle selection preserves the force-Paddle/AUTO/global-unavailable gates, the mode permission/force predicates, the special-read Paddle preference, and the `mlkit=first` property.
- First ML Kit failure propagates `RecogniserClosed`; other failures continue toward Paddle, while the caller separately decides whether the optional module should set the global unavailable flag.
- The fallback ML Kit attempt propagates closed sessions and ordinary errors; `MlKitGone` routes to Paddle status; optional-module errors route onward only if the per-language failure timestamp is strictly older than 120,000 ms.
- The obfuscated n9i readiness enum is not present as a standalone class in the diagnostic tree. Its ordinal switch remains opaque in this policy; no guessed human-readable enum names are assigned.

The route policy is not yet wired into the main woh coroutine. Mode predicates are supplied by the adapter because the actual z3l enum class file was omitted from this source snapshot.


## znh AUTO-route correction

Separated the two different AUTO empty-result cases present in znh: fetching/unavailable status branches can return empty before a Paddle attempt (source switch cases 2–4), while the ready branch returns empty only after the Paddle inference attempt returns null (case 1). They are no longer collapsed into a single broad ordinal predicate.


## n9i cache-key and quick-recognizer source correction

The complete decompiled `n9i.m30522b()` body in the diagnostic source was checked. The manager now follows its actual contract:
- Cache key is produced from the recognizer model name, a suffix (`""` only when both optional quick files exist; otherwise `"+quick"`), and raw Ascent options `a5p.f436s`, passed through `pxh.m33563r`. The join is injected instead of substituting a guessed runtime version/profile key.
- Quick selection requires both the source mode predicate and the exact script enum predicate (`rkh.f77875e`). The rkh enum declaration is absent from the committed source tree, so this predicate is injected rather than assuming Latin.
- Present quick assets carry the small model, parsed dictionary and a default confidence of 0.97 (the caller supplies the parsed `sure` override).
- The main recognizer dictionary is explicit session input; file loading/parsing remains in the model repository.
- `LinkageError` marks the ORT runtime unavailable but leaves cached sessions intact in this catch branch. Ordinary `Exception` still closes and clears all sessions.
- `threads` is independently passed to b2k; `i2k` contains max-pixels, block, spin and line-worker settings.


## Twelfth faithful Kotlin port: u9i/iqi model download lifecycle

Added `AscentOcrModelDownloader.kt` with focused unit tests from the full decompiled Ascent sources:
- `u9i.m36502a/b/d/e/f/g/h/i`: per-file readiness, language-group readiness, network-keyed retry state, background single-file/group scheduling and disk-space gate.
- `iqi.m25658a/b`: HTTP Range resume, strict Content-Range validation, 20s connect / 30s read timeout, 64 KiB streaming, SHA-256 verification, partial-file retention on short/interrupted reads, and final rename only after verification.
- Single-file and language-group backoff starts at 60 seconds, doubles to a 30-minute cap, and is bypassed when the active network identity changes.
- The original 20 MiB minimum free-space reserve is preserved separately from the model bytes required by the pending request.
- The downloader uses the exact pinned files from `AscentOcrModelRegistry`; it does not download a model for AUTO, since the source resolves AUTO before requesting a recognizer.

Boundary:
- This commit ports file acquisition and readiness only. It does not claim the complete `b2k` ONNX detector/recognizer inference pipeline or connect downloads into `n9i`/the reader route yet.


## Twelfth faithful Kotlin port: b2k ONNX session factory

Added \`AscentOnnxSessionFactory.kt\` and unit tests from b2k.g() and its constructor:
- Detector: intra-op = configured threads, CPU arena off, memory-pattern follows \`i2k.block\`.
- Full/quick recognizer: intra-op = 1 when line-worker pool is enabled, otherwise configured threads; CPU arena on; memory-pattern off.
- All sessions: inter-op=1, sequential execution, ALL_OPT, error-only log, \`mlas.disable_kleidiai=1\`; \`session.intra_op.allow_spinning=0\` only when \`i2k.spin\` is false.
- Construction is transactional for detector/main recognizer; optional quick model failure is non-fatal, matching b2k.
- Input tensor names are read from the first input in each session.
- Dictionary helper prepends \`blank\` and appends a trailing single-space sentinel.

This ports session configuration and ownership only. b2k's tensor preprocessing, quadrilateral crop, CTC decoding, confidence fallback and parallel region executor remain separate work.


## Thirteenth faithful Kotlin port: b2k geometry, bilinear maps and tensor format

Added \`AscentOcrTensorMath.kt\`:
- \`AscentOcrRegion\`: c2k packed pixels, dimensions, eight-corner quadrilateral and rotation flag.
- \`AscentBilinearAxis\`: d2k half-pixel center mapping, lower/upper indices and interpolation weights.
- \`AscentOcrTensorFormat\`: e2k means \`[0.485, 0.456, 0.406]\`, deviations \`[0.229, 0.224, 0.225]\`, source channel bit offsets \`[0,8,16]\`, and planar FloatBuffer writer.
- \`AscentOcrTensorPreprocessor\`: equal-size lookup-table path and resized bilinear path yielding channel-major \`1x3xHxW\` normalized floats.

Tests cover data shape, up/downscale mappings, constants, packed channel order, four-neighbor interpolation and planar buffer offsets. The detector's connected-component grouping, polygon filtering and recognizer CTC decoding remain separate.


## Fourteenth faithful Kotlin port: b2k recognizer crop preprocessing

A source review of b2k.o() showed recognizer crops use a different normalization path from detector preprocessing. Added \`AscentRecognizerTensorPreprocessor\`:
- fixed recognizer height 48;
- aspect-ratio-derived width, with a minimum width of 320 for already-rotated/vertical crops;
- width minimum 8 and maximum 3,200;
- content width is separate from tensor width so unused right-hand tensor space remains zero-filled;
- half-pixel bilinear sampling via d2k;
- source channel shifts [0, 8, 16];
- normalization to [-1, 1], not the e2k mean/std normalization used by the detector path.

Renamed the previous e2k-based helper to \`AscentDetectorTensorPreprocessor\` to keep those two model-input contracts distinct. Tests cover ordinary/rotated/extreme aspect ratios, zero padding and recognizer normalization.


## Fourteenth faithful Kotlin port: b2k recognizer crop preprocessing

A source review of b2k.o() showed recognizer crops use a different normalization path from detector preprocessing. Added \`AscentRecognizerTensorPreprocessor\`:
- fixed recognizer height 48;
- aspect-ratio-derived width, with a minimum width of 320 for already-rotated/vertical crops;
- width minimum 8 and maximum 3,200;
- content width is separate from tensor width so unused right-hand tensor space remains zero-filled;
- half-pixel bilinear sampling via d2k;
- source channel shifts [0, 8, 16];
- normalization to [-1, 1], not the e2k mean/std normalization used by the detector path.

The e2k mean/std path is maintained separately as \`AscentDetectorTensorPreprocessor\`. Tests cover ordinary/rotated/extreme aspect ratios, zero padding and recognizer normalization.


## Fifteenth faithful Kotlin port: b2k CTC decoding and quick fallback

Added \`AscentCtcGreedyDecoder\` and \`AscentQuickRecognizerFallback\`:
- CTC output is read as [timeSteps, classCount].
- Argmax uses strict greater-than comparison, preserving the first index on ties.
- Class zero is blank; adjacent duplicate class IDs are collapsed, while a blank resets the repeat state.
- Confidence is the mean maximum score for nonblank, non-repeated steps; zero when no such step exists.
- b2k.k() quick route requires an available quick session, a non-rotated region, and threshold <= 1.0.
- Quick result is returned only when confidence >= threshold and the injected source text-validity predicate passes; all other cases invoke the full recognizer.
- Quick-attempt and quick-accepted counters mirror the source counters.

The validator is injected because K2k's implementation class is absent from the available decompiled tree; the port does not fabricate a replacement text-validity regex.


## Sixteenth faithful Kotlin port: b2k detector sizing and probability runs

Added \`AscentDetectorPostprocessor\` with the source-backed front half of b2k.j():
- Small source images where width+height <64 are padded to at least 32x32, preserving their pixels at the top-left.
- If the smaller side is below 64, dimensions are scaled until that side reaches 64.
- The larger side is capped at 4,000.
- The configured detector pixel budget is then enforced with a square-root scale factor.
- Both tensor dimensions are rounded using Java \`Math.rint(size/32)*32\`, with a 32-pixel minimum.
- Detector probability-map runs use a strict >0.2 threshold and inclusive x endpoints.
- Runs are connected only across adjacent rows whose x ranges overlap/touch; deterministic union-find roots preserve source run order; at most 3,000 components continue to contour tracing.

The downstream polygon contour builder, component area/fill tests and quadrilateral quality filters call h2k/g2k helpers whose class bodies are absent from the available source tree. This commit stops at the proven connected-run stage rather than substituting an unverified contour algorithm.


## Seventeenth faithful Kotlin port: b2k quadrilateral score and geometry filter

Added \`AscentDetectorPolygonFilter\` for the verified portion of b2k.j() after contour extraction:
- Rejects source polygon area <3.
- Applies an injected corner-order normalization callback (the h2k.b body is absent).
- Clips its floor/ceil bounding box to the detector probability-map bounds.
- Reproduces signed edge-distance point inclusion with a 0.5-pixel tolerance and averages only included detector scores.
- Rejects mean confidence <0.4.
- Reproduces the 1.4 harmonic-side inset allowance and minimum adjusted side length of 5.
- Maps the four normalized corners back to original image coordinates with Math.rint and bounds clamping.
- Applies the optional Reader-side region filter through an injected bounds predicate.

The missing h2k contour extraction and corner-order helper implementations remain explicit integration dependencies; this code consumes their four-point output and does not invent a substitute contour algorithm.


## Nineteenth faithful Kotlin port: a5p image dimensions and region-slice facade

Added \`AscentImageDimensions\` and \`AscentPageProcessor\`:
- PNG IHDR and JPEG SOF dimensions are read directly from the encoded header.
- WebP/other formats and unrecognized headers go through Android BitmapFactory bounds fallback, not a guessed WebP parser (the original nnj helper is missing from the committed diagnostic source snapshot).
- Page layout uses the exact a5p slice-count/boundary helpers and source page key.
- A single p4p decoder instance is reused across slice requests so the original full-image fallback is cached.
- Slice dimensions and bounds are validated, then decoded slices are drawn at their original vertical offsets into the page Bitmap.

The larger a5p group/window coordinator, full-image reuse, DecodeService selection and long-page multi-source assembly remain separate methods to port; this facade does not claim all a5p methods are complete.


## Page/detector edge-case correction

Fixed lazy decoder cleanup to check the actual \`Lazy\` delegate before closing it. Detector run extraction now requires \`score > threshold\`, so NaN scores cannot become one-pixel foreground runs. Polygon filtering rejects non-finite reported areas, and its bounds-callback test compares quadrilateral contents rather than relying on JVM IntArray reference equality.


## Twentieth faithful Kotlin port: csb StaticLayout rendering path

Added \`AscentImageRenderer\`:
- Requires the \`gbc\` background-restorer adapter; all valid regions are restored before the first text draw.
- Builds StaticLayout with center alignment, 1.05 line spacing, includePad=false, break strategy 1 and optional hyphenation 2.
- Uses nine text-size fitting attempts.
- Applies region rotation around its center.
- Renders an outline stroke pass before the filled text pass.
- Validates region bounds and skips regions whose background repair fails.

The full csb style resolver and concrete gbc.m21274f integration remain to be ported. This is the StaticLayout/Canvas drawing core, not a claim that all csb behavior is complete.


## Twenty-first faithful Kotlin port: PageTranslation lifecycle engine

Added \`AscentPageTranslationEngine\` plus Reader/Translator port interfaces. This composes the previously ported Ascent pieces into one controller:
- source page cache and partial cache at 16 MiB / 12 MiB base, scaled by the clamped phone tier multiplier;
- ahead window \`aheadTier * 2 + 8\` and next chapter \`aheadTier + 4\`;
- a single-thread ahead scheduler, page-fetch jobs, readiness watches, and cancellation outside the current window;
- Reader page lifecycle callbacks, source-language warm hook, page cache invalidation, retry state, and reader close cleanup;
- Ascent strip planner, priority turns, incremental Progress callbacks and original \`translateStrip\` arguments;
- single-page fallback through the original \`translate(image,key,sourceLang)\` contract if strip planning is not applicable.

This remains an engine/controller port behind \`AscentReaderPagePort\` and \`AscentPageTranslator\`; the concrete Shinpo ReaderPage adapter and ReaderViewModel redirection are still pending. Existing Shinpo translation providers remain untouched.


## Twenty-second faithful integration component: Ascent ↔ Shinpo translation adapter

Added \`AscentShinpoTranslatorAdapter\` implementing the original PageTranslator method shapes:
- \`translate(image,key,sourceLang)\`
- \`translateStrip(keys,images,want,coreFrom,coreTo,sourceLang,targetLang,moreAbove,moreBelow,progress,nextKeys,nextImages)\`

The adapter sends OCR to an injected Ascent recognizer, sends only each recognized text string to an injected Shinpo text-translation callback, then gives the translated Ascent regions to the Ascent renderer. Image decoding/encoding are injected so page format and output quality remain host-controlled.

The adapter does not import, edit, or duplicate any provider implementation. The actual \`TextTranslator\` function reference is supplied at construction. The OCR callback still needs the concrete \`woh/znh/b2k\` engine; it is not replaced with Shinpo's old OCR.


## PageTranslation lifecycle state correction

Recorded the current Reader page in \`onPageShown\` so ahead translation can resolve the active chapter's page list, and clear that reference on reader close. Removed temporary maps that were no longer required by the strip planner callback.


## Twenty-third faithful Kotlin port: b2k recognizer ONNX execution

Added \`AscentOrtRecognizerSessionRunner\` and \`AscentPaddleTextRecognizer\`:
- creates recognizer input tensor with the source [1,3,48,width] shape from the separate recognizer preprocessing path;
- invokes quick or full ONNX session with the source session input name;
- validates output tensor dimensions and FloatBuffer length, then delegates to the CTC greedy decoder;
- applies the b2k quick-vs-full confidence/text-validity fallback and rotated-region exclusion.

The quadrilateral crop and h2k contour extraction that feed these recognizer regions remain separate dependencies. This component accepts an already extracted \`AscentOcrRegion\`; it does not claim the whole OCR path is connected yet.


## PageTranslation ahead-window edge-case correction

The reader-page reference is now validated against the live chapter page-list bounds before lookahead. Fetch jobs outside the newly calculated window are cancelled before returning from an all-ready/empty window, so stale work cannot remain registered merely because there is no missing page in the current window.


## Twenty-fourth faithful Kotlin port: Paddle page OCR composition

Added \`AscentPaddlePageOcrEngine\`, composing the existing Ascent detector, source-derived polygon score/geometry filter, language session resources and CTC recognizer:
- obtains n9i/b2k session and dictionary resources for the selected script;
- runs detector and extracts contour candidates through the source h2k adapter;
- applies source-backed area/confidence/geometry filters;
- passes accepted quadrilaterals to the source b2k perspective-crop adapter;
- runs quick/full ONNX recognition and returns text, confidence, crop region and page-space quadrilateral.

The h2k contour and b2k perspective crop bodies are still explicit injectable dependencies because those source helper bodies are not present in the available diagnostic tree. The composition layer does not replace them with approximate contour/crop code.


## Ahead-fetch registration race correction

Changed ahead-fetch and readiness-watch jobs to \`CoroutineStart.LAZY\`, register them in the keyed job map first, then start them. Completion now uses conditional \`ConcurrentHashMap.remove(key, currentJob)\`, so:
- a job cannot complete before its registry entry exists;
- an old job cannot remove a newer job registered under the same page ID;
- cancelling stale-window entries remains idempotent.


## Translation adapter: preserve Ascent strip as one OCR operation

Refactored \`AscentPageOcr\` to expose \`recognizeStrip(request)\`, returning OCR regions keyed by page. \`translateStrip\` now invokes OCR once for the entire group and passes through every original strip parameter (core bounds, want, context flags, follow-up page images/keys and Progress). Text translation remains a per-recognized-string callback into Shinpo's existing translator, and output regions are sent to the Ascent renderer. This avoids degrading the Ascent strip method into repeated per-page OCR calls.


## Twenty-fifth faithful Kotlin component: woh/znh OCR route controller

Added \`AscentOcrTranslateController\` with explicit ML Kit and Paddle adapters:
- route selection delegates to source-derived znh mode/language policy;
- ML Kit closed-recognizer failures propagate;
- ordinary ML Kit failure marks that language unavailable and proceeds to Paddle;
- optional-module failure records the per-language timestamp without making ML Kit globally unavailable;
- Paddle readiness remains an opaque n9i source-switch ordinal, preserving AUTO empty-result branches without inventing names;
- language-specific unavailable state can be cleared when the optional module becomes available again.

The exact ML Kit exception mapping and concrete ReadService adapter are supplied by the source ML Kit module integration; this controller does not reinterpret unrelated failures as a closed recognizer.


## Paddle image adapter

Added \`AscentPaddleRunnerAdapter\` to connect encoded Reader page images to the Ascent Paddle page engine:
- decodes the encoded page through the injected image codec;
- copies the ARGB pixel array into the Ascent page OCR engine;
- routes through language-specific n9i resources;
- converts each accepted quadrilateral/result into an Ascent render region through a csb style resolver;
- releases the decoded bitmap in all return/error paths.

This is a concrete bridge from znh Paddle route to the already-added detector/crop/recognizer composition. The h2k contour and b2k perspective crop implementations remain their own dependencies.


## Twenty-sixth faithful Kotlin port: h2k convex hull and minimum-area rectangles

Added `AscentMinimumAreaRectangle` and `AscentH2kContourExtractor` from the verified JADX bodies of h2k.m21911a/m21912b/m21913c:
- Sorts and deduplicates run-endpoint coordinates, builds the source monotonic convex hull, and evaluates each hull edge as a rectangle axis.
- Preserves the source minimum-area comparison and the exact four-corner construction.
- Ports h2k.m21912b stable X sorting and corner ordering.
- Correctly models g2k.f31286b as the shorter rectangle side (not polygon area); b2k rejects a contour only when that value is below 3 pixels.
- The Paddle page OCR engine now defaults to this source-backed contour extractor and corner ordering instead of requiring callers to supply guessed geometry.

Optimized detector connected-component grouping:
- Replaced repeated `runs.indexOf` and nested row-pair scans with row-index buckets and the source's adjacent-row two-pointer scan.
- Retains deterministic union-find roots and component source order.
- Added geometry, duplicate/collinear, minimum-side and grouping regression tests.

The b2k perspective sampling/rotation stage and the remaining h2k-to-render path are still separate work; this port does not claim full page OCR is complete.


## Twenty-seventh faithful Kotlin port: b2k perspective crop and vertical rotation

Added `AscentPerspectiveCropper` from the b2k.f body:
- Computes output dimensions from the maximum of the opposite edge lengths, using source integer truncation.
- Samples the four-corner transform on its source grid and clamps source coordinates to the image.
- Performs three-channel bilinear interpolation with the source `Math.rint` rounding and channel bit offsets.
- Keeps ordinary regions in their sampled orientation; regions whose height/width ratio is at least 1.5 are transposed and marked `alreadyRotated`, matching the recognizer contract.
- The Paddle page OCR engine now defaults to both source-backed h2k contour extraction and b2k perspective cropping.

Added tests for axis-aligned sampling, perspective interpolation, source rounding, tall-region rotation and invalid inputs. RTL output ordering and b2k's optional reverse-orientation recognition retry remain pending.


## Twenty-eighth faithful Kotlin port: t1k dictionary parser and n9i cache key

Added `AscentOcrDictionaryParser` as a literal line-oriented port of t1k.m35686a():
- exact two-space `character_dict:` header and exact two-space `- ` list prefix;
- CRLF normalization, space-only trimming, YAML single-quote unescaping and stop-at-first-non-list semantics;
- missing header or empty section returns null, matching the source helper.

Added `AscentOcrCacheKey` from pxh.m33565r(): the key is exactly the concatenation of model name, the caller-selected quick suffix and raw Ascent options, with no inserted separators. The session manager now has this source implementation as its default while retaining injectable keys for isolated tests.


## Twenty-ninth faithful integration component: n9i resource repository

Added `AscentPaddleResourceRepository`, joining the source components into a language-scoped runtime:
- Uses the Android private model directory, active `ConnectivityManager.activeNetwork` identity, and existing u9i/iqi downloader.
- Waits until the detector, recognizer model and dictionary are all ready; then parses the original `t1k` dictionary and prepares CTC blank/trailing-space tokens.
- Requests Quick model/dictionary independently and treats them as optional; eligibility is restricted to the source's Latin enum case.
- Reads `quick`, `threads`, `max`, `block`, `spin`, `lines` and `sure` from the raw comma-delimited Ascent options string.
- Opens and caches source-configured ONNX sessions via n9i manager; one page run now sends the same language session to both detector and recognizer.
- Uses the Android memory/64-bit device profile and the same source options for memory and worker settings.

The repository exposes a concrete Paddle page-recognizer adapter but does not yet replace Shinpo's OCR route; ML Kit routing, the original woh orchestration, csb/gbc rendering, and ReaderViewModel integration remain the next stage.


## Thirtieth integration component: use Ascent Paddle inside Shinpo's existing automatic OCR route

Added `AscentPaddleOcrEngine` implementing the existing `UncoveredOcrEngine` contract:
- Converts Ascent quadrilaterals, confidence, vertical crop state and tilt into Shinpo `TextBlock` geometry.
- Supports the languages/scripts actually present in the a9i model registry; AUTO is resolved only from evidence, and unsupported scripts remain on the existing Paddle fallback.
- For missed-region OCR, the Ascent detector rejects candidates already covered by an ML Kit line using Shinpo's existing half-overlap geometry rule.
- Model downloads and ONNX sessions use the new resource repository; until a model is present or when ONNX fails, the existing Paddle V5/Manga reader remains the fallback.
- The existing `AscentAutoOcrEngine` now selects these Ascent-backed wrappers; the old translation provider, OCR preferences and manual engine choices are untouched.
- Quick recognition is enabled through the source caller default when both Quick model assets are present; the recovered k2k.a(String) text gate is applied before accepting Quick output, and the runtime quick option can still disable it.

This is the first live OCR route integration in Shinpo. Device/runtime acceptance and reader-page validation remain separate gates.


## Unit-test diagnostics and corrections

A full release unit-test pass exposed several issues that compilation alone could not catch. Corrected:
- ONNX Runtime `OrtSession` is a concrete class, so tests now use the project's existing MockK dependency instead of Java dynamic proxies.
- The source queue must reject an inactive waiter before it can acquire an idle turn.
- The AUTO-route “ready but Paddle miss” test now uses the source ordinal for the branch that attempts Paddle and then returns empty.
- Confidence/mean-score tests use a small tolerance for Float-to-Double representation.
- A test of the default n9i cache key now injects a deterministic clock instead of invoking the Android SystemClock stub.
- JPEG SOF headers can be shorter than PNG IHDR headers; the generic minimum check now allows a valid 4-byte JPEG prefix while each parser retains its own segment-length checks.
- p4p rejects invalid image bounds before attempting region decode.
- Bitmap pixel tests explicitly use Robolectric's native graphics mode; LRU tests use valid encoded PNG input so decode actually touches the intended entry.


## Translation adapter batching correction

The PageTranslator adapter now sends all recognized strings for a complete strip through Shinpo's existing list-based translation callback exactly once. It validates the returned item count before rendering, then assigns the translated results back to their original page/region positions. Single-page translation uses the same list contract with one item. No provider implementation or provider configuration was changed.


## Language resolver package correction

Moved the Ascent script/language resolver into the ascent package so the route adapter and its focused unit tests reference the same internal component without cross-package visibility mistakes.


## znh AUTO readiness switch correction

The readiness switch is not shared between AUTO and an explicit recognizer language. AUTO's ready branch is the one that actually calls Paddle and maps a no-text result to an empty list; fetch/unavailable AUTO branches return empty before Paddle. The policy now keeps the AUTO ordinal-1 branch distinct from the ordinary-language ordinal-0 branch. ML Kit cancellation is also rethrown rather than swallowed by route fallback.


## ONNX native boundary and unit-test correction

Introduced `AscentInferenceSession` as a pure Kotlin interface with an Android `AscentOrtInferenceSession` implementation:
- Detector and recognizer tests now inject fake inference handles and never initialize ONNX Runtime JNI.
- Production still wraps and executes the original `OrtSession` objects, copies output tensors and closes native resources transactionally.
- Detector preprocessing, output-shape validation, probability-map extraction and CTC decode remain independently testable without native libraries.
- Quick and full recognizer paths share the same session contract, avoiding test-only behavior in production code.

The Binder TX1/TX2 instrumentation test currently requires Android's real SharedMemory/ashmem kernel support. Robolectric returned the service's invalid-memory status for those transactions, so it is excluded from the JVM unit-test gate pending on-device instrumentation; DecodeImageStore and region decode remain covered by pure JVM/Robolectric tests.


## Thirty-first faithful Kotlin port: gbc bitmap/mask primitives

Added `AscentGbcMaskOps` from gbc.m21269a through m21273e:
- Pixel sampling honors bitmap bounds and the optional source sample predicate.
- RGB clustering uses online integer means, Manhattan distance, the source threshold comparison and descending cluster population.
- 2D mask dilation follows the source's two-pass horizontal/vertical scan, then intersects the allowed mask.
- RGB difference ignores alpha and sums the three channel deltas.
- Flood-fill queue insertion marks a pixel exactly once and respects the blocked mask.

These are exact reusable primitives for the larger gbc background restoration routine. The full m21274f flood-fill/edge-color selection and csb typography/style policy are not yet ported; no claim of complete background restoration is made.


## Thirty-second faithful Kotlin port: csb/gld text style and fit rules

Added `AscentCsbRenderStyle` from the original csb/gld helpers:
- Parses only the original seven-character `#RRGGBB` lettering override and preserves fallback colors for Art and small-text regions.
- Computes the original sRGB linearized luminance threshold (0.179) and chooses black/white outline contrast.
- Ports the vertical/horizontal preferred maximum font-size formula and narrow-width 4.5× threshold.
- Ports the line-width maximum helper and three outline-width formulas (Art 22%, small 16%, standard 10%, with original minimums).

The current Canvas renderer now consumes these color/outline rules and can derive its text-size ceiling from the original OCR region font size and vertical flag. The exact csb bubble/Art/flat layout selection and neighbour collision recovery still need their complete region records and lifecycle wiring.

## Source-faithful ports added after the 58% baseline

### PageTranslation RetryAllowance

Added `AscentRetryAllowance.kt` from the original `RetryAllowance.smali` and its nested `Failing` class:
- Keeps the page-failure map (`since`, `times`, `wantAt`) separate from the unsettled-page set.
- Preserves the linear per-page delay `min(firstDelayMs * times, maxDelayMs)`.
- Preserves the single pending timer, earliest-deadline rescheduling, finite allowance, `due`, `answered`, `worthWaiting`, `afresh`, `settled`, `restart` and `clear` semantics.
- This is distinct from the separate loader `PageRetries` schedule (2s / 6s / 15s); the PageTranslation instance uses 12 / 5s / 30s / 20s.

Focused source-behavior tests were added. They are not the Android runtime acceptance gate.

### CSB predicates passed into gbc

Added `AscentGbcFilters.kt` with source-backed predicates:
- `qrb.a(II)Z`, `rrb.a(II)Z`, and `srb.a(II)Z` are ported from their available Smali method bodies.
- `csb.m17417m` row-segment lookup preserves the `y + pageOffset` map key and inclusive x bounds stored at indexes 1 and 2.
- `csb.m17418n` preserves the per-column top/bottom range and strict row min/max x comparisons.
- The `AscentUrbFilter` and `AscentVrbFilter` classes are provisional call-site reconstructions only. Their `urb.smali` and `vrb.smali` bodies are absent from the available diagnostic DEX tree, so they are not accepted as faithful ports.

Boundary: the original `zrb`/CSB region-state construction is not yet connected to these predicates; the renderer still receives an injected `AscentBackgroundRestorer`, and no production GBC adapter is instantiated.

## Thirty-third faithful Kotlin component: PageTranslation RetryAllowance

Added `AscentRetryAllowance.kt` from the original `RetryAllowance.smali`, kept separate from the reader loader's `PageRetries` policy:
- Constructor defaults preserve `max=12`, `firstDelayMs=5,000`, `maxDelayMs=30,000`, and `waitMs=20,000`.
- Per-page failures retain the original first-failure timestamp, increment attempt count, and schedule a linear `firstDelayMs * times` delay capped at `maxDelayMs`.
- A single pending timer is maintained; a newly earlier deadline can move it forward, while later deadlines do not replace it.
- `due(now)` uses the source's `wantAt <= now + firstDelayMs` window and removes only the returned page IDs from the unsettled set.
- `answered`, `next`, `afresh`, `settled`, `isUnsettled`, `restart`, `clear`, and `worthWaiting` preserve their distinct source semantics, including the 20-second wait horizon.
- Added focused tests for linear/capped delays, timer movement, answered allowance reset, wait eligibility, settlement, and clear behavior.

Integration boundary: `AscentPageTranslationEngine` now uses this allowance for its PageTranslation retry lifecycle, with synchronized scheduling/reset and a retry-generation guard against stale timer rescheduling. The separate `AscentPageRetries` remains for the reader loader's independent 2s/6s/15s retry policy; the two state machines are not merged. The controller still needs its concrete ReaderPage adapter and production lifecycle wiring.

## Thirty-fourth faithful PageTranslation port: ahead window and stitch continuation

Updated `AscentPageTranslationEngine.translateAhead()` against the source `PageTranslation.translateAhead()` body:
- Resolves the visible page by object identity inside the current chapter page list and aborts when the reader's showing pair no longer matches.
- Builds the current-chapter window with `aheadTier * 2 + 8` pages.
- Appends up to `aheadTier + 4` pages from the next chapter only when the current window reaches the chapter boundary; it does not fill unused quota by taking an arbitrary remainder.
- Models `viewerStitches` continuation using the source's sequential next-page identity check, keeps that continuation page in the fetch-retention window, and preserves the distinct `aheadLeftOpen` retry path.
- Preserves `aheadTried`, `isUnsettled`, and translated-cache checks before page reads; missing bytes schedule ahead fetching and readiness observation; a missing final stitch continuation is fetched and watched separately.
- Preserves the source's bounded eight-attempt, 2,500 ms next-chapter arrival wait.
- Adds explicit Reader-port callbacks for translation-enabled state, cached-page detection, and pending next-chapter availability. These are contracts for the concrete Shinpo Reader adapter, not defaulted guesses about Reader state.

Integration boundary: this is a source-backed controller path but no concrete `AscentReaderPagePort<ReaderPage>` is instantiated in `ReaderViewModel` yet. Cache persistence, actual Reader invalidation/render handoff, and the production translator/OCR construction still need implementation before this component counts as end-to-end integrated.

## Thirty-fifth faithful scheduling correction: Turns initial wait

Rechecked `PageTranslation$Turns.enter()` directly in Smali and corrected `AscentTurns.enter()`:
- A waiter is first appended to the shared waiting list.
- If no turn is held, its distance is positive, and a nearer request may still arrive, it performs the initial 250 ms condition wait.
- The source checks `isActive` only inside the subsequent arbitration loop; it does not reject an inactive request before the initial wait.
- Nearest-distance arbitration, stable first waiter on ties, 250 ms re-evaluation, cancellation removal/signalling, and `leave()` signalling remain intact.

## Retry lifecycle integration correction

Connected the source-backed `AscentRetryAllowance` to the PageTranslation controller and serialised allowance mutation, timer scheduling, and chapter/settings reset under one monitor. A retry generation token prevents a cancelled timer from re-registering itself after `dropRetry()`. Due pages are delivered as one page-id set through `onPagesStale`, matching the source callback shape. Chapter `warm()` is gated by the translation-enabled setting; the default translator warm implementation remains a no-op.

Verification boundary: these commits trigger the named Android Preview Kotlin build workflow. Do not count the controller as Reader-integrated until the concrete page adapter and image display path are connected, and do not count background restoration as ported until the complete `gbc.f()` body replaces the current custom eraser path.

## GBC source-body audit and correction (2026-12-30)

Source inspected:
- `gbc.smali`, method descriptor `f(Bitmap, Rect, int, qrb, ebc, srb, Integer, int): int`, source lines 568–3,527.
- `csb.smali`, the three call sites that invoke `gbc.f`.
- `qrb.smali`, `rrb.smali`, and `srb.smali` predicate bodies.
- The earlier diagnostic extraction omitted these helper classes. A follow-up scan of the complete ascent-decompiled-output DEX tree recovered `hac.smali`, `urb.smali`, `vrb.smali` and `syo.smali`; their helper bodies are now ported and tested in Kotlin.

Source-backed behavior now recorded in the Kotlin port:
- The function clips its Rect to the Bitmap, rejects either side <2, and rejects area >3,000,000 pixels.
- It forms the first mask from `qrb.a(x,y)` (or true when the optional qrb is omitted), then forms `zArr2` from that first mask AND `ebc.a(x,y)`. In the current request adapter these correspond to `regionFilter` and `sampleFilter`; `letteringZone` represents their intersection.
- Candidate pixels are selected only inside `zArr2`, and only when RGB-Manhattan distance from the background palette is strictly >45 for an explicit background override or >84 otherwise.
- A pixel is classified as a stroke only when its nearest letter-palette distance is <=120 and is strictly less than its nearest background-palette distance.
- The enclosed-area check counts `zArr2 && !exterior && !stroke`; when that share is <=50%, the source fills `zArr2 && !exterior` into the stroke mask.
- The antialias expansion after the first dilation requires the first-dilated mask to be true, the pixel not already to be a stroke, and background distance >36.
- The final smoothing/write path keeps the inner dilation as the write mask; the larger outer dilation is used only as the reconstruction exclusion boundary.

CSB call-site default masks:
- Main qrb/rrb/srb call: default mask `0xC0`; source GBC therefore uses `maximumStrokeShare=1.0`.
- Override-color urb call: default mask `0xA8`; source GBC uses `maximumStrokeShare=1.0` and the explicit region background override.
- Per-Rect vrb fallback call: default mask `0x68`; bit `0x80` is not set, so GBC uses `maximumStrokeShare=0.55`. The Rect is expanded by 4px on all sides before the call.

Remaining source gaps and integration status:
- The `hac` histogram helper has since been recovered from the complete DEX and is now used by `AscentGbcBackgroundRestorer`; its RGB/luma, class selection and component decisions have focused regression coverage. Visual/device parity for the full `gbc.f` routine remains a separate acceptance gate.
- `urb` and `vrb` source bodies have since been recovered; `AscentUrbFilter` and `AscentVrbFilter` mirror their half-open Rect containment semantics, including the optional Rect argument on `urb`.
- `AscentZrb` now carries the source-proven typed parent/child `zrb.p` list and maps those fields into `AscentCsbBackgroundState`; batch restoration preserves the source GBC-then-deferred-cleanup order. The remaining gap is the live producer that attaches this state to OCR `AscentRenderRegion` objects.
- `AscentGbcBackgroundRestorer` is not yet injected into a production `AscentImageRenderer` instance. Shinpo's current live OCR/render path still uses the old service/eraser route. Do not count this module as end-to-end connected.
- The new GBC unit cases cover the qrb∩ebc mask direction, the strict 45/84 background thresholds, the <=120 letter-distance threshold, the strict comparison against the background, enclosed-fill mask direction, and the >36 antialias condition. The current workflow skips release unit-test execution; those tests are authored but not reported as executed.

## Reader integration audit (current branch head)

- `ReaderViewModel` still instantiates `TranslationLookahead` and calls `translationLookahead.onPageSelected`.
- `AscentPageTranslationEngine` and `AscentShinpoTranslatorAdapter` exist but are not instantiated by `ReaderViewModel`.
- The Android manifest declares `AscentDecodeService`, but the client/service binding owner and the actual Ascent page pipeline lifecycle must still be traced and connected.
- Existing Shinpo translation provider implementations remain untouched.

## CSB scanline branch port and exact callback field map

Added `AscentCsbBackgroundRestoration.kt` and `AscentCsbBackgroundState`, then attached the optional state to `AscentRenderRegion.backgroundRepair`. The implementation is based on `csb.l(Bitmap, zrb, pageOffset)` at `csb.smali` lines 6863–8721.

The scanline branch is ported with the source constants and sequence:
- Shift source Rects by `pageOffset`; if the source Rect list is empty, use the main area.
- Pad Rects by `max(2, int(lineScale * 0.12))` for Art or `max(2, int(lineScale * 0.30))` otherwise.
- Expand the main repair area by `max(3, int(lineScale * 0.25))` for Art; otherwise use factor 1.6 when scanline runs exist or 0.45 when they do not.
- Union padded Rects and the optional clip only on the non-Art path, then intersect with the scanline bounds inset by `max(2, int(min(width,height) * 0.03))`.
- Build the source row map keyed by absolute scanline y and the x-column top/bottom arrays; keep row min/max x under local y (`absoluteY - pageOffset`).
- When the source run-rectangle flag is set, iterate the shifted source Rects (not padded Rects), derive each Rect's vertical extent from the per-column arrays, and apply `lineScale * 4` expansion. A source-review correction changed the Kotlin loop from padded Rects to shifted source Rects; a focused regression test locks this difference.
- Evaluate the eight perimeter samples of each 3×3 grid through `csb.m17418n`; select the corresponding padded Rect when at least three samples fail.
- Construct qrb/rrb/srb with the same source-backed state and call GBC with mask `0xC0`, null background override, and maximum stroke share 1.0. A zero return follows the source diagnostic path; it does not invoke a second restoration algorithm.

Callback fields are now mapped from the source constructors:
- `qrb`: shifted source Rects, scanline bounds, top/bottom column arrays, row-bound refs/maps, and selected padded Rects.
- `rrb`: the pre-runRect repair-bounds snapshot, shifted source Rects, selected padded Rects, cached row/segment state, page offset, derived run Rects, optional clip, scanline bounds, and column arrays.
- `srb`: row cursor/list state, the row-segment map, page offset, and padded Rect exclusions.
- `csb.m17417m` keeps its absolute-y map lookup (`localY + pageOffset`) and inclusive segment x test. `csb.m17418n` keeps the source column envelope and strict x comparison against the row minimum/maximum.

Important boundary:
- The Kotlin `AscentCsbBackgroundState` is a typed carrier for the fields observed by `csb.l`; the producer that constructs the original `zrb` state from Ascent region/reader data has not yet been ported or connected. The new renderer field is therefore not evidence that production OCR regions currently carry this metadata.
- The Kotlin restorer now has source-backed flat/Art and scanline branches, and the `urb`/`vrb` predicates are present. Those paths are still isolated from the live OCR-to-render callback because the Reader-side region producer has not been connected.
- The `hac`, `urb` and `vrb` helper bodies are recovered. The full GBC path still needs end-to-end visual/device parity verification, and `AscentGbcCsbBackgroundRestorer` is not yet instantiated by the live Reader rendering path.

Tests authored:
- `AscentCsbBackgroundRestorationTest` checks the scanline absolute-y/page-offset mapping, strict column envelope, separate padded Rects, and the source requirement that run Rects originate from shifted source Rects.
- Workflow status is reported separately; these tests are source-focused unit tests and have not been reported as executed by the current Preview Kotlin workflow.

## Thirty-sixth faithful a5p port: mutable Bitmap decode and JPEG encoding

Added `AscentA5pBitmapCodec.kt` from the exact `a5p.smali` method descriptors:
- `e([B)Bitmap` / JADX `m239e`: creates `BitmapFactory.Options`, sets `inMutable=true` and `inPreferredConfig=ARGB_8888`, decodes the encoded byte array, and returns null on any thrown failure.
- `h(Bitmap)[B` / JADX `m240h`: compresses JPEG at quality `0x5c = 92` using an initial `ByteArrayOutputStream(0x10000 = 65,536)` and returns its bytes. The source ignores the boolean result from `Bitmap.compress`, so the port does the same.
- Added native-graphics unit cases for mutable ARGB_8888 output, invalid-data null handling, and successful JPEG round-trip dimensions.

This completes the mutable Bitmap and JPEG-92 helpers only. Additional A5P components have since been ported: PNG/JPEG/WebP dimensions, p4p region decoding, 20M-pixel sampling/retry, long-page slice priority/preview/progressive state, language-group cache trimming and the transparent-page alpha gate. The complete recursive a5p.o/r coordinator, all cross-page/memory-budget branches and live Reader dispatch remain incomplete. Tests are authored; no CI test/build result is claimed for this unpushed batch.

## Source recovery correction: GBC histogram and region predicates

A follow-up inspection of the complete `ascent-decompiled-output` DEX tree found the original `hac.smali`, `urb.smali`, and `vrb.smali` bodies that were absent from the earlier diagnostic-only extraction. The current Kotlin implementation already contains the recovered logic:
- `AscentGbcBackgroundHistogram` ports `hac` RGB distance, strict palette membership, integer luma, Otsu thresholding, class means, four-connected component shares, and the 75% / 15% / 35% orientation decisions.
- `AscentUrbFilter` and `AscentVrbFilter` match the source half-open Rect containment semantics, including the optional Rect accepted by `urb`.
- `AscentCsbBackgroundRestorer` wires these predicates into flat and Art GBC routes. This corrects the older note that these two predicates and the histogram helper were still unrecovered.

Added direct regression coverage for the histogram's RGB/luma helpers, minority-letter/background ordering, ambiguous equal classes, minimum sample count, invalid dimensions, and strict palette membership. This closes the source-recovery/test gap for these helpers; it does not by itself prove on-device visual parity or complete Reader lifecycle integration.

## Source recovery correction: CSB speck colour selection

Recovered `syo.smali` from the complete DEX tree. `syo.c([I,List<Integer>)` returns the integer-truncated RGB mean of the listed pixel indexes, forces opaque alpha, and returns null for an empty list. `syo.b(II)` is RGB Manhattan distance and `syo.a(III)` enumerates the eight in-bounds neighbours in row-major order.

Added `AscentSyoColorSelector` with direct regression coverage and made it the default `AscentCsbSpeckCleanup` selector. The default `AscentGbcCsbBackgroundRestorer` now enables the source `trb` cleanup on the scanline path instead of silently omitting it. Explicitly passing null still disables that optional route for callers reproducing a source path without `trb`.

This closes the missing colour-selection dependency; it does not prove the full ReaderViewModel bridge or device-level background parity.

## Source-faithful CSB parent/child restoration and two-phase cleanup

A full trace of `csb.z(Bitmap, List<Pair<...>>)` and `csb.l(Bitmap,zrb,pageOffset)` confirmed that each parent `zrb` is followed by every `zrb.p` child during the GBC phase. All returned `trb` cleanup closures are then invoked only after every region's GBC work has completed, before Canvas text drawing.

Updated `AscentZrb.p` from an opaque `List<Any>` to the source-proven `List<AscentZrb>`, and carried those children through `AscentCsbBackgroundState.nestedRegions`. Added a batch restoration hook to `AscentBackgroundRestorer`; the normal renderer uses it once per page, while `AscentGbcCsbBackgroundRestorer` processes all parent/child GBC regions first and defers all successful scanline cleanups until the end of that batch. The default non-batch behavior remains compatible with simple/injected restorers.

Added tests for nested zrb state preservation and the renderer's one-call batch hook. This closes a real ordering/region-loss gap in the CSB port; it does not yet connect the Ascent renderer to the live Reader's final bitmap callback.

## Source-faithful k2k quick-text gate

Recovered `k2k.a(String)` from the complete DEX. It rejects blank input, every UTF-16 character in the inclusive U+0250–U+2070 interval, and direct letter↔digit transitions; punctuation/whitespace-separated digits remain valid. This is the method called by the source quick-recognizer fallback, not the adjacent static token regex fields.

Added `AscentK2kTextValidator` and exact boundary/transition tests, then replaced the permissive `isNotBlank` injection in the production Ascent Paddle route with the source validator. The Ascent auto OCR route now permits the Latin-only Quick model when the runtime `quick` option allows it and both Quick assets are available; resource repository still falls back to the full recognizer when assets are absent, text fails validation, confidence is below threshold, or the crop is rotated. The model repository's runtime option can disable Quick explicitly. No cloud translation provider was touched.

## A5P JPEG cursor parity correction

Inspected the complete `a5p.n([B)[I` Smali body instead of relying on generic JPEG marker parsing. Its cursor requires an FF marker exactly at the current offset, skips only repeated FF fill bytes, stops at SOI/EOI/SOS and restart/TEM markers according to the source, validates SOF length >=7, and advances non-SOF segments by the original `segmentLength + 2` cursor expression. The prior Kotlin parser searched forward for any later FF byte and therefore accepted malformed byte gaps the source rejects.

Updated `AscentImageDimensions.readJpeg` to follow that cursor behavior with bounds-safe arithmetic and added regression tests for arbitrary-byte gaps, repeated FF prefixes, and short SOF segments. The PNG and WebP dimension branches remain source-matched; the Android bounds decode remains the fallback.

## A5P language-group cache switch parity

The original `a5p.o` uses an outer `q4p` LRU capped at four language groups and per-group `LinkedHashMap` caches capped at eight pages. On every language-group switch, it looks up the previously active group and removes its eldest entries until only the two most recently used page states remain.

The Kotlin long-page processor already matched the 4/8 capacities but had omitted the previous-group trim. Added the active-group lifecycle and close/recycle of evicted page states, plus a regression test that populates three pages in one group, switches language groups, and verifies the oldest state is evicted while the two newest remain. This is A5P cache-lifecycle parity, not a claim that the entire recursive `a5p.o` translation coordinator is complete.

## Production Quick OCR activation

The source `k2k.a(String)` validator is now implemented and wired into the production Ascent Paddle page recognizer. Removed the obsolete `quick=0` runtime override from `PageTranslationService`; the production resource repository now uses the caller's source default (`quickAllowed=true`) and retains explicit runtime disable support. Quick remains Latin-only and is used only when both Quick assets are available; missing assets, rejected text, low confidence, or rotated crop continue to fall back to the full recognizer.

Added a focused runtime-options test for the absent-option caller-default behavior. No translation provider, cloud API, or existing provider configuration was changed.

A second line-by-line review of the source marker branch corrected the repeated-SOI edge case: after the initial FF D8 signature, a later D8 marker is also a terminating marker (along with EOI and SOS). The earlier note describing repeated SOI as length-bearing was incorrect and has been replaced; the regression test now expects the source-compatible null result.

## PageTranslation pipeline lock and direct-result semantics

The original `PageTranslation.translateInTurn()` uses one shared `withPipeline()` lock around both ordinary page translation and strip translation. The Kotlin port previously locked only strip calls, allowing concurrent direct-page provider requests. Moved the lock boundary to cover both paths, with a second active-page/language validation after acquiring it and before publishing the result.

The original also treats a zero-length translator result as its "no text" sentinel and caches/returns the original input image. The direct-page path previously cached the empty byte array itself; it now normalizes the sentinel to the original image. Added coroutine tests for serialized direct requests, dropping an in-flight result after a source-language change, and preserving the original image on the empty-result path. The code change is committed but not yet built or test-run.

A second instruction-level evaluation of the original `k2k.a(String)` Smali confirmed that `if-gt 0x2000,current` rejects values below U+2000 and `if-ge 0x2070,current` rejects values through U+2070. Together they reject the complete inclusive U+0250–U+2070 interval. The Kotlin predicate and tests now preserve that continuous interval; the intermediate-symbol allowance described in an earlier note was incorrect.

## A5P transparent-page alpha filter recovery

Recovered `h1n.b([B)` and `h1n.a(Bitmap)` from the complete DEX. The byte probe distinguishes JPEG, PNG color-type/`tRNS` metadata, and WebP `VP8`/`VP8L`/`VP8X` alpha flags. The bitmap pass samples every fourth pixel on every fourth row, counting alpha below 250; it requires at least eight transparent samples and a 1% sample ratio. A5P skips this path only when both the encoded format may carry transparency and the decoded bitmap actually has significant alpha.

Added `AscentTransparentImageFilter` plus tests using structurally valid PNG IHDR/IEND and IHDR/tRNS chunk sequences, JPEG, WebP alpha flags, and the exact bitmap sample threshold. Wired the filter into `AscentPaddleRunnerAdapter` before pixel extraction and recognizer invocation; the adapter still recycles the decoded bitmap through its `finally` path.

## nnj WebP VP8L packed-width correction

Compared `AscentImageDimensions.readWebp` directly with the complete `nnj.e([B)` Smali body. The VP8L width field is byte 21 as the low eight bits plus byte 22's low six bits shifted left eight; the prior Kotlin formula reversed those positions. Corrected the bit assembly and changed the regression fixture to asymmetric packed values (expected 9525 × 3147), so an accidental byte-order reversal is visible.

A direct instruction review of `a5p.n([B)` corrected the non-SOF JPEG cursor increment. The source reads the 16-bit segment length at markerOffset + 2 and then adds that length plus 2 to the marker cursor (not plus 4). Updated the parser constant and added an APP0-before-SOF fixture that only succeeds with the exact source cursor.

## Latest source-audit status (2026-12-30)

The full DEX review corrected several omissions in the earlier diagnostic-only extraction: nnj, hac, urb, vrb and syo are available in the complete source tree. Their Kotlin helpers are now present with focused regression cases. A5P JPEG/VP8L cursor and packed-field fixes, k2k Unicode-range correction, PageTranslation pipeline serialization, A5P alpha gating and CSB parent/child cleanup ordering are also recorded above.

Remaining acceptance blockers are architectural rather than another isolated helper: AscentPageTranslationEngine and AscentShinpoTranslatorAdapter are not yet instantiated by ReaderViewModel; live OCR regions do not yet supply the complete source zrb state to the Ascent renderer; the full woh/a5p.o/r orchestration and GBC device parity are not complete. All new commits are still unpushed; no build or unit-test run has been executed for this accumulated batch.

## GBC EBC/SRB background-sample filter correction

A direct read of gbc.a(Bitmap, ebc, samples, x, y) and gbc.f(Bitmap, Rect, int, qrb, ebc, srb, Integer, int) identified two source-order details that the earlier Kotlin adapter had reversed: border/grid background samples are gated by EBC (not QRB), and the fallback grid first samples EBC∩SRB, then clears/retries with EBC alone if fewer than 12 samples survive. Updated the background-palette sampler to use sampleFilter as EBC and secondarySampleFilter as SRB, keeping QRB only for zArr1/zArr2 and the HAC input mask. Added focused tests for EBC border sampling and the sparse-SRB fallback. This correction changes palette selection before OCR text-stroke inpainting, so it is treated as a GBC correctness fix rather than a cosmetic refactor.

The GBC grid fallback has one more source threshold: after the EBC-only second pass, a result still smaller than 12 is cleared before clustering. The helper now mirrors that final clear for both the SRB-present and SRB-absent paths. Added a below-12 regression case and fixed the assertion import in the new sampler tests.

## GBC enclosed-area and push-pull mask polarity correction

A direct trace of `gbc.f` labels `:goto_5d6` through `:cond_5f9` exposed two boolean-polarity errors in the prior Kotlin port. The flood-fill array marks exterior-reachable pixels, so the enclosed count must use `!exterior` (inside zArr2, non-stroke, not exterior-reachable), not `exterior`. Separately, the source push-pull repair mask is evaluated only where both QRB and the outer dilation are true; the previous Kotlin `if (allowed || outerDilation) continue` selected the inverse area. Added `isSourceBackgroundRepairPixel` to encode the source predicate and changed the enclosed count to the non-exterior side. Regression tests now cover both polarity boundaries and the exact 120/tie comparison. These are functional GBC correctness fixes; visual parity still requires a built/device run.

The GBC push-pull pyramid's termination predicate was also corrected from `width > 1 && height > 1` to the source condition `width > 1 || height > 1`: reduction continues until both dimensions reach 1. Added edge-case tests for 1×N and N×1 regions, which were prematurely terminating in the previous Kotlin implementation.

## Source-faithful YJH → ZRB producer recovery

Recovered `woh.a1(Lyjh; String; float): zrb` and the complete `yjh` field shape from the full DEX tree. Added `AscentYjh` as a typed payload and `AscentZrbFactory` as the exact conversion:
- `zrb.e = yjh.s ?: yjh.b`; `zrb.o = null` (the source constructor passes null).
- The optional `woh.q1` entry is represented separately as a copy of `yjh.b` only when `yjh.s != null`; `layoutRect()` matches `woh.V2(zrb)`.
- Scanline triples and Rect lists are copied, not aliased.
- Child `yjh.r` entries are recursively mapped in order with empty names and scale 1.0.

Added regression tests for all constructor fields consumed by `a1`, optional q1 layout override, defensive copies, and recursive child defaults. This completes the producer adapter from a source `yjh` region; it does not claim the OCR detector currently constructs a complete `yjh` payload.

## GBC source smoothing correction

The original `gbc.f` smoothing loop updates only pixels inside the inner-dilation mask and accumulates neighbour RGB channels with no colour bias. The prior Kotlin port inverted that mask and added an artificial +1 to left-neighbour channels. Corrected the helper and added an exact 3-pixel row regression test. No build or test execution is claimed for this unpushed batch.

The `woh.a1` producer audit was extended to nested children: each recursive call can add its own `q1` rectangle entry, not just the root. `AscentZrbFactory.Result` now returns the complete identity-based list of layout-rect overrides for every parent/child region and resolves `V2(zrb)` by object identity before falling back to `zrb.e`. This avoids losing child overrides and avoids collapsing structurally equal regions into one map key.
