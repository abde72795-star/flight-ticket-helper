#!/usr/bin/env bash
set -euo pipefail

WORDS_DIR="app/src/main/assets/ocrfix"
mkdir -p "$WORDS_DIR"
tmp="$WORDS_DIR/en_words.txt.tmp"
curl -fL --retry 3 --retry-delay 2 \
  "https://raw.githubusercontent.com/first20hours/google-10000-english/master/20k.txt" \
  -o "$tmp"
if [[ "$(wc -l < "$tmp")" -le 15000 ]]; then
  echo "The Lens text-correction dictionary is incomplete." >&2
  rm -f "$tmp"
  exit 1
fi
mv "$tmp" "$WORDS_DIR/en_words.txt"
echo "Lens post-recognition text-correction dictionary ready."
