#!/usr/bin/env python3
"""Builds the raw (unsigned) ArminNg update manifest with GitHub Release asset URLs.

Usage: make_manifest.py <versionName> <versionCode> <releaseNotes> <out.json> \
    <arm64.apk> <arm64.ssdelta> <baseArm64Sha256> <armeabi.apk> <armeabi.ssdelta> <baseArmeabiSha256> \
    [fromVersionCode]
Then sign with scripts/sign_manifest.py and attach the signed file to the GitHub
Release as version-release.json (the app verifies the Ed25519 envelope).
"""
import hashlib, json, os, sys

REPO = "Armin13891219A/ArminNG"
SIGNER = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317"

def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def asset_url(tag, path):
    return f"https://github.com/{REPO}/releases/download/{tag}/{os.path.basename(path)}"

def main():
    a = sys.argv[1:]
    if len(a) not in (10, 11):
        print(__doc__); raise SystemExit(2)
    version_name, version_code, notes, out = a[0], int(a[1]), a[2], a[3]
    from_code = int(a[10]) if len(a) == 11 else version_code - 1
    tag = f"v{version_name}"
    apks = {}
    for abi, apk, delta, base_sha in (
        ("arm64-v8a", a[4], a[5], a[6]),
        ("armeabi-v7a", a[7], a[8], a[9]),
    ):
        apks[abi] = {
            "url": asset_url(tag, apk),
            "sha256": sha256(apk),
            "sizeBytes": os.path.getsize(apk),
            "deltas": [{
                "fromVersionCode": from_code,
                "baseSha256": base_sha,
                "baseSignerSha256": SIGNER,
                "url": asset_url(tag, delta),
                "sha256": sha256(delta),
                "sizeBytes": os.path.getsize(delta),
            }],
        }
    manifest = {
        "versionCode": version_code,
        "versionName": version_name,
        "signerSha256": SIGNER,
        "releaseNotes": notes,
        "releaseUrl": f"https://github.com/{REPO}/releases/tag/{tag}",
        "apks": apks,
    }
    with open(out, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2); f.write("\n")
    print(f"WROTE {out}")

if __name__ == "__main__":
    main()
