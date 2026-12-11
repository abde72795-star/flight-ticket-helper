# Ascent OCR integration notes

Target baseline: `9aa3c3ed979c14469fe496cce19194dd3604ecad` (Actions run 48574382842).
This integration branch preserves the target commit and adds a tested, explicit language-to-recogniser registry.

## What the Ascent evidence actually establishes

The Checkmate DEX/source evidence is obfuscated and must not be treated as a full source reconstruction:

- `Ascent_Engine_Extraction/source/p000_znh.java.part01.txt`: the OCR coordinator checks the `mlkit=first` preference. If ML Kit cannot be obtained (including its optional module), it logs that PP-OCR will read from then on. The fallback path asks the PP-OCR recogniser manager for the recogniser associated with the requested script.
- `Ascent_Engine_Extraction/source/p000_n9i.java.part01.txt`: PP-OCR recognisers are downloaded/stored under the app-private `files/ocr-models` directory. The manager keeps a small in-memory recogniser set (maximum two in the inspected code), releases older recognisers, and supports a small/quick recogniser before the main recogniser when the `quick` flag is enabled.
- `Ascent_Engine_Extraction/source/p000_woh.java.part01.txt`: the reader can report that it could not determine the language and asks the user to choose it in Translate. The same code contains the PP-OCR processing path and image-region/reading-order handling.
- `Ascent_Engine_Extraction/source/p000_e9i.java.part01.txt`, `p000_f9i.java.part01.txt`, and `p000_g9i.java.part01.txt`: timing logs expose detector, boxes/cuts, recogniser, and decode stages.
- The resource archive contains ONNX Runtime and Ascent Llama native libraries, but no OCR ONNX/TFLite/Paddle model weights. Their presence alone does not prove that a particular recogniser works or identify a per-language model file.

## What is integrated here

- The app's manually selected OCR engine remains authoritative. This registry selects a recognition head only after the user has selected a Paddle profile; it does not silently switch ML Kit/NCNN/ONNX engines.
- Paddle language routing is now centralised in `OcrLanguageProfiles` and covered by unit tests.
- Known specialised PP-OCRv5 heads are routed for Korean, Arabic-family (Arabic/Persian/Urdu), Cyrillic (Russian/Ukrainian/Bulgarian), Greek, Thai, Devanagari/Hindi, Tamil, Telugu, and supported Latin languages.
- Japanese/Chinese continue to use the chosen profile's default recogniser unless the user explicitly selects the manga-specialised PP-OCRv6 profile.
- Existing region-first reading, enlarged region recognition, user-selected engine, manual OCR language setting, provider routing, RTL layout, caches, and inpaint path are preserved. No existing engine or translation provider is removed.

## Important boundary

The DEX evidence proves an ML Kit-first preference and PP-OCR fallback on unavailable ML Kit, but the obfuscated DEX extract in Checkmate does not yet provide a complete, trustworthy mapping of every Ascent language ID to every downloaded model URL. This branch therefore records only model routes already backed by the target branch's published model audit/model URLs; it does not invent an Ascent model catalogue.

## Validation

Unit tests cover the explicit language-to-recogniser map. The branch workflow compiles Kotlin, runs the translation/OCR unit-test package, and builds a preview APK. CI result must be checked after push.
