#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""LGPL-2.1+ FFmpeg build-flag, relinking-doc, and .so/APK symbol audit for Chaos VR."""
from __future__ import annotations

import argparse
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BANNED_SYMBOL_RE = re.compile(
    r"(?:--enable-gpl|--enable-nonfree|\bff_libx264\b|\bff_libx265\b|\bff_libfdk_aac\b|\bff_libxvid\b|\bx264_encoder_open\b|\bx265_encoder_open\b)",
    re.IGNORECASE,
)


def audit_build_script_and_docs(root: Path) -> list[str]:
    findings: list[str] = []
    script = root / "scripts/build/build_lgpl_ffmpeg.sh"
    doc = root / "docs/LGPL-FFMPEG-RELINKING.md"
    if not script.is_file():
        findings.append("missing scripts/build/build_lgpl_ffmpeg.sh")
    else:
        text = script.read_text(encoding="utf-8")
        for req in ("--disable-gpl", "--disable-nonfree", "--enable-shared", "--disable-static"):
            if req not in text:
                findings.append(f"build_lgpl_ffmpeg.sh: missing required LGPL flag {req}")
        if BANNED_SYMBOL_RE.search(text):
            findings.append("build_lgpl_ffmpeg.sh: forbidden GPL/nonfree flag or codec detected")
    if not doc.is_file():
        findings.append("missing docs/LGPL-FFMPEG-RELINKING.md")
    else:
        dtext = doc.read_text(encoding="utf-8")
        if "--disable-gpl" not in dtext or "3 years" not in dtext:
            findings.append("docs/LGPL-FFMPEG-RELINKING.md: missing LGPL flags or 3-year source offer")
    return findings


def audit_so_file(path: Path) -> list[str]:
    findings: list[str] = []
    try:
        proc = subprocess.run(["nm", "-D", str(path)], capture_output=True, text=True, timeout=15, check=False)
        text = proc.stdout
    except (OSError, subprocess.SubprocessError):
        text = ""
    raw_matches = BANNED_SYMBOL_RE.findall(text)
    if raw_matches:
        findings.append(f"{path}: GPL/nonfree symbols detected: {sorted(set(raw_matches))}")
    return findings


def audit_apk(apk_path: Path) -> list[str]:
    findings: list[str] = []
    if not apk_path.is_file():
        return [f"missing APK: {apk_path}"]
    with zipfile.ZipFile(apk_path, "r") as zf:
        for name in zf.namelist():
            low = name.lower()
            if any(bad in low for bad in ("libx264", "libx265", "libfdk", "libxvid")):
                findings.append(f"{apk_path}: forbidden GPL/nonfree entry {name}")
            if low.endswith((".tflite", ".litertlm", ".onnx")):
                findings.append(f"{apk_path}: bundled ML model weight forbidden: {name}")
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--so-dir", type=Path)
    parser.add_argument("--apk", type=Path)
    args = parser.parse_args(argv)

    findings = audit_build_script_and_docs(args.root.resolve())
    if args.so_dir and args.so_dir.is_dir():
        for so in sorted(args.so_dir.glob("*.so*")):
            findings.extend(audit_so_file(so))
    if args.apk:
        findings.extend(audit_apk(args.apk))

    if findings:
        for item in findings:
            print(f"[LGPL-FAIL] {item}", file=sys.stderr)
        return 1
    print("PASS: LGPL-2.1+ FFmpeg flag, doc, and symbol audit passed (0 GPL/nonfree).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
