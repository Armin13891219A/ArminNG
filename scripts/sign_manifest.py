#!/usr/bin/env python3
"""Signs an ArminNg update manifest using exact payloadB64 bytes and an Ed25519 private key."""
import base64
import json
import sys
from cryptography.hazmat.primitives import serialization

def main():
    if len(sys.argv) != 4:
        print("Usage: sign_manifest.py <priv_key.pem> <raw_manifest.json> <signed_manifest.json>")
        raise SystemExit(2)
    priv_path, in_path, out_path = sys.argv[1:4]
    with open(priv_path, "rb") as f:
        priv = serialization.load_pem_private_key(f.read(), password=None)
    with open(in_path, "rb") as f:
        payload_bytes = f.read()
    # Validate valid JSON before signing
    parsed = json.loads(payload_bytes.decode("utf-8"))
    sig = priv.sign(payload_bytes)
    envelope = {
        "format": "subscanner-signed-manifest",
        "versionCode": parsed.get("versionCode"),
        "versionName": parsed.get("versionName"),
        "payloadB64": base64.b64encode(payload_bytes).decode("ascii"),
        "signatureEd25519": base64.b64encode(sig).decode("ascii"),
    }
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(envelope, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(f"SIGNED {out_path} ({len(payload_bytes)} payload bytes)")

if __name__ == "__main__":
    main()
