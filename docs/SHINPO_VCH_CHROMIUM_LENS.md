# Shinpo VCH — Chromium Lens OCR

VCH is built only from the pinned VF CI commit that produced workflow run 52433512628:
`bf09378db3f483b2ee93d3db18383e9c98759b25`.

The experiment is isolated on `experiment/shinpo-vch-chromium-lens`. It does not modify the VF branch or Claude branches.

## Package and signing isolation

- Android application ID: `app.komikku.vch` (sideloads beside the other Shinpo installs).
- Launcher label: `Shinpo VCH`.
- Dedicated signing identity: alias `shinpo-vch`, separate from the existing Shinpo preview keys.
- VCH certificate SHA-256: `31e77c066b15db2efe18f3de3f98d529affdc588565ea8560e7d1f2a708a4890` (CI verifies this fingerprint before artifact upload).
- The build workflow restores `app/shinpo-vch.keystore` from the committed base64 keystore before packaging. This is an experimental signing key and must not be reused for a production release.

## OCR implementation

The Chromium Lens option sends one compressed full-page image in one Protobuf `crupload` request. It parses the returned paragraph → line → word hierarchy and preserves paragraph text, word text/separators, individual word rectangles, normalized paragraph geometry, rotation and top-to-bottom writing direction. Word boxes remain attached to OCR blocks and are retained in the translated-block cache (legacy cache entries decode with an empty word list), while the paragraph box is used for translated overlay rendering. OCR diagnostics include the word rectangles for page-level inspection.

The existing OCR region detector, strip reads, closer-look pass and local PP-OCR retry are bypassed only for this explicit mode. Local OCR engines remain available from the chooser. Lens paragraphs are passed through without a second line-merging stage.

The page is resized only when needed to stay at or below 2 megapixels and 2200 pixels on the longest edge. JPEG quality is 94. Geometry is mapped back to the original bitmap before the existing renderer uses it.

## Privacy and availability

This is an unofficial Chromium Lens endpoint, not the on-device ML Kit library. Selecting it uploads the comic page to Google. It requires a network connection. The publicly published Chromium client key can be restricted or revoked, and Google's private endpoint may change without notice. There is no guarantee of a one-second response time or of Lens accuracy on every manga page.

## Protocol research attribution

The wire layout and field meanings were researched using [bropines/chrome-lens-py](https://github.com/bropines/chrome-lens-py), released under the MIT License (Copyright 2024 Bropines). VCH contains an independent Kotlin implementation of the small request/response subset it needs; it does not package that project's Python source or dependencies.

### MIT License notice

Copyright (c) 2024 Bropines

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
