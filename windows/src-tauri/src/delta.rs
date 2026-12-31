//! Pure-Rust binary delta patcher matching Android's `SSDLT1\n` format.
//!
//! Header:
//!   - 7 bytes magic: `SSDLT1\n`
//!   - i32 BE base_version_code
//!   - i32 BE target_version_code
//!   - 32 bytes base SHA-256
//!   - 32 bytes target SHA-256
//!   - i64 BE target_size
//!   - GZIP stream of opcodes:
//!       0x00 = END
//!       0x01 = COPY (i64 BE offset, i32 BE length) from base file
//!       0x02 = ADD  (i32 BE length, byte[length] literal payload)

use flate2::read::GzDecoder;
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::Path;

const MAGIC: &[u8; 7] = b"SSDLT1\n";
const OP_END: u8 = 0x00;
const OP_COPY: u8 = 0x01;
const OP_ADD: u8 = 0x02;
const MAX_TARGET_BYTES: u64 = 160 * 1024 * 1024;
const MAX_OP_BYTES: usize = 32 * 1024 * 1024;

#[derive(Debug, Clone)]
pub struct DeltaHeader {
    pub base_version_code: i32,
    pub target_version_code: i32,
    pub base_sha256_hex: String,
    pub target_sha256_hex: String,
    pub target_size: u64,
}

pub fn file_sha256_hex(path: &Path) -> Result<String, String> {
    let mut f = File::open(path).map_err(|e| format!("Cannot open {}: {e}", path.display()))?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = f.read(&mut buf).map_err(|e| format!("Read error: {e}"))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(bytes_to_hex(&hasher.finalize()))
}

fn bytes_to_hex(bytes: &[u8]) -> String {
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write;
        let _ = write!(&mut s, "{b:02x}");
    }
    s
}

fn read_u8<R: Read>(r: &mut R) -> Result<u8, String> {
    let mut b = [0u8; 1];
    r.read_exact(&mut b).map_err(|e| format!("Unexpected EOF in delta: {e}"))?;
    Ok(b[0])
}

fn read_i32_be<R: Read>(r: &mut R) -> Result<i32, String> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b).map_err(|e| format!("Unexpected EOF in delta header/op: {e}"))?;
    Ok(i32::from_be_bytes(b))
}

fn read_i64_be<R: Read>(r: &mut R) -> Result<i64, String> {
    let mut b = [0u8; 8];
    r.read_exact(&mut b).map_err(|e| format!("Unexpected EOF in delta header/op: {e}"))?;
    Ok(i64::from_be_bytes(b))
}

pub fn apply_patch(
    base_path: &Path,
    patch_path: &Path,
    output_path: &Path,
    expected_base_sha: Option<&str>,
    expected_target_sha: Option<&str>,
) -> Result<DeltaHeader, String> {
    let res = apply_patch_inner(
        base_path,
        patch_path,
        output_path,
        expected_base_sha,
        expected_target_sha,
    );
    if res.is_err() {
        let _ = fs::remove_file(output_path);
    }
    res
}

fn apply_patch_inner(
    base_path: &Path,
    patch_path: &Path,
    output_path: &Path,
    expected_base_sha: Option<&str>,
    expected_target_sha: Option<&str>,
) -> Result<DeltaHeader, String> {
    if !base_path.is_file() {
        return Err("Installed base binary is missing or unreadable.".into());
    }
    let actual_base_sha = file_sha256_hex(base_path)?;
    if let Some(exp) = expected_base_sha {
        if !exp.trim().is_empty() && !actual_base_sha.eq_ignore_ascii_case(exp.trim()) {
            return Err("Installed binary hash does not match delta base.".into());
        }
    }

    let mut raw_in = BufReader::with_capacity(
        32 * 1024,
        File::open(patch_path).map_err(|e| format!("Cannot open delta patch: {e}"))?,
    );
    let mut magic = [0u8; 7];
    raw_in
        .read_exact(&mut magic)
        .map_err(|_| "Invalid delta patch header.".to_string())?;
    if &magic != MAGIC {
        return Err("Invalid delta patch magic.".into());
    }

    let base_code = read_i32_be(&mut raw_in)?;
    let target_code = read_i32_be(&mut raw_in)?;
    let mut base_sha_bytes = [0u8; 32];
    let mut target_sha_bytes = [0u8; 32];
    raw_in
        .read_exact(&mut base_sha_bytes)
        .map_err(|_| "Truncated delta base hash.".to_string())?;
    raw_in
        .read_exact(&mut target_sha_bytes)
        .map_err(|_| "Truncated delta target hash.".to_string())?;
    let target_size_raw = read_i64_be(&mut raw_in)?;
    if target_size_raw <= 0 || (target_size_raw as u64) > MAX_TARGET_BYTES {
        return Err("Invalid delta target size.".into());
    }
    let target_size = target_size_raw as u64;
    let base_sha_hex = bytes_to_hex(&base_sha_bytes);
    let target_sha_hex = bytes_to_hex(&target_sha_bytes);

    if !actual_base_sha.eq_ignore_ascii_case(&base_sha_hex) {
        return Err("Installed binary does not match patch base SHA-256.".into());
    }
    if let Some(exp) = expected_target_sha {
        if !exp.trim().is_empty() && !target_sha_hex.eq_ignore_ascii_case(exp.trim()) {
            return Err("Delta target SHA-256 does not match signed manifest.".into());
        }
    }

    let mut base_file =
        File::open(base_path).map_err(|e| format!("Cannot open base binary: {e}"))?;
    let base_len = base_file
        .metadata()
        .map_err(|e| format!("Cannot stat base binary: {e}"))?
        .len();

    let mut out = BufWriter::with_capacity(
        64 * 1024,
        File::create(output_path).map_err(|e| format!("Cannot create patched binary: {e}"))?,
    );
    let mut gz = GzDecoder::new(raw_in);
    let mut hasher = Sha256::new();
    let mut copy_buf = vec![0u8; 64 * 1024];
    let mut written_total: u64 = 0;

    loop {
        match read_u8(&mut gz)? {
            OP_END => break,
            OP_COPY => {
                let offset_raw = read_i64_be(&mut gz)?;
                let len_raw = read_i32_be(&mut gz)?;
                if offset_raw < 0 || len_raw <= 0 {
                    return Err("Corrupt COPY instruction in delta patch.".into());
                }
                let offset = offset_raw as u64;
                let len = len_raw as usize;
                if len > MAX_OP_BYTES || offset > base_len.saturating_sub(len as u64) {
                    return Err("Delta COPY out of bounds.".into());
                }
                if (len as u64) > target_size.saturating_sub(written_total) {
                    return Err("Delta output exceeds declared target size.".into());
                }
                base_file
                    .seek(SeekFrom::Start(offset))
                    .map_err(|e| format!("Base seek error: {e}"))?;
                let mut rem = len;
                while rem > 0 {
                    let want = rem.min(copy_buf.len());
                    let n = base_file
                        .read(&mut copy_buf[..want])
                        .map_err(|e| format!("Base read error: {e}"))?;
                    if n == 0 {
                        return Err("Unexpected EOF in base binary.".into());
                    }
                    out.write_all(&copy_buf[..n])
                        .map_err(|e| format!("Output write error: {e}"))?;
                    hasher.update(&copy_buf[..n]);
                    rem -= n;
                    written_total += n as u64;
                }
            }
            OP_ADD => {
                let len_raw = read_i32_be(&mut gz)?;
                if len_raw <= 0 {
                    return Err("Corrupt ADD instruction in delta patch.".into());
                }
                let len = len_raw as usize;
                if len > MAX_OP_BYTES {
                    return Err("Delta ADD instruction too large.".into());
                }
                if (len as u64) > target_size.saturating_sub(written_total) {
                    return Err("Delta output exceeds declared target size.".into());
                }
                let mut rem = len;
                while rem > 0 {
                    let want = rem.min(copy_buf.len());
                    let n = gz
                        .read(&mut copy_buf[..want])
                        .map_err(|e| format!("Delta payload read error: {e}"))?;
                    if n == 0 {
                        return Err("Unexpected EOF in delta payload.".into());
                    }
                    out.write_all(&copy_buf[..n])
                        .map_err(|e| format!("Output write error: {e}"))?;
                    hasher.update(&copy_buf[..n]);
                    rem -= n;
                    written_total += n as u64;
                }
            }
            other => return Err(format!("Unknown delta opcode: {other}")),
        }
    }

    out.flush().map_err(|e| format!("Flush error: {e}"))?;
    drop(out);

    if written_total != target_size {
        return Err("Reconstructed binary size mismatch.".into());
    }
    let actual_target_sha = bytes_to_hex(&hasher.finalize());
    if !actual_target_sha.eq_ignore_ascii_case(&target_sha_hex) {
        return Err("Reconstructed binary SHA-256 verification failed.".into());
    }

    Ok(DeltaHeader {
        base_version_code: base_code,
        target_version_code: target_code,
        base_sha256_hex: base_sha_hex,
        target_sha256_hex: target_sha_hex,
        target_size,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;

    #[test]
    fn ssdlt1_roundtrip_and_tamper() {
        let dir = std::env::temp_dir().join(format!("arminng-delta-test-{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let base = dir.join("base.bin");
        let target = dir.join("target.bin");
        let patch = dir.join("test.ssdelta");
        let out = dir.join("out.bin");

        let base_bytes = b"HELLO_WORLD_0123456789_OLD_SECTION_TAIL";
        let target_bytes = b"HELLO_WORLD_0123456789_NEW_SECTION_TAIL";
        fs::write(&base, base_bytes).unwrap();
        fs::write(&target, target_bytes).unwrap();

        let base_sha = Sha256::digest(base_bytes);
        let target_sha = Sha256::digest(target_bytes);

        let mut raw = Vec::new();
        raw.extend_from_slice(MAGIC);
        raw.extend_from_slice(&1i32.to_be_bytes());
        raw.extend_from_slice(&2i32.to_be_bytes());
        raw.extend_from_slice(&base_sha);
        raw.extend_from_slice(&target_sha);
        raw.extend_from_slice(&(target_bytes.len() as i64).to_be_bytes());
        let mut enc = GzEncoder::new(raw, Compression::default());
        enc.write_all(&[OP_COPY]).unwrap();
        enc.write_all(&0i64.to_be_bytes()).unwrap();
        enc.write_all(&23i32.to_be_bytes()).unwrap();
        enc.write_all(&[OP_ADD]).unwrap();
        enc.write_all(&3i32.to_be_bytes()).unwrap();
        enc.write_all(b"NEW").unwrap();
        enc.write_all(&[OP_COPY]).unwrap();
        enc.write_all(&26i64.to_be_bytes()).unwrap();
        enc.write_all(&13i32.to_be_bytes()).unwrap();
        enc.write_all(&[OP_END]).unwrap();
        let finished = enc.finish().unwrap();
        fs::write(&patch, finished).unwrap();

        let hdr = apply_patch(&base, &patch, &out, None, None).expect("delta patch should apply");
        assert_eq!(hdr.base_version_code, 1);
        assert_eq!(hdr.target_version_code, 2);
        assert_eq!(fs::read(&out).unwrap(), target_bytes);

        // Wrong expected target hash must fail and clean up output
        assert!(apply_patch(
            &base,
            &patch,
            &out,
            None,
            Some("0000000000000000000000000000000000000000000000000000000000000000")
        )
        .is_err());
        assert!(!out.exists());

        let _ = fs::remove_dir_all(&dir);
    }
}
