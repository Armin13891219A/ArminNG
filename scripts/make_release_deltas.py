#!/usr/bin/env python3
"""Generate + round-trip-verify last-five SSDLT1 release deltas.

Config JSON shape:
{
  "targetVersionCode": 69,
  "targets": {"arm64-v8a": "/path/target-arm64.apk",
              "armeabi-v7a": "/path/target-armeabi.apk"},
  "bases": [
    {"versionCode": 64,
     "apks": {"arm64-v8a": "/path/base64-arm64.apk",
              "armeabi-v7a": "/path/base64-armeabi.apk"}}
  ],
  "outDir": "/path/out"
}

Writes ArminNg-<abi>-v<from>-to-v<target>.ssdelta for every base/ABI and
deltas.json metadata consumed by scripts/make_manifest.py --deltas-json.
Every delta is applied back to its exact base and compared byte-for-byte
with the target before it is written.
"""
import hashlib
import json
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from make_delta import build_delta, verify_delta  # noqa: E402


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    cfg = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    target_code = int(cfg["targetVersionCode"])
    targets = cfg["targets"]
    bases = sorted(cfg["bases"], key=lambda b: int(b["versionCode"]))
    if not (1 <= len(bases) <= 5):
        raise SystemExit("bases must contain the last 1..5 versionCodes")
    codes = [int(b["versionCode"]) for b in bases]
    if codes != list(range(target_code - len(codes), target_code)):
        raise SystemExit(f"bases must be consecutive previous codes, got {codes} for {target_code}")
    out_dir = pathlib.Path(cfg["outDir"])
    out_dir.mkdir(parents=True, exist_ok=True)
    metadata = []
    for abi, target_path in targets.items():
        target = pathlib.Path(target_path).read_bytes()
        for base_cfg in bases:
            from_code = int(base_cfg["versionCode"])
            base_path = base_cfg["apks"][abi]
            base = pathlib.Path(base_path).read_bytes()
            patch = build_delta(base, target, from_code, target_code)
            verify_delta(base, patch, target)
            name = f"ArminNg-{abi}-v{from_code}-to-v{target_code}.ssdelta"
            (out_dir / name).write_bytes(patch)
            entry = {
                "abi": abi,
                "fromVersionCode": from_code,
                "file": name,
                "baseSha256": sha256(base),
                "sha256": sha256(patch),
                "sizeBytes": len(patch),
                "primary": from_code == target_code - 1,
            }
            metadata.append(entry)
            print(f"DELTA_OK {name} {len(patch)} bytes sha256={entry['sha256']} round-trip exact")
    (out_dir / "deltas.json").write_text(
        json.dumps(metadata, indent=2) + "\n", encoding="utf-8"
    )
    print(f"WROTE {out_dir / 'deltas.json'} ({len(metadata)} deltas)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
