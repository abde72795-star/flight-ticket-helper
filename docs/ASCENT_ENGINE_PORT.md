# Ascent engine port — source-backed foundation

Target base: `97dfbc3312dca271efbcf4e0133e31cc6243853b`

Port branch: `claude/ascent-engine-port`

Reference source: `abde72795-star/dex@ascent-diagnostic-experiment`

## What this commit ports exactly

1. `AscentModelRegistry.kt` transcribes the model descriptors in `a9i.smali`: expected byte sizes, SHA-256 digests, immutable Hugging Face URLs, filenames, shared detector, per-script recognizers/dictionaries, Han/Japanese aliasing, and quick Latin pack.
2. `AscentPageTranslationPolicy.kt` transcribes the constants and index formulas from `PageTranslation.java`: page-ahead formula, next-chapter formula, cache tiers, four-page core, one-page context, eight following pages, strip indices, and tall-page threshold.
3. `AscentPageTranslator.kt` ports the exact public method contract from `ReaderHost$PageTranslator.smali`, including the default no-op `warm(String)` and the `Progress` callbacks.

## Critical source findings

- `ReaderHost.PageTranslator.warm(String)` is a default no-op in the extracted interface. It does **not** load ML Kit or Paddle models. The OCR controller's own constructor and model/session manager are separate.
- `woh` receives a `wss` instance in its constructor and invokes `wss.m38560i(vts, ...)` after constructing a structured `vts` request from grouped OCR lines. The `wss` implementation and `vts` class definitions are absent from the available extraction.
- The exact `ReaderHost.PageTranslator` implementation that connects `PageTranslation` to the OCR controller is also absent. Therefore this commit deliberately does not fabricate an image-to-text translation adapter.
- `DecodeService`, `woh`, `n9i`, `gbc`, and `csb` have substantial Smali bodies, but the extraction omits some dependent classes/types. A runnable Kotlin port must translate the complete call graph, not copy isolated methods with unresolved types.

## Next port stages

1. Port the Ascent page lifecycle and retry/turn scheduling around the new host adapter.
2. Port DecodeService's region decode and SharedMemory ownership.
3. Port the OCR controller's script voting, ML Kit/Paddle routing, line/balloon grouping, incomplete-edge handling, and translation-request construction.
4. Port the manager's delayed release, recognizer LRU, model file checks, and low-memory callbacks.
5. Port background repair and the renderer as a matched erase-then-draw pipeline.
6. Implement the adapter at the proven `wss` boundary to Shinpo's existing `TextTranslator`, preserving the host translator's request/retry behavior. The exact mapping must wait for the `vts` structure and `wss` implementation.

No legacy Shinpo OCR engine is invoked by these files. They are isolated, source-backed Ascent components and are not yet wired as the active reader pipeline.
