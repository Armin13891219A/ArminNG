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
    # Index non-overlapping base blocks for fast exact matching
    idx: dict[bytes, int] = {}
    for off in range(0, len(base) - BLOCK + 1, BLOCK):
        h = hashlib.blake2b(base[off:off + BLOCK], digest_size=8).digest()
        idx.setdefault(h, off)

    ops = io.BytesIO()
    literal = bytearray()

    def flush_literal():
        pos = 0
        n = len(literal)
        while pos < n:
            chunk = literal[pos:pos + MAX_OP]
            ops.write(struct.pack(">BI", OP_ADD, len(chunk)))
            ops.write(chunk)
            pos += len(chunk)
        literal.clear()

    def emit_copy(off: int, length: int):
        pos = 0
        while pos < length:
            chunk_len = min(MAX_OP, length - pos)
            ops.write(struct.pack(">BQI", OP_COPY, off + pos, chunk_len))
            pos += chunk_len

    i = 0
    tlen = len(target)
    blen = len(base)
    while i < tlen:
        if i + BLOCK <= tlen:
            h = hashlib.blake2b(target[i:i + BLOCK], digest_size=8).digest()
            b_off = idx.get(h)
            if b_off is not None and base[b_off:b_off + BLOCK] == target[i:i + BLOCK]:
                # Extend match forward
                match_len = BLOCK
                while (
                    i + match_len < tlen
                    and b_off + match_len < blen
                    and target[i + match_len:i + match_len + 256] == base[b_off + match_len:b_off + match_len + 256]
                ):
                    step = min(256, tlen - (i + match_len), blen - (b_off + match_len))
                    if step <= 0:
                        break
                    match_len += step
                # Byte-exact tail extend
                while (
                    i + match_len < tlen
                    and b_off + match_len < blen
                    and target[i + match_len] == base[b_off + match_len]
                ):
                    match_len += 1
                flush_literal()
                emit_copy(b_off, match_len)
                i += match_len
                continue
        literal.append(target[i])
        i += 1
    flush_literal()
    ops.write(bytes([OP_END]))

    out = io.BytesIO()
    out.write(MAGIC)
    out.write(struct.pack(">II", base_code, target_code))
    out.write(sha256_bytes(base))
    out.write(sha256_bytes(target))
    out.write(struct.pack(">Q", tlen))
    out.write(gzip.compress(ops.getvalue(), compresslevel=9))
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
