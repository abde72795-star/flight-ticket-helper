# Ascent OCR integration notes

Target baseline: `9aa3c3ed979c14469fe496cce19194dd3604ecad` (Actions run 48574382842).
This branch preserves that target and adds an explicit, tested language-to-recogniser registry.

## What the Ascent evidence establishes

The Checkmate DEX/source evidence is obfuscated and is not a full source reconstruction:

- `p000_znh.java.part01.txt`: OCR checks the `mlkit=first` preference. If ML Kit cannot be obtained (including its optional module), the coordinator logs that PP-OCR will read from then on. Its fallback path asks the PP-OCR recogniser manager for the recogniser associated with the requested script.
- `p000_n9i.java.part01.txt`: PP-OCR recognisers are stored under app-private `files/ocr-models`. The manager keeps a small in-memory recogniser set (maximum two in the inspected code), releases older recognisers, and supports a small/quick recogniser before the main recogniser when `quick` is enabled.
- `p000_woh.java.part01.txt`: when the reader cannot determine the text language it asks the user to choose it in Translate. The same class contains the page OCR/translation, line grouping, region and reading-order processing.
- `p000_e9i.java.part01.txt`, `p000_f9i.java.part01.txt`, and `p000_g9i.java.part01.txt`: timing logs separate detector, box/cut, recogniser and decode stages.
- The supplied resource archive contains ONNX Runtime and Ascent Llama native libraries, but no OCR model weights. Runtime libraries do not identify which per-language recogniser weights were downloaded.

## What is integrated in this branch

- The selected OCR engine remains manual and authoritative. The registry selects a recogniser head only inside the selected Paddle engine; it never silently switches between ML Kit, NCNN and ONNX.
- PP-OCRv5 model selection is centralised in `OcrLanguageProfiles` and unit-tested.
- The model families follow PaddleOCR's published PP-OCRv5 language matrix: Korean; Arabic script (Arabic, Persian, Uyghur, Urdu, Pashto, Kurdish, Sindhi, Balochi); East Slavic (Russian, Ukrainian, Belarusian); other Cyrillic; Greek; Thai; Devanagari; Tamil; Telugu; Latin-script languages; and the dedicated English head for the V5 mobile profile.
- Japanese/Chinese continue to use the selected profile's default recogniser unless the user explicitly selects PP-OCRv6 Manga.
- Existing region-first reading, crop enlargement, whole-page retry, manual OCR-language preference, provider-language routing, RTL layout, vertical CJK order, caches and Hayai inpainting are preserved. No existing engine or translation provider is removed.

## Evidence boundary

The DEX proves an ML Kit-first preference and PP-OCR fallback when ML Kit is unavailable, but it does not yet provide a complete trustworthy mapping of every Ascent language ID to every downloaded model URL. Therefore the new registry follows the official PP-OCRv5 model catalogue already compatible with this app's model downloader; it does not claim to have recovered every private Ascent model mapping.

Official model-language reference: https://github.com/PaddlePaddle/PaddleOCR/blob/main/docs/version3.x/algorithm/PP-OCRv5/PP-OCRv5_multi_languages.en.md

## Validation

The branch workflow compiles Kotlin, runs the translation/OCR unit-test package and builds a preview APK. Check the workflow result before treating this branch as build-verified.
