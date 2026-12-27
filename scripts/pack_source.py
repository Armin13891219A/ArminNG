#!/usr/bin/env python3
"""Clean source zip packager — strictly excludes local.properties, .kotlin, build outputs, and signing secrets."""
import os
import sys
import zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
OUT = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else os.path.join(ROOT, "ArminNg-source.zip")

SKIP_DIRS = {".gradle", "build", ".git", ".idea", ".kotlin", "__pycache__", "captures"}
SKIP_FILES = {"local.properties", "signing.properties", "keystore.properties"}
SKIP_EXT = {".jks", ".keystore", ".p12", ".pfx", ".key"}

count = 0
with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as zf:
    for cur_root, dirs, files in os.walk(ROOT):
        dirs[:] = [d for d in sorted(dirs) if d not in SKIP_DIRS]
        for fn in sorted(files):
            low = fn.lower()
            if low in SKIP_FILES:
                continue
            if os.path.splitext(low)[1] in SKIP_EXT:
                continue
            if low.endswith(".pem") and "assets" not in cur_root.replace("\\", "/"):
                continue
            if low.endswith(".ssdelta") or low.endswith(".apk") or low == os.path.basename(OUT):
                continue
            full = os.path.join(cur_root, fn)
            rel = os.path.relpath(full, ROOT)
            zf.write(full, os.path.join("ArminNg", rel))
            count += 1

print(f"PACKED {count} files -> {OUT} ({os.path.getsize(OUT)} bytes)")
