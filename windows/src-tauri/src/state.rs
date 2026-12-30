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
pub struct LogEntry {
    pub ts: u64,
    pub source: String,
    pub level: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    #[serde(default = "default_theme")]
    pub theme: String,
    #[serde(default = "default_accent")]
    pub accent: String,
    #[serde(default = "default_language")]
    pub language: String,
    #[serde(default = "default_vpn_engine")]
    pub vpn_engine: String,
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
    pub scan_concurrency: u16,
    #[serde(default = "default_scan_timeout_ms")]
    pub scan_timeout_ms: u64,
    #[serde(default = "default_scan_test_url")]
    pub scan_test_url: String,
    // --- Android parity settings (wired to real backend effects) ---
    #[serde(default)]
    pub auto_failover: bool,
    #[serde(default = "default_routing_mode")]
    pub routing_mode: String, // global | bypassLan | bypassIran
    #[serde(default = "default_dns_preset")]
    pub dns_preset: String, // cloudflare | google | quad9 | adguard | custom
    #[serde(default)]
    pub custom_doh_url: String,
    #[serde(default)]
    pub bypass_domains: Vec<String>,
    #[serde(default = "default_true")]
    pub block_quic: bool,
    #[serde(default)]
    pub tls_fragment: bool,
    #[serde(default = "default_true")]
    pub enable_local_proxy: bool,
    #[serde(default)]
    pub idle_disconnect_min: u32, // 0 = off, clamp 0..=120
    #[serde(default)]
    pub auto_scan_interval_min: u32, // 0 = off, clamp 0..=60
    #[serde(default = "default_true")]
    pub skip_private_hosts: bool,
    #[serde(default = "default_batch_concurrency")]
    pub batch_concurrency: u16, // clamp 1..=32
    #[serde(default = "default_scan_mode")]
    pub delay_test_mode: String, // warm | cold (synced with scan_mode)
    #[serde(default = "default_scan_method")]
    pub delay_test_type: String, // https | tcp (synced with scan_method)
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
fn default_vpn_engine() -> String {
    "xray".into()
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
fn default_scan_concurrency() -> u16 {
    8
}
fn default_scan_timeout_ms() -> u64 {
    5000
}
fn default_routing_mode() -> String {
    "bypassLan".into()
}
fn default_dns_preset() -> String {
    "cloudflare".into()
}
fn default_batch_concurrency() -> u16 {
    32
}
fn default_scan_test_url() -> String {
    "https://www.gstatic.com/generate_204".into()
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            theme: default_theme(),
            accent: default_accent(),
            language: default_language(),
            vpn_engine: default_vpn_engine(),
            system_proxy: true,
            minimize_to_tray: true,
            autostart: false,
            allow_lan: false,
            bypass_lan: true,
            socks_port: default_socks_port(),
            http_port: default_http_port(),
            dns_server: default_dns_server(),
            scan_method: default_scan_method(),
            scan_mode: default_scan_mode(),
            scan_concurrency: default_scan_concurrency(),
            scan_timeout_ms: default_scan_timeout_ms(),
            scan_test_url: default_scan_test_url(),
            auto_failover: false,
            routing_mode: default_routing_mode(),
            dns_preset: default_dns_preset(),
            custom_doh_url: String::new(),
            bypass_domains: Vec::new(),
            block_quic: true,
            tls_fragment: false,
            enable_local_proxy: true,
            idle_disconnect_min: 0,
            auto_scan_interval_min: 0,
            skip_private_hosts: true,
            batch_concurrency: default_batch_concurrency(),
            delay_test_mode: default_scan_mode(),
            delay_test_type: default_scan_method(),
        }
    }
}

impl AppSettings {
    pub fn sanitize(&mut self) {
        if !matches!(self.theme.as_str(), "obsidian" | "paper" | "system") {
            self.theme = default_theme();
        }
        if !matches!(
            self.accent.as_str(),
            "materialYou" | "blue" | "emerald" | "violet" | "rose" | "amber" | "cyan"
                | "monochrome"
        ) {
            self.accent = default_accent();
        }
        if !matches!(self.language.as_str(), "en" | "fa") {
            self.language = default_language();
        }
        if !matches!(self.vpn_engine.as_str(), "xray" | "firefox") {
            self.vpn_engine = default_vpn_engine();
        }
        if self.socks_port < 1024 || self.socks_port > 65530 {
            self.socks_port = default_socks_port();
        }
        if self.http_port < 1024 || self.http_port > 65530 {
            self.http_port = default_http_port();
        }
        if self.http_port == self.socks_port {
            self.http_port = if self.socks_port < 65530 {
                self.socks_port + 1
            } else {
                self.socks_port - 1
            };
        }
        let dns = self.dns_server.trim().to_string();
        self.dns_server = if dns.is_empty() {
            default_dns_server()
        } else {
            dns
        };
        if !matches!(self.scan_method.as_str(), "https" | "tcp") {
            self.scan_method = default_scan_method();
        }
        if !matches!(self.scan_mode.as_str(), "warm" | "cold") {
            self.scan_mode = default_scan_mode();
        }
        self.scan_concurrency = self.scan_concurrency.clamp(1, 32);
        self.scan_timeout_ms = self.scan_timeout_ms.clamp(1500, 15000);
        if !matches!(self.routing_mode.as_str(), "global" | "bypassLan" | "bypassIran") {
            self.routing_mode = default_routing_mode();
        }
        // Legacy bypass_lan toggle stays in sync with routing mode.
        self.bypass_lan = self.routing_mode != "global";
        if !matches!(
            self.dns_preset.as_str(),
            "cloudflare" | "google" | "quad9" | "adguard" | "custom"
        ) {
            self.dns_preset = default_dns_preset();
        }
        let doh = self.custom_doh_url.trim().to_string();
        self.custom_doh_url =
            if doh.starts_with("https://") && !doh.chars().any(char::is_whitespace) {
                doh
            } else {
                String::new()
            };
        self.bypass_domains = crate::parity::sanitize_bypass_domains(&self.bypass_domains);
        self.idle_disconnect_min = self.idle_disconnect_min.min(120);
        self.auto_scan_interval_min = self.auto_scan_interval_min.min(60);
        self.batch_concurrency = self.batch_concurrency.clamp(1, 32);
        if !matches!(self.delay_test_mode.as_str(), "warm" | "cold") {
            self.delay_test_mode = self.scan_mode.clone();
        }
        if !matches!(self.delay_test_type.as_str(), "https" | "tcp") {
            self.delay_test_type = self.scan_method.clone();
        }
        let url = self.scan_test_url.trim().to_string();
        if url.starts_with("https://") || url.starts_with("http://") {
            self.scan_test_url = url;
        } else {
            self.scan_test_url = default_scan_test_url();
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingsPatch {
    pub theme: Option<String>,
    pub accent: Option<String>,
    pub language: Option<String>,
    pub vpn_engine: Option<String>,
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
    pub scan_concurrency: Option<u16>,
    pub scan_timeout_ms: Option<u64>,
    pub scan_test_url: Option<String>,
    pub auto_failover: Option<bool>,
    pub routing_mode: Option<String>,
    pub dns_preset: Option<String>,
    pub custom_doh_url: Option<String>,
    pub bypass_domains: Option<Vec<String>>,
    pub block_quic: Option<bool>,
    pub tls_fragment: Option<bool>,
    pub enable_local_proxy: Option<bool>,
    pub idle_disconnect_min: Option<u32>,
    pub auto_scan_interval_min: Option<u32>,
    pub skip_private_hosts: Option<bool>,
    pub batch_concurrency: Option<u16>,
    pub delay_test_mode: Option<String>,
    pub delay_test_type: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SourceItem {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub source_type: String,
    #[serde(default)]
    pub badge: Option<String>,
    #[serde(default)]
    pub url: String,
    #[serde(default)]
    pub updated_at: u64,
    #[serde(default)]
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyConfig {
    pub id: String,
    pub source_id: String,
    pub name: String,
    pub protocol: String,
    pub host: String,
    pub port: u16,
    #[serde(default = "default_transport")]
    pub transport: String,
    #[serde(default = "default_security")]
    pub security: String,
    #[serde(default = "default_country_code")]
    pub country_code: String,
    #[serde(default = "default_country_name")]
    pub country_name: String,
    #[serde(default)]
    pub exit_ip: Option<String>,
    #[serde(default)]
    pub ping_ms: Option<u64>,
    #[serde(default)]
    pub verified: bool,
    #[serde(default)]
    pub last_tested_at: Option<u64>,
    #[serde(default)]
    pub raw: String,
    #[serde(default)]
    pub params: Value,
}

fn default_transport() -> String {
    "tcp".into()
}
fn default_security() -> String {
    "none".into()
}
fn default_country_code() -> String {
    "XX".into()
}
fn default_country_name() -> String {
    "Unknown".into()
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct TrafficSample {
    pub download_bps: u64,
    pub upload_bps: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VpnStatus {
    pub state: String,
    #[serde(default = "default_vpn_engine")]
    pub engine: String,
    pub config_id: Option<String>,
    pub active_config_snapshot: Option<ProxyConfig>,
    pub ping_ms: Option<u64>,
    #[serde(default)]
    pub exit_ip: Option<String>,
    #[serde(default)]
    pub country_code: Option<String>,
    #[serde(default)]
    pub country_name: Option<String>,
    pub error: Option<String>,
    pub system_proxy_active: bool,
    pub connected_at: Option<u64>,
    #[serde(default)]
    pub download_bps: u64,
    #[serde(default)]
    pub upload_bps: u64,
    #[serde(default)]
    pub download_bytes: u64,
    #[serde(default)]
    pub upload_bytes: u64,
    #[serde(default)]
    pub traffic_history: Vec<TrafficSample>,
}

impl Default for VpnStatus {
    fn default() -> Self {
        Self {
            state: "disconnected".into(),
            engine: "xray".into(),
            config_id: None,
            active_config_snapshot: None,
            ping_ms: None,
            exit_ip: None,
            country_code: None,
            country_name: None,
            error: None,
            system_proxy_active: false,
            connected_at: None,
            download_bps: 0,
            upload_bps: 0,
            download_bytes: 0,
            upload_bytes: 0,
            traffic_history: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScanState {
    pub running: bool,
    #[serde(default = "default_scan_stage")]
    pub stage: String,
    pub completed: usize,
    pub total: usize,
    pub verified: usize,
    #[serde(default)]
    pub tcp_reachable: usize,
    pub current_id: Option<String>,
    /// completed/total*100 rounded to 1 decimal (0.0 when total is 0).
    /// Integer percent stayed 0% for most of a large HTTPS scan.
    #[serde(default)]
    pub percent: f64,
    /// Configs whose probe has started (started >= completed).
    #[serde(default)]
    pub started: usize,
    /// started - completed: probes currently in flight.
    #[serde(default)]
    pub in_flight: usize,
    /// Fastest verified latency seen in this scan.
    #[serde(default)]
    pub best_ping_ms: Option<u64>,
    /// Distinct verified country codes seen in this scan.
    #[serde(default)]
    pub countries: usize,
    #[serde(default)]
    pub country_codes: Vec<String>,
}

impl ScanState {
    pub fn percent_of(completed: usize, total: usize) -> f64 {
        if total == 0 { return 0.0; }
        ((completed as f64 * 1000.0 / total as f64).round() / 10.0).min(100.0)
    }
    /// Recompute derived fields; call before every emit.
    pub fn refresh(&mut self) {
        self.percent = Self::percent_of(self.completed, self.total);
        self.in_flight = self.started.saturating_sub(self.completed);
        self.countries = self.country_codes.len();
    }
    pub fn record_start(&mut self, id: &str) {
        self.started += 1;
        self.current_id = Some(id.to_string());
        self.refresh();
    }
    pub fn record_result(&mut self, ok: bool, tcp_ok: bool, latency_ms: Option<u64>, country_code: Option<&str>) {
        self.completed += 1;
        if tcp_ok { self.tcp_reachable += 1; }
        if ok {
            self.verified += 1;
            if let Some(ms) = latency_ms {
                self.best_ping_ms = Some(self.best_ping_ms.map_or(ms, |b| b.min(ms)));
            }
            if let Some(cc) = country_code {
                let cc = cc.trim().to_ascii_uppercase();
                if !cc.is_empty() && cc != "XX" && !self.country_codes.contains(&cc) && self.country_codes.len() < 64 {
                    self.country_codes.push(cc);
                    self.country_codes.sort();
                }
            }
        }
        self.refresh();
    }
}

fn default_scan_stage() -> String {
    "idle".into()
}

impl Default for ScanState {
    fn default() -> Self {
        Self {
            running: false,
            stage: "idle".into(),
            completed: 0,
            total: 0,
            verified: 0,
            tcp_reachable: 0,
            current_id: None,
            percent: 0.0,
            started: 0,
            in_flight: 0,
            best_ping_ms: None,
            countries: 0,
            country_codes: Vec::new(),
        }
    }
}

#[cfg(test)]
mod scan_state_tests {
    use super::ScanState;
    #[test]
    fn percent_one_decimal_not_stuck_at_zero() {
        assert_eq!(ScanState::percent_of(0, 0), 0.0);
        assert_eq!(ScanState::percent_of(1, 4000), 0.0);
        assert_eq!(ScanState::percent_of(20, 4000), 0.5);
        assert_eq!(ScanState::percent_of(1, 3), 33.3);
        assert_eq!(ScanState::percent_of(4000, 4000), 100.0);
    }
    #[test]
    fn best_ping_and_countries_dedup() {
        let mut s = ScanState { total: 4, ..Default::default() };
        s.record_start("a"); s.record_start("b");
        assert_eq!(s.in_flight, 2);
        s.record_result(true, true, Some(120), Some("de"));
        s.record_result(true, true, Some(80), Some("DE"));
        s.record_result(false, false, None, Some("fr"));
        s.record_result(true, true, Some(200), Some("XX"));
        assert_eq!(s.best_ping_ms, Some(80));
        assert_eq!(s.countries, 1);
        assert_eq!(s.country_codes, vec!["DE".to_string()]);
        assert_eq!(s.completed, 4);
        assert_eq!(s.percent, 100.0);
        assert_eq!(s.in_flight, 0);
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct XrayDownloadProgress {
    pub stage: String,
    pub percent: u8,
    pub message: String,
    pub tag: Option<String>,
    pub mb_rec: Option<String>,
    pub mb_tot: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FirefoxAccount {
    pub id: String,
    pub label: String,
    pub token: String,
    pub added_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FirefoxAccountPublic {
    pub id: String,
    pub label: String,
    pub token_hint: String,
    pub added_at: u64,
}

impl FirefoxAccountPublic {
    pub fn from_account(acc: &FirefoxAccount) -> Self {
        let chars: Vec<char> = acc.token.chars().collect();
        let hint = if chars.len() <= 8 {
            "••••••••".to_string()
        } else {
            let head: String = chars.iter().take(4).collect();
            let tail: String = chars.iter().skip(chars.len() - 4).collect();
            format!("{head}••••{tail}")
        };
        Self {
            id: acc.id.clone(),
            label: acc.label.clone(),
            token_hint: hint,
            added_at: acc.added_at,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FirefoxServer {
    pub id: String,
    pub host: String,
    pub port: u16,
    pub city: String,
    pub country_code: String,
    pub country_name: String,
    #[serde(default)]
    pub ping_ms: Option<u64>,
    #[serde(default)]
    pub reachable: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FirefoxPersistedState {
    #[serde(default)]
    pub accounts: Vec<FirefoxAccount>,
    #[serde(default)]
    pub active_account_id: Option<String>,
    #[serde(default)]
    pub selected_server_id: Option<String>,
    #[serde(default)]
    pub servers: Vec<FirefoxServer>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FirefoxPublicState {
    pub has_account: bool,
    pub accounts: Vec<FirefoxAccountPublic>,
    pub active_account_id: Option<String>,
    pub selected_server_id: Option<String>,
    pub servers: Vec<FirefoxServer>,
    pub pinging: bool,
    pub core_installed: bool,
    pub core_status: String,
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PersistedState {
    #[serde(default)]
    pub settings: AppSettings,
    #[serde(default)]
    pub sources: Vec<SourceItem>,
    #[serde(default)]
    pub configs: Vec<ProxyConfig>,
    #[serde(default)]
    pub pinned_countries: Vec<String>,
    #[serde(default)]
    pub selected_config_id: Option<String>,
    #[serde(default)]
    pub firefox: FirefoxPersistedState,
    #[serde(default)]
    pub default_sub_seeded: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SpeedTestState {
    pub phase: String, // idle | downloading | uploading | done | error | canceled
    pub download_mbps: Option<f64>,
    pub upload_mbps: Option<f64>,
    pub bytes_transferred: u64,
    pub tested_at_ms: Option<u64>,
    pub error: Option<String>,
}

impl Default for SpeedTestState {
    fn default() -> Self {
        Self {
            phase: "idle".into(),
            download_mbps: None,
            upload_mbps: None,
            bytes_transferred: 0,
            tested_at_ms: None,
            error: None,
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PublicState {
    pub settings: AppSettings,
    pub sources: Vec<SourceItem>,
    pub configs: Vec<ProxyConfig>,
    pub pinned_countries: Vec<String>,
    pub selected_config_id: Option<String>,
    pub vpn_status: VpnStatus,
    pub scan_state: ScanState,
    pub speed_test: SpeedTestState,
    pub firefox: FirefoxPublicState,
    pub has_proxy_backup: bool,
    pub system_dark: bool,
    pub is_maximized: bool,
}

pub fn load_state(path: &Path) -> Result<PersistedState, String> {
    if !path.exists() {
        return Ok(PersistedState::default());
    }
    let raw = fs::read_to_string(path).map_err(|e| format!("Read state failed: {e}"))?;
    let mut parsed: PersistedState =
        serde_json::from_str(&raw).map_err(|e| format!("Parse state failed: {e}"))?;
    parsed.settings.sanitize();
    Ok(parsed)
}

pub fn save_state(path: &Path, state: &PersistedState) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Create state dir failed: {e}"))?;
    }
    let json =
        serde_json::to_string_pretty(state).map_err(|e| format!("Serialize state failed: {e}"))?;
    let tmp = path.with_extension("json.tmp");
    fs::write(&tmp, json).map_err(|e| format!("Write temp state failed: {e}"))?;
    if let Err(e) = fs::rename(&tmp, path) {
        let _ = fs::remove_file(path);
        fs::rename(&tmp, path).map_err(|_| format!("Commit state failed: {e}"))?;
    }
    Ok(())
}