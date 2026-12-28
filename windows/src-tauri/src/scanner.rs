use crate::state::ProxyConfig;
use crate::xray::{self, check_local_port};
use rustls::{ClientConfig, RootCertStore};
use rustls_pki_types::ServerName;
use serde::Serialize;
use serde_json::{json, Value};
use std::fs;
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::process::Command;
use tokio::sync::{watch, Semaphore};
use tokio_rustls::TlsConnector;
use url::Url;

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
pub struct ScanItemResult {
    pub config_id: String,
    pub ok: bool,
    pub latency_ms: Option<u64>,
    pub error: Option<String>,
}

// ============================================================================
// REAL TCP CONNECT PING
// ============================================================================
pub async fn tcp_connect_once(host: &str, port: u16, timeout_ms: u64) -> ProbeResult {
    let started = Instant::now();
    match tokio::time::timeout(
        Duration::from_millis(timeout_ms),
        TcpStream::connect((host, port)),
    )
    .await
    {
        Ok(Ok(_stream)) => ProbeResult {
            ok: true,
            latency_ms: Some(started.elapsed().as_millis().max(1) as u64),
            status_code: None,
            error: None,
        },
        Ok(Err(e)) => ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("TCP error: {e}")),
        },
        Err(_) => ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some("TCP connect timeout".into()),
        },
    }
}

async fn test_tcp_config(cfg: &ProxyConfig, mode: &str, timeout_ms: u64) -> ProbeResult {
    if mode == "warm" {
        let first = tcp_connect_once(&cfg.host, cfg.port, timeout_ms).await;
        if !first.ok {
            return first;
        }
        let second = tcp_connect_once(&cfg.host, cfg.port, timeout_ms).await;
        if second.ok { second } else { first }
    } else {
        tcp_connect_once(&cfg.host, cfg.port, timeout_ms).await
    }
}

// ============================================================================
// RUST SOCKS5 -> TLS (rustls) -> HTTPS GET PROBE (HONEST IN-TUNNEL CHECK)
// ============================================================================
fn build_tls_connector() -> Result<TlsConnector, String> {
    let mut root_store = RootCertStore::empty();
    root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());

    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| format!("TLS protocol config error: {e}"))?
        .with_root_certificates(root_store)
        .with_no_client_auth();

    Ok(TlsConnector::from(Arc::new(config)))
}

async fn probe_through_socks5_inner(
    socks_host: &str,
    socks_port: u16,
    test_url: &str,
    started: Instant,
) -> ProbeResult {
    let parsed = match Url::parse(test_url) {
        Ok(u) => u,
        Err(_) => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some("Invalid test URL".into()),
            }
        }
    };

    let target_host = match parsed.host_str() {
        Some(h) => h.trim_start_matches('[').trim_end_matches(']').to_string(),
        None => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some("Test URL missing host".into()),
            }
        }
    };
    let is_https = parsed.scheme() == "https";
    let target_port = parsed.port().unwrap_or(if is_https { 443 } else { 80 });
    let mut req_path = if parsed.path().is_empty() {
        "/".to_string()
    } else {
        parsed.path().to_string()
    };
    if let Some(q) = parsed.query() {
        req_path.push('?');
        req_path.push_str(q);
    }

    let mut stream = match TcpStream::connect((socks_host, socks_port)).await {
        Ok(s) => s,
        Err(e) => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some(format!("SOCKS5 connect error: {e}")),
            }
        }
    };

    // 1. SOCKS5 greeting (version 5, 1 method: no auth)
    if let Err(e) = stream.write_all(&[0x05, 0x01, 0x00]).await {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("SOCKS5 greeting write error: {e}")),
        };
    }

    let mut greet_resp = [0u8; 2];
    if let Err(e) = stream.read_exact(&mut greet_resp).await {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("SOCKS5 greeting read error: {e}")),
        };
    }
    if greet_resp[0] != 0x05 || greet_resp[1] != 0x00 {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some("SOCKS5 handshake rejected".into()),
        };
    }

    // 2. SOCKS5 CONNECT command with ATYP=0x03 (domain)
    let host_bytes = target_host.as_bytes();
    if host_bytes.len() > 255 {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some("Target hostname too long for SOCKS5".into()),
        };
    }
    let mut req_buf = Vec::with_capacity(4 + 1 + host_bytes.len() + 2);
    req_buf.extend_from_slice(&[0x05, 0x01, 0x00, 0x03, host_bytes.len() as u8]);
    req_buf.extend_from_slice(host_bytes);
    req_buf.extend_from_slice(&target_port.to_be_bytes());

    if let Err(e) = stream.write_all(&req_buf).await {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("SOCKS5 CONNECT write error: {e}")),
        };
    }

    let mut head4 = [0u8; 4];
    if let Err(e) = stream.read_exact(&mut head4).await {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("SOCKS5 CONNECT read error: {e}")),
        };
    }
    if head4[0] != 0x05 || head4[1] != 0x00 {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("SOCKS5 upstream failed (reply 0x{:02x})", head4[1])),
        };
    }

    // Drain remaining bound address + port bytes
    let drain_len = match head4[3] {
        0x01 => 4 + 2,
        0x04 => 16 + 2,
        0x03 => {
            let mut len_b = [0u8; 1];
            if let Err(e) = stream.read_exact(&mut len_b).await {
                return ProbeResult {
                    ok: false,
                    latency_ms: None,
                    status_code: None,
                    error: Some(format!("SOCKS5 domain length read error: {e}")),
                };
            }
            len_b[0] as usize + 2
        }
        _ => {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some("SOCKS5 invalid address type".into()),
            }
        }
    };
    let mut drain = vec![0u8; drain_len];
    if let Err(e) = stream.read_exact(&mut drain).await {
        return ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("SOCKS5 address drain error: {e}")),
        };
    }

    // 3. HTTP/HTTPS request over tunnel
    let http_req = format!(
        "GET {req_path} HTTP/1.1\r\nHost: {target_host}\r\nUser-Agent: ArminNg/2.0.0\r\nConnection: close\r\n\r\n"
    );

    let status_line = if is_https {
        let connector = match build_tls_connector() {
            Ok(c) => c,
            Err(e) => {
                return ProbeResult {
                    ok: false,
                    latency_ms: None,
                    status_code: None,
                    error: Some(e),
                }
            }
        };
        let server_name = match ServerName::try_from(target_host.clone()) {
            Ok(sn) => sn,
            Err(_) => {
                return ProbeResult {
                    ok: false,
                    latency_ms: None,
                    status_code: None,
                    error: Some("Invalid TLS server name".into()),
                }
            }
        };
        let mut tls_stream = match connector.connect(server_name, stream).await {
            Ok(s) => s,
            Err(e) => {
                return ProbeResult {
                    ok: false,
                    latency_ms: None,
                    status_code: None,
                    error: Some(format!("TLS handshake error: {e}")),
                }
            }
        };
        if let Err(e) = tls_stream.write_all(http_req.as_bytes()).await {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some(format!("HTTPS write error: {e}")),
            };
        }
        read_http_status_line(&mut tls_stream).await
    } else {
        if let Err(e) = stream.write_all(http_req.as_bytes()).await {
            return ProbeResult {
                ok: false,
                latency_ms: None,
                status_code: None,
                error: Some(format!("HTTP write error: {e}")),
            };
        }
        read_http_status_line(&mut stream).await
    };

    match status_line {
        Ok(line) => {
            let code = line
                .split_whitespace()
                .nth(1)
                .and_then(|s| s.parse::<u16>().ok())
                .unwrap_or(0);
            let latency_ms = started.elapsed().as_millis().max(1) as u64;
            if (200..400).contains(&code) {
                ProbeResult {
                    ok: true,
                    latency_ms: Some(latency_ms),
                    status_code: Some(code),
                    error: None,
                }
            } else {
                ProbeResult {
                    ok: false,
                    latency_ms: None,
                    status_code: if code > 0 { Some(code) } else { None },
                    error: Some(format!("Unexpected HTTP status: {line}")),
                }
            }
        }
        Err(e) => ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(e),
        },
    }
}

async fn read_http_status_line<S: AsyncReadExt + Unpin>(stream: &mut S) -> Result<String, String> {
    let mut buf = Vec::with_capacity(256);
    let mut tmp = [0u8; 256];
    while buf.len() < 4096 {
        let n = stream
            .read(&mut tmp)
            .await
            .map_err(|e| format!("TLS/HTTP read error: {e}"))?;
        if n == 0 {
            return Err("Tunnel closed before HTTP response".into());
        }
        buf.extend_from_slice(&tmp[..n]);
        if let Some(pos) = buf.windows(2).position(|w| w == b"\r\n") {
            return Ok(String::from_utf8_lossy(&buf[..pos]).into_owned());
        }
    }
    Err("HTTP response header too long".into())
}

pub async fn probe_through_socks5(
    socks_host: &str,
    socks_port: u16,
    test_url: &str,
    timeout_ms: u64,
) -> ProbeResult {
    let started = Instant::now();
    match tokio::time::timeout(
        Duration::from_millis(timeout_ms),
        probe_through_socks5_inner(socks_host, socks_port, test_url, started),
    )
    .await
    {
        Ok(res) => res,
        Err(_) => ProbeResult {
            ok: false,
            latency_ms: None,
            status_code: None,
            error: Some(format!("Tunnel probe timed out after {timeout_ms}ms")),
        },
    }
}

// ============================================================================
// EPHEMERAL MULTI-OUTBOUND XRAY BATCH SCANNER (REAL HTTPS-THROUGH-PROXY TESTS)
// ============================================================================
fn allocate_free_ports(count: usize) -> Result<Vec<u16>, String> {
    let mut listeners = Vec::with_capacity(count);
    let mut ports = Vec::with_capacity(count);
    for _ in 0..count {
        let l = TcpListener::bind(("127.0.0.1", 0))
            .map_err(|e| format!("Failed allocating local port: {e}"))?;
        let port = l
            .local_addr()
            .map_err(|e| format!("Failed reading allocated port: {e}"))?
            .port();
        ports.push(port);
        listeners.push(l);
    }
    drop(listeners);
    Ok(ports)
}

async fn wait_for_port_open(
    port: u16,
    timeout_ms: u64,
    cancel_rx: &watch::Receiver<bool>,
) -> bool {
    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    while Instant::now() < deadline {
        if *cancel_rx.borrow() {
            return false;
        }
        if check_local_port(port).await {
            return true;
        }
        tokio::time::sleep(Duration::from_millis(80)).await;
    }
    false
}

pub struct ScanOptions {
    pub method: String,
    pub mode: String,
    pub concurrency: usize,
    pub timeout_ms: u64,
    pub test_url: String,
    pub xray_bin_path: Option<PathBuf>,
    pub temp_dir: PathBuf,
}

async fn scan_https_batch<F>(
    batch: &[ProxyConfig],
    opts: &ScanOptions,
    xray_bin: &Path,
    cancel_rx: watch::Receiver<bool>,
    on_result: Arc<F>,
) where
    F: Fn(ScanItemResult) + Send + Sync + 'static,
{
    let _ = fs::create_dir_all(&opts.temp_dir);

    let mut runnable: Vec<(ProxyConfig, Value)> = Vec::new();
    for cfg in batch {
        match xray::build_outbound(cfg) {
            Ok(outbound) => runnable.push((cfg.clone(), outbound)),
            Err(err) => {
                on_result(ScanItemResult {
                    config_id: cfg.id.clone(),
                    ok: false,
                    latency_ms: None,
                    error: Some(err),
                });
            }
        }
    }
    if runnable.is_empty() {
        return;
    }

    let ports = match allocate_free_ports(runnable.len()) {
        Ok(p) => p,
        Err(err) => {
            for (cfg, _) in &runnable {
                on_result(ScanItemResult {
                    config_id: cfg.id.clone(),
                    ok: false,
                    latency_ms: None,
                    error: Some(err.clone()),
                });
            }
            return;
        }
    };
    tokio::time::sleep(Duration::from_millis(30)).await;

    let mut inbounds = Vec::with_capacity(runnable.len());
    let mut outbounds = Vec::with_capacity(runnable.len());
    let mut rules = Vec::with_capacity(runnable.len());

    for (idx, (_, outbound)) in runnable.iter_mut().enumerate() {
        let in_tag = format!("in_{idx}");
        let out_tag = format!("out_{idx}");
        if let Some(obj) = outbound.as_object_mut() {
            obj.insert("tag".into(), Value::String(out_tag.clone()));
        }
        inbounds.push(json!({
            "tag": in_tag,
            "listen": "127.0.0.1",
            "port": ports[idx],
            "protocol": "socks",
            "settings": { "udp": false }
        }));
        outbounds.push(outbound.clone());
        rules.push(json!({
            "type": "field",
            "inboundTag": [in_tag],
            "outboundTag": out_tag
        }));
    }

    let config_obj = json!({
        "log": { "loglevel": "none" },
        "inbounds": inbounds,
        "outbounds": outbounds,
        "routing": { "domainStrategy": "AsIs", "rules": rules }
    });

    let cfg_file = opts
        .temp_dir
        .join(format!("scan_{}.json", crate::configs::make_id("tmp")));
    if let Err(e) = fs::write(&cfg_file, config_obj.to_string()) {
        for (cfg, _) in &runnable {
            on_result(ScanItemResult {
                config_id: cfg.id.clone(),
                ok: false,
                latency_ms: None,
                error: Some(format!("Failed writing scan config: {e}")),
            });
        }
        return;
    }

    let mut cmd = Command::new(xray_bin);
    cmd.arg("run")
        .arg("-c")
        .arg(&cfg_file)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped());

    #[cfg(windows)]
    cmd.creation_flags(xray::CREATE_NO_WINDOW);

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            let _ = fs::remove_file(&cfg_file);
            for (cfg, _) in &runnable {
                on_result(ScanItemResult {
                    config_id: cfg.id.clone(),
                    ok: false,
                    latency_ms: None,
                    error: Some(format!("Failed spawning scanner Xray: {e}")),
                });
            }
            return;
        }
    };

    let ready = wait_for_port_open(ports[0], 4000, &cancel_rx).await;
    if !ready || *cancel_rx.borrow() {
        let _ = child.kill().await;
        let _ = child.wait().await;
        let _ = fs::remove_file(&cfg_file);
        let err_msg = if *cancel_rx.borrow() {
            "Scan cancelled".to_string()
        } else {
            "Scanner Xray startup failed".to_string()
        };
        for (cfg, _) in &runnable {
            on_result(ScanItemResult {
                config_id: cfg.id.clone(),
                ok: false,
                latency_ms: None,
                error: Some(err_msg.clone()),
            });
        }
        return;
    }

    let mut handles = Vec::with_capacity(runnable.len());
    for (idx, (cfg, _)) in runnable.into_iter().enumerate() {
        let port = ports[idx];
        let test_url = opts.test_url.clone();
        let timeout_ms = opts.timeout_ms;
        let mode = opts.mode.clone();
        let rx = cancel_rx.clone();
        let cb = on_result.clone();

        handles.push(tokio::spawn(async move {
            if *rx.borrow() {
                cb(ScanItemResult {
                    config_id: cfg.id,
                    ok: false,
                    latency_ms: None,
                    error: Some("Cancelled".into()),
                });
                return;
            }
            let first = probe_through_socks5("127.0.0.1", port, &test_url, timeout_ms).await;
            if !first.ok {
                cb(ScanItemResult {
                    config_id: cfg.id,
                    ok: false,
                    latency_ms: None,
                    error: first.error,
                });
                return;
            }
            if mode == "warm" && !*rx.borrow() {
                let second = probe_through_socks5("127.0.0.1", port, &test_url, timeout_ms).await;
                let best = if second.ok { second } else { first };
                cb(ScanItemResult {
                    config_id: cfg.id,
                    ok: true,
                    latency_ms: best.latency_ms,
                    error: None,
                });
            } else {
                cb(ScanItemResult {
                    config_id: cfg.id,
                    ok: true,
                    latency_ms: first.latency_ms,
                    error: None,
                });
            }
        }));
    }

    for h in handles {
        let _ = h.await;
    }

    let _ = child.kill().await;
    let _ = child.wait().await;
    let _ = fs::remove_file(&cfg_file);
}

// ============================================================================
// PUBLIC SCANNER ENTRY POINT
// ============================================================================
pub async fn scan_configs<F>(
    configs: Vec<ProxyConfig>,
    opts: ScanOptions,
    cancel_rx: watch::Receiver<bool>,
    on_result: F,
) where
    F: Fn(ScanItemResult) + Send + Sync + 'static,
{
    let safe_concurrency = opts.concurrency.clamp(1, 32);
    let cb = Arc::new(on_result);

    if opts.method == "https" {
        if let Some(ref xray_bin) = opts.xray_bin_path {
            for batch in configs.chunks(safe_concurrency) {
                if *cancel_rx.borrow() {
                    break;
                }
                scan_https_batch(batch, &opts, xray_bin, cancel_rx.clone(), cb.clone()).await;
            }
            return;
        }
    }

    // TCP Ping worker pool with bounded concurrency
    let sem = Arc::new(Semaphore::new(safe_concurrency));
    let mut handles = Vec::with_capacity(configs.len());

    for cfg in configs {
        if *cancel_rx.borrow() {
            break;
        }
        let permit = match sem.clone().acquire_owned().await {
            Ok(p) => p,
            Err(_) => break,
        };
        let mode = opts.mode.clone();
        let timeout_ms = opts.timeout_ms;
        let rx = cancel_rx.clone();
        let cb_clone = cb.clone();

        handles.push(tokio::spawn(async move {
            let _permit = permit;
            if *rx.borrow() {
                return;
            }
            let res = test_tcp_config(&cfg, &mode, timeout_ms).await;
            cb_clone(ScanItemResult {
                config_id: cfg.id,
                ok: res.ok,
                latency_ms: res.latency_ms,
                error: res.error,
            });
        }));
    }

    for h in handles {
        let _ = h.await;
    }
}