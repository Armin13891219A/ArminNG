#!/usr/bin/env python3
"""Generates and self-verifies an exact SSDLT1 binary delta patch compatible with DeltaPatcher.kt."""
import gzip
import hashlib
import io
import struct
import sys

MAGIC = b"SSDLT1\n"
OP_END = 0x00
OP_COPY = 0x01
OP_ADD = 0x02
BLOCK = 512
MAX_OP = 16 * 1024 * 1024


def sha256_bytes(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def build_delta(base: bytes, target: bytes, base_code: int, target_code: int) -> bytes:
    """Fast exact-match delta: 16-byte anchors indexed every 256 bytes
    in the base, matches extended in chunks. Same SSDLT1 wire format
    DeltaPatcher.kt applies; multi-version releases need 10 deltas,
    so this must stay fast on ~50 MB APKs."""
    index: dict[bytes, list[int]] = {}
    for off in range(0, len(base) - 16, 256):
        index.setdefault(base[off:off + 16], []).append(off)
    ops = bytearray()
    pending = bytearray()

    def flush_add():
        nonlocal pending
        while pending:
            chunk = bytes(pending[:1 << 20])
            pending = pending[len(chunk):]
            ops.extend(b"\x02" + struct.pack(">i", len(chunk)) + chunk)

    i = 0
    while i < len(target):
        best_off, best_len = -1, 0
        if i + 16 <= len(target):
            for off in index.get(target[i:i + 16], ()):
                maxlen = min(len(base) - off, len(target) - i)
                length = 16
                while length < maxlen:
                    step = min(8192, maxlen - length)
                    if base[off + length:off + length + step] == target[i + length:i + length + step]:
                        length += step
                    else:
                        lo = 0
                        while lo < step and base[off + length + lo] == target[i + length + lo]:
                            lo += 1
                        length += lo
                        break
                if length > best_len:
                    best_off, best_len = off, length
                    if best_len >= 1 << 20:
                        break
        if best_len >= 64:
            flush_add()
            ops.extend(b"\x01" + struct.pack(">qi", best_off, best_len))
            i += best_len
        else:
            pending.append(target[i])
            i += 1
            if len(pending) >= (1 << 20):
                flush_add()
    flush_add()
    ops.extend(b"\x00")
    out = io.BytesIO()
    out.write(MAGIC)
    out.write(struct.pack(">II", base_code, target_code))
    out.write(sha256_bytes(base))
    out.write(sha256_bytes(target))
    out.write(struct.pack(">Q", len(target)))
    out.write(gzip.compress(bytes(ops), compresslevel=9, mtime=0))
    return out.getvalue()


def verify_delta(base: bytes, patch: bytes, expected_target: bytes) -> None:
    bio = io.BytesIO(patch)
    assert bio.read(len(MAGIC)) == MAGIC
    _bc, _tc = struct.unpack(">II", bio.read(8))
    bsha = bio.read(32)
    tsha = bio.read(32)
    tsize = struct.unpack(">Q", bio.read(8))[0]
    assert bsha == sha256_bytes(base)
    assert tsha == sha256_bytes(expected_target)
    assert tsize == len(expected_target)

    ops = io.BytesIO(gzip.decompress(bio.read()))
    rebuilt = bytearray()
    while True:
        op = ops.read(1)[0]
        if op == OP_END:
            break
        elif op == OP_COPY:
            off, length = struct.unpack(">QI", ops.read(12))
            rebuilt.extend(base[off:off + length])
        elif op == OP_ADD:
            length = struct.unpack(">I", ops.read(4))[0]
            rebuilt.extend(ops.read(length))
        else:
            raise ValueError(f"Unknown opcode {op}")
    assert bytes(rebuilt) == expected_target, "Reconstructed APK mismatch!"


def main():
    if len(sys.argv) != 6:
        print("Usage: make_delta.py <base.apk> <target.apk> <base_code> <target_code> <out.ssdelta>")
        raise SystemExit(2)
    base_p, target_p, bc, tc, out_p = sys.argv[1:6]
    base = open(base_p, "rb").read()
    target = open(target_p, "rb").read()
    patch = build_delta(base, target, int(bc), int(tc))
    verify_delta(base, patch, target)
    with open(out_p, "wb") as f:
        f.write(patch)
    print(f"DELTA_OK {out_p} ({len(patch)} bytes, {len(patch) / len(target) * 100:.1f}% of full APK)")


if __name__ == "__main__":
    main()
