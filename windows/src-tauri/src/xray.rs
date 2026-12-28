use crate::state::{ProxyConfig, XrayDownloadProgress};
use futures_util::StreamExt;
use serde::Deserialize;
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::net::TcpStream;
use tokio::process::{Child, Command};
use tokio::sync::Mutex as AsyncMutex;

const XRAY_REPO: &str = "XTLS/Xray-core";
const MAX_XRAY_ZIP_BYTES: usize = 100 * 1024 * 1024; // 100 MB safety cap

#[cfg(windows)]
pub const CREATE_NO_WINDOW: u32 = 0x0800_0000;

// ============================================================================
// BUILD XRAY OUTBOUND & FULL CONFIG JSON
// ============================================================================
fn get_str<'a>(p: &'a Value, key: &str) -> &'a str {
    p.get(key).and_then(|v| v.as_str()).unwrap_or("")
}

fn get_bool(p: &Value, key: &str) -> bool {
    p.get(key).and_then(|v| v.as_bool()).unwrap_or(false)
}

fn build_stream_settings(p: &Value, default_tls: &str) -> Value {
    let network_raw = get_str(p, "network");
    let network = if network_raw.is_empty() {
        "tcp".to_string()
    } else {
        network_raw.to_ascii_lowercase()
    };

    let sec_raw = {
        let s = get_str(p, "security");
        if !s.is_empty() {
            s
        } else {
            let t = get_str(p, "tls");
            if !t.is_empty() { t } else { default_tls }
        }
    };
    let security = match sec_raw.to_ascii_lowercase().as_str() {
        "tls" => "tls",
        "reality" => "reality",
        _ => "none",
    };

    let mut stream = Map::new();
    stream.insert(
        "network".into(),
        Value::String(if network == "h2" {
            "http".into()
        } else if network == "splithttp" {
            "xhttp".into()
        } else {
            network.clone()
        }),
    );
    stream.insert("security".into(), Value::String(security.into()));

    let sni = {
        let s = get_str(p, "sni");
        if !s.is_empty() { s } else { get_str(p, "host") }
    };
    let fp = {
        let f = get_str(p, "fingerprint");
        if f.is_empty() { "chrome" } else { f }
    };

    if security == "tls" {
        let mut tls_obj = Map::new();
        if !sni.is_empty() {
            tls_obj.insert("serverName".into(), Value::String(sni.into()));
        }
        tls_obj.insert(
            "allowInsecure".into(),
            Value::Bool(get_bool(p, "allowInsecure")),
        );
        if let Some(arr) = p.get("alpn").and_then(|v| v.as_array()) {
            let list: Vec<Value> = arr
                .iter()
                .filter_map(|v| v.as_str().filter(|s| !s.is_empty()))
                .map(|s| Value::String(s.into()))
                .collect();
            if !list.is_empty() {
                tls_obj.insert("alpn".into(), Value::Array(list));
            }
        }
        tls_obj.insert("fingerprint".into(), Value::String(fp.into()));
        stream.insert("tlsSettings".into(), Value::Object(tls_obj));
    } else if security == "reality" {
        let spx = {
            let s = get_str(p, "spx");
            if s.is_empty() { "/" } else { s }
        };
        stream.insert(
            "realitySettings".into(),
            json!({
                "serverName": sni,
                "fingerprint": fp,
                "publicKey": get_str(p, "pbk"),
                "shortId": get_str(p, "sid"),
                "spiderX": spx,
            }),
        );
    }

    let p_host = get_str(p, "host");
    let p_path = {
        let x = get_str(p, "path");
        if x.is_empty() { "/" } else { x }
    };

    match network.as_str() {
        "ws" => {
            let mut ws = Map::new();
            ws.insert("path".into(), Value::String(p_path.into()));
            if !p_host.is_empty() {
                ws.insert("headers".into(), json!({ "Host": p_host }));
            }
            stream.insert("wsSettings".into(), Value::Object(ws));
        }
        "grpc" => {
            let svc = {
                let s = get_str(p, "serviceName");
                if !s.is_empty() { s } else { get_str(p, "path") }
            };
            stream.insert(
                "grpcSettings".into(),
                json!({
                    "serviceName": svc,
                    "multiMode": get_str(p, "mode") == "multi",
                }),
            );
        }
        "httpupgrade" => {
            let mut hu = Map::new();
            hu.insert("path".into(), Value::String(p_path.into()));
            if !p_host.is_empty() {
                hu.insert("host".into(), Value::String(p_host.into()));
            }
            stream.insert("httpupgradeSettings".into(), Value::Object(hu));
        }
        "xhttp" | "splithttp" => {
            let mode = {
                let m = get_str(p, "mode");
                if m.is_empty() { "auto" } else { m }
            };
            let mut xh = Map::new();
            xh.insert("path".into(), Value::String(p_path.into()));
            if !p_host.is_empty() {
                xh.insert("host".into(), Value::String(p_host.into()));
            }
            xh.insert("mode".into(), Value::String(mode.into()));
            stream.insert("xhttpSettings".into(), Value::Object(xh));
        }
        "http" | "h2" => {
            let mut h2 = Map::new();
            h2.insert("path".into(), Value::String(p_path.into()));
            if !p_host.is_empty() {
                h2.insert("host".into(), json!([p_host]));
            }
            stream.insert("httpSettings".into(), Value::Object(h2));
        }
        "tcp" if get_str(p, "headerType") == "http" => {
            let headers = if !p_host.is_empty() {
                json!({ "Host": [p_host] })
            } else {
                json!({})
            };
            stream.insert(
                "tcpSettings".into(),
                json!({
                    "header": {
                        "type": "http",
                        "request": {
                            "path": [p_path],
                            "headers": headers,
                        }
                    }
                }),
            );
        }
        _ => {}
    }

    Value::Object(stream)
}

pub fn build_outbound(config: &ProxyConfig) -> Result<Value, String> {
    if config.protocol.is_empty() || config.host.is_empty() || config.port == 0 {
        return Err("Incomplete proxy config.".into());
    }
    let p = &config.parsed;
    let proto = config.protocol.to_ascii_lowercase();

    match proto.as_str() {
        "vmess" => {
            let uuid = get_str(p, "uuid");
            if uuid.is_empty() {
                return Err("VMess config missing UUID.".into());
            }
            let alter_id = p.get("alterId").and_then(|v| v.as_i64()).unwrap_or(0);
            let scy = {
                let s = get_str(p, "security");
                if s.is_empty() { "auto" } else { s }
            };
            Ok(json!({
                "tag": "proxy",
                "protocol": "vmess",
                "settings": {
                    "vnext": [{
                        "address": config.host,
                        "port": config.port,
                        "users": [{
                            "id": uuid,
                            "alterId": alter_id,
                            "security": scy,
                        }]
                    }]
                },
                "streamSettings": build_stream_settings(p, "none"),
            }))
        }
        "vless" => {
            let uuid = get_str(p, "uuid");
            if uuid.is_empty() {
                return Err("VLESS config missing UUID.".into());
            }
            let enc = {
                let e = get_str(p, "encryption");
                if e.is_empty() { "none" } else { e }
            };
            let mut user = Map::new();
            user.insert("id".into(), Value::String(uuid.into()));
            user.insert("encryption".into(), Value::String(enc.into()));
            let flow = get_str(p, "flow");
            if !flow.is_empty() {
                user.insert("flow".into(), Value::String(flow.into()));
            }
            Ok(json!({
                "tag": "proxy",
                "protocol": "vless",
                "settings": {
                    "vnext": [{
                        "address": config.host,
                        "port": config.port,
                        "users": [Value::Object(user)]
                    }]
                },
                "streamSettings": build_stream_settings(p, "none"),
            }))
        }
        "trojan" => {
            let password = get_str(p, "password");
            Ok(json!({
                "tag": "proxy",
                "protocol": "trojan",
                "settings": {
                    "servers": [{
                        "address": config.host,
                        "port": config.port,
                        "password": password,
                    }]
                },
                "streamSettings": build_stream_settings(p, "tls"),
            }))
        }
        "ss" | "shadowsocks" => {
            let method = get_str(p, "method");
            let password = get_str(p, "password");
            if method.is_empty() {
                return Err("Shadowsocks config missing cipher method.".into());
            }
            Ok(json!({
                "tag": "proxy",
                "protocol": "shadowsocks",
                "settings": {
                    "servers": [{
                        "address": config.host,
                        "port": config.port,
                        "method": method,
                        "password": password,
                    }]
                }
            }))
        }
        "hysteria2" | "hy2" => {
            let sni = {
                let s = get_str(p, "sni");
                if s.is_empty() { config.host.as_str() } else { s }
            };
            Ok(json!({
                "tag": "proxy",
                "protocol": "hysteria",
                "settings": {
                    "version": 2,
                    "address": config.host,
                    "port": config.port,
                },
                "streamSettings": {
                    "network": "hysteria",
                    "security": "tls",
                    "tlsSettings": {
                        "serverName": sni,
                        "allowInsecure": get_bool(p, "allowInsecure"),
                        "alpn": ["h3"],
                    },
                    "hysteriaSettings": {
                        "version": 2,
                        "auth": get_str(p, "password"),
                    }
                }
            }))
        }
        _ => Err(format!(
            "Unsupported protocol \"{}\" for Xray-core.",
            config.protocol
        )),
    }
}

pub struct XrayConfigOptions<'a> {
    pub socks_port: u16,
    pub http_port: u16,
    pub allow_lan: bool,
    pub bypass_lan: bool,
    pub dns_server: &'a str,
}

pub fn build_xray_config(
    config: &ProxyConfig,
    opts: &XrayConfigOptions<'_>,
) -> Result<Value, String> {
    let listen_addr = if opts.allow_lan {
        "0.0.0.0"
    } else {
        "127.0.0.1"
    };
    let outbound = build_outbound(config)?;
    let mut rules = Vec::new();
    if opts.bypass_lan {
        rules.push(json!({
            "type": "field",
            "ip": [
                "127.0.0.0/8",
                "10.0.0.0/8",
                "172.16.0.0/12",
                "192.168.0.0/16",
                "169.254.0.0/16",
                "::1/128",
                "fc00::/7",
                "fe80::/10"
            ],
            "outboundTag": "direct"
        }));
    }

    Ok(json!({
        "log": { "loglevel": "warning" },
        "dns": {
            "servers": [opts.dns_server, "8.8.8.8"]
        },
        "inbounds": [
            {
                "tag": "socks-in",
                "listen": listen_addr,
                "port": opts.socks_port,
                "protocol": "socks",
                "sniffing": {
                    "enabled": true,
                    "destOverride": ["http", "tls", "quic"],
                    "routeOnly": false
                },
                "settings": {
                    "auth": "noauth",
                    "udp": true
                }
            },
            {
                "tag": "http-in",
                "listen": listen_addr,
                "port": opts.http_port,
                "protocol": "http",
                "sniffing": {
                    "enabled": true,
                    "destOverride": ["http", "tls", "quic"],
                    "routeOnly": false
                },
                "settings": {
                    "allowTransparent": false
                }
            }
        ],
        "outbounds": [
            outbound,
            { "tag": "direct", "protocol": "freedom", "settings": {} },
            { "tag": "block", "protocol": "blackhole", "settings": {} }
        ],
        "routing": {
            "domainStrategy": "AsIs",
            "rules": rules
        }
    }))
}

// ============================================================================
// XRAY-CORE DOWNLOADER WITH SHA-256 VERIFICATION & ZIP EXTRACTION
// ============================================================================
#[derive(Deserialize)]
struct GhRelease {
    tag_name: Option<String>,
    assets: Option<Vec<GhAsset>>,
}

#[derive(Deserialize)]
struct GhAsset {
    name: String,
    browser_download_url: String,
    digest: Option<String>,
}

fn select_xray_asset_name() -> &'static str {
    #[cfg(all(target_os = "windows", target_arch = "aarch64"))]
    {
        "Xray-windows-arm64-v8a.zip"
    }
    #[cfg(all(target_os = "windows", not(target_arch = "aarch64")))]
    {
        "Xray-windows-64.zip"
    }
    #[cfg(all(target_os = "macos", target_arch = "aarch64"))]
    {
        "Xray-macos-arm64-v8a.zip"
    }
    #[cfg(all(target_os = "macos", not(target_arch = "aarch64")))]
    {
        "Xray-macos-64.zip"
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos"), target_arch = "aarch64"))]
    {
        "Xray-linux-arm64-v8a.zip"
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos"), not(target_arch = "aarch64")))]
    {
        "Xray-linux-64.zip"
    }
}

fn parse_sha256_from_dgst(dgst_text: &str) -> Option<String> {
    for line in dgst_text.lines() {
        let t = line.trim();
        let lower = t.to_ascii_lowercase();
        if lower.starts_with("sha2-256=") || lower.starts_with("sha256=") {
            if let Some((_, rhs)) = t.split_once('=') {
                let candidate = rhs.trim().to_ascii_lowercase();
                if candidate.len() == 64 && candidate.bytes().all(|b| b.is_ascii_hexdigit()) {
                    return Some(candidate);
                }
            }
        }
    }
    None
}

fn extract_zip_safe(zip_path: &Path, dest_dir: &Path) -> Result<(), String> {
    let file = File::open(zip_path).map_err(|e| format!("Failed to open Xray zip: {e}"))?;
    let mut archive =
        zip::ZipArchive::new(file).map_err(|e| format!("Invalid Xray zip archive: {e}"))?;

    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|e| format!("Failed reading zip entry: {e}"))?;
        let Some(rel_path) = entry.enclosed_name().map(|p| p.to_path_buf()) else {
            continue;
        };
        let out_path = dest_dir.join(rel_path);
        if entry.is_dir() {
            fs::create_dir_all(&out_path)
                .map_err(|e| format!("Failed creating dir during extract: {e}"))?;
        } else {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent)
                    .map_err(|e| format!("Failed creating parent dir: {e}"))?;
            }
            let mut out_file = File::create(&out_path)
                .map_err(|e| format!("Failed creating extracted file: {e}"))?;
            std::io::copy(&mut entry, &mut out_file)
                .map_err(|e| format!("Failed extracting file: {e}"))?;
        }
    }
    Ok(())
}

// ============================================================================
// XRAY PROCESS MANAGER
// ============================================================================
pub type LogCallback = Arc<dyn Fn(&str, &str) + Send + Sync>;
pub type UnexpectedExitCallback = Arc<dyn Fn(Option<i32>) + Send + Sync>;

pub struct XrayManager {
    xray_dir: PathBuf,
    on_log: LogCallback,
    on_unexpected_exit: UnexpectedExitCallback,
    download_lock: AsyncMutex<()>,
    child: Arc<AsyncMutex<Option<Child>>>,
    active_pid: Arc<StdMutex<Option<u32>>>,
    running: Arc<AtomicBool>,
    stopping: Arc<AtomicBool>,
}

impl XrayManager {
    pub fn new(
        xray_dir: PathBuf,
        on_log: LogCallback,
        on_unexpected_exit: UnexpectedExitCallback,
    ) -> Self {
        Self {
            xray_dir,
            on_log,
            on_unexpected_exit,
            download_lock: AsyncMutex::new(()),
            child: Arc::new(AsyncMutex::new(None)),
            active_pid: Arc::new(StdMutex::new(None)),
            running: Arc::new(AtomicBool::new(false)),
            stopping: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn get_binary_path(&self) -> PathBuf {
        #[cfg(windows)]
        {
            self.xray_dir.join("xray.exe")
        }
        #[cfg(not(windows))]
        {
            self.xray_dir.join("xray")
        }
    }

    pub fn has_binary(&self) -> bool {
        let bin = self.get_binary_path();
        fs::metadata(&bin)
            .map(|m| m.is_file() && m.len() > 100 * 1024)
            .unwrap_or(false)
    }

    pub fn is_running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    pub async fn ensure_binary<F>(
        &self,
        on_progress: F,
        force_redownload: bool,
    ) -> Result<PathBuf, String>
    where
        F: Fn(XrayDownloadProgress) + Send + Sync,
    {
        if !force_redownload && self.has_binary() {
            return Ok(self.get_binary_path());
        }

        let _guard = self.download_lock.lock().await;
        if !force_redownload && self.has_binary() {
            return Ok(self.get_binary_path());
        }

        fs::create_dir_all(&self.xray_dir)
            .map_err(|e| format!("Failed to create xray directory: {e}"))?;

        let asset_name = select_xray_asset_name();
        let dgst_name = format!("{asset_name}.dgst");

        on_progress(XrayDownloadProgress {
            stage: "checking".into(),
            percent: 2,
            message: format!("Checking latest Xray-core release ({asset_name})..."),
            tag: None,
            mb_rec: None,
            mb_tot: None,
        });
        (self.on_log)(
            "info",
            &format!("Fetching latest Xray-core release metadata for {asset_name}..."),
        );

        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(60))
            .user_agent("ArminNg-Windows/2.0.0")
            .build()
            .map_err(|e| format!("HTTP client error: {e}"))?;

        let rel: GhRelease = client
            .get(format!(
                "https://api.github.com/repos/{XRAY_REPO}/releases/latest"
            ))
            .header("Accept", "application/vnd.github+json")
            .send()
            .await
            .map_err(|e| format!("Failed to query Xray-core release: {e}"))?
            .error_for_status()
            .map_err(|e| format!("GitHub API error: {e}"))?
            .json()
            .await
            .map_err(|e| format!("Failed to parse GitHub release JSON: {e}"))?;

        let tag = rel.tag_name.unwrap_or_else(|| "latest".into());
        let assets = rel.assets.unwrap_or_default();
        let zip_asset = assets
            .iter()
            .find(|a| a.name == asset_name)
            .ok_or_else(|| format!("Could not find {asset_name} in Xray-core release {tag}."))?;

        // Obtain expected SHA-256 from GitHub asset digest or .dgst companion file
        let mut expected_sha256: Option<String> = zip_asset
            .digest
            .as_deref()
            .and_then(|d| d.strip_prefix("sha256:"))
            .map(|h| h.trim().to_ascii_lowercase())
            .filter(|h| h.len() == 64 && h.bytes().all(|b| b.is_ascii_hexdigit()));

        if expected_sha256.is_none() {
            if let Some(dgst_asset) = assets.iter().find(|a| a.name == dgst_name) {
                let dgst_text = client
                    .get(&dgst_asset.browser_download_url)
                    .send()
                    .await
                    .map_err(|e| format!("Failed to download Xray checksum file: {e}"))?
                    .error_for_status()
                    .map_err(|e| format!("Checksum download error: {e}"))?
                    .text()
                    .await
                    .map_err(|e| format!("Failed reading checksum file: {e}"))?;
                expected_sha256 = parse_sha256_from_dgst(&dgst_text);
            }
        }

        let expected_sha256 = expected_sha256.ok_or_else(|| {
            format!("Refusing to install Xray-core {tag}: missing SHA-256 digest metadata.")
        })?;

        let zip_path = self.xray_dir.join(asset_name);
        on_progress(XrayDownloadProgress {
            stage: "downloading".into(),
            percent: 5,
            message: format!("Downloading Xray-core {tag}..."),
            tag: Some(tag.clone()),
            mb_rec: Some("0.0".into()),
            mb_tot: Some("0.0".into()),
        });
        (self.on_log)("info", &format!("Downloading {asset_name} ({tag})..."));

        let resp = client
            .get(&zip_asset.browser_download_url)
            .send()
            .await
            .map_err(|e| format!("Failed to download Xray-core: {e}"))?
            .error_for_status()
            .map_err(|e| format!("Xray download HTTP error: {e}"))?;

        let total = resp.content_length().unwrap_or(0) as usize;
        if total > MAX_XRAY_ZIP_BYTES {
            return Err("Xray archive exceeds safety size limit.".into());
        }

        let mut out_file =
            File::create(&zip_path).map_err(|e| format!("Failed to create zip file: {e}"))?;
        let mut hasher = Sha256::new();
        let mut received: usize = 0;
        let mut last_emit = Instant::now() - Duration::from_secs(1);
        let mut stream = resp.bytes_stream();

        while let Some(chunk) = stream.next().await {
            let chunk = match chunk {
                Ok(c) => c,
                Err(e) => {
                    drop(out_file);
                    let _ = fs::remove_file(&zip_path);
                    return Err(format!("Xray download stream error: {e}"));
                }
            };
            received += chunk.len();
            if received > MAX_XRAY_ZIP_BYTES {
                drop(out_file);
                let _ = fs::remove_file(&zip_path);
                return Err("Xray download exceeded safety size cap.".into());
            }
            hasher.update(&chunk);
            if let Err(e) = out_file.write_all(&chunk) {
                drop(out_file);
                let _ = fs::remove_file(&zip_path);
                return Err(format!("Failed writing Xray zip: {e}"));
            }
            if total > 0 && last_emit.elapsed() >= Duration::from_millis(120) {
                last_emit = Instant::now();
                let pct = ((received as f64 / total as f64) * 90.0).min(90.0) as u8;
                let mb_rec = format!("{:.1}", received as f64 / 1024.0 / 1024.0);
                let mb_tot = format!("{:.1}", total as f64 / 1024.0 / 1024.0);
                on_progress(XrayDownloadProgress {
                    stage: "downloading".into(),
                    percent: pct.max(5),
                    message: format!("Downloading Xray-core {tag} ({mb_rec} / {mb_tot} MB)..."),
                    tag: Some(tag.clone()),
                    mb_rec: Some(mb_rec),
                    mb_tot: Some(mb_tot),
                });
            }
        }
        drop(out_file);

        // Verify SHA-256 checksum
        on_progress(XrayDownloadProgress {
            stage: "verifying".into(),
            percent: 93,
            message: "Verifying Xray-core SHA-256 checksum...".into(),
            tag: Some(tag.clone()),
            mb_rec: None,
            mb_tot: None,
        });
        let actual_sha256 = hex::encode(hasher.finalize());
        if actual_sha256 != expected_sha256 {
            let _ = fs::remove_file(&zip_path);
            return Err(format!(
                "SHA-256 verification failed for {asset_name}! Expected {expected_sha256}, got {actual_sha256}."
            ));
        }
        (self.on_log)(
            "info",
            &format!("Verified Xray-core {tag} SHA-256: {actual_sha256}"),
        );

        // Extract zip safely in a blocking thread
        on_progress(XrayDownloadProgress {
            stage: "extracting".into(),
            percent: 96,
            message: "Extracting Xray-core...".into(),
            tag: Some(tag.clone()),
            mb_rec: None,
            mb_tot: None,
        });

        let zp = zip_path.clone();
        let dest = self.xray_dir.clone();
        tokio::task::spawn_blocking(move || extract_zip_safe(&zp, &dest))
            .await
            .map_err(|e| format!("Extraction task failed: {e}"))??;
        let _ = fs::remove_file(&zip_path);

        let bin_path = self.get_binary_path();
        if !bin_path.exists() {
            return Err("Xray binary not found after extraction.".into());
        }

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&bin_path, fs::Permissions::from_mode(0o755));
        }

        (self.on_log)(
            "info",
            &format!("Xray-core {tag} installed to {}", bin_path.display()),
        );
        on_progress(XrayDownloadProgress {
            stage: "ready".into(),
            percent: 100,
            message: format!("Xray-core {tag} ready"),
            tag: Some(tag),
            mb_rec: None,
            mb_tot: None,
        });
        Ok(bin_path)
    }

    pub async fn start(&self, config_obj: &Value, socks_port: u16) -> Result<(), String> {
        if self.is_running() {
            self.stop().await;
        }

        let bin_path = self.get_binary_path();
        if !bin_path.exists() {
            return Err("Xray-core binary is missing.".into());
        }

        fs::create_dir_all(&self.xray_dir)
            .map_err(|e| format!("Failed to create xray directory: {e}"))?;
        let config_path = self.xray_dir.join("active-config.json");
        let cfg_str = serde_json::to_string_pretty(config_obj)
            .map_err(|e| format!("Failed to serialize Xray config: {e}"))?;
        fs::write(&config_path, cfg_str)
            .map_err(|e| format!("Failed to write active-config.json: {e}"))?;

        self.stopping.store(false, Ordering::SeqCst);

        let mut cmd = Command::new(&bin_path);
        cmd.arg("run")
            .arg("-c")
            .arg(&config_path)
            .current_dir(&self.xray_dir)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());

        #[cfg(windows)]
        cmd.creation_flags(CREATE_NO_WINDOW);

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("Failed to spawn Xray-core: {e}"))?;

        let pid = child.id();
        if let Ok(mut guard) = self.active_pid.lock() {
            *guard = pid;
        }
        self.running.store(true, Ordering::SeqCst);

        let early_error = Arc::new(StdMutex::new(String::new()));

        if let Some(stdout) = child.stdout.take() {
            let log_cb = self.on_log.clone();
            tokio::spawn(async move {
                let mut reader = BufReader::new(stdout).lines();
                while let Ok(Some(line)) = reader.next_line().await {
                    let clean = line.trim();
                    if clean.is_empty() {
                        continue;
                    }
                    let low = clean.to_ascii_lowercase();
                    let lvl = if low.contains("error") || low.contains("failed") || low.contains("panic") {
                        "error"
                    } else if low.contains("warn") {
                        "warn"
                    } else {
                        "info"
                    };
                    (log_cb)(lvl, clean);
                }
            });
        }

        if let Some(stderr) = child.stderr.take() {
            let log_cb = self.on_log.clone();
            let err_acc = early_error.clone();
            tokio::spawn(async move {
                let mut reader = BufReader::new(stderr).lines();
                while let Ok(Some(line)) = reader.next_line().await {
                    let clean = line.trim();
                    if clean.is_empty() {
                        continue;
                    }
                    if let Ok(mut acc) = err_acc.lock() {
                        if acc.len() < 300 {
                            if !acc.is_empty() {
                                acc.push_str(" | ");
                            }
                            acc.push_str(clean);
                        }
                    }
                    let low = clean.to_ascii_lowercase();
                    let lvl = if low.contains("warn") && !low.contains("error") {
                        "warn"
                    } else {
                        "error"
                    };
                    (log_cb)(lvl, clean);
                }
            });
        }

        {
            let mut slot = self.child.lock().await;
            *slot = Some(child);
        }

        // Wait until local SOCKS5 port opens OR process exits early
        let deadline = Instant::now() + Duration::from_millis(4500);
        let mut opened = false;
        while Instant::now() < deadline {
            {
                let mut slot = self.child.lock().await;
                if let Some(ch) = slot.as_mut() {
                    if let Ok(Some(status)) = ch.try_wait() {
                        *slot = None;
                        self.running.store(false, Ordering::SeqCst);
                        if let Ok(mut g) = self.active_pid.lock() {
                            *g = None;
                        }
                        let msg = early_error
                            .lock()
                            .ok()
                            .map(|s| s.clone())
                            .filter(|s| !s.is_empty())
                            .unwrap_or_else(|| {
                                format!(
                                    "Xray exited immediately during startup (code {:?}).",
                                    status.code()
                                )
                            });
                        return Err(msg);
                    }
                } else {
                    return Err("Xray process handle disappeared.".into());
                }
            }

            if check_local_port(socks_port).await {
                opened = true;
                break;
            }
            tokio::time::sleep(Duration::from_millis(120)).await;
        }

        if !opened {
            self.stop().await;
            let msg = early_error
                .lock()
                .ok()
                .map(|s| s.clone())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| {
                    format!("Xray did not open local SOCKS5 port {socks_port} within timeout.")
                });
            return Err(msg);
        }

        // Spawn background exit watcher
        let child_arc = self.child.clone();
        let running_arc = self.running.clone();
        let stopping_arc = self.stopping.clone();
        let pid_arc = self.active_pid.clone();
        let on_exit = self.on_unexpected_exit.clone();

        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(250)).await;
                let exited = {
                    let mut slot = child_arc.lock().await;
                    match slot.as_mut() {
                        Some(ch) => match ch.try_wait() {
                            Ok(Some(status)) => {
                                *slot = None;
                                Some(status.code())
                            }
                            Ok(None) => None,
                            Err(_) => {
                                *slot = None;
                                Some(None)
                            }
                        },
                        None => return,
                    }
                };
                if let Some(code) = exited {
                    running_arc.store(false, Ordering::SeqCst);
                    if let Ok(mut g) = pid_arc.lock() {
                        *g = None;
                    }
                    if !stopping_arc.load(Ordering::SeqCst) {
                        (on_exit)(code);
                    }
                    return;
                }
            }
        });

        Ok(())
    }

    pub async fn stop(&self) {
        self.stopping.store(true, Ordering::SeqCst);
        let child_opt = {
            let mut slot = self.child.lock().await;
            slot.take()
        };
        if let Some(mut ch) = child_opt {
            let _ = ch.kill().await;
            let _ = tokio::time::timeout(Duration::from_millis(1500), ch.wait()).await;
        }
        self.running.store(false, Ordering::SeqCst);
        if let Ok(mut g) = self.active_pid.lock() {
            *g = None;
        }
    }

    pub fn stop_sync(&self) {
        self.stopping.store(true, Ordering::SeqCst);
        self.running.store(false, Ordering::SeqCst);
        let pid_opt = self.active_pid.lock().ok().and_then(|mut g| g.take());
        if let Some(pid) = pid_opt {
            #[cfg(windows)]
            {
                use std::os::windows::process::CommandExt;
                let _ = std::process::Command::new("taskkill")
                    .args(["/PID", &pid.to_string(), "/F", "/T"])
                    .creation_flags(CREATE_NO_WINDOW)
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .status();
            }
            #[cfg(not(windows))]
            {
                let _ = std::process::Command::new("kill")
                    .args(["-9", &pid.to_string()])
                    .status();
            }
        }
    }
}

pub async fn check_local_port(port: u16) -> bool {
    tokio::time::timeout(
        Duration::from_millis(400),
        TcpStream::connect(("127.0.0.1", port)),
    )
    .await
    .map(|r| r.is_ok())
    .unwrap_or(false)
}