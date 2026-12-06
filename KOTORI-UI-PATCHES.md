# komiko-to-kotori

Kotori's look and color-switching, adapted to Komikku. Patches for abde72795-star/kodmo (master @ c324416).
Based on https://github.com/tailolicon/kotori (Apache-2.0, see LICENSE / NOTICE).

## Patches (apply in order)
1. 0001 Library: category chips with icon + count. COLOR = category POSITION (1 pink, 2 violet, 3 teal, 4 blue,
   5 orange, 6 green, 7 red, 8 fuchsia, 9 cyan, 10 yellow, 11 indigo, 12 crimson, then repeats).
   Move a category to another position -> it changes color. Icon comes from keywords in the name (else a bookmark).
   Swiping between categories crossfades the colors (chips, unread badge, refresh, soft glow).
   Adds theme/kotori/{KotoriColors,KotoriShapes,KotoriAccents}.kt, CategoryAccent.kt; edits LibraryTabs/LibraryContent.
2. 0002 Home: Kotori floating bottom bar. Each tab (Library, Updates, History, Browse, More) has its own color;
   switching tabs recolors the screen. Library then overrides with its category color. Tablet rail unchanged.
3. 0003 Icon tiles in More/Settings rows (rounded tinted tile, tint follows the accent) + glass chapter rows
   (rounded Kotori-corner cards, accent-tinted when selected, dimmed when read).

## Install
git apply patches/0001-*.patch && git apply patches/0002-*.patch && git apply patches/0003-*.patch   (or ./apply.sh)

## Notes
- Not compiled here (no Kotlin toolchain). If Actions fails, send the error log.
- The manga details screen is opened above Home, so it keeps your normal theme color (not the tab color).
- Unchanged for now: reader, manga screen header/buttons, fonts.
