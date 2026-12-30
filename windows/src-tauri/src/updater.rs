//! Windows update check mirroring the Android AppUpdater semantics:
//! GitHub-primary, Google Drive fallback, Ed25519-signed manifest,
//! host allowlists. Drive is only a mirror of the same signed manifest;
//! verification is identical regardless of transport.

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use ed25519_dalek::{Signature, VerifyingKey};
use serde::Deserialize;
use serde_json::{json, Value};
use std::time::Duration;

pub const GITHUB_OWNER: &str = "ArminDevA";
pub const GITHUB_REPO: &str = "ArminNG";
/// Signed manifest asset published with every `windows-v*` release.
pub const WINDOWS_MANIFEST_ASSET_NAME: &str = "windows-version-release.json";
/// Same pinned Ed25519 public key as Android (AppUpdater.kt).
pub const MANIFEST_ED25519_PUBKEY_HEX: &str =
    "cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1";
/// Drive file id of the mirrored signed Windows manifest
/// (`windows-version-release.json`, replaced in place every release).
/// Do not reuse the Android manifest id: that payload is the Android
/// schema, not the Windows one.
pub const DRIVE_WINDOWS_MANIFEST_FILE_ID: &str = "1kO05oK8j1mHA71PYphXVhUFfWOAsTYGT";

const GITHUB_HOSTS: [&str; 4] = [
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
];
const DRIVE_HOSTS: [&str; 3] = [
    "drive.google.com",
    "docs.google.com",
    "drive.usercontent.google.com",
];
const MAX_MANIFEST_BYTES: usize = 256 * 1024;

#[derive(Debug, Clone, PartialEq)]
pub struct WindowsArtifact {
    pub url: String,
    pub sha256: String,
    pub size_bytes: u64,
    pub drive_url: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct WindowsManifest {
    pub version_name: String,
    pub release_notes: String,
    pub release_url: String,
    pub artifact: WindowsArtifact,
}

pub fn parse_semver(tag: &str) -> (u64, u64, u64) {
    let t = tag.trim();
    let cleaned = t
        .strip_prefix("windows-v")
        .or_else(|| t.strip_prefix("WINDOWS-V"))
        .or_else(|| t.strip_prefix('v'))
        .or_else(|| t.strip_prefix('V'))
        .unwrap_or(t);
    let base = cleaned.split('-').next().unwrap_or(cleaned);
    let mut parts = base
        .split('.')
        .map(|p| p.chars().take_while(|c| c.is_ascii_digit()).collect::<String>())
        .map(|p| p.parse::<u64>().unwrap_or(0));
    (
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
    )
}

fn host_of(url: &str) -> Option<String> {
    let rest = url.trim().strip_prefix("https://")?;
    let host = rest.split(['/', '?', '#']).next()?.split('@').last()?;
    let host = host.split(':').next()?.to_ascii_lowercase();
    if host.is_empty() { None } else { Some(host) }
}

pub fn is_github_url(url: &str) -> bool {
    host_of(url).map(|h| GITHUB_HOSTS.contains(&h.as_str())).unwrap_or(false)
}

pub fn is_drive_url(url: &str) -> bool {
    host_of(url).map(|h| DRIVE_HOSTS.contains(&h.as_str())).unwrap_or(false)
}

pub fn is_allowed_update_url(url: &str) -> bool {
    is_github_url(url) || is_drive_url(url)
}

fn is_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.chars().all(|c| c.is_ascii_hexdigit())
}

fn hex_decode(s: &str) -> Option<Vec<u8>> {
    if s.len() % 2 != 0 {
        return None;
    }
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&s[i..i + 2], 16).ok())
        .collect()
}

/// Verify the Android envelope format:
/// `{format:"subscanner-signed-manifest", payloadB64, signatureEd25519}`.
pub fn verify_signed_envelope(envelope_json: &str, pubkey_hex: &str) -> Option<Vec<u8>> {
    let env: Value = serde_json::from_str(envelope_json.trim()).ok()?;
    if env.get("format")?.as_str()? != "subscanner-signed-manifest" {
        return None;
    }
    let payload = BASE64.decode(env.get("payloadB64")?.as_str()?.trim()).ok()?;
    let sig_bytes = BASE64.decode(env.get("signatureEd25519")?.as_str()?.trim()).ok()?;
    let key_bytes: [u8; 32] = hex_decode(pubkey_hex)?.try_into().ok()?;
    let sig_arr: [u8; 64] = sig_bytes.try_into().ok()?;
    let key = VerifyingKey::from_bytes(&key_bytes).ok()?;
    key.verify_strict(&payload, &Signature::from_bytes(&sig_arr)).ok()?;
    Some(payload)
}

/// Payload schema (Windows):
/// `{platform:"windows", versionName, releaseNotes, releaseUrl,
///   windows:{url, sha256, sizeBytes, driveUrl?}}`
/// Also accepts `apks:{"windows-x64":{...}}` for schema compatibility.
pub fn parse_windows_manifest(payload_json: &str) -> Option<WindowsManifest> {
    let obj: Value = serde_json::from_str(payload_json).ok()?;
    if let Some(platform) = obj.get("platform").and_then(|v| v.as_str()) {
        if platform != "windows" {
            return None;
        }
    }
    let version_name = obj.get("versionName")?.as_str()?.trim().to_string();
    if version_name.is_empty() || parse_semver(&version_name) == (0, 0, 0) {
        return None;
    }
    let artifact_obj = obj
        .get("windows")
        .or_else(|| obj.get("apks").and_then(|a| a.get("windows-x64")))?;
    let url = artifact_obj.get("url")?.as_str()?.trim().to_string();
    if !is_allowed_update_url(&url) {
        return None;
    }
    let sha256 = artifact_obj
        .get("sha256")?
        .as_str()?
        .trim()
        .to_ascii_lowercase();
    if !is_sha256_hex(&sha256) {
        return None;
    }
    let drive_url = artifact_obj
        .get("driveUrl")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| is_drive_url(s));
    let releases_url = format!("https://github.com/{GITHUB_OWNER}/{GITHUB_REPO}/releases");
    let release_url = obj
        .get("releaseUrl")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| is_allowed_update_url(s))
        .unwrap_or(releases_url);
    Some(WindowsManifest {
        version_name,
        release_notes: obj
            .get("releaseNotes")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .chars()
            .take(600)
            .collect(),
        release_url,
        artifact: WindowsArtifact {
            url,
            sha256,
            size_bytes: artifact_obj
                .get("sizeBytes")
                .and_then(|v| v.as_u64())
                .unwrap_or(0),
            drive_url,
        },
    })
}

pub fn parse_and_verify_windows_manifest(envelope_json: &str) -> Option<WindowsManifest> {
    let payload = verify_signed_envelope(envelope_json, MANIFEST_ED25519_PUBKEY_HEX)?;
    parse_windows_manifest(std::str::from_utf8(&payload).ok()?)
}

#[derive(Deserialize)]
struct GhReleaseListItem {
    tag_name: Option<String>,
    draft: Option<bool>,
    prerelease: Option<bool>,
    html_url: Option<String>,
    published_at: Option<String>,
    body: Option<String>,
    assets: Option<Vec<GhReleaseAsset>>,
}

#[derive(Deserialize)]
struct GhReleaseAsset {
    name: Option<String>,
    browser_download_url: Option<String>,
}

fn drive_download_url(file_id: &str) -> String {
    format!("https://drive.google.com/uc?export=download&id={file_id}")
}

async fn fetch_text(client: &reqwest::Client, url: &str) -> Result<String, String> {
    if !is_allowed_update_url(url) {
        return Err(format!("Update URL host is not allowlisted: {url}"));
    }
    let resp = client
        .get(url)
        .header("Accept", "application/vnd.github+json, application/json, text/plain, */*")
        .send()
        .await
        .map_err(|e| {
            if e.is_timeout() {
                "Update check timed out".to_string()
            } else {
                e.to_string()
            }
        })?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }
    let bytes = resp.bytes().await.map_err(|e| e.to_string())?;
    if bytes.len() > MAX_MANIFEST_BYTES * 4 {
        return Err("Update metadata too large".into());
    }
    let mut text = String::from_utf8(bytes.to_vec()).map_err(|e| e.to_string())?;
    // Google Drive occasionally returns an HTML interstitial/confirm page even for small files.
    if is_drive_url(url)
        && (text.trim_start().starts_with("<!DOCTYPE html")
            || text.contains("confirm=")
            || text.contains("download_warning"))
    {
        if let Some(id) = url.split("id=").nth(1).map(|s| s.split('&').next().unwrap_or(s)) {
            let confirm_url = format!(
                "https://drive.usercontent.google.com/download?id={id}&export=download&confirm=t"
            );
            let resp2 = client
                .get(&confirm_url)
                .send()
                .await
                .map_err(|e| e.to_string())?;
            if resp2.status().is_success() {
                let bytes2 = resp2.bytes().await.map_err(|e| e.to_string())?;
                if bytes2.len() <= MAX_MANIFEST_BYTES * 4 {
                    if let Ok(t2) = String::from_utf8(bytes2.to_vec()) {
                        text = t2;
                    }
                }
            }
        }
    }
    Ok(text)
}

fn manifest_result(
    installed: &str,
    manifest: &WindowsManifest,
    source: &str,
    latest_tag: &str,
    published_at: Option<String>,
) -> Value {
    let has_update = parse_semver(&manifest.version_name) > parse_semver(installed);
    // Prefer the transport the manifest came from for the download itself,
    // exactly like Android's orderedDownloadUrls.
    let (download_url, download_source) = if source == "drive" {
        match &manifest.artifact.drive_url {
            Some(d) => (d.clone(), "drive"),
            None => (manifest.artifact.url.clone(), "github"),
        }
    } else {
        (manifest.artifact.url.clone(), "github")
    };
    json!({
        "ok": true,
        "installedVersion": installed,
        "latestVersion": manifest.version_name,
        "latestTag": latest_tag,
        "hasUpdate": has_update,
        "releaseUrl": manifest.release_url,
        "downloadUrl": download_url,
        "driveDownloadUrl": manifest.artifact.drive_url,
        "sha256": manifest.artifact.sha256,
        "sizeBytes": manifest.artifact.size_bytes,
        "source": source,
        "downloadSource": download_source,
        "publishedAt": published_at,
        "notes": manifest.release_notes,
    })
}

async fn check_drive_signed(client: &reqwest::Client, installed_version: &str) -> Result<Value, String> {
    if DRIVE_WINDOWS_MANIFEST_FILE_ID.is_empty() {
        return Err("Google Drive mirror is not configured.".into());
    }
    let drive_url = drive_download_url(DRIVE_WINDOWS_MANIFEST_FILE_ID);
    let text = fetch_text(client, &drive_url).await?;
    let manifest = parse_and_verify_windows_manifest(&text)
        .ok_or_else(|| "Google Drive manifest signature verification failed (Ed25519) or file not yet published.".to_string())?;
    Ok(manifest_result(
        installed_version,
        &manifest,
        "drive",
        &format!("windows-v{}", manifest.version_name),
        None,
    ))
}

/// GitHub-primary signed-manifest check with automatic Google Drive fallback.
/// Pass `prefer_source = Some("drive")` to check Google Drive directly first.
pub async fn check_updates_with_source(installed_version: &str, prefer_source: Option<&str>) -> Value {
    let releases_url = format!("https://github.com/{GITHUB_OWNER}/{GITHUB_REPO}/releases");
    let client = match reqwest::Client::builder()
        .timeout(Duration::from_secs(12))
        .user_agent(format!("ArminNg-Windows/{installed_version}"))
        .build()
    {
        Ok(c) => c,
        Err(e) => {
            return json!({
                "ok": false,
                "installedVersion": installed_version,
                "error": format!("HTTP client error: {e}"),
                "releasesUrl": releases_url,
            });
        }
    };

    if prefer_source == Some("drive") {
        return match check_drive_signed(&client, installed_version).await {
            Ok(v) => v,
            Err(drive_err) => match check_github_signed(&client, installed_version).await {
                Ok(v) => v,
                Err(gh_err) => json!({
                    "ok": false,
                    "installedVersion": installed_version,
                    "error": format!("Drive: {drive_err} · GitHub: {gh_err}"),
                    "releasesUrl": releases_url,
                }),
            },
        };
    }

    match check_github_signed(&client, installed_version).await {
        Ok(value) => {
            // If GitHub only had an unsigned legacy release, prefer a valid signed Drive manifest if newer.
            let is_legacy = value.get("source").and_then(|v| v.as_str()) == Some("github-unsigned-legacy");
            if is_legacy {
                if let Ok(drive_val) = check_drive_signed(&client, installed_version).await {
                    let gh_ver = value.get("latestVersion").and_then(|v| v.as_str()).unwrap_or("0.0.0");
                    let dr_ver = drive_val.get("latestVersion").and_then(|v| v.as_str()).unwrap_or("0.0.0");
                    if parse_semver(dr_ver) >= parse_semver(gh_ver) {
                        return drive_val;
                    }
                }
            }
            value
        }
        Err(github_err) => match check_drive_signed(&client, installed_version).await {
            Ok(v) => v,
            Err(drive_err) => json!({
                "ok": false,
                "installedVersion": installed_version,
                "error": format!("{github_err} · Drive mirror: {drive_err}"),
                "releasesUrl": releases_url,
            }),
        },
    }
}

pub async fn check_updates(installed_version: &str) -> Value {
    check_updates_with_source(installed_version, None).await
}

async fn check_github_signed(
    client: &reqwest::Client,
    installed_version: &str,
) -> Result<Value, String> {
    let api_url =
        format!("https://api.github.com/repos/{GITHUB_OWNER}/{GITHUB_REPO}/releases?per_page=30");
    let text = fetch_text(client, &api_url).await?;
    let list: Vec<GhReleaseListItem> =
        serde_json::from_str(&text).map_err(|e| format!("Failed to parse release metadata: {e}"))?;

    let best = list
        .into_iter()
        .filter(|r| !r.draft.unwrap_or(false) && !r.prerelease.unwrap_or(false))
        .filter(|r| {
            r.tag_name
                .as_deref()
                .map(|t| t.to_ascii_lowercase().starts_with("windows-v"))
                .unwrap_or(false)
        })
        .max_by_key(|r| parse_semver(r.tag_name.as_deref().unwrap_or("0.0.0")));

    let releases_url = format!("https://github.com/{GITHUB_OWNER}/{GITHUB_REPO}/releases");
    let Some(rel) = best else {
        return Ok(json!({
            "ok": true,
            "installedVersion": installed_version,
            "latestVersion": installed_version,
            "latestTag": format!("windows-v{installed_version}"),
            "hasUpdate": false,
            "releaseUrl": releases_url,
            "downloadUrl": releases_url,
            "source": "github",
            "publishedAt": Value::Null,
            "notes": "",
        }));
    };

    let latest_tag = rel.tag_name.clone().unwrap_or_default();
    let assets = rel.assets.unwrap_or_default();
    let manifest_url = assets
        .iter()
        .find(|a| a.name.as_deref() == Some(WINDOWS_MANIFEST_ASSET_NAME))
        .and_then(|a| a.browser_download_url.clone());

    if let Some(manifest_url) = manifest_url {
        let envelope = fetch_text(client, &manifest_url).await?;
        let manifest = parse_and_verify_windows_manifest(&envelope)
            .ok_or_else(|| "Windows manifest signature verification failed (Ed25519)".to_string())?;
        // Tag must bind to the signed manifest version, like Android.
        if parse_semver(&latest_tag) != parse_semver(&manifest.version_name) {
            return Err("Windows manifest version does not match release tag".into());
        }
        return Ok(manifest_result(
            installed_version,
            &manifest,
            "github",
            &latest_tag,
            rel.published_at.clone(),
        ));
    }

    // Transition fallback: release predates the signed Windows manifest.
    let latest_ver = latest_tag
        .strip_prefix("windows-v")
        .or_else(|| latest_tag.strip_prefix("WINDOWS-V"))
        .or_else(|| latest_tag.strip_prefix('v'))
        .unwrap_or(&latest_tag)
        .to_string();
    let html_url = rel.html_url.clone().unwrap_or_else(|| releases_url.clone());
    let win_asset_url = assets
        .into_iter()
        .find(|a| {
            a.name
                .as_deref()
                .map(|n| n.to_ascii_lowercase().ends_with(".exe"))
                .unwrap_or(false)
        })
        .and_then(|a| a.browser_download_url)
        .filter(|u| is_allowed_update_url(u));
    Ok(json!({
        "ok": true,
        "installedVersion": installed_version,
        "latestVersion": if latest_ver.is_empty() { installed_version.to_string() } else { latest_ver.clone() },
        "latestTag": if latest_tag.is_empty() { format!("windows-v{installed_version}") } else { latest_tag },
        "hasUpdate": parse_semver(&latest_ver) > parse_semver(installed_version),
        "releaseUrl": html_url,
        "downloadUrl": win_asset_url.unwrap_or(html_url),
        "source": "github-unsigned-legacy",
        "publishedAt": rel.published_at,
        "notes": rel.body.unwrap_or_default().chars().take(600).collect::<String>(),
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn semver_windows_tags() {
        assert_eq!(parse_semver("windows-v2.0.1"), (2, 0, 1));
        assert!(parse_semver("windows-v2.1.0") > parse_semver("2.0.9"));
        assert_eq!(parse_semver("v1.3.3"), (1, 3, 3));
    }

    #[test]
    fn host_allowlist() {
        assert!(is_allowed_update_url("https://github.com/ArminDevA/ArminNG/releases"));
        assert!(is_drive_url("https://drive.google.com/uc?export=download&id=x"));
        assert!(!is_allowed_update_url("https://github.com.evil.example/x"));
        assert!(!is_allowed_update_url("http://github.com/x"));
    }

    #[test]
    fn signed_manifest_roundtrip_and_tamper() {
        let signing = SigningKey::from_bytes(&[7u8; 32]);
        let pubkey_hex = signing
            .verifying_key()
            .to_bytes()
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let payload = r#"{"platform":"windows","versionName":"2.1.0","releaseNotes":"n","releaseUrl":"https://github.com/ArminDevA/ArminNG/releases","windows":{"url":"https://github.com/ArminDevA/ArminNG/releases/download/windows-v2.1.0/ArminNg.exe","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sizeBytes":123,"driveUrl":"https://drive.google.com/uc?export=download&id=abc"}}"#;
        let sig = signing.sign(payload.as_bytes());
        let envelope = json!({
            "format": "subscanner-signed-manifest",
            "payloadB64": B64.encode(payload),
            "signatureEd25519": B64.encode(sig.to_bytes()),
        })
        .to_string();
        let verified = verify_signed_envelope(&envelope, &pubkey_hex).expect("valid signature");
        let manifest = parse_windows_manifest(std::str::from_utf8(&verified).unwrap())
            .expect("valid manifest");
        assert_eq!(manifest.version_name, "2.1.0");
        assert!(manifest.artifact.drive_url.is_some());

        let tampered = envelope.replace("2.1.0", "9.9.9");
        assert!(verify_signed_envelope(&tampered, &pubkey_hex).is_none()
            || parse_windows_manifest(&tampered).is_none());
        let bad_payload = payload.replace("github.com", "evil.example");
        assert!(parse_windows_manifest(&bad_payload).is_none());
    }
}
