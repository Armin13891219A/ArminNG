# Multi-version delta updates

Every Android release ships exact SSDLT1 deltas from the **last five
versionCodes** for both ABIs, so skipping a release no longer forces a
full APK download.

## Manifest schema

Signed payload (`version-release.json` envelope unchanged):

```json
"apks": {
  "arm64-v8a": {
    "url": "https://github.com/ArminDevA/ArminNG/releases/download/vX.Y.Z/ArminNg-X.Y.Z-arm64-v8a-release.apk",
    "sha256": "<target apk sha256>",
    "sizeBytes": 0,
    "driveUrl": "https://drive.google.com/uc?export=download&id=<stable apk id>",
    "deltas": [
      {
        "fromVersionCode": 64,
        "baseSha256": "<exact signed base apk sha256>",
        "baseSignerSha256": "<pinned signer sha256>",
        "url": "https://github.com/ArminDevA/ArminNG/releases/download/vX.Y.Z/ArminNg-arm64-v8a-v64-to-v69.ssdelta",
        "sha256": "<delta sha256>",
        "sizeBytes": 0,
        "driveFileId": "<stable Drive id for this exact delta>",
        "driveUrl": "https://drive.google.com/uc?export=download&id=<same id>",
        "primary": false
      }
    ],
    "delta": { "...": "legacy copy of the primary previous-version entry" }
  }
}
```

Rules:

- `deltas[]` is sorted by `fromVersionCode`, consecutive, ending at
  `versionCode - 1`; that last entry has `"primary": true`.
- The primary delta keeps the embedded stable Drive delta IDs
  (`AppUpdater.DRIVE_DELTA_FILE_IDS`), replaced in place each release.
- Every older-version delta has its **own** stable Drive file/ID,
  also replaced in place each release. Never point an older delta at
  the primary Drive ID: the SHA-256 check would reject the wrong
  patch after wasting the download.
- `delta` (singular) duplicates the primary entry for older updaters.
- The updater selects only an exact match on installed
  versionCode + base APK SHA-256 + signer, verifies the delta
  SHA-256, patches, then verifies patched APK SHA-256/signer/version
  before install. No match means full APK fallback.

## Release process

1. Archive every signed release APK (both ABIs); the last five are
   delta bases for the next release.
2. Write a config for `scripts/make_release_deltas.py` (see its
   docstring) and run it. It generates all 10 deltas and
   round-trip-verifies each one: patching the exact base must
   reproduce the target APK byte-for-byte.
3. Replace Drive files in place: APKs, primary deltas, extra deltas,
   then the signed manifest **last**. Verify size + MD5 for each.
4. Build the raw manifest with
   `scripts/make_manifest.py ... --deltas-json out/deltas.json
   --delta-drive-ids-json delta-drive-ids.json`, sign it with
   `scripts/sign_manifest.py`, and replace the Drive manifest.
5. Publish the GitHub release. The publish workflow downloads every
   APK/delta referenced by the signed manifest from Drive (using each
   entry's `driveUrl`), SHA-256-verifies them, and uploads all of
   them as release assets — no workflow change is needed when the
   delta count changes, as long as every entry carries `driveUrl`
   and a GitHub asset `url` whose filename matches.

## Stable Drive delta slots

Replace these files in place each release (offset = target
versionCode − fromVersionCode). Primary (offset 1) IDs are also
embedded in `AppUpdater.kt`.

| ABI | offset 5 | offset 4 | offset 3 | offset 2 | offset 1 (primary) |
|---|---|---|---|---|---|
| arm64-v8a | `1U8vQXeJG7sW2CunL0uGVd1qoXiNf86RX` | `1WKYE4VYjYT-LzIk1aXW0vocgY1n7tv3v` | `18C1h_1xkeBW_Xdx83MUnWdftjp0sVQ0E` | `1ZZAaS86oIGHwU2C9ap58Oeu2TrRQ9V-1` | `1VznH7ZZgWeVKEO9dkkCYI-huCf79GWg6` |
| armeabi-v7a | `15VXE6KXb-YHYBDBbRoxKwWFe37CF2KOz` | `1502YdPMcQhV-p1APIjnlXFSic57SwJOP` | `1cZ4L1kvRyt-9ojsVF7BvzgBagvIKMO-3` | `1A_ZyAFuT_9b9hnRbnGASUsVlqZBLWLVu` | `1x9_figSBsSuTevRxHvqT1Mi23fmPhd_d` |
