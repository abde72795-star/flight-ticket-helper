#!/usr/bin/env bash
set -euo pipefail

WORDS_DIR="app/src/main/ocrAssets/ocrfix"
WORDS_FILE="$WORDS_DIR/en_words.txt"
mkdir -p "$WORDS_DIR"

temporary="$WORDS_FILE.part"
trap 'rm -f "$temporary"' EXIT
curl --fail --location --retry 3 --retry-delay 2 \
  "https://raw.githubusercontent.com/first20hours/google-10000-english/master/20k.txt" \
  --output "$temporary"

line_count="$(wc -l < "$temporary")"
if (( line_count < 15000 )); then
  echo "The OCR English word list is incomplete: $line_count lines (expected at least 15000)." >&2
  exit 1
fi

mv "$temporary" "$WORDS_FILE"
trap - EXIT
test -s "$WORDS_FILE"
echo "OCR English correction dictionary ready ($line_count entries)."
