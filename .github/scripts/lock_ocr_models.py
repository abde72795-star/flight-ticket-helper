#!/usr/bin/env python3
"""Pins and checks every OCR model in the manifest against the real files.

An entry with an empty revision or sha256 is filled from the file it names; a filled one must match.
Weights are only hashed here, never written into the project.
"""
import hashlib
import json
import sys
import time
import urllib.request

PATH = "app/src/main/assets/ocr-model-manifest.json"


def fetch(url):
    for attempt in range(1, 4):
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "ocr-lock"}), timeout=120)
        except Exception:
            if attempt == 3:
                raise
            time.sleep(20 * attempt)


def revision_of(repository):
    revision = revisions.get(repository)
    if revision is None:
        with fetch(f"https://huggingface.co/api/models/{repository}/revision/main") as response:
            revision = revisions[repository] = json.load(response)["sha"]
    return revision


def digest(url):
    value = hashlib.sha256()
    with fetch(url) as response:
        for block in iter(lambda: response.read(1 << 20), b""):
            value.update(block)
    return value.hexdigest()


with open(PATH, encoding="utf-8") as source:
    manifest = json.load(source)
revisions = {}
failures = []
for model in manifest["models"]:
    repository, name = model["repository"], model["file"]
    if not model["revision"]:
        model["revision"] = revision_of(repository)
    if model.get("host") == "github":
        url = f"https://raw.githubusercontent.com/{repository}/{model['revision']}/{name}"
    else:
        url = f"https://huggingface.co/{repository}/resolve/{model['revision']}/{name}"
    actual = digest(url)
    if not model["sha256"]:
        model["sha256"] = actual
    elif model["sha256"] != actual:
        failures.append(f"{repository}/{name}: manifest {model['sha256']}, file {actual}")
    print(f"checked {repository}/{name}", flush=True)

if failures:
    sys.exit("SHA-256 mismatch:\n" + "\n".join(failures))

text = '{\n  "models": [\n' + ",\n".join("    " + json.dumps(m) for m in manifest["models"]) + "\n  ]\n}\n"
with open(PATH, "w", encoding="utf-8") as target:
    target.write(text)
print("-----BEGIN OCR MANIFEST-----")
print(text, end="")
print("-----END OCR MANIFEST-----")
