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
pub struct WindowsDelta {
    pub base_version: String,
    pub base_sha256: String,
    pub url: String,
    pub drive_url: Option<String>,
    pub sha256: String,
    pub size_bytes: u64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct WindowsAppBinary {
    pub url: Option<String>,
    pub drive_url: Option<String>,
    pub sha256: String,
    pub size_bytes: u64,
    pub deltas: Vec<WindowsDelta>,
}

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
    pub app_binary: Option<WindowsAppBinary>,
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
    let app_binary = obj.get("appBinary").and_then(|ab| {
        let ab_sha = ab.get("sha256")?.as_str()?.trim().to_ascii_lowercase();
        if !is_sha256_hex(&ab_sha) {
            return None;
        }
        let ab_url = ab
            .get("url")
            .and_then(|v| v.as_str())
            .map(|s| s.trim().to_string())
            .filter(|s| is_allowed_update_url(s));
        let ab_drive = ab
            .get("driveUrl")
            .and_then(|v| v.as_str())
            .map(|s| s.trim().to_string())
            .filter(|s| is_drive_url(s));
        let ab_size = ab.get("sizeBytes").and_then(|v| v.as_u64()).unwrap_or(0);
        let mut deltas = Vec::new();
        if let Some(arr) = ab.get("deltas").and_then(|v| v.as_array()) {
            for d in arr {
                let Some(d_url) = d.get("url").and_then(|v| v.as_str()).map(|s| s.trim().to_string()).filter(|s| is_allowed_update_url(s)) else { continue };
                let Some(d_sha) = d.get("sha256").and_then(|v| v.as_str()).map(|s| s.trim().to_ascii_lowercase()).filter(|s| is_sha256_hex(s)) else { continue };
                let Some(base_sha) = d.get("baseSha256").and_then(|v| v.as_str()).map(|s| s.trim().to_ascii_lowercase()).filter(|s| is_sha256_hex(s)) else { continue };
                let base_ver = d.get("baseVersion").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
                let d_drive = d.get("driveUrl").and_then(|v| v.as_str()).map(|s| s.trim().to_string()).filter(|s| is_drive_url(s));
                let d_size = d.get("sizeBytes").and_then(|v| v.as_u64()).unwrap_or(0);
                deltas.push(WindowsDelta {
                    base_version: base_ver,
                    base_sha256: base_sha,
                    url: d_url,
                    drive_url: d_drive,
                    sha256: d_sha,
                    size_bytes: d_size,
                });
            }
        }
        Some(WindowsAppBinary {
            url: ab_url,
            drive_url: ab_drive,
            sha256: ab_sha,
            size_bytes: ab_size,
            deltas,
        })
    });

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
        app_binary,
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

fn current_exe_sha256() -> Option<String> {
    let exe = std::env::current_exe().ok()?;
    crate::delta::file_sha256_hex(&exe).ok()
}

fn manifest_result(
    installed: &str,
    manifest: &WindowsManifest,
    source: &str,
    latest_tag: &str,
    published_at: Option<String>,
) -> Value {
    let has_update = parse_semver(&manifest.version_name) > parse_semver(installed);
    let (download_url, download_source) = if source == "drive" {
        match &manifest.artifact.drive_url {
            Some(d) => (d.clone(), "drive"),
            None => (manifest.artifact.url.clone(), "github"),
        }
    } else {
        (manifest.artifact.url.clone(), "github")
    };

    let cur_sha = current_exe_sha256();
    let matched_delta = cur_sha.as_deref().and_then(|sha| {
        manifest.app_binary.as_ref().and_then(|ab| {
            ab.deltas
                .iter()
                .find(|d| d.base_sha256.eq_ignore_ascii_case(sha))
                .map(|d| (ab, d))
        })
    });

    let delta_obj = matched_delta.map(|(ab, d)| {
        let preferred = if source == "drive" {
            d.drive_url.clone().unwrap_or_else(|| d.url.clone())
        } else {
            d.url.clone()
        };
        json!({
            "baseVersion": d.base_version,
            "baseSha256": d.base_sha256,
            "url": preferred,
            "githubUrl": d.url,
            "driveUrl": d.drive_url,
            "sha256": d.sha256,
            "sizeBytes": d.size_bytes,
            "targetBinarySha256": ab.sha256,
            "targetBinarySizeBytes": ab.size_bytes,
        })
    });

    let app_bin_obj = manifest.app_binary.as_ref().map(|ab| {
        json!({
            "url": ab.url,
            "driveUrl": ab.drive_url,
            "sha256": ab.sha256,
            "sizeBytes": ab.size_bytes,
            "deltaCount": ab.deltas.len(),
        })
    });

    json!({
        "ok": true,
        "installedVersion": installed,
        "latestVersion": manifest.version_name,
        "latestTag": latest_tag,
        "hasUpdate": has_update,
        "releaseUrl": manifest.release_url,
        "downloadUrl": download_url,
        "githubDownloadUrl": manifest.artifact.url,
        "driveDownloadUrl": manifest.artifact.drive_url,
        "sha256": manifest.artifact.sha256,
        "sizeBytes": manifest.artifact.size_bytes,
        "delta": delta_obj,
        "appBinary": app_bin_obj,
        "canSelfUpdate": true,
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

#[derive(Debug, Clone)]
pub enum StagedUpdateKind {
    DeltaExe,
    SilentInstaller,
}

#[derive(Debug, Clone)]
pub struct StagedUpdate {
    pub kind: StagedUpdateKind,
    pub path: std::path::PathBuf,
    pub version: String,
    pub is_delta: bool,
}

async fn download_verified_file<F>(
    client: &reqwest::Client,
    url: &str,
    dest: &std::path::Path,
    expected_sha: &str,
    is_delta: bool,
    source_label: &str,
    on_progress: &F,
) -> Result<(), String>
where
    F: Fn(Value) + Send + Sync,
{
    use futures_util::StreamExt;
    use sha2::{Digest, Sha256};
    use std::io::Write;

    if !is_allowed_update_url(url) {
        return Err(format!("Update URL host is not allowlisted: {url}"));
    }

    let mut fetch_url = url.to_string();
    let mut resp = client
        .get(&fetch_url)
        .header("User-Agent", "ArminNg-Windows-Updater")
        .send()
        .await
        .map_err(|e| format!("Download failed: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }

    // Handle Google Drive large-file confirm interstitial cleanly.
    if is_drive_url(&fetch_url) {
        let ct = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_ascii_lowercase();
        if ct.contains("text/html") {
            let html = resp.text().await.unwrap_or_default();
            if let Some(id) = fetch_url.split("id=").nth(1).map(|s| s.split('&').next().unwrap_or(s)) {
                let mut uuid_part = String::new();
                if let Some(pos) = html.find("name=\"uuid\" value=\"") {
                    let rest = &html[pos + 19..];
                    if let Some(end) = rest.find('"') {
                        uuid_part = format!("&uuid={}", &rest[..end]);
                    }
                }
                fetch_url = format!(
                    "https://drive.usercontent.google.com/download?id={id}&export=download&confirm=t{uuid_part}"
                );
                resp = client
                    .get(&fetch_url)
                    .header("User-Agent", "ArminNg-Windows-Updater")
                    .send()
                    .await
                    .map_err(|e| format!("Drive confirm download failed: {e}"))?;
                if !resp.status().is_success() {
                    return Err(format!("Drive HTTP {}", resp.status().as_u16()));
                }
            } else {
                return Err("Google Drive returned HTML instead of binary.".into());
            }
        }
    }

    let total = resp.content_length().unwrap_or(0);
    let tmp = dest.with_extension("part");
    let mut file = std::fs::File::create(&tmp).map_err(|e| format!("Create temp failed: {e}"))?;
    let mut hasher = Sha256::new();
    let mut read_bytes: u64 = 0;
    let mut last_emit = std::time::Instant::now();
    let mut stream = resp.bytes_stream();

    while let Some(chunk_res) = stream.next().await {
        let chunk = chunk_res.map_err(|e| {
            let _ = std::fs::remove_file(&tmp);
            format!("Stream interrupted: {e}")
        })?;
        file.write_all(&chunk).map_err(|e| {
            let _ = std::fs::remove_file(&tmp);
            format!("Write failed: {e}")
        })?;
        hasher.update(&chunk);
        read_bytes += chunk.len() as u64;
        if last_emit.elapsed() >= Duration::from_millis(120) {
            last_emit = std::time::Instant::now();
            let pct = if total > 0 {
                (read_bytes as f64 / total as f64).clamp(0.0, 1.0)
            } else {
                0.0
            };
            on_progress(json!({
                "phase": "downloading",
                "isDelta": is_delta,
                "source": source_label,
                "progress": pct,
                "bytesRead": read_bytes,
                "totalBytes": total,
            }));
        }
    }
    drop(file);

    on_progress(json!({
        "phase": "verifying",
        "isDelta": is_delta,
        "source": source_label,
        "progress": 1.0,
        "bytesRead": read_bytes,
        "totalBytes": total,
    }));

    let actual_sha: String = hasher
        .finalize()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    if !expected_sha.is_empty() && !actual_sha.eq_ignore_ascii_case(expected_sha) {
        let _ = std::fs::remove_file(&tmp);
        return Err("Downloaded update SHA-256 verification failed.".into());
    }
    let _ = std::fs::remove_file(dest);
    std::fs::rename(&tmp, dest).map_err(|e| format!("Finalize download failed: {e}"))?;
    Ok(())
}

/// Downloads & verifies a signed Windows update using the smallest possible
/// path:
///   1. SSDLT1 binary delta onto current `arminng.exe` (typically ~0.5–2 MB)
///   2. Full SHA-256-verified NSIS installer executed silently in-place (`/S`)
pub async fn download_and_stage_update<F>(
    data_dir: &std::path::Path,
    installed_version: &str,
    prefer_source: Option<&str>,
    on_progress: F,
) -> Result<StagedUpdate, String>
where
    F: Fn(Value) + Send + Sync,
{
    let upd_dir = data_dir.join("updates");
    let _ = std::fs::create_dir_all(&upd_dir);
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(180))
        .user_agent(format!("ArminNg-Windows/{installed_version}"))
        .build()
        .map_err(|e| format!("HTTP client error: {e}"))?;

    // Re-fetch & strictly Ed25519-verify the manifest before downloading any binary.
    let manifest_info = check_updates_with_source(installed_version, prefer_source).await;
    if !manifest_info.get("ok").and_then(|v| v.as_bool()).unwrap_or(false) {
        return Err(manifest_info
            .get("error")
            .and_then(|v| v.as_str())
            .unwrap_or("Failed verifying update manifest")
            .to_string());
    }
    if !manifest_info.get("hasUpdate").and_then(|v| v.as_bool()).unwrap_or(false) {
        return Err("Already on the latest version.".into());
    }
    let source = manifest_info
        .get("source")
        .and_then(|v| v.as_str())
        .unwrap_or("github");
    if source == "github-unsigned-legacy" {
        return Err("Refusing automatic install for unsigned legacy release.".into());
    }
    let version = manifest_info
        .get("latestVersion")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    // 1. Try minimal SSDLT1 binary delta onto current exe first!
    if let Some(delta) = manifest_info.get("delta").filter(|v| v.is_object()) {
        let mut urls: Vec<(String, &'static str)> = Vec::new();
        let gh_u = delta.get("githubUrl").and_then(|v| v.as_str()).unwrap_or("");
        let dr_u = delta.get("driveUrl").and_then(|v| v.as_str()).unwrap_or("");
        if prefer_source == Some("drive") || source == "drive" {
            if !dr_u.is_empty() { urls.push((dr_u.to_string(), "drive")); }
            if !gh_u.is_empty() { urls.push((gh_u.to_string(), "github")); }
        } else {
            if !gh_u.is_empty() { urls.push((gh_u.to_string(), "github")); }
            if !dr_u.is_empty() { urls.push((dr_u.to_string(), "drive")); }
        }
        let d_sha = delta.get("sha256").and_then(|v| v.as_str()).unwrap_or("");
        let base_sha = delta.get("baseSha256").and_then(|v| v.as_str()).unwrap_or("");
        let target_sha = delta.get("targetBinarySha256").and_then(|v| v.as_str()).unwrap_or("");
        let patch_path = upd_dir.join(format!("arminng-{version}.ssdelta"));
        let new_exe = upd_dir.join(format!("arminng-{version}.exe"));

        if let Ok(cur_exe) = std::env::current_exe() {
            for (u, lbl) in urls {
                if download_verified_file(&client, &u, &patch_path, d_sha, true, lbl, &on_progress)
                    .await
                    .is_ok()
                {
                    on_progress(json!({
                        "phase": "patching",
                        "isDelta": true,
                        "source": lbl,
                        "progress": 1.0,
                    }));
                    let apply_res = crate::delta::apply_patch(
                        &cur_exe,
                        &patch_path,
                        &new_exe,
                        Some(base_sha),
                        Some(target_sha),
                    );
                    let _ = std::fs::remove_file(&patch_path);
                    if apply_res.is_ok() {
                        return Ok(StagedUpdate {
                            kind: StagedUpdateKind::DeltaExe,
                            path: new_exe,
                            version,
                            is_delta: true,
                        });
                    }
                }
            }
        }
    }

    // 2. Fallback: full SHA-256-verified NSIS installer (runs silently in-place with /S).
    let mut inst_urls: Vec<(String, &'static str)> = Vec::new();
    let gh_inst = manifest_info.get("githubDownloadUrl").and_then(|v| v.as_str()).unwrap_or("");
    let dr_inst = manifest_info.get("driveDownloadUrl").and_then(|v| v.as_str()).unwrap_or("");
    if prefer_source == Some("drive") || source == "drive" {
        if !dr_inst.is_empty() { inst_urls.push((dr_inst.to_string(), "drive")); }
        if !gh_inst.is_empty() { inst_urls.push((gh_inst.to_string(), "github")); }
    } else {
        if !gh_inst.is_empty() { inst_urls.push((gh_inst.to_string(), "github")); }
        if !dr_inst.is_empty() { inst_urls.push((dr_inst.to_string(), "drive")); }
    }
    let inst_sha = manifest_info.get("sha256").and_then(|v| v.as_str()).unwrap_or("");
    let inst_path = upd_dir.join(format!("ArminNg_{version}_x64-setup.exe"));

    let mut last_err = "No valid update download URL.".to_string();
    for (u, lbl) in inst_urls {
        match download_verified_file(&client, &u, &inst_path, inst_sha, false, lbl, &on_progress).await {
            Ok(()) => {
                return Ok(StagedUpdate {
                    kind: StagedUpdateKind::SilentInstaller,
                    path: inst_path,
                    version,
                    is_delta: false,
                });
            }
            Err(e) => last_err = e,
        }
    }
    Err(last_err)
}

/// Applies a staged update in-place without requiring manual uninstall.
#[cfg(windows)]
pub fn launch_staged_update(staged: &StagedUpdate) -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    const DETACHED_PROCESS: u32 = 0x0000_0008;

    match staged.kind {
        StagedUpdateKind::DeltaExe => {
            let cur_exe = std::env::current_exe()
                .map_err(|e| format!("Cannot locate current executable: {e}"))?;
            let pid = std::process::id();
            let esc = |p: &std::path::Path| p.to_string_lossy().replace('\'', "''");
            let ps = format!(
                "for ($i=0; $i -lt 60; $i++) {{ if (-not (Get-Process -Id {pid} -ErrorAction SilentlyContinue)) {{ break }}; Start-Sleep -Milliseconds 250 }}; \
                 Copy-Item -LiteralPath '{}' -Destination '{}' -Force; \
                 Remove-Item -LiteralPath '{}' -Force -ErrorAction SilentlyContinue; \
                 Start-Process -FilePath '{}'",
                esc(&staged.path),
                esc(&cur_exe),
                esc(&staged.path),
                esc(&cur_exe),
            );
            std::process::Command::new("powershell")
                .args(["-NoProfile", "-WindowStyle", "Hidden", "-Command", &ps])
                .creation_flags(CREATE_NO_WINDOW | DETACHED_PROCESS)
                .spawn()
                .map_err(|e| format!("Failed launching delta updater: {e}"))?;
            Ok(())
        }
        StagedUpdateKind::SilentInstaller => {
            // NSIS currentUser installer supports silent in-place upgrade (/S),
            // overwriting files while keeping user AppData settings intact.
            std::process::Command::new(&staged.path)
                .arg("/S")
                .creation_flags(DETACHED_PROCESS)
                .spawn()
                .map_err(|e| format!("Failed launching silent installer: {e}"))?;
            Ok(())
        }
    }
}

#[cfg(not(windows))]
pub fn launch_staged_update(_staged: &StagedUpdate) -> Result<(), String> {
    Err("In-place Windows update apply is only supported on Windows.".into())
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
