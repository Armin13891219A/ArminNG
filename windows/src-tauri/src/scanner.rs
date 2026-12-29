use crate::configs::country_name_en;
use crate::state::ProxyConfig;
use crate::xray::build_xray_scan_config;
use serde::Serialize;
use serde_json::Value;
use std::fs;
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::sync::{watch, Semaphore};

#[cfg(windows)]
use std::os::windows::process::CommandExt;

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProbeResult {
    pub ok: bool,
    pub latency_ms: Option<u64>,
    pub status_code: Option<u16>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ScanResult {
    pub config_id: String,
    pub ok: bool,
    pub tcp_ok: bool,
    pub latency_ms: Option<u64>,
    pub status_code: Option<u16>,
    pub exit_ip: Option<String>,
    pub country_code: Option<String>,
    pub country_name: Option<String>,
    pub error: Option<String>,
}

pub struct ScanOptions {
    pub method: String, // "https" | "tcp"
    pub mode: String,   // "warm" | "cold"
    pub concurrency: usize,
    pub timeout_ms: u64,
    pub test_url: String,
    pub xray_bin_path: Option<PathBuf>,
    pub temp_dir: PathBuf,
}

/// Real HTTPS probe routed through a local SOCKS5 proxy using `socks5h://`
/// so DNS resolves remotely inside the tunnel (no local DNS leaks or poisoning).
pub async fn probe_through_socks5(
    socks_host: &str,
    socks_port: u16,
    test_url: &str,
    timeout_ms: u64,
) -> ProbeResult {
    probe_through_socks5_mode(socks_host, socks_port, test_url, timeout_ms, "cold").await
}

pub async fn probe_through_socks5_mode(
    socks_host: &str,
    socks_port: u16,
    test_url: &str,
    timeout_ms: u64,
    mode: &str,
) -> ProbeResult {
    let proxy_url = format!("socks5h://{socks_host}:{socks_port}");
    let proxy = match reqwest::Proxy::all(&proxy_url) {
        Ok(p) => p,
        Err(e) => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some(format!("Invalid SOCKS5 proxy URI: {e}")),
            }
        }
    };

    let client = match reqwest::Client::builder()
        .proxy(proxy)
        .timeout(Duration::from_millis(timeout_ms.max(1500)))
        .connect_timeout(Duration::from_millis(timeout_ms.max(1500)))
        .redirect(reqwest::redirect::Policy::none())
        .user_agent("ArminNg-Probe/2.0.1")
        .build()
    {
        Ok(c) => c,
        Err(e) => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some(format!("HTTP client error: {e}")),
            }
        }
    };

    // First request (establishes TCP + TLS through tunnel)
    let t0 = Instant::now();
    let first = match client.get(test_url).send().await {
        Ok(resp) => {
            let status = resp.status().as_u16();
            let ms = t0.elapsed().as_millis().max(1) as u64;
            if status >= 200 && status < 400 {
                (ms, status)
            } else {
                return ProbeResult {
                    ok: false,
                    latency_ms: None,
                    status_code: Some(status),
                    error: Some(format!("Probe returned HTTP {status}")),
                };
            }
        }
        Err(e) => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some(if e.is_timeout() {
                    "Tunnel probe timed out".into()
                } else {
                    format!("Tunnel probe error: {e}")
                }),
            }
        }
    };

    // Warm mode: measure a second lightweight request over the already-open TLS session
    if mode == "warm" {
        let warm_timeout = Duration::from_millis((timeout_ms / 2).clamp(1200, 3500));
        let t1 = Instant::now();
        if let Ok(Ok(resp)) =
            tokio::time::timeout(warm_timeout, client.head(test_url).send()).await
        {
            let status = resp.status().as_u16();
            if status >= 200 && status < 400 {
                let warm_ms = t1.elapsed().as_millis().max(1) as u64;
                return ProbeResult {
                    ok: true,
                    latency_ms: Some(warm_ms),
                    status_code: Some(status),
                    error: None,
                };
            }
        }
    }

    ProbeResult {
        ok: true,
        latency_ms: Some(first.0),
        status_code: Some(first.1),
        error: None,
    }
}

/// Real in-tunnel GeoIP lookup (mirrors Android `GeoProbe.kt` endpoints).
/// Returns `Some((exit_ip, iso2_country_code, country_name, elapsed_ms))`.
pub async fn probe_geo_through_socks5(
    socks_host: &str,
    socks_port: u16,
    timeout_ms: u64,
) -> Option<(String, String, String, u64)> {
    let proxy = reqwest::Proxy::all(format!("socks5h://{socks_host}:{socks_port}")).ok()?;
    let client = reqwest::Client::builder()
        .proxy(proxy)
        .timeout(Duration::from_millis(timeout_ms.clamp(2000, 8000)))
        .user_agent("ArminNg-GeoProbe/2.0.1")
        .build()
        .ok()?;

    const GEO_URLS: &[&str] = &[
        "https://ipwho.is/",
        "https://ipinfo.io/json",
        "https://freeipapi.com/api/json",
    ];

    for &url in GEO_URLS {
        let t0 = Instant::now();
        let Ok(resp) = client.get(url).header("Accept", "application/json").send().await else {
            continue;
        };
        if !resp.status().is_success() {
            continue;
        }
        let Ok(json) = resp.json::<Value>().await else {
            continue;
        };
        let elapsed = t0.elapsed().as_millis().max(1) as u64;

        // 1. ipwho.is
        if url.contains("ipwho.is") {
            if json.get("success").and_then(|v| v.as_bool()) == Some(true) {
                if let (Some(ip), Some(cc)) = (
                    json.get("ip").and_then(|v| v.as_str()),
                    json.get("country_code").and_then(|v| v.as_str()),
                ) {
                    let cc_up = normalize_iso2(cc);
                    if !cc_up.is_empty() {
                        let name = json
                            .get("country")
                            .and_then(|v| v.as_str())
                            .filter(|s| !s.trim().is_empty())
                            .map(|s| s.trim().to_string())
                            .unwrap_or_else(|| country_name_en(&cc_up).to_string());
                        return Some((ip.trim().to_string(), cc_up, name, elapsed));
                    }
                }
            }
            continue;
        }

        // 2. ipinfo.io
        if url.contains("ipinfo.io") {
            if let (Some(ip), Some(cc)) = (
                json.get("ip").and_then(|v| v.as_str()),
                json.get("country").and_then(|v| v.as_str()),
            ) {
                let cc_up = normalize_iso2(cc);
                if !cc_up.is_empty() {
                    let name = country_name_en(&cc_up).to_string();
                    return Some((ip.trim().to_string(), cc_up, name, elapsed));
                }
            }
            continue;
        }

        // 3. freeipapi.com
        if let (Some(ip), Some(cc)) = (
            json.get("ipAddress").and_then(|v| v.as_str()),
            json.get("countryCode").and_then(|v| v.as_str()),
        ) {
            let cc_up = normalize_iso2(cc);
            if !cc_up.is_empty() {
                let name = json
                    .get("countryName")
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.trim().is_empty())
                    .map(|s| s.trim().to_string())
                    .unwrap_or_else(|| country_name_en(&cc_up).to_string());
                return Some((ip.trim().to_string(), cc_up, name, elapsed));
            }
        }
    }

    None
}

fn normalize_iso2(raw: &str) -> String {
    let up = raw.trim().to_ascii_uppercase();
    if up.len() == 2 && up.chars().all(|c| c.is_ascii_alphabetic()) && up != "UN" && up != "XX" {
        if up == "UK" {
            "GB".to_string()
        } else {
            up
        }
    } else {
        String::new()
    }
}

async fn tcp_connect_ping(host: &str, port: u16, timeout_ms: u64) -> Result<u64, String> {
    let target = format!("{host}:{port}");
    let t0 = Instant::now();
    match tokio::time::timeout(
        Duration::from_millis(timeout_ms.clamp(1000, 10000)),
        TcpStream::connect(&target),
    )
    .await
    {
        Ok(Ok(_stream)) => Ok(t0.elapsed().as_millis().max(1) as u64),
        Ok(Err(e)) => Err(format!("TCP failed: {e}")),
        Err(_) => Err("TCP connect timed out".into()),
    }
}

fn allocate_ephemeral_port() -> Option<u16> {
    let listener = TcpListener::bind("127.0.0.1:0").ok()?;
    listener.local_addr().ok().map(|a| a.port())
}

struct EphemeralXrayGuard {
    child: Option<Child>,
    cfg_path: PathBuf,
}

impl Drop for EphemeralXrayGuard {
    fn drop(&mut self) {
        if let Some(mut ch) = self.child.take() {
            let _ = ch.kill();
            let _ = ch.wait();
        }
        let _ = fs::remove_file(&self.cfg_path);
    }
}

async fn scan_single_via_xray(
    cfg: &ProxyConfig,
    xray_bin: &Path,
    temp_dir: &Path,
    test_url: &str,
    mode: &str,
    timeout_ms: u64,
    cancel_rx: &watch::Receiver<bool>,
) -> ScanResult {
    let is_udp_proto = matches!(
        cfg.protocol.to_ascii_lowercase().as_str(),
        "hysteria2" | "hy2" | "wireguard" | "wg"
    );

    // Fast TCP pre-check for TCP-based protocols so dead nodes skip Xray spawn entirely
    let mut tcp_ok = is_udp_proto;
    if !is_udp_proto {
        let tcp_budget = timeout_ms.min(2800);
        match tcp_connect_ping(&cfg.host, cfg.port, tcp_budget).await {
            Ok(_) => tcp_ok = true,
            Err(e) => {
                return ScanResult {
                    config_id: cfg.id.clone(),
                    ok: false,
                    tcp_ok: false,
                    latency_ms: None,
                    status_code: None,
                    exit_ip: None,
                    country_code: None,
                    country_name: None,
                    error: Some(e),
                };
            }
        }
    }

    if *cancel_rx.borrow() {
        return ScanResult {
            config_id: cfg.id.clone(),
            ok: false,
            tcp_ok,
            latency_ms: None,
            status_code: None,
            exit_ip: None,
            country_code: None,
            country_name: None,
            error: Some("Cancelled".into()),
        };
    }

    let Some(port) = allocate_ephemeral_port() else {
        return ScanResult {
            config_id: cfg.id.clone(),
            ok: false,
            tcp_ok,
            latency_ms: None,
            status_code: None,
            exit_ip: None,
            country_code: None,
            country_name: None,
            error: Some("Could not allocate local port".into()),
        };
    };

    let scan_cfg = match build_xray_scan_config(cfg, port) {
        Ok(v) => v,
        Err(e) => {
            return ScanResult {
                config_id: cfg.id.clone(),
                ok: false,
                tcp_ok,
                latency_ms: None,
                status_code: None,
                exit_ip: None,
                country_code: None,
                country_name: None,
                error: Some(e),
            };
        }
    };

    let _ = fs::create_dir_all(temp_dir);
    let cfg_path = temp_dir.join(format!("scan_{}_{}.json", cfg.id, port));
    if let Err(e) = fs::write(&cfg_path, scan_cfg.to_string()) {
        return ScanResult {
            config_id: cfg.id.clone(),
            ok: false,
            tcp_ok,
            latency_ms: None,
            status_code: None,
            exit_ip: None,
            country_code: None,
            country_name: None,
            error: Some(format!("Failed writing temp scan config: {e}")),
        };
    }

    let mut cmd = Command::new(xray_bin);
    cmd.arg("run")
        .arg("-c")
        .arg(&cfg_path)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());

    #[cfg(windows)]
    cmd.creation_flags(CREATE_NO_WINDOW);

    let child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            let _ = fs::remove_file(&cfg_path);
            return ScanResult {
                config_id: cfg.id.clone(),
                ok: false,
                tcp_ok,
                latency_ms: None,
                status_code: None,
                exit_ip: None,
                country_code: None,
                country_name: None,
                error: Some(format!("Failed launching Xray: {e}")),
            };
        }
    };

    let mut guard = EphemeralXrayGuard {
        child: Some(child),
        cfg_path,
    };

    // Wait for local SOCKS5 inbound to accept connections (up to 2.2s)
    let ready_deadline = Instant::now() + Duration::from_millis(2200);
    let mut ready = false;
    while Instant::now() < ready_deadline {
        if *cancel_rx.borrow() {
            return ScanResult {
                config_id: cfg.id.clone(),
                ok: false,
                tcp_ok,
                latency_ms: None,
                status_code: None,
                exit_ip: None,
                country_code: None,
                country_name: None,
                error: Some("Cancelled".into()),
            };
        }
        if let Some(ref mut ch) = guard.child {
            if let Ok(Some(st)) = ch.try_wait() {
                return ScanResult {
                    config_id: cfg.id.clone(),
                    ok: false,
                    tcp_ok,
                    latency_ms: None,
                    status_code: None,
                    exit_ip: None,
                    country_code: None,
                    country_name: None,
                    error: Some(format!("Xray exited during scan (code {:?})", st.code())),
                };
            }
        }
        if tokio::time::timeout(
            Duration::from_millis(90),
            TcpStream::connect(format!("127.0.0.1:{port}")),
        )
        .await
        .map(|r| r.is_ok())
        .unwrap_or(false)
        {
            ready = true;
            break;
        }
        tokio::time::sleep(Duration::from_millis(45)).await;
    }

    if !ready {
        return ScanResult {
            config_id: cfg.id.clone(),
            ok: false,
            tcp_ok,
            latency_ms: None,
            status_code: None,
            exit_ip: None,
            country_code: None,
            country_name: None,
            error: Some("Xray SOCKS5 inbound did not open in time".into()),
        };
    }

    let probe = probe_through_socks5_mode("127.0.0.1", port, test_url, timeout_ms, mode).await;
    if !probe.ok {
        return ScanResult {
            config_id: cfg.id.clone(),
            ok: false,
            tcp_ok,
            latency_ms: None,
            status_code: probe.status_code,
            exit_ip: None,
            country_code: None,
            country_name: None,
            error: probe.error,
        };
    }

    // Resolve real exit country & IP through the verified tunnel when missing or unknown
    let mut exit_ip = cfg.exit_ip.clone();
    let mut country_code = if cfg.country_code != "XX" {
        Some(cfg.country_code.clone())
    } else {
        None
    };
    let mut country_name = if cfg.country_code != "XX" {
        Some(cfg.country_name.clone())
    } else {
        None
    };

    if !*cancel_rx.borrow() && (country_code.is_none() || exit_ip.is_none()) {
        if let Some((ip, cc, cn, _geo_ms)) =
            probe_geo_through_socks5("127.0.0.1", port, timeout_ms.min(4000)).await
        {
            exit_ip = Some(ip);
            country_code = Some(cc);
            country_name = Some(cn);
        }
    }

    ScanResult {
        config_id: cfg.id.clone(),
        ok: true,
        tcp_ok,
        latency_ms: probe.latency_ms,
        status_code: probe.status_code,
        exit_ip,
        country_code,
        country_name,
        error: None,
    }
}

pub async fn scan_configs<F, G>(
    targets: Vec<ProxyConfig>,
    opts: ScanOptions,
    cancel_rx: watch::Receiver<bool>,
    on_start: G,
    on_result: F,
) where
    F: Fn(ScanResult) + Send + Sync + 'static,
    G: Fn(String) + Send + Sync + 'static,
{
    let concurrency = opts.concurrency.clamp(1, 32);
    let sem = Arc::new(Semaphore::new(concurrency));
    let on_result = Arc::new(on_result);
    let on_start = Arc::new(on_start);
    let opts = Arc::new(opts);

    let mut handles = Vec::with_capacity(targets.len());

    for cfg in targets {
        if *cancel_rx.borrow() {
            break;
        }
        let permit = match sem.clone().acquire_owned().await {
            Ok(p) => p,
            Err(_) => break,
        };
        if *cancel_rx.borrow() {
            drop(permit);
            break;
        }

        on_start(cfg.id.clone());
        let opts_c = opts.clone();
        let cb = on_result.clone();
        let cancel_c = cancel_rx.clone();

        handles.push(tokio::spawn(async move {
            let _permit = permit;
            let res = if opts_c.method == "https" {
                if let Some(ref bin) = opts_c.xray_bin_path {
                    scan_single_via_xray(
                        &cfg,
                        bin,
                        &opts_c.temp_dir,
                        &opts_c.test_url,
                        &opts_c.mode,
                        opts_c.timeout_ms,
                        &cancel_c,
                    )
                    .await
                } else {
                    ScanResult {
                        config_id: cfg.id.clone(),
                        ok: false,
                        tcp_ok: false,
                        latency_ms: None,
                        status_code: None,
                        exit_ip: None,
                        country_code: None,
                        country_name: None,
                        error: Some("Xray-core binary missing".into()),
                    }
                }
            } else {
                match tcp_connect_ping(&cfg.host, cfg.port, opts_c.timeout_ms).await {
                    Ok(ms) => ScanResult {
                        config_id: cfg.id.clone(),
                        ok: true,
                        tcp_ok: true,
                        latency_ms: Some(ms),
                        status_code: None,
                        exit_ip: None,
                        country_code: None,
                        country_name: None,
                        error: None,
                    },
                    Err(e) => ScanResult {
                        config_id: cfg.id.clone(),
                        ok: false,
                        tcp_ok: false,
                        latency_ms: None,
                        status_code: None,
                        exit_ip: None,
                        country_code: None,
                        country_name: None,
                        error: Some(e),
                    },
                }
            };
            cb(res);
        }));
    }

    for h in handles {
        let _ = h.await;
    }
    let _ = fs::remove_dir_all(&opts.temp_dir);
}