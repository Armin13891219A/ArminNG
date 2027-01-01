#!/usr/bin/env python3
"""Builds the raw (unsigned) ArminNg update manifest with GitHub Release asset
URLs plus Google Drive mirror URLs (driveUrl per APK/delta).

Usage: make_manifest.py <versionName> <versionCode> <releaseNotes> <out.json> \\
    <arm64.apk> <arm64.ssdelta> <baseArm64Sha256> <armeabi.apk> <armeabi.ssdelta> <baseArmeabiSha256> \\
    [fromVersionCode] [--no-drive] \\
    [--drive-arm64-apk-id ID] [--drive-armeabi-apk-id ID] \\
    [--drive-arm64-delta-id ID] [--drive-armeabi-delta-id ID] \
    [--deltas-json deltas.json] [--delta-drive-ids-json ids.json]

Multi-version deltas: --deltas-json is scripts/make_release_deltas.py
output (last five versionCodes, both ABIs); --delta-drive-ids-json maps
delta filename -> stable Drive file ID for every entry. The manifest
carries apks[abi].deltas[] plus legacy apks[abi].delta (primary only).

Drive mirror: the manifest/APK/delta files in Drive are replaced IN PLACE
each release, so their file IDs never change and the defaults below (the
same IDs embedded in AppUpdater.kt) stay valid. Override an ID only if a
Drive file was ever recreated instead of replaced. --no-drive omits all
driveUrl fields (the app then falls back to its embedded IDs).

Publish order (avoids a stale-mirror window; the app SHA-256-verifies every
download either way and retries GitHub if Drive is stale):
  1. Replace the Drive APK + delta files in place.
  2. Replace the Drive manifest file in place.
  3. Publish the GitHub Release with the same files.
Then sign with scripts/sign_manifest.py; attach the signed file to the
GitHub Release as version-release.json AND replace the Drive manifest file
with the same signed bytes (the app verifies the Ed25519 envelope from
either transport).
"""
import hashlib, json, os, sys

REPO = "ArminDevA/ArminNG"
SIGNER = "7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317"

# Stable Drive file IDs (replace-in-place keeps them); keep in sync with
# AppUpdater.kt DRIVE_*_FILE_IDS.
DRIVE_IDS = {
    ("arm64-v8a", "apk"): "1RNGcxCAurIqF21AU9e1WURzBcwoVpTeP",
    ("armeabi-v7a", "apk"): "1gLXxl_37vLc9lC652XA2oJOwbBBK-azB",
    ("arm64-v8a", "delta"): "1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6",
    ("armeabi-v7a", "delta"): "1x9_figSBsSuTevRxHvqT1Mi23fmPhd_d",
}
DRIVE_ID_FLAGS = {
    "--drive-arm64-apk-id": ("arm64-v8a", "apk"),
    "--drive-armeabi-apk-id": ("armeabi-v7a", "apk"),
    "--drive-arm64-delta-id": ("arm64-v8a", "delta"),
    "--drive-armeabi-delta-id": ("armeabi-v7a", "delta"),
}

def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def asset_url(tag, path):
    return f"https://github.com/{REPO}/releases/download/{tag}/{os.path.basename(path)}"

def drive_url(file_id):
    return f"https://drive.google.com/uc?export=download&id={file_id}"

def main():
    a = sys.argv[1:]
    drive_ids = dict(DRIVE_IDS)
    use_drive = True
    deltas_json = None
    delta_drive_ids = {}
    positional = []
    i = 0
    while i < len(a):
        if a[i] == "--no-drive":
            use_drive = False
            i += 1
        elif a[i] in DRIVE_ID_FLAGS:
            if i + 1 >= len(a) or not a[i + 1].strip():
                print(__doc__); raise SystemExit(2)
            drive_ids[DRIVE_ID_FLAGS[a[i]]] = a[i + 1].strip()
            i += 2
        elif a[i] == "--deltas-json":
            if i + 1 >= len(a): print(__doc__); raise SystemExit(2)
            deltas_json = a[i + 1]; i += 2
        elif a[i] == "--delta-drive-ids-json":
            if i + 1 >= len(a): print(__doc__); raise SystemExit(2)
            with open(a[i + 1], encoding="utf-8") as f:
                delta_drive_ids = json.load(f)
            i += 2
        elif a[i].startswith("--"):
            print(f"unknown flag: {a[i]}\n{__doc__}"); raise SystemExit(2)
        else:
            positional.append(a[i])
            i += 1
    if len(positional) not in (10, 11):
        print(__doc__); raise SystemExit(2)
    a = positional
    version_name, version_code, notes, out = a[0], int(a[1]), a[2], a[3]
    from_code = int(a[10]) if len(a) == 11 else version_code - 1
    tag = f"v{version_name}"
    apks = {}
    for abi, apk, delta, base_sha in (
        ("arm64-v8a", a[4], a[5], a[6]),
        ("armeabi-v7a", a[7], a[8], a[9]),
    ):
        if deltas_json:
            with open(deltas_json, encoding="utf-8") as f:
                all_deltas = json.load(f)
            delta_entries = []
            delta_dir = os.path.dirname(os.path.abspath(delta))
            for d in sorted(
                (x for x in all_deltas if x["abi"] == abi),
                key=lambda x: x["fromVersionCode"],
            ):
                entry = {
                    "fromVersionCode": d["fromVersionCode"],
                    "baseSha256": d["baseSha256"],
                    "baseSignerSha256": SIGNER,
                    "url": asset_url(tag, d["file"]),
                    "sha256": d["sha256"],
                    "sizeBytes": d["sizeBytes"],
                    "primary": bool(d.get("primary")),
                }
                # Cross-check metadata against the file on disk.
                disk = os.path.join(delta_dir, d["file"])
                if sha256(disk) != entry["sha256"] or os.path.getsize(disk) != entry["sizeBytes"]:
                    raise SystemExit(f"delta metadata mismatch for {disk}")
                if use_drive:
                    file_id = delta_drive_ids.get(d["file"])
                    if not file_id:
                        raise SystemExit(f"missing Drive ID for {d['file']}")
                    entry["driveFileId"] = file_id
                    entry["driveUrl"] = drive_url(file_id)
                delta_entries.append(entry)
            if not delta_entries:
                raise SystemExit(f"no deltas for {abi} in {deltas_json}")
        else:
            delta_entries = [{
                "fromVersionCode": from_code,
                "baseSha256": base_sha,
                "baseSignerSha256": SIGNER,
                "url": asset_url(tag, delta),
                "sha256": sha256(delta),
                "sizeBytes": os.path.getsize(delta),
                "primary": True,
            }]
            if use_drive:
                delta_entries[0]["driveFileId"] = drive_ids[(abi, "delta")]
                delta_entries[0]["driveUrl"] = drive_url(drive_ids[(abi, "delta")])
        primary = next((d for d in delta_entries if d.get("primary")), delta_entries[-1])
        apk_entry = {
            "url": asset_url(tag, apk),
            "sha256": sha256(apk),
            "sizeBytes": os.path.getsize(apk),
            "deltas": delta_entries,
            # Legacy single-delta field for older updaters.
            "delta": primary,
        }
        if use_drive:
            apk_entry["driveUrl"] = drive_url(drive_ids[(abi, "apk")])
        apks[abi] = apk_entry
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
