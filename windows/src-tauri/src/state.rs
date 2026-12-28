use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::fs;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

pub const MAX_LOG_ENTRIES: usize = 600;

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Settings {
    #[serde(default = "default_theme")]
    pub theme: String,
    #[serde(default = "default_accent")]
    pub accent: String,
    #[serde(default = "default_language")]
    pub language: String,
    #[serde(default = "default_true")]
    pub system_proxy: bool,
    #[serde(default = "default_true")]
    pub minimize_to_tray: bool,
    #[serde(default)]
    pub autostart: bool,
    #[serde(default)]
    pub allow_lan: bool,
    #[serde(default = "default_true")]
    pub bypass_lan: bool,
    #[serde(default = "default_socks_port")]
    pub socks_port: u16,
    #[serde(default = "default_http_port")]
    pub http_port: u16,
    #[serde(default = "default_dns_server")]
    pub dns_server: String,
    #[serde(default = "default_scan_method")]
    pub scan_method: String,
    #[serde(default = "default_scan_mode")]
    pub scan_mode: String,
    #[serde(default = "default_scan_concurrency")]
    pub scan_concurrency: u32,
    #[serde(default = "default_scan_timeout")]
    pub scan_timeout_ms: u64,
    #[serde(default = "default_scan_url")]
    pub scan_test_url: String,
}

fn default_theme() -> String {
    "obsidian".into()
}
fn default_accent() -> String {
    "materialYou".into()
}
fn default_language() -> String {
    "en".into()
}
fn default_true() -> bool {
    true
}
fn default_socks_port() -> u16 {
    10808
}
fn default_http_port() -> u16 {
    10809
}
fn default_dns_server() -> String {
    "1.1.1.1".into()
}
fn default_scan_method() -> String {
    "https".into()
}
fn default_scan_mode() -> String {
    "warm".into()
}
fn default_scan_concurrency() -> u32 {
    8
}
fn default_scan_timeout() -> u64 {
    5000
}
fn default_scan_url() -> String {
    "https://www.gstatic.com/generate_204".into()
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            theme: default_theme(),
            accent: default_accent(),
            language: default_language(),
            system_proxy: true,
            minimize_to_tray: true,
            autostart: false,
            allow_lan: false,
            bypass_lan: true,
            socks_port: 10808,
            http_port: 10809,
            dns_server: default_dns_server(),
            scan_method: default_scan_method(),
            scan_mode: default_scan_mode(),
            scan_concurrency: 8,
            scan_timeout_ms: 5000,
            scan_test_url: default_scan_url(),
        }
    }
}

impl Settings {
    pub fn sanitize(&mut self) {
        if !matches!(self.theme.as_str(), "obsidian" | "paper" | "system") {
            self.theme = default_theme();
        }
        if !matches!(
            self.accent.as_str(),
            "materialYou" | "blue" | "emerald" | "violet" | "rose"
        ) {
            self.accent = default_accent();
        }
        if !matches!(self.language.as_str(), "en" | "fa") {
            self.language = default_language();
        }
        self.socks_port = self.socks_port.clamp(1024, 65530);
        self.http_port = self.http_port.clamp(1024, 65530);
        if self.http_port == self.socks_port {
            self.http_port = if self.socks_port < 65530 {
                self.socks_port + 1
            } else {
                self.socks_port - 1
            };
        }
        self.scan_concurrency = self.scan_concurrency.clamp(1, 32);
        self.scan_timeout_ms = self.scan_timeout_ms.clamp(1500, 15000);
        if !matches!(self.scan_method.as_str(), "https" | "tcp") {
            self.scan_method = default_scan_method();
        }
        if !matches!(self.scan_mode.as_str(), "warm" | "cold") {
            self.scan_mode = default_scan_mode();
        }
        let dns = self.dns_server.trim();
        if dns.is_empty()
            || !dns
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | ':' | '-'))
        {
            self.dns_server = default_dns_server();
        } else {
            self.dns_server = dns.to_string();
        }
        let url = self.scan_test_url.trim();
        if !url.to_ascii_lowercase().starts_with("https://") {
            self.scan_test_url = default_scan_url();
        } else {
            self.scan_test_url = url.to_string();
        }
    }
}

#[derive(Debug, Clone, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SettingsPatch {
    pub theme: Option<String>,
    pub accent: Option<String>,
    pub language: Option<String>,
    pub system_proxy: Option<bool>,
    pub minimize_to_tray: Option<bool>,
    pub autostart: Option<bool>,
    pub allow_lan: Option<bool>,
    pub bypass_lan: Option<bool>,
    pub socks_port: Option<u16>,
    pub http_port: Option<u16>,
    pub dns_server: Option<String>,
    pub scan_method: Option<String>,
    pub scan_mode: Option<String>,
    pub scan_concurrency: Option<u32>,
    pub scan_timeout_ms: Option<u64>,
    pub scan_test_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SourceItem {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub source_type: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub badge: Option<String>,
    pub url: String,
    pub updated_at: u64,
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyConfig {
    pub id: String,
    pub source_id: String,
    pub protocol: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub transport: String,
    pub tls: String,
    pub country_code: String,
    pub country_name: String,
    pub raw: String,
    pub parsed: Value,
    pub ping_ms: Option<u64>,
    pub verified: bool,
    pub last_tested_at: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct PersistedState {
    #[serde(default)]
    pub settings: Settings,
    #[serde(default)]
    pub sources: Vec<SourceItem>,
    #[serde(default)]
    pub configs: Vec<ProxyConfig>,
    #[serde(default)]
    pub pinned_countries: Vec<String>,
    #[serde(default)]
    pub selected_config_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VpnStatus {
    pub state: String,
    pub config_id: Option<String>,
    pub active_config_snapshot: Option<ProxyConfig>,
    pub ping_ms: Option<u64>,
    pub error: Option<String>,
    pub system_proxy_active: bool,
    pub connected_at: Option<u64>,
}

impl Default for VpnStatus {
    fn default() -> Self {
        Self {
            state: "disconnected".into(),
            config_id: None,
            active_config_snapshot: None,
            ping_ms: None,
            error: None,
            system_proxy_active: false,
            connected_at: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ScanState {
    pub running: bool,
    pub completed: usize,
    pub total: usize,
    pub verified: usize,
    pub current_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LogEntry {
    pub ts: u64,
    pub source: String,
    pub level: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PublicState {
    pub settings: Settings,
    pub sources: Vec<SourceItem>,
    pub configs: Vec<ProxyConfig>,
    pub pinned_countries: Vec<String>,
    pub selected_config_id: Option<String>,
    pub vpn_status: VpnStatus,
    pub scan_state: ScanState,
    pub has_proxy_backup: bool,
    pub system_dark: bool,
    pub is_maximized: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct XrayDownloadProgress {
    pub stage: String,
    pub percent: u8,
    pub message: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tag: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mb_rec: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mb_tot: Option<String>,
}

pub fn load_state(path: &Path) -> Result<PersistedState, String> {
    if !path.exists() {
        return Ok(PersistedState::default());
    }
    let raw = fs::read_to_string(path).map_err(|e| format!("Failed to read state.json: {e}"))?;
    let mut parsed: PersistedState =
        serde_json::from_str(&raw).map_err(|e| format!("Failed to parse state.json: {e}"))?;
    parsed.settings.sanitize();
    Ok(parsed)
}

pub fn save_state(path: &Path, state: &PersistedState) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Failed to create app data dir: {e}"))?;
    }
    let tmp = path.with_extension("json.tmp");
    let json = serde_json::to_string_pretty(state)
        .map_err(|e| format!("Failed to serialize state: {e}"))?;
    fs::write(&tmp, json).map_err(|e| format!("Failed to write temporary state: {e}"))?;
    // On Windows fs::rename fails if destination exists on older filesystems; replace safely
    if path.exists() {
        let _ = fs::remove_file(path);
    }
    fs::rename(&tmp, path).map_err(|e| format!("Failed to commit state.json: {e}"))?;
    Ok(())
}