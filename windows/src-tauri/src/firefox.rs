//! Firefox VPN engine for Windows — same architecture as Android.
//!
//! Android (`FirefoxCoreManager.kt`) does NOT talk to Mozilla relays
//! directly: it spawns the bundled arman core daemon (`libarmancore.so`,
//! armanlife/arman-vpn-client) and drives it over a loopback dashboard
//! API (`dashboard.addr` + `local-api.token`, `X-Local-Token` header).
//! Accounts are real Firefox accounts added through that API
//! (`/api/signin` email+password, `/api/signin/browser` email+session
//! token, then poll/answer for email-code/TOTP/captcha steps), locations
//! come from `/api/locations`, and traffic exits through the daemon's
//! own SOCKS5 proxy once `/api/power` is on and status phase is
//! `running`.
//!
//! The previous Windows implementation invented a "TLS CONNECT relay"
//! to `*.prod.mozaws.net` hosts with a user-pasted "proxy token" as
//! Bearer/Basic auth. No such Mozilla endpoint or credential exists, so
//! adding an account could never lead to a working connection. This
//! module replaces it with the Android model: locate a Windows build of
//! the arman core (`armancore.exe`, bundled beside the app like
//! `xray.exe`, or pointed to by `ARMINNG_FIREFOX_CORE`), spawn/adopt it,
//! and bridge the app's local SOCKS5/HTTP inbounds into the daemon's
//! SOCKS5 proxy. If the core binary is absent we say so honestly
//! instead of faking a relay.

use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;

pub type FirefoxLogCallback = Arc<dyn Fn(&str, &str) + Send + Sync>;

pub const DASHBOARD_ADDR: &str = "127.0.0.1:10820";
pub const PROXY_ADDR: &str = "127.0.0.1:10810";

const CORE_BINARY_NAMES: [&str; 8] = [
    "armancore.exe",
    "arman-core.exe",
    "firefox-core.exe",
    "libarmancore.exe",
    "armancore",
    "arman-core",
    "firefox-core",
    "libarmancore.so",
];

#[derive(Debug, Clone)]
pub struct FxAccount {
    pub id: String,
    pub email: String,
    pub name: String,
    pub active: bool,
    pub enabled: bool,
    pub status: String,
}

#[derive(Debug, Clone)]
pub struct FxLocation {
    pub code: String,
    pub name: String,
    pub city: String,
    pub ping_ms: Option<u64>,
    pub recommended: bool,
}

#[derive(Debug, Clone)]
pub struct FxSignIn {
    pub id: String,
    pub email: String,
    pub step: String,
    pub message: String,
    pub error: String,
    pub account_id: String,
}

impl FxSignIn {
    pub fn to_json(&self) -> Value {
        json!({
            "id": self.id,
            "email": self.email,
            "step": self.step,
            "message": self.message,
            "error": self.error,
            "accountId": self.account_id,
            "finished": matches!(self.step.as_str(), "done" | "failed" | "cancelled"),
            "needsInput": self.step.starts_with("need_"),
        })
    }
}

/// FxA session tokens are 64 lowercase hex chars (Android
/// `SESSION_TOKEN_REGEX`); anything else is not a browser session token.
pub fn is_valid_session_token(raw: &str) -> bool {
    let t = raw.trim().to_ascii_lowercase();
    t.len() == 64 && t.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

pub fn parse_host_port(listen: &str) -> Option<(String, u16)> {
    let clean = listen.trim();
    let idx = clean.rfind(':')?;
    if idx == 0 || idx + 1 >= clean.len() {
        return None;
    }
    let host_raw = clean[..idx].trim_matches(|c| c == '[' || c == ']');
    let host = if host_raw.is_empty() || host_raw == "0.0.0.0" || host_raw == "::" {
        "127.0.0.1".to_string()
    } else {
        host_raw.to_string()
    };
    let port: u16 = clean[idx + 1..].parse().ok()?;
    if port == 0 {
        return None;
    }
    Some((host, port))
}

fn str_field(obj: &Value, keys: &[&str]) -> String {
    for k in keys {
        if let Some(s) = obj.get(k).and_then(|v| v.as_str()) {
            if !s.is_empty() {
                return s.to_string();
            }
        }
    }
    String::new()
}

pub fn parse_accounts(obj: &Value) -> Vec<FxAccount> {
    let mut out = Vec::new();
    if let Some(arr) = obj.get("accounts").and_then(|v| v.as_array()) {
        for a in arr {
            let email = str_field(a, &["email"]);
            let mut id = str_field(a, &["id", "account_id", "uid"]);
            if id.is_empty() {
                id = email.clone();
            }
            if id.is_empty() {
                continue;
            }
            out.push(FxAccount {
                name: {
                    let n = str_field(a, &["name", "label"]);
                    if n.is_empty() { email.clone() } else { n }
                },
                email,
                id,
                active: a
                    .get("active")
                    .or_else(|| a.get("is_active"))
                    .and_then(|v| v.as_bool())
                    .unwrap_or(false),
                enabled: a.get("enabled").and_then(|v| v.as_bool()).unwrap_or(true),
                status: str_field(a, &["status"]),
            });
        }
    }
    out
}

pub fn parse_locations(obj: &Value) -> Vec<FxLocation> {
    let mut out = Vec::new();
    if let Some(arr) = obj.get("locations").and_then(|v| v.as_array()) {
        for l in arr {
            let code = str_field(l, &["code"]);
            if code.is_empty() {
                continue;
            }
            let ping = l
                .get("ping_ms")
                .and_then(|v| v.as_u64())
                .filter(|ms| *ms > 0);
            out.push(FxLocation {
                code,
                name: str_field(l, &["name"]),
                city: str_field(l, &["city"]),
                ping_ms: ping,
                recommended: l
                    .get("recommended")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(false),
            });
        }
    }
    out
}

pub fn parse_signin(obj: &Value) -> FxSignIn {
    FxSignIn {
        id: str_field(obj, &["id"]),
        email: str_field(obj, &["email"]),
        step: str_field(obj, &["step"]),
        message: str_field(obj, &["message"]),
        error: str_field(obj, &["error"]),
        account_id: str_field(obj, &["account_id"]),
    }
}

/// Some core handlers answer HTTP 200 with an `error` field (or
/// `ok: false`); that is a rejection, not success (Android
/// `throwIfApiError`).
fn throw_if_api_error(obj: &Value) -> Result<(), String> {
    if let Some(err) = obj.get("error").and_then(|v| v.as_str()) {
        if !err.is_empty() {
            return Err(err.to_string());
        }
    }
    if obj.get("ok").and_then(|v| v.as_bool()) == Some(false) {
        return Err("Firefox core rejected the request".to_string());
    }
    Ok(())
}

pub struct FirefoxManager {
    on_log: FirefoxLogCallback,
    bridge_running: Arc<AtomicBool>,
    stop_tx: Mutex<Option<watch::Sender<bool>>>,
    bridge_handles: Mutex<Vec<tokio::task::JoinHandle<()>>>,
    child: Mutex<Option<tokio::process::Child>>,
    /// Serializes adopt/spawn so concurrent UI/VPN calls cannot
    /// race two daemons onto the same data folder (exit code 3).
    ensure_lock: tokio::sync::Mutex<()>,
    data_dir: Mutex<Option<PathBuf>>,
    resource_dir: Mutex<Option<PathBuf>>,
    active_dashboard_addr: Mutex<String>,
    traffic: Arc<crate::traffic::TrafficCounters>,
    http: reqwest::Client,
}

/// Percent-encode one URL path segment (account ids are opaque).
fn url_encode_segment(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

/// Spawn arguments for the arman core daemon.
///
/// Upstream `cmd/arman-vpn-core` (pinned commit dd90ff9) defines
/// `-app` as a BOOLEAN flag ("started by the desktop app") and
/// rejects any positional argument with exit code 2
/// ("unexpected arguments: ..."). Passing `-app arminng` therefore
/// killed the daemon instantly on every start — the reported
/// "Firefox exit error". Android likewise passes no app name.
pub fn core_spawn_args(data_dir: &Path) -> Vec<String> {
    vec![
        "-app".to_string(),
        "-data-dir".to_string(),
        data_dir.to_string_lossy().into_owned(),
    ]
}

/// Redact anything credential-shaped from a daemon stderr line
/// before it reaches the UI or the log: 64-hex session tokens,
/// bearer/basic values, and password/token assignments.
pub fn redact_stderr_line(line: &str) -> String {
    let mut out = String::with_capacity(line.len());
    for word in line.split_whitespace() {
        let lower = word.to_ascii_lowercase();
        let is_hex_token = word.len() >= 32
            && word.bytes().all(|b| b.is_ascii_hexdigit());
        if is_hex_token
            || lower.starts_with("password=")
            || lower.starts_with("token=")
            || lower.starts_with("session_token=")
            || lower.starts_with("authorization:")
        {
            out.push_str("[redacted] ");
        } else {
            out.push_str(word);
            out.push(' ');
        }
    }
    out.trim_end().chars().take(240).collect()
}

/// Human, actionable exit error: resolved core path, exit code
/// (upstream: 1 error, 2 bad arguments, 3 another copy serves the
/// data folder, 4 dashboard address held) and the redacted
/// stderr tail — never just a raw code.
pub fn format_core_exit_error(
    core_path: &Path,
    exit_code: Option<i32>,
    stderr_tail: &[String],
) -> String {
    let reason = match exit_code {
        Some(2) => "bad startup arguments (app/core version mismatch)",
        Some(3) => "another Firefox core copy already serves the data folder",
        Some(4) => "the dashboard address 127.0.0.1:10820 is held by another program",
        Some(1) => "the core reported an internal error",
        _ => "the core stopped unexpectedly",
    };
    let code = exit_code.map(|c| c.to_string()).unwrap_or_else(|| "unknown".into());
    let tail = stderr_tail
        .iter()
        .map(|l| redact_stderr_line(l))
        .filter(|l| !l.is_empty())
        .collect::<Vec<_>>()
        .join(" | ");
    if tail.is_empty() {
        format!(
            "Firefox core exited (code {code}: {reason}). Core: {}. See the Firefox log in the data folder.",
            core_path.display()
        )
    } else {
        format!(
            "Firefox core exited (code {code}: {reason}): {tail}. Core: {}",
            core_path.display()
        )
    }
}

impl FirefoxManager {
    pub fn new(on_log: FirefoxLogCallback, traffic: Arc<crate::traffic::TrafficCounters>) -> Self {
        let http = reqwest::Client::builder()
            .no_proxy()
            .connect_timeout(Duration::from_secs(3))
            .timeout(Duration::from_secs(25))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new());
        Self {
            on_log,
            bridge_running: Arc::new(AtomicBool::new(false)),
            stop_tx: Mutex::new(None),
            bridge_handles: Mutex::new(Vec::new()),
            child: Mutex::new(None),
            ensure_lock: tokio::sync::Mutex::new(()),
            data_dir: Mutex::new(None),
            resource_dir: Mutex::new(None),
            active_dashboard_addr: Mutex::new(DASHBOARD_ADDR.to_string()),
            traffic,
            http,
        }
    }

    fn core_dir(app_data_dir: &Path) -> PathBuf {
        app_data_dir.join("firefox_core")
    }

    /// Tauri resource dir: bundle.resources land here in the NSIS
    /// install, so the bundled armancore.exe is searched there first.
    pub fn set_resource_dir(&self, dir: Option<PathBuf>) {
        if let Ok(mut slot) = self.resource_dir.lock() {
            *slot = dir;
        }
    }

    /// Locate a Windows build of the arman core, mirroring how xray.exe
    /// is bundled as a resource beside the app.
    pub fn core_binary(&self, app_data_dir: &Path) -> Option<PathBuf> {
        if let Ok(p) = std::env::var("ARMINNG_FIREFOX_CORE") {
            let pb = PathBuf::from(p.trim());
            if pb.is_file() {
                return Some(pb);
            }
        }
        let mut dirs: Vec<PathBuf> = Vec::new();
        if let Ok(slot) = self.resource_dir.lock() {
            if let Some(d) = slot.as_ref() {
                dirs.push(d.clone());
                dirs.push(d.join("resources"));
            }
        }
        if let Ok(exe) = std::env::current_exe() {
            if let Some(parent) = exe.parent() {
                dirs.push(parent.to_path_buf());
                dirs.push(parent.join("resources"));
            }
        }
        dirs.push(Self::core_dir(app_data_dir));
        dirs.push(app_data_dir.to_path_buf());
        for dir in dirs {
            for name in CORE_BINARY_NAMES {
                let cand = dir.join(name);
                if cand.is_file() {
                    return Some(cand);
                }
            }
        }
        None
    }

    pub fn core_installed(&self, app_data_dir: &Path) -> bool {
        self.core_binary(app_data_dir).is_some()
    }

    pub fn core_status_label(&self, app_data_dir: &Path) -> String {
        match self.core_binary(app_data_dir) {
            Some(p) => format!(
                "Firefox core ({})",
                p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()
            ),
            None => "Firefox core not bundled (armancore.exe missing)".to_string(),
        }
    }

    pub fn is_running(&self) -> bool {
        self.bridge_running.load(Ordering::SeqCst)
    }

    fn remember_dir(&self, app_data_dir: &Path) -> PathBuf {
        let dir = Self::core_dir(app_data_dir);
        if let Ok(mut slot) = self.data_dir.lock() {
            *slot = Some(dir.clone());
        }
        dir
    }

    fn dir(&self) -> Result<PathBuf, String> {
        self.data_dir
            .lock()
            .ok()
            .and_then(|g| g.clone())
            .ok_or_else(|| "Firefox core not initialized".to_string())
    }

    fn read_local_token(dir: &Path) -> Option<String> {
        std::fs::read_to_string(dir.join("local-api.token"))
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
    }

    fn read_dashboard_addr(dir: &Path) -> Option<String> {
        let raw = std::fs::read_to_string(dir.join("dashboard.addr")).ok()?;
        let clean = raw
            .trim()
            .trim_start_matches("http://")
            .trim_start_matches("https://")
            .trim_end_matches('/')
            .to_string();
        parse_host_port(&clean).map(|(h, p)| format!("{h}:{p}"))
    }

    async fn api(
        &self,
        method: reqwest::Method,
        path: &str,
        body: Option<Value>,
        timeout: Duration,
    ) -> Result<Value, String> {
        let dir = self.dir()?;
        let token = Self::read_local_token(&dir)
            .ok_or_else(|| "Firefox core API not ready".to_string())?;
        let addr = Self::read_dashboard_addr(&dir).unwrap_or_else(|| DASHBOARD_ADDR.to_string());
        let url = format!("http://{addr}{path}");
        let mut req = self
            .http
            .request(method.clone(), &url)
            .header("X-Local-Token", token)
            .timeout(timeout);
        if method != reqwest::Method::GET {
            // The core expects a JSON body on every non-GET, DELETE
            // included (Android apiDelete).
            req = req.json(&body.unwrap_or_else(|| json!({})));
        }
        let res = req
            .send()
            .await
            .map_err(|e| format!("Firefox core API unreachable: {e}"))?;
        let status = res.status();
        let text = res.text().await.unwrap_or_default();
        let obj: Value = if text.trim().is_empty() {
            json!({})
        } else {
            serde_json::from_str(&text).unwrap_or_else(|_| json!({}))
        };
        if !status.is_success() {
            let msg = obj
                .get("error")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .unwrap_or_else(|| format!("HTTP {}", status.as_u16()));
            return Err(msg);
        }
        Ok(obj)
    }

    async fn api_get(&self, path: &str) -> Result<Value, String> {
        self.api(reqwest::Method::GET, path, None, Duration::from_secs(25)).await
    }

    async fn api_post(&self, path: &str, body: Value) -> Result<Value, String> {
        self.api(reqwest::Method::POST, path, Some(body), Duration::from_secs(25)).await
    }

    /// Adopt a healthy already-running daemon, otherwise spawn the
    /// bundled core and wait for its dashboard API (Android
    /// `ensureRunning`).
    pub async fn ensure_running(&self, app_data_dir: &Path) -> Result<(), String> {
        let _guard = self.ensure_lock.lock().await;
        let dir = self.remember_dir(app_data_dir);
        std::fs::create_dir_all(&dir).map_err(|e| format!("Firefox core dir: {e}"))?;

        if Self::read_local_token(&dir).is_some()
            && Self::read_dashboard_addr(&dir).is_some()
            && self.api_get("/api/status").await.is_ok()
        {
            return Ok(());
        }

        // A previous child that is no longer answering is stale or
        // wedged; stop it so the fresh spawn can bind the dashboard
        // instead of exiting with code 3/4.
        let stale = self.child.lock().ok().and_then(|mut g| g.take());
        if let Some(mut stale) = stale {
            let _ = stale.start_kill();
            let _ = stale.wait().await;
        }

        let bin = self.core_binary(app_data_dir).ok_or_else(|| {
            "Firefox core is not bundled with this build (armancore.exe missing next to ArminNg). \
             Firefox accounts cannot be added or connected without it."
                .to_string()
        })?;

        // Seed Mozilla/arman extra root CAs just like Android FirefoxCoreManager.ensureInitialAssets.
        let roots_dst = dir.join("extra-roots.pem");
        if !roots_dst.is_file() {
            let mut roots_sources: Vec<PathBuf> = Vec::new();
            if let Ok(slot) = self.resource_dir.lock() {
                if let Some(d) = slot.as_ref() {
                    roots_sources.push(d.join("arman-extra-roots.pem"));
                    roots_sources.push(d.join("resources").join("arman-extra-roots.pem"));
                    roots_sources.push(d.join("extra-roots.pem"));
                }
            }
            if let Ok(exe) = std::env::current_exe() {
                if let Some(parent) = exe.parent() {
                    roots_sources.push(parent.join("arman-extra-roots.pem"));
                    roots_sources.push(parent.join("resources").join("arman-extra-roots.pem"));
                }
            }
            for src in roots_sources {
                if src.is_file() && std::fs::copy(&src, &roots_dst).is_ok() {
                    break;
                }
            }
        }

        let cfg = dir.join("config.json");
        let write_ports = |dash_addr: &str, proxy_addr: &str| {
            let mut obj = std::fs::read_to_string(&cfg)
                .ok()
                .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
                .filter(|v| v.is_object())
                .unwrap_or_else(|| json!({}));
            if let Some(map) = obj.as_object_mut() {
                let mut dash_obj = map
                    .get("dashboard")
                    .and_then(|v| v.as_object())
                    .cloned()
                    .unwrap_or_default();
                dash_obj.insert("listen".into(), json!(dash_addr));
                map.insert("dashboard".into(), Value::Object(dash_obj));

                let mut proxy_obj = map
                    .get("proxy")
                    .and_then(|v| v.as_object())
                    .cloned()
                    .unwrap_or_default();
                proxy_obj.insert("listen".into(), json!(proxy_addr));
                proxy_obj.insert("idle_sleep".into(), json!("0s"));
                map.insert("proxy".into(), Value::Object(proxy_obj));
            }
            let _ = std::fs::write(&cfg, serde_json::to_string_pretty(&obj).unwrap_or_default());
        };

        let mut last_err = String::new();
        for attempt in 0..2 {
            let dash_port = if attempt == 0 {
                crate::traffic::pick_free_local_port(10820, &[])
            } else {
                crate::traffic::pick_ephemeral_local_port(&[])
            };
            let proxy_port = if attempt == 0 {
                crate::traffic::pick_free_local_port(10810, &[dash_port])
            } else {
                crate::traffic::pick_ephemeral_local_port(&[dash_port])
            };
            let dash_addr = format!("127.0.0.1:{dash_port}");
            let proxy_addr = format!("127.0.0.1:{proxy_port}");
            write_ports(&dash_addr, &proxy_addr);
            if let Ok(mut g) = self.active_dashboard_addr.lock() {
                *g = dash_addr.clone();
            }

            // Stale addr/token from a dead daemon would point at a dead port.
            let _ = std::fs::remove_file(dir.join("local-api.token"));
            let _ = std::fs::remove_file(dir.join("dashboard.addr"));

            let mut cmd = tokio::process::Command::new(&bin);
            cmd.args(core_spawn_args(&dir))
                .current_dir(&dir)
                .stdin(Stdio::piped())
                .stdout(Stdio::null())
                .stderr(Stdio::piped())
                .kill_on_drop(false);
            #[cfg(windows)]
            {
                const CREATE_NO_WINDOW: u32 = 0x0800_0000;
                cmd.creation_flags(CREATE_NO_WINDOW);
            }
            let mut child = cmd
                .spawn()
                .map_err(|e| format!("Could not start Firefox core {}: {e}", bin.display()))?;

            let stderr_tail = Arc::new(Mutex::new(Vec::<String>::new()));
            if let Some(stderr) = child.stderr.take() {
                let slot = stderr_tail.clone();
                tokio::spawn(async move {
                    let mut lines = BufReader::new(stderr).lines();
                    while let Ok(Some(line)) = lines.next_line().await {
                        if !line.trim().is_empty() {
                            if let Ok(mut g) = slot.lock() {
                                g.push(line);
                                if g.len() > 8 {
                                    g.remove(0);
                                }
                            }
                        }
                    }
                });
            }
            if let Ok(mut slot) = self.child.lock() {
                *slot = Some(child);
            }
            (self.on_log)(
                "info",
                &format!("Firefox core started ({}) on {dash_addr}", bin.display()),
            );

            let mut exited_code4 = false;
            for _ in 0..48 {
                let exit_status = self
                    .child
                    .lock()
                    .ok()
                    .and_then(|mut g| g.as_mut().and_then(|c| c.try_wait().ok().flatten()));
                if let Some(status) = exit_status {
                    tokio::time::sleep(Duration::from_millis(120)).await;
                    let tail = stderr_tail.lock().map(|g| g.clone()).unwrap_or_default();
                    let raw_msg = format_core_exit_error(&bin, status.code(), &tail);
                    let message = raw_msg.replace(DASHBOARD_ADDR, &dash_addr);
                    if let Ok(mut slot) = self.child.lock() {
                        *slot = None;
                    }
                    if status.code() == Some(4) && attempt == 0 {
                        (self.on_log)(
                            "warn",
                            &format!("Firefox dashboard port {dash_addr} busy; retrying on a free ephemeral port..."),
                        );
                        exited_code4 = true;
                        last_err = message;
                        break;
                    }
                    // Caller logs the returned error once (no duplicate log lines).
                    return Err(message);
                }
                if Self::read_local_token(&dir).is_some()
                    && Self::read_dashboard_addr(&dir).is_some()
                    && self.api_get("/api/status").await.is_ok()
                {
                    return Ok(());
                }
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
            if !exited_code4 {
                return Err("Firefox core API timeout".to_string());
            }
        }
        Err(if last_err.is_empty() {
            "Firefox core failed to bind a free dashboard port".to_string()
        } else {
            last_err
        })
    }

    pub async fn status(&self) -> Result<Value, String> {
        self.api_get("/api/status").await
    }

    pub async fn accounts(&self) -> Result<Vec<FxAccount>, String> {
        Ok(parse_accounts(&self.api_get("/api/accounts").await?))
    }

    pub async fn locations(&self) -> Result<Vec<FxLocation>, String> {
        Ok(parse_locations(&self.api_get("/api/locations").await?))
    }

    pub async fn ping_locations(&self, codes: &[String]) -> Result<Vec<FxLocation>, String> {
        let body = json!({ "codes": codes, "fresh": true, "stream": false });
        let obj = self
            .api(
                reqwest::Method::POST,
                "/api/locations/ping",
                Some(body),
                Duration::from_secs(95),
            )
            .await?;
        throw_if_api_error(&obj)?;
        Ok(parse_locations(&obj))
    }

    pub async fn set_location(&self, code: &str) -> Result<(), String> {
        throw_if_api_error(&self.api_post("/api/location", json!({ "country": code })).await?)
    }

    pub async fn set_power(&self, on: bool) -> Result<(), String> {
        throw_if_api_error(&self.api_post("/api/power", json!({ "on": on })).await?)
    }

    pub async fn signin_direct(&self, email: &str, password: &str) -> Result<FxSignIn, String> {
        let obj = self
            .api_post("/api/signin", json!({ "email": email.trim(), "password": password }))
            .await?;
        Ok(parse_signin(&obj))
    }

    pub async fn signin_browser(&self, email: &str, session_token: &str) -> Result<FxSignIn, String> {
        if !is_valid_session_token(session_token) {
            return Err(
                "Session token must be the 64-character hex Firefox session token".to_string(),
            );
        }
        let obj = self
            .api_post(
                "/api/signin/browser",
                json!({
                    "email": email.trim(),
                    "session_token": session_token.trim().to_ascii_lowercase(),
                }),
            )
            .await?;
        Ok(parse_signin(&obj))
    }

    pub async fn signin_poll(&self, id: &str) -> Result<FxSignIn, String> {
        Ok(parse_signin(&self.api_get(&format!("/api/signin/{id}")).await?))
    }

    pub async fn signin_answer(&self, id: &str, value: &str) -> Result<FxSignIn, String> {
        let obj = self
            .api_post(&format!("/api/signin/{id}"), json!({ "value": value }))
            .await?;
        Ok(parse_signin(&obj))
    }

    pub async fn signin_cancel(&self, id: &str) {
        let _ = self
            .api(reqwest::Method::DELETE, &format!("/api/signin/{id}"), None, Duration::from_secs(10))
            .await;
    }

    pub async fn activate_account(&self, id: &str) -> Result<(), String> {
        throw_if_api_error(
            &self
                .api_post(&format!("/api/accounts/{}/activate", url_encode_segment(id)), json!({}))
                .await?,
        )
    }

    pub async fn remove_account(&self, id: &str) -> Result<(), String> {
        let obj = self
            .api(
                reqwest::Method::DELETE,
                &format!("/api/accounts/{}", url_encode_segment(id)),
                None,
                Duration::from_secs(25),
            )
            .await?;
        throw_if_api_error(&obj)
    }

    /// Wait until the daemon reports phase `running` with a proxy
    /// listen address (Android `waitForProxyAddress`).
    pub async fn wait_for_proxy(&self, timeout: Duration) -> Option<(String, u16)> {
        let deadline = tokio::time::Instant::now() + timeout;
        while tokio::time::Instant::now() < deadline {
            if let Ok(status) = self.status().await {
                let listen = status
                    .get("proxy")
                    .and_then(|p| p.get("listen"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let phase = status
                    .get("state")
                    .and_then(|s| s.get("phase"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                if phase == "running" && !listen.is_empty() {
                    if let Some(addr) = parse_host_port(listen) {
                        return Some(addr);
                    }
                }
                if phase == "error" || phase == "failed" {
                    return None;
                }
            }
            tokio::time::sleep(Duration::from_millis(400)).await;
        }
        None
    }

    /// Bridge the app's local SOCKS5/HTTP inbounds into the daemon's
    /// SOCKS5 proxy, so system-proxy and per-app settings keep working
    /// exactly like the Xray engine.
    pub async fn start_bridge(
        &self,
        proxy_host: &str,
        proxy_port: u16,
        socks_port: u16,
        http_port: u16,
        allow_lan: bool,
    ) -> Result<(), String> {
        self.stop_bridge();
        tokio::time::sleep(Duration::from_millis(25)).await;
        let bind_ip = if allow_lan { "0.0.0.0" } else { "127.0.0.1" };
        let bind_retry = |port: u16, label: &'static str| async move {
            let mut last = String::new();
            for attempt in 0..8 {
                match TcpListener::bind((bind_ip, port)).await {
                    Ok(l) => return Ok(l),
                    Err(e) => {
                        let retryable = e.kind() == std::io::ErrorKind::AddrInUse;
                        last = format!("Failed binding local {label} port {port}: {e}");
                        if !retryable || attempt == 7 {
                            return Err(last);
                        }
                        tokio::time::sleep(Duration::from_millis(60)).await;
                    }
                }
            }
            Err(last)
        };
        let socks_listener = bind_retry(socks_port, "SOCKS5").await?;
        let http_listener = bind_retry(http_port, "HTTP").await?;

        let (stop_tx, stop_rx) = watch::channel(false);
        if let Ok(mut slot) = self.stop_tx.lock() {
            *slot = Some(stop_tx);
        }
        self.bridge_running.store(true, Ordering::SeqCst);
        (self.on_log)(
            "info",
            &format!(
                "Firefox bridge ready on {bind_ip}:{socks_port} (SOCKS5) & {bind_ip}:{http_port} (HTTP) -> core proxy {proxy_host}:{proxy_port}"
            ),
        );

        let upstream = Arc::new((proxy_host.to_string(), proxy_port));
        let mut handles = Vec::with_capacity(2);
        {
            let mut rx = stop_rx.clone();
            let running = self.bridge_running.clone();
            let up = upstream.clone();
            let counters = self.traffic.clone();
            let log_cb = self.on_log.clone();
            handles.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => { if *rx.borrow() { break; } }
                        accepted = socks_listener.accept() => {
                            match accepted {
                                Ok((stream, _)) => {
                                    let up2 = up.clone();
                                    let c2 = counters.clone();
                                    tokio::spawn(async move {
                                        let _ = handle_socks5_client(stream, &up2, c2).await;
                                    });
                                }
                                Err(e) => {
                                    (log_cb)("warn", &format!("SOCKS5 accept error: {e}"));
                                    break;
                                }
                            }
                        }
                    }
                }
                running.store(false, Ordering::SeqCst);
            }));
        }
        {
            let mut rx = stop_rx;
            let up = upstream;
            let counters = self.traffic.clone();
            let log_cb = self.on_log.clone();
            handles.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => { if *rx.borrow() { break; } }
                        accepted = http_listener.accept() => {
                            match accepted {
                                Ok((stream, _)) => {
                                    let up2 = up.clone();
                                    let c2 = counters.clone();
                                    tokio::spawn(async move {
                                        let _ = handle_http_client(stream, &up2, c2).await;
                                    });
                                }
                                Err(e) => {
                                    (log_cb)("warn", &format!("HTTP accept error: {e}"));
                                    break;
                                }
                            }
                        }
                    }
                }
            }));
        }
        if let Ok(mut hs) = self.bridge_handles.lock() {
            *hs = handles;
        }
        Ok(())
    }

    fn stop_bridge(&self) {
        self.bridge_running.store(false, Ordering::SeqCst);
        if let Ok(mut slot) = self.stop_tx.lock() {
            if let Some(tx) = slot.take() {
                let _ = tx.send(true);
            }
        }
        if let Ok(mut hs) = self.bridge_handles.lock() {
            for h in hs.drain(..) {
                h.abort();
            }
        }
    }

    /// Disconnect: stop the bridge and power the daemon off (the core
    /// process itself stays for the next connect, like Android).
    pub async fn stop(&self) {
        self.stop_bridge();
        let _ = tokio::time::timeout(Duration::from_secs(5), self.set_power(false)).await;
        tokio::time::sleep(Duration::from_millis(35)).await;
    }

    pub fn stop_sync(&self) {
        self.stop_bridge();
    }
}

/// Open a SOCKS5 CONNECT through the daemon's proxy.
async fn open_upstream(
    upstream: &(String, u16),
    target_host: &str,
    target_port: u16,
) -> Result<TcpStream, String> {
    let mut s = tokio::time::timeout(
        Duration::from_secs(10),
        TcpStream::connect((upstream.0.as_str(), upstream.1)),
    )
    .await
    .map_err(|_| "Firefox core proxy timeout".to_string())?
    .map_err(|e| format!("Firefox core proxy unreachable: {e}"))?;
    let _ = s.set_nodelay(true);
    s.write_all(&[0x05, 0x01, 0x00]).await.map_err(|e| e.to_string())?;
    let mut greet = [0u8; 2];
    s.read_exact(&mut greet).await.map_err(|e| e.to_string())?;
    if greet[0] != 0x05 || greet[1] != 0x00 {
        return Err("Firefox core proxy refused SOCKS5 no-auth".into());
    }
    let mut req = vec![0x05, 0x01, 0x00];
    if let Ok(ip) = target_host.parse::<std::net::Ipv4Addr>() {
        req.push(0x01);
        req.extend_from_slice(&ip.octets());
    } else if let Ok(ip) = target_host.parse::<std::net::Ipv6Addr>() {
        req.push(0x04);
        req.extend_from_slice(&ip.octets());
    } else {
        let host = target_host.as_bytes();
        if host.len() > 255 {
            return Err("Target hostname too long".into());
        }
        req.push(0x03);
        req.push(host.len() as u8);
        req.extend_from_slice(host);
    }
    req.extend_from_slice(&target_port.to_be_bytes());
    s.write_all(&req).await.map_err(|e| e.to_string())?;

    let mut head = [0u8; 4];
    s.read_exact(&mut head).await.map_err(|e| e.to_string())?;
    if head[0] != 0x05 || head[1] != 0x00 {
        return Err(format!("Firefox core proxy CONNECT failed (code {})", head[1]));
    }
    match head[3] {
        0x01 => {
            let mut buf = [0u8; 6];
            s.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
        }
        0x03 => {
            let mut len = [0u8; 1];
            s.read_exact(&mut len).await.map_err(|e| e.to_string())?;
            let mut buf = vec![0u8; len[0] as usize + 2];
            s.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
        }
        0x04 => {
            let mut buf = [0u8; 18];
            s.read_exact(&mut buf).await.map_err(|e| e.to_string())?;
        }
        _ => return Err("Firefox core proxy sent bad reply".into()),
    }
    Ok(s)
}

async fn handle_socks5_client(
    mut client: TcpStream,
    upstream: &(String, u16),
    counters: Arc<crate::traffic::TrafficCounters>,
) -> Result<(), String> {
    let _ = client.set_nodelay(true);
    let mut head = [0u8; 2];
    client.read_exact(&mut head).await.map_err(|e| e.to_string())?;
    if head[0] != 0x05 {
        return Err("Not SOCKS5".into());
    }
    let mut methods = vec![0u8; head[1] as usize];
    client.read_exact(&mut methods).await.map_err(|e| e.to_string())?;
    client.write_all(&[0x05, 0x00]).await.map_err(|e| e.to_string())?;

    let mut req = [0u8; 4];
    client.read_exact(&mut req).await.map_err(|e| e.to_string())?;
    if req[0] != 0x05 || req[1] != 0x01 {
        let _ = client.write_all(&[0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0]).await;
        return Err("Only SOCKS5 CONNECT supported".into());
    }
    let target_host = match req[3] {
        0x01 => {
            let mut ip = [0u8; 4];
            client.read_exact(&mut ip).await.map_err(|e| e.to_string())?;
            format!("{}.{}.{}.{}", ip[0], ip[1], ip[2], ip[3])
        }
        0x03 => {
            let mut len = [0u8; 1];
            client.read_exact(&mut len).await.map_err(|e| e.to_string())?;
            let mut domain = vec![0u8; len[0] as usize];
            client.read_exact(&mut domain).await.map_err(|e| e.to_string())?;
            String::from_utf8_lossy(&domain).into_owned()
        }
        0x04 => {
            let mut ip = [0u8; 16];
            client.read_exact(&mut ip).await.map_err(|e| e.to_string())?;
            std::net::Ipv6Addr::from(ip).to_string()
        }
        _ => return Err("Unsupported ATYP".into()),
    };
    let mut port_buf = [0u8; 2];
    client.read_exact(&mut port_buf).await.map_err(|e| e.to_string())?;
    let target_port = u16::from_be_bytes(port_buf);

    let up = match open_upstream(upstream, &target_host, target_port).await {
        Ok(s) => s,
        Err(e) => {
            let _ = client.write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0]).await;
            return Err(e);
        }
    };
    client
        .write_all(&[0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
        .await
        .map_err(|e| e.to_string())?;
    let _ = crate::traffic::streaming_relay(client, up, counters).await;
    Ok(())
}

async fn handle_http_client(
    client: TcpStream,
    upstream: &(String, u16),
    counters: Arc<crate::traffic::TrafficCounters>,
) -> Result<(), String> {
    let _ = client.set_nodelay(true);
    let mut reader = BufReader::new(client);
    let mut first_line = String::new();
    if reader.read_line(&mut first_line).await.map_err(|e| e.to_string())? == 0 {
        return Ok(());
    }
    let parts: Vec<&str> = first_line.split_whitespace().collect();
    if parts.len() < 3 {
        return Err("Malformed HTTP request line".into());
    }
    let (method, target, version) = (parts[0], parts[1], parts[2]);
    let mut headers = Vec::new();
    loop {
        let mut line = String::new();
        let r = reader.read_line(&mut line).await.map_err(|e| e.to_string())?;
        if r == 0 || line == "\r\n" || line == "\n" {
            break;
        }
        headers.push(line);
    }

    if method.eq_ignore_ascii_case("CONNECT") {
        let (host, port) = split_authority(target, 443)?;
        let mut client_stream = reader.into_inner();
        let up = match open_upstream(upstream, &host, port).await {
            Ok(s) => s,
            Err(e) => {
                let _ = client_stream
                    .write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
                    .await;
                return Err(e);
            }
        };
        client_stream
            .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            .await
            .map_err(|e| e.to_string())?;
        let _ = crate::traffic::streaming_relay(client_stream, up, counters).await;
        Ok(())
    } else {
        let parsed = url::Url::parse(target).map_err(|e| format!("Invalid proxy URL: {e}"))?;
        let host = parsed.host_str().ok_or_else(|| "Missing host".to_string())?.to_string();
        let port = parsed.port().unwrap_or(80);
        let mut path_and_q = parsed.path().to_string();
        if let Some(q) = parsed.query() {
            path_and_q.push('?');
            path_and_q.push_str(q);
        }
        let mut up = open_upstream(upstream, &host, port).await?;
        let mut rebuilt = format!("{method} {path_and_q} {version}\r\n");
        for h in headers {
            if !h.to_ascii_lowercase().starts_with("proxy-connection:") {
                rebuilt.push_str(&h);
            }
        }
        rebuilt.push_str("\r\n");
        up.write_all(rebuilt.as_bytes()).await.map_err(|e| e.to_string())?;
        counters.add_up(rebuilt.len() as u64);
        let client_stream = reader.into_inner();
        let _ = crate::traffic::streaming_relay(client_stream, up, counters).await;
        Ok(())
    }
}

fn split_authority(auth: &str, default_port: u16) -> Result<(String, u16), String> {
    let t = auth.trim();
    if t.starts_with('[') {
        let close = t.find(']').ok_or_else(|| "Invalid IPv6 authority".to_string())?;
        let host = t[1..close].to_string();
        let port = t[close + 1..]
            .strip_prefix(':')
            .and_then(|p| p.parse::<u16>().ok())
            .unwrap_or(default_port);
        Ok((host, port))
    } else if let Some((h, p)) = t.rsplit_once(':') {
        Ok((h.to_string(), p.parse::<u16>().unwrap_or(default_port)))
    } else {
        Ok((t.to_string(), default_port))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spawn_args_have_no_positional_argument() {
        // Regression: `-app arminng` made the daemon exit 2 with
        // "unexpected arguments: arminng" on every start.
        let args = core_spawn_args(Path::new("C:/data/firefox_core"));
        assert_eq!(args, vec!["-app", "-data-dir", "C:/data/firefox_core"]);
    }

    #[test]
    fn exit_error_is_actionable_and_redacted() {
        let tail = vec![
            "app-error: 2 unexpected arguments".to_string(),
            format!("token={}", "a".repeat(64)),
        ];
        let msg = format_core_exit_error(Path::new("C:/app/armancore.exe"), Some(2), &tail);
        assert!(msg.contains("code 2"));
        assert!(msg.contains("bad startup arguments"));
        assert!(msg.contains("armancore.exe"));
        assert!(!msg.contains(&"a".repeat(64)));
        let msg3 = format_core_exit_error(Path::new("armancore.exe"), Some(3), &[]);
        assert!(msg3.contains("another Firefox core copy"));
    }

    #[test]
    fn session_token_validation() {
        assert!(is_valid_session_token(&"a".repeat(64)));
        assert!(is_valid_session_token(&"0123456789abcdef".repeat(4)));
        assert!(!is_valid_session_token("short"));
        assert!(!is_valid_session_token(&"g".repeat(64)));
        assert!(!is_valid_session_token(&"a".repeat(63)));
    }

    #[test]
    fn host_port_parsing() {
        assert_eq!(parse_host_port("127.0.0.1:10810"), Some(("127.0.0.1".into(), 10810)));
        assert_eq!(parse_host_port("0.0.0.0:10810"), Some(("127.0.0.1".into(), 10810)));
        assert_eq!(parse_host_port("[::1]:10810"), Some(("::1".into(), 10810)));
        assert_eq!(parse_host_port("nope"), None);
        assert_eq!(parse_host_port("127.0.0.1:0"), None);
    }

    #[test]
    fn accounts_and_locations_parsing() {
        let acc = parse_accounts(&json!({"accounts":[
            {"id":"1","email":"a@b.c","active":true},
            {"account_id":"2","email":"d@e.f","enabled":false},
            {"email":"only@email.x"}
        ]}));
        assert_eq!(acc.len(), 3);
        assert!(acc[0].active);
        assert!(!acc[1].enabled);
        assert_eq!(acc[2].id, "only@email.x");

        let loc = parse_locations(&json!({"locations":[
            {"code":"US","name":"United States","city":"Ashburn","ping_ms":42},
            {"code":"DE","name":"Germany","ping_ms":0}
        ]}));
        assert_eq!(loc.len(), 2);
        assert_eq!(loc[0].ping_ms, Some(42));
        assert_eq!(loc[1].ping_ms, None);
    }

    #[test]
    fn api_error_detection() {
        assert!(throw_if_api_error(&json!({"ok":true})).is_ok());
        assert!(throw_if_api_error(&json!({"error":"nope"})).is_err());
        assert!(throw_if_api_error(&json!({"ok":false})).is_err());
    }
}
