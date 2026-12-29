use crate::state::{FirefoxAccount, FirefoxServer};
use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use rustls::pki_types::ServerName;
use rustls::{ClientConfig, RootCertStore};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, Once};
use std::time::{Duration, Instant};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;
use tokio_rustls::TlsConnector;

pub type FirefoxLogCallback = Arc<dyn Fn(&str, &str) + Send + Sync>;

static RUSTLS_INIT: Once = Once::new();

fn ensure_rustls_provider() {
    RUSTLS_INIT.call_once(|| {
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
}

fn build_tls_connector() -> TlsConnector {
    ensure_rustls_provider();
    let mut roots = RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let cfg = ClientConfig::builder()
        .with_root_certificates(roots)
        .with_no_client_auth();
    TlsConnector::from(Arc::new(cfg))
}

/// Default Firefox Private Network / Mozilla HTTPS Relay endpoints (mirrors Android Firefox engine catalog).
pub fn default_servers() -> Vec<FirefoxServer> {
    vec![
        FirefoxServer {
            id: "fx-us-east".into(),
            host: "us.prod.mozaws.net".into(),
            port: 443,
            city: "Ashburn".into(),
            country_code: "US".into(),
            country_name: "United States".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-de-fra".into(),
            host: "de.prod.mozaws.net".into(),
            port: 443,
            city: "Frankfurt".into(),
            country_code: "DE".into(),
            country_name: "Germany".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-nl-ams".into(),
            host: "nl.prod.mozaws.net".into(),
            port: 443,
            city: "Amsterdam".into(),
            country_code: "NL".into(),
            country_name: "Netherlands".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-gb-lon".into(),
            host: "gb.prod.mozaws.net".into(),
            port: 443,
            city: "London".into(),
            country_code: "GB".into(),
            country_name: "United Kingdom".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-fr-par".into(),
            host: "fr.prod.mozaws.net".into(),
            port: 443,
            city: "Paris".into(),
            country_code: "FR".into(),
            country_name: "France".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-se-sto".into(),
            host: "se.prod.mozaws.net".into(),
            port: 443,
            city: "Stockholm".into(),
            country_code: "SE".into(),
            country_name: "Sweden".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-ch-zrh".into(),
            host: "ch.prod.mozaws.net".into(),
            port: 443,
            city: "Zurich".into(),
            country_code: "CH".into(),
            country_name: "Switzerland".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-ca-tor".into(),
            host: "ca.prod.mozaws.net".into(),
            port: 443,
            city: "Toronto".into(),
            country_code: "CA".into(),
            country_name: "Canada".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-sg-sin".into(),
            host: "sg.prod.mozaws.net".into(),
            port: 443,
            city: "Singapore".into(),
            country_code: "SG".into(),
            country_name: "Singapore".into(),
            ping_ms: None,
            reachable: false,
        },
        FirefoxServer {
            id: "fx-jp-tyo".into(),
            host: "jp.prod.mozaws.net".into(),
            port: 443,
            city: "Tokyo".into(),
            country_code: "JP".into(),
            country_name: "Japan".into(),
            ping_ms: None,
            reachable: false,
        },
    ]
}

/// Native Rust HTTPS-CONNECT Relay Engine for ArminNg Windows.
/// Exposes local SOCKS5 + HTTP proxy inbounds on the configured ports and tunnels
/// every stream over TLS to the selected Firefox/Mozilla HTTPS proxy relay with
/// Bearer or Basic proxy authentication. Built directly into the binary — zero external core download needed.
pub struct FirefoxManager {
    on_log: FirefoxLogCallback,
    running: Arc<AtomicBool>,
    stop_tx: Mutex<Option<watch::Sender<bool>>>,
}

impl FirefoxManager {
    pub fn new(on_log: FirefoxLogCallback) -> Self {
        ensure_rustls_provider();
        Self {
            on_log,
            running: Arc::new(AtomicBool::new(false)),
            stop_tx: Mutex::new(None),
        }
    }

    pub fn core_status_label(&self) -> String {
        "Built-in Rust TLS Relay".to_string()
    }

    pub fn is_running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    /// Parse credential string into an HTTP `Proxy-Authorization` header value.
    /// Supports:
    /// - Full header value (`Bearer ...` or `Basic ...`)
    /// - `user:password` -> `Basic base64(user:password)`
    /// - Raw token -> `Bearer <token>`
    fn build_proxy_auth_header(token: &str) -> String {
        let t = token.trim();
        let low = t.to_ascii_lowercase();
        if low.starts_with("bearer ") || low.starts_with("basic ") {
            t.to_string()
        } else if t.contains(':') && !t.contains(' ') {
            format!("Basic {}", B64.encode(t.as_bytes()))
        } else {
            format!("Bearer {t}")
        }
    }

    /// Optional custom relay override: if user pastes `host:port|token` or `https://user:pass@host:port`,
    /// honor their custom host/port cleanly while preserving default server catalog.
    fn resolve_relay_target(server: &FirefoxServer, account: &FirefoxAccount) -> (String, u16, String) {
        let raw = account.token.trim();
        if let Some((hp, tok)) = raw.split_once('|') {
            if let Some((h, p)) = hp.trim().rsplit_once(':') {
                if let Ok(port) = p.parse::<u16>() {
                    if !h.is_empty() && port > 0 && !tok.trim().is_empty() {
                        return (h.trim().to_string(), port, Self::build_proxy_auth_header(tok));
                    }
                }
            }
        }
        if raw.starts_with("https://") || raw.starts_with("http://") {
            if let Ok(u) = url::Url::parse(raw) {
                if let Some(h) = u.host_str() {
                    let port = u.port().unwrap_or(443);
                    let auth = if !u.username().is_empty() {
                        let pw = u.password().unwrap_or("");
                        Self::build_proxy_auth_header(&format!("{}:{pw}", u.username()))
                    } else {
                        String::new()
                    };
                    return (h.to_string(), port, auth);
                }
            }
        }
        (
            server.host.clone(),
            server.port,
            Self::build_proxy_auth_header(raw),
        )
    }

    pub async fn start(
        &self,
        server: &FirefoxServer,
        account: &FirefoxAccount,
        socks_port: u16,
        http_port: u16,
        allow_lan: bool,
    ) -> Result<(), String> {
        self.stop().await;

        let bind_ip = if allow_lan { "0.0.0.0" } else { "127.0.0.1" };
        let socks_listener = TcpListener::bind((bind_ip, socks_port))
            .await
            .map_err(|e| format!("Failed binding Firefox local SOCKS5 port {socks_port}: {e}"))?;
        let http_listener = TcpListener::bind((bind_ip, http_port))
            .await
            .map_err(|e| format!("Failed binding Firefox local HTTP port {http_port}: {e}"))?;

        let (relay_host, relay_port, auth_header) = Self::resolve_relay_target(server, account);
        let tls = build_tls_connector();

        // Fast upfront TLS handshake preflight to relay host so dead relays fail immediately with an honest message
        let preflight_addr = format!("{relay_host}:{relay_port}");
        let tcp = tokio::time::timeout(Duration::from_secs(5), TcpStream::connect(&preflight_addr))
            .await
            .map_err(|_| format!("Timed out connecting to Firefox relay {preflight_addr}"))?
            .map_err(|e| format!("Could not reach Firefox relay {preflight_addr}: {e}"))?;
        let sni = ServerName::try_from(relay_host.clone())
            .map_err(|_| format!("Invalid Firefox relay hostname: {relay_host}"))?;
        let _tls_check = tokio::time::timeout(Duration::from_secs(5), tls.connect(sni, tcp))
            .await
            .map_err(|_| format!("TLS handshake timed out for {relay_host}"))?
            .map_err(|e| format!("TLS handshake failed for {relay_host}: {e}"))?;

        let (stop_tx, stop_rx) = watch::channel(false);
        if let Ok(mut slot) = self.stop_tx.lock() {
            *slot = Some(stop_tx);
        }
        self.running.store(true, Ordering::SeqCst);

        (self.on_log)(
            "info",
            &format!(
                "Firefox local relay ready on {bind_ip}:{socks_port} (SOCKS5) & {bind_ip}:{http_port} (HTTP) -> {relay_host}:{relay_port}"
            ),
        );

        let relay_host = Arc::new(relay_host);
        let auth_header = Arc::new(auth_header);

        // SOCKS5 inbound accept loop
        {
            let mut rx = stop_rx.clone();
            let running = self.running.clone();
            let rh = relay_host.clone();
            let ah = auth_header.clone();
            let tls_c = tls.clone();
            let log_cb = self.on_log.clone();
            tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() { break; }
                        }
                        accepted = socks_listener.accept() => {
                            match accepted {
                                Ok((stream, _)) => {
                                    let rh2 = rh.clone();
                                    let ah2 = ah.clone();
                                    let tls2 = tls_c.clone();
                                    tokio::spawn(async move {
                                        let _ = handle_socks5_client(stream, &rh2, relay_port, &ah2, &tls2).await;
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
            });
        }

        // HTTP CONNECT + HTTP forward proxy inbound accept loop
        {
            let mut rx = stop_rx;
            let rh = relay_host;
            let ah = auth_header;
            let tls_c = tls;
            let log_cb = self.on_log.clone();
            tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() { break; }
                        }
                        accepted = http_listener.accept() => {
                            match accepted {
                                Ok((stream, _)) => {
                                    let rh2 = rh.clone();
                                    let ah2 = ah.clone();
                                    let tls2 = tls_c.clone();
                                    tokio::spawn(async move {
                                        let _ = handle_http_client(stream, &rh2, relay_port, &ah2, &tls2).await;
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
            });
        }

        Ok(())
    }

    pub async fn stop(&self) {
        self.stop_sync();
        tokio::time::sleep(Duration::from_millis(35)).await;
    }

    pub fn stop_sync(&self) {
        self.running.store(false, Ordering::SeqCst);
        if let Ok(mut slot) = self.stop_tx.lock() {
            if let Some(tx) = slot.take() {
                let _ = tx.send(true);
            }
        }
    }

    /// Real TLS handshake RTT probe for each Firefox relay server in parallel.
    pub async fn ping_all_servers(
        &self,
        servers: &[FirefoxServer],
        timeout_ms: u64,
    ) -> Vec<(String, Option<u64>, bool)> {
        let tls = build_tls_connector();
        let mut handles = Vec::with_capacity(servers.len());

        for srv in servers.iter().cloned() {
            let tls_c = tls.clone();
            handles.push(tokio::spawn(async move {
                let addr = format!("{}:{}", srv.host, srv.port);
                let budget = Duration::from_millis(timeout_ms.clamp(1200, 8000));
                let t0 = Instant::now();
                let res = tokio::time::timeout(budget, async {
                    let tcp = TcpStream::connect(&addr).await.ok()?;
                    let sni = ServerName::try_from(srv.host.clone()).ok()?;
                    let _stream = tls_c.connect(sni, tcp).await.ok()?;
                    Some(t0.elapsed().as_millis().max(1) as u64)
                })
                .await;

                match res {
                    Ok(Some(ms)) => (srv.id, Some(ms), true),
                    _ => (srv.id, None, false),
                }
            }));
        }

        let mut out = Vec::with_capacity(handles.len());
        for h in handles {
            if let Ok(item) = h.await {
                out.push(item);
            }
        }
        out
    }
}

async fn open_relay_tunnel(
    relay_host: &str,
    relay_port: u16,
    auth_header: &str,
    tls: &TlsConnector,
    target_host: &str,
    target_port: u16,
) -> Result<tokio_rustls::client::TlsStream<TcpStream>, String> {
    let tcp = tokio::time::timeout(
        Duration::from_secs(8),
        TcpStream::connect((relay_host, relay_port)),
    )
    .await
    .map_err(|_| "Relay TCP timeout".to_string())?
    .map_err(|e| format!("Relay TCP error: {e}"))?;

    let _ = tcp.set_nodelay(true);
    let sni = ServerName::try_from(relay_host.to_string())
        .map_err(|_| "Invalid relay SNI".to_string())?;
    let mut tls_stream = tokio::time::timeout(Duration::from_secs(8), tls.connect(sni, tcp))
        .await
        .map_err(|_| "Relay TLS timeout".to_string())?
        .map_err(|e| format!("Relay TLS error: {e}"))?;

    let authority = if target_host.contains(':') && !target_host.starts_with('[') {
        format!("[{target_host}]:{target_port}")
    } else {
        format!("{target_host}:{target_port}")
    };

    let mut req = format!(
        "CONNECT {authority} HTTP/1.1\r\nHost: {authority}\r\nUser-Agent: Mozilla/5.0\r\nProxy-Connection: keep-alive\r\n"
    );
    if !auth_header.is_empty() {
        req.push_str(&format!("Proxy-Authorization: {auth_header}\r\n"));
    }
    req.push_str("\r\n");

    tls_stream
        .write_all(req.as_bytes())
        .await
        .map_err(|e| format!("Relay write error: {e}"))?;
    tls_stream
        .flush()
        .await
        .map_err(|e| format!("Relay flush error: {e}"))?;

    // Read HTTP status & headers until \r\n\r\n
    let mut header_buf = Vec::with_capacity(512);
    let mut byte = [0u8; 1];
    while header_buf.len() < 8192 {
        let n = tokio::time::timeout(Duration::from_secs(8), tls_stream.read(&mut byte))
            .await
            .map_err(|_| "Relay CONNECT reply timeout".to_string())?
            .map_err(|e| format!("Relay read error: {e}"))?;
        if n == 0 {
            return Err("Relay closed connection before CONNECT reply".into());
        }
        header_buf.push(byte[0]);
        if header_buf.ends_with(b"\r\n\r\n") {
            break;
        }
    }

    let head = String::from_utf8_lossy(&header_buf);
    let status_line = head.lines().next().unwrap_or("");
    let code = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .unwrap_or(0);
    if code != 200 {
        return Err(format!("Relay rejected CONNECT: {status_line}"));
    }

    Ok(tls_stream)
}

async fn handle_socks5_client(
    mut client: TcpStream,
    relay_host: &str,
    relay_port: u16,
    auth_header: &str,
    tls: &TlsConnector,
) -> Result<(), String> {
    let _ = client.set_nodelay(true);

    // 1. Greeting
    let mut head = [0u8; 2];
    client.read_exact(&mut head).await.map_err(|e| e.to_string())?;
    if head[0] != 0x05 {
        return Err("Not SOCKS5".into());
    }
    let nmethods = head[1] as usize;
    let mut methods = vec![0u8; nmethods];
    client.read_exact(&mut methods).await.map_err(|e| e.to_string())?;
    client.write_all(&[0x05, 0x00]).await.map_err(|e| e.to_string())?;

    // 2. Request
    let mut req = [0u8; 4];
    client.read_exact(&mut req).await.map_err(|e| e.to_string())?;
    if req[0] != 0x05 || req[1] != 0x01 {
        let _ = client
            .write_all(&[0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
            .await;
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
            client
                .read_exact(&mut domain)
                .await
                .map_err(|e| e.to_string())?;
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
    client
        .read_exact(&mut port_buf)
        .await
        .map_err(|e| e.to_string())?;
    let target_port = u16::from_be_bytes(port_buf);

    let mut upstream = match open_relay_tunnel(
        relay_host,
        relay_port,
        auth_header,
        tls,
        &target_host,
        target_port,
    )
    .await
    {
        Ok(s) => s,
        Err(e) => {
            let _ = client
                .write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                .await;
            return Err(e);
        }
    };

    client
        .write_all(&[0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
        .await
        .map_err(|e| e.to_string())?;

    let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
    Ok(())
}

async fn handle_http_client(
    client: TcpStream,
    relay_host: &str,
    relay_port: u16,
    auth_header: &str,
    tls: &TlsConnector,
) -> Result<(), String> {
    let _ = client.set_nodelay(true);
    let mut reader = BufReader::new(client);
    let mut first_line = String::new();
    let n = reader
        .read_line(&mut first_line)
        .await
        .map_err(|e| e.to_string())?;
    if n == 0 {
        return Ok(());
    }

    let parts: Vec<&str> = first_line.split_whitespace().collect();
    if parts.len() < 3 {
        return Err("Malformed HTTP request line".into());
    }
    let method = parts[0];
    let target = parts[1];
    let version = parts[2];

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
        let mut upstream =
            match open_relay_tunnel(relay_host, relay_port, auth_header, tls, &host, port).await {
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

        let _ = tokio::io::copy_bidirectional(&mut client_stream, &mut upstream).await;
        Ok(())
    } else {
        // Plain HTTP proxy request (e.g. GET http://example.com/path HTTP/1.1)
        let parsed = url::Url::parse(target).map_err(|e| format!("Invalid proxy URL: {e}"))?;
        let host = parsed
            .host_str()
            .ok_or_else(|| "Missing host".to_string())?
            .to_string();
        let port = parsed.port().unwrap_or(80);
        let mut path_and_q = parsed.path().to_string();
        if let Some(q) = parsed.query() {
            path_and_q.push('?');
            path_and_q.push_str(q);
        }

        let mut upstream =
            open_relay_tunnel(relay_host, relay_port, auth_header, tls, &host, port).await?;

        let mut rebuilt = format!("{method} {path_and_q} {version}\r\n");
        for h in headers {
            if !h.to_ascii_lowercase().starts_with("proxy-connection:") {
                rebuilt.push_str(&h);
            }
        }
        rebuilt.push_str("\r\n");
        upstream
            .write_all(rebuilt.as_bytes())
            .await
            .map_err(|e| e.to_string())?;

        let mut client_stream = reader.into_inner();
        let _ = tokio::io::copy_bidirectional(&mut client_stream, &mut upstream).await;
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
        let port = p.parse::<u16>().unwrap_or(default_port);
        Ok((h.to_string(), port))
    } else {
        Ok((t.to_string(), default_port))
    }
}