#!/usr/bin/env python3
"""Verify the dedicated Shinpo VCH preview APK identity and signature."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

APK_ROOT = Path("app/build/outputs/apk")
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
    if not APK_ROOT.is_dir():
        fail(f"Expected APK output root does not exist: {APK_ROOT}")

    # AGP output layout depends on the flavors actually configured in this checkout.
    # The preview build may be at apk/preview or apk/<flavor>/preview; do not assume
    # a "standard" flavor directory that is not represented by the Gradle task graph.
    apks = sorted(
        path
        for path in APK_ROOT.rglob("*.apk")
        if "preview" in path.relative_to(APK_ROOT).parts
    )
    if not apks:
        discovered = sorted(APK_ROOT.rglob("*.apk"))
        fail(
            f"No preview APK found under {APK_ROOT}.",
            "APK files found under the APK root:\n" + "\n".join(str(path) for path in discovered),
        )

    aapt = android_tool("aapt")
    apksigner = android_tool("apksigner")
    print(f"Verifying {len(apks)} preview APK(s).")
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
        # Build Tools 37 emits "V2 Signer: ..."; other versions may emit
        # "Signer #1 ...". Accept both apksigner report layouts.
        digest_matches = re.findall(
            r"^(?:Signer\s+#\d+|V\d+(?:\.\d+)?\s+Signer):\s+"
            r"certificate SHA-256 digest:\s*([0-9a-fA-F:]+)\s*$",
            signature_report,
            re.MULTILINE | re.IGNORECASE,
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
        fail("No preview APK passed the VCH identity checks.")
    print(
        f"VCH identity verified for {verified} APK(s): "
        f"package={EXPECTED_PACKAGE}, certificate={EXPECTED_CERT_SHA256}"
    )


if __name__ == "__main__":
    main()
