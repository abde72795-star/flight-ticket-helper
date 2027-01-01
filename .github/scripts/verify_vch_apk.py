#!/usr/bin/env python3
"""Verify the dedicated Shinpo VCH standardPreview APK identity and signature."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

APK_DIR = Path("app/build/outputs/apk/standard/preview")
EXPECTED_PACKAGE = "app.komikku.vch"
EXPECTED_CERT_SHA256 = "31e77c066b15db2efe18f3de3f98d529affdc588565ea8560e7d1f2a708a4890"


def fail(message: str, details: str = "") -> "NoReturn":
    print(f"::error::{message}", file=sys.stderr)
    if details:
        print(details, file=sys.stderr)
    raise SystemExit(1)


def version_key(path: Path) -> tuple[int, ...]:
    values = re.findall(r"\d+", path.name)
    return tuple(int(value) for value in values) if values else (0,)


def android_tool(name: str) -> str:
    roots = [
        os.environ.get("ANDROID_SDK_ROOT", ""),
        os.environ.get("ANDROID_HOME", ""),
    ]
    candidates: list[Path] = []
    for root in roots:
        build_tools = Path(root) / "build-tools" if root else None
        if build_tools and build_tools.is_dir():
            candidates.extend(
                directory / name
                for directory in sorted(build_tools.iterdir(), key=version_key, reverse=True)
                if directory.is_dir()
            )
    for candidate in candidates:
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    located = shutil.which(name)
    if located:
        return located
    fail(
        f"Could not locate executable {name}.",
        f"ANDROID_SDK_ROOT={roots[0]!r}; ANDROID_HOME={roots[1]!r}",
    )


def run_tool(command: list[str], description: str) -> str:
    result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    output = result.stdout.strip()
    if result.returncode != 0:
        fail(f"{description} failed (exit={result.returncode}).", output)
    return output


def main() -> None:
    if not APK_DIR.is_dir():
        fail(f"Expected APK output directory does not exist: {APK_DIR}")

    apks = sorted(APK_DIR.glob("*.apk"))
    if not apks:
        discovered = sorted(Path("app/build/outputs/apk").rglob("*.apk"))
        fail(
            f"No standardPreview APK found in {APK_DIR}.",
            "APK files found elsewhere:\n" + "\n".join(str(path) for path in discovered),
        )

    aapt = android_tool("aapt")
    apksigner = android_tool("apksigner")
    print(f"Verifying {len(apks)} standardPreview APK(s).")
    print(f"aapt={aapt}")
    print(f"apksigner={apksigner}")

    verified = 0
    for apk in apks:
        print(f"\nVerifying APK: {apk}")

        badging = run_tool([aapt, "dump", "badging", str(apk)], f"aapt on {apk}")
        package_match = re.search(r"^package: name='([^']+)'", badging, re.MULTILINE)
        actual_package = package_match.group(1) if package_match else "<missing>"
        print(f"Detected application id: {actual_package}")
        if actual_package != EXPECTED_PACKAGE:
            fail(
                f"Unexpected application id in {apk}.",
                f"Expected: {EXPECTED_PACKAGE}\nActual: {actual_package}\n{badging}",
            )

        signature_report = run_tool(
            [apksigner, "verify", "--verbose", "--print-certs", str(apk)],
            f"apksigner verification on {apk}",
        )
        digest_matches = re.findall(
            r"Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F:]+)",
            signature_report,
            re.IGNORECASE,
        )
        actual_digests = [re.sub(r"[^0-9a-f]", "", value.lower()) for value in digest_matches]
        print(f"Detected signer SHA-256 digest(s): {actual_digests or ['<missing>']}")
        if not actual_digests:
            fail(
                f"apksigner did not report a signer SHA-256 digest for {apk}.",
                signature_report,
            )
        if any(len(value) != 64 for value in actual_digests):
            fail(f"Malformed signer SHA-256 digest reported for {apk}.", signature_report)
        if EXPECTED_CERT_SHA256 not in actual_digests:
            fail(
                f"VCH signing certificate mismatch for {apk}.",
                f"Expected: {EXPECTED_CERT_SHA256}\nActual: {actual_digests}\n{signature_report}",
            )
        verified += 1

    if verified == 0:
        fail("No standardPreview APK passed the VCH identity checks.")
    print(
        f"VCH identity verified for {verified} APK(s): "
        f"package={EXPECTED_PACKAGE}, certificate={EXPECTED_CERT_SHA256}"
    )


if __name__ == "__main__":
    main()
