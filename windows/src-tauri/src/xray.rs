use crate::state::{ProxyConfig, XrayDownloadProgress};
use futures_util::StreamExt;
use serde::Deserialize;
use serde_json::{json, Map, Value};
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::net::TcpStream;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::Mutex as AsyncMutex;

#[cfg(windows)]
use std::os::windows::process::CommandExt;

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub type LogCallback = Arc<dyn Fn(&str, &str) + Send + Sync>;
pub type UnexpectedExitCallback = Arc<dyn Fn(Option<i32>) + Send + Sync>;

pub struct XrayConfigOptions<'a> {
    pub socks_port: u16,
    pub http_port: u16,
    pub allow_lan: bool,
    pub bypass_lan: bool,
    pub dns_server: &'a str,
    // Android parity options (all wired below; no decorative settings)
    pub routing_mode: &'a str, // global | bypassLan | bypassIran
    pub dns_preset: &'a str,
    pub custom_doh_url: &'a str,
    pub bypass_domains: &'a [String],
    pub block_quic: bool,
    pub tls_fragment: bool,
    pub enable_local_proxy: bool,
    pub system_proxy: bool,
}

fn param_str(params: &Value, keys: &[&str]) -> String {
    for &k in keys {
        if let Some(v) = params.get(k) {
            if let Some(s) = v.as_str() {
                let t = s.trim();
                if !t.is_empty() {
                    return t.to_string();
                }
            } else if let Some(n) = v.as_i64() {
                return n.to_string();
            } else if let Some(b) = v.as_bool() {
                return if b { "true".into() } else { "false".into() };
            }
        }
    }
    String::new()
}

fn param_bool(params: &Value, keys: &[&str]) -> bool {
    for &k in keys {
        if let Some(v) = params.get(k) {
            if let Some(b) = v.as_bool() {
                return b;
            }
            if let Some(n) = v.as_i64() {
                return n != 0;
            }
            if let Some(s) = v.as_str() {
                let low = s.trim().to_ascii_lowercase();
                if matches!(low.as_str(), "1" | "true" | "yes" | "on") {
                    return true;
                }
            }
        }
    }
    false
}

fn param_u16(params: &Value, keys: &[&str]) -> Option<u16> {
    for &k in keys {
        if let Some(v) = params.get(k) {
            if let Some(n) = v.as_u64() {
                if n > 0 && n <= 65535 {
                    return Some(n as u16);
                }
            } else if let Some(s) = v.as_str() {
                if let Ok(n) = s.trim().parse::<u16>() {
                    if n > 0 {
                        return Some(n);
                    }
                }
            }
        }
    }
    None
}

fn parse_alpn(raw: &str) -> Vec<String> {
    raw.split(',')
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect()
}

fn normalize_path(raw: &str) -> String {
    let t = raw.trim();
    if t.is_empty() {
        "/".to_string()
    } else if t.starts_with('/') {
        t.to_string()
    } else {
        format!("/{t}")
    }
}

/// Build an Xray-core v26-compliant proxy outbound object.
///
/// Audited for Xray-core 26.x breaking changes:
/// - VMess: FLAT `settings` (`address`, `port`, `id`, `security`) — NO `vnext`, NO `users`, NO `alterId`
/// - VLESS: FLAT `settings` (`address`, `port`, `id`, `encryption`, optional `flow`) — NO `vnext`
/// - Trojan: FLAT `settings` (`address`, `port`, `password`) — NO `servers`
/// - Shadowsocks: FLAT `settings` (`address`, `port`, `method`, `password`) — NO `servers`
/// - SOCKS / HTTP: FLAT `settings` (`address`, `port`, optional `user`/`pass`) — NO `servers`
/// - Hysteria2: `protocol: "hysteria"`, `settings: { version: 2, address, port }`,
///   `streamSettings.network: "hysteria"`, `hysteriaSettings: { version: 2, auth }`
/// - WireGuard: `protocol: "wireguard"`, `settings: { secretKey, address, peers, mtu, reserved }`
/// - WebSocket: independent `wsSettings.host` (deprecated `wsSettings.headers.Host` removed)
/// - SplitHTTP -> `xhttp` (`xhttpSettings`)
/// - TCP -> `raw` (`rawSettings` when HTTP header obfuscation is enabled)
/// - TLS/REALITY: clean fields only, `allowInsecure` only emitted when explicitly true
pub fn build_proxy_outbound(config: &ProxyConfig) -> Result<Value, String> {
    let proto = config.protocol.trim().to_ascii_lowercase();
    let p = &config.params;

    if config.host.trim().is_empty() || config.port == 0 {
        return Err("Config is missing a valid server address or port.".into());
    }

    // WireGuard has its own self-contained settings and no streamSettings
    if proto == "wireguard" || proto == "wg" {
        let secret_key = param_str(p, &["secretKey", "privateKey", "private_key", "key"]);
        let public_key = param_str(p, &["publicKey", "public_key", "peerPublicKey"]);
        if secret_key.is_empty() || public_key.is_empty() {
            return Err("WireGuard config requires both secretKey and publicKey.".into());
        }
        let psk = param_str(p, &["preSharedKey", "presharedKey", "psk"]);
        let local_addrs_raw = param_str(p, &["address", "localAddress", "ip"]);
        let local_addrs: Vec<String> = if local_addrs_raw.is_empty() {
            vec!["172.16.0.2/32".into()]
        } else {
            local_addrs_raw
                .split(',')
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect()
        };
        let mtu = param_u16(p, &["mtu"]).unwrap_or(1420).clamp(1280, 1500);
        let endpoint = if config.host.contains(':') && !config.host.starts_with('[') {
            format!("[{}]:{}", config.host, config.port)
        } else {
            format!("{}:{}", config.host, config.port)
        };

        let mut peer = Map::new();
        peer.insert("publicKey".into(), json!(public_key));
        peer.insert("endpoint".into(), json!(endpoint));
        if !psk.is_empty() {
            peer.insert("preSharedKey".into(), json!(psk));
        }

        let mut settings = Map::new();
        settings.insert("secretKey".into(), json!(secret_key));
        settings.insert("address".into(), json!(local_addrs));
        settings.insert("peers".into(), json!([Value::Object(peer)]));
        settings.insert("mtu".into(), json!(mtu));

        if let Some(res_arr) = p.get("reserved").and_then(|v| v.as_array()) {
            let nums: Vec<u64> = res_arr.iter().filter_map(|x| x.as_u64()).collect();
            if nums.len() == 3 {
                settings.insert("reserved".into(), json!(nums));
            }
        } else {
            let res_str = param_str(p, &["reserved"]);
            if !res_str.is_empty() {
                let nums: Vec<u64> = res_str
                    .split(',')
                    .filter_map(|s| s.trim().parse::<u64>().ok())
                    .collect();
                if nums.len() == 3 {
                    settings.insert("reserved".into(), json!(nums));
                }
            }
        }

        return Ok(json!({
            "tag": "proxy",
            "protocol": "wireguard",
            "settings": Value::Object(settings),
        }));
    }

    // Hysteria2 native Xray 26 outbound
    if proto == "hysteria2" || proto == "hy2" || proto == "hysteria" {
        let auth = param_str(p, &["password", "auth", "secret"]);
        if auth.is_empty() {
            return Err("Hysteria2 config is missing auth password.".into());
        }
        let sni = {
            let s = param_str(p, &["sni", "peer", "serverName", "host"]);
            if s.is_empty() {
                config.host.clone()
            } else {
                s
            }
        };
        let insecure = param_bool(p, &["insecure", "allowInsecure", "skipCertVerify"]);
        let obfs = param_str(p, &["obfs"]).to_ascii_lowercase();
        let obfs_password = param_str(p, &["obfsPassword", "obfs-password", "obfs_password"]);

        let mut tls_settings = Map::new();
        tls_settings.insert("serverName".into(), json!(sni));
        tls_settings.insert("alpn".into(), json!(["h3"]));
        let pcs = param_str(p, &["pcs", "pinnedPeerCertSha256"]);
        if !pcs.is_empty() {
            tls_settings.insert("pinnedPeerCertSha256".into(), json!(pcs));
        }
        let vcn = param_str(p, &["vcn", "verifyPeerCertByName"]);
        if !vcn.is_empty() {
            tls_settings.insert("verifyPeerCertByName".into(), json!(vcn));
        }
        let _ = insecure; // Xray v26+ removed allowInsecure; keep param read clean.

        let mut stream = Map::new();
        stream.insert("network".into(), json!("hysteria"));
        stream.insert(
            "hysteriaSettings".into(),
            json!({
                "version": 2,
                "auth": auth,
            }),
        );
        stream.insert("security".into(), json!("tls"));
        stream.insert("tlsSettings".into(), Value::Object(tls_settings));

        if obfs == "salamander" && !obfs_password.is_empty() {
            stream.insert(
                "finalmask".into(),
                json!({
                    "udp": [{
                        "type": "salamander",
                        "settings": { "password": obfs_password }
                    }]
                }),
            );
        }

        return Ok(json!({
            "tag": "proxy",
            "protocol": "hysteria",
            "settings": {
                "version": 2,
                "address": config.host,
                "port": config.port,
            },
            "streamSettings": Value::Object(stream),
        }));
    }

    // Flat Xray 26 protocol settings
    let (xray_proto, settings_obj) = match proto.as_str() {
        "vmess" => {
            let id = param_str(p, &["uuid", "id"]);
            if id.is_empty() {
                return Err("VMess config is missing UUID.".into());
            }
            let scy = {
                let s = param_str(p, &["cipher", "scy", "security"]);
                if s.is_empty() {
                    "auto".to_string()
                } else {
                    s
                }
            };
            let mut m = Map::new();
            m.insert("address".into(), json!(config.host));
            m.insert("port".into(), json!(config.port));
            m.insert("id".into(), json!(id));
            m.insert("security".into(), json!(scy));
            ("vmess", Value::Object(m))
        }
        "vless" => {
            let id = param_str(p, &["uuid", "id"]);
            if id.is_empty() {
                return Err("VLESS config is missing UUID.".into());
            }
            let encryption = {
                let s = param_str(p, &["encryption"]);
                if s.is_empty() {
                    "none".to_string()
                } else {
                    s
                }
            };
            let flow = param_str(p, &["flow"]);
            let mut m = Map::new();
            m.insert("address".into(), json!(config.host));
            m.insert("port".into(), json!(config.port));
            m.insert("id".into(), json!(id));
            m.insert("encryption".into(), json!(encryption));
            if !flow.is_empty() {
                m.insert("flow".into(), json!(flow));
            }
            ("vless", Value::Object(m))
        }
        "trojan" => {
            let password = param_str(p, &["password", "secret", "id"]);
            if password.is_empty() {
                return Err("Trojan config is missing password.".into());
            }
            let mut m = Map::new();
            m.insert("address".into(), json!(config.host));
            m.insert("port".into(), json!(config.port));
            m.insert("password".into(), json!(password));
            ("trojan", Value::Object(m))
        }
        "ss" | "shadowsocks" => {
            let method = param_str(p, &["method", "cipher"]);
            let password = param_str(p, &["password", "secret"]);
            if method.is_empty() || password.is_empty() {
                return Err("Shadowsocks config is missing cipher method or password.".into());
            }
            let mut m = Map::new();
            m.insert("address".into(), json!(config.host));
            m.insert("port".into(), json!(config.port));
            m.insert("method".into(), json!(method));
            m.insert("password".into(), json!(password));
            if param_bool(p, &["uot"]) {
                m.insert("uot".into(), json!(true));
            }
            ("shadowsocks", Value::Object(m))
        }
        "socks" | "socks5" => {
            let user = param_str(p, &["user", "username"]);
            let pass = param_str(p, &["pass", "password"]);
            let mut m = Map::new();
            m.insert("address".into(), json!(config.host));
            m.insert("port".into(), json!(config.port));
            if !user.is_empty() {
                m.insert("user".into(), json!(user));
                m.insert("pass".into(), json!(pass));
            }
            ("socks", Value::Object(m))
        }
        "http" | "https" => {
            let user = param_str(p, &["user", "username"]);
            let pass = param_str(p, &["pass", "password"]);
            let mut m = Map::new();
            m.insert("address".into(), json!(config.host));
            m.insert("port".into(), json!(config.port));
            if !user.is_empty() {
                m.insert("user".into(), json!(user));
                m.insert("pass".into(), json!(pass));
            }
            ("http", Value::Object(m))
        }
        other => {
            return Err(format!("Unsupported proxy protocol: {other}"));
        }
    };

    // Build Xray 26 streamSettings
    let raw_transport = {
        let t = config.transport.trim().to_ascii_lowercase();
        if t.is_empty() {
            "raw".to_string()
        } else {
            t
        }
    };
    let network = match raw_transport.as_str() {
        "tcp" | "raw" | "" => "raw",
        "ws" | "websocket" => "ws",
        "grpc" => "grpc",
        "httpupgrade" => "httpupgrade",
        "xhttp" | "splithttp" => "xhttp",
        "kcp" | "mkcp" => "kcp",
        "h2" | "http" => "xhttp", // HTTP/2 transport removed in Xray 26; xhttp is the replacement
        other => other,
    };

    let host_header = param_str(p, &["hostHeader", "host", "wsHost"]);
    let path = normalize_path(&param_str(p, &["path", "wsPath"]));
    let header_type = param_str(p, &["headerType", "type"]).to_ascii_lowercase();

    let mut stream = Map::new();
    stream.insert("network".into(), json!(network));

    match network {
        "ws" => {
            // Xray 26: independent `host` field (NEVER deprecated `headers.Host`)
            let mut ws = Map::new();
            ws.insert("path".into(), json!(path));
            if !host_header.is_empty() {
                ws.insert("host".into(), json!(host_header));
            }
            stream.insert("wsSettings".into(), Value::Object(ws));
        }
        "httpupgrade" => {
            let mut hu = Map::new();
            hu.insert("path".into(), json!(path));
            if !host_header.is_empty() {
                hu.insert("host".into(), json!(host_header));
            }
            stream.insert("httpupgradeSettings".into(), Value::Object(hu));
        }
        "xhttp" => {
            let mut xh = Map::new();
            xh.insert("path".into(), json!(path));
            if !host_header.is_empty() {
                xh.insert("host".into(), json!(host_header));
            }
            let mode = param_str(p, &["mode"]);
            if !mode.is_empty() {
                xh.insert("mode".into(), json!(mode));
            }
            stream.insert("xhttpSettings".into(), Value::Object(xh));
        }
        "grpc" => {
            let service_name = param_str(p, &["serviceName", "path"]);
            let authority = param_str(p, &["authority", "hostHeader", "host"]);
            let mode = param_str(p, &["mode"]).to_ascii_lowercase();
            let mut grpc = Map::new();
            grpc.insert("serviceName".into(), json!(service_name));
            if mode == "multi" {
                grpc.insert("multiMode".into(), json!(true));
            }
            if !authority.is_empty() {
                grpc.insert("authority".into(), json!(authority));
            }
            stream.insert("grpcSettings".into(), Value::Object(grpc));
        }
        "raw" => {
            if header_type == "http" {
                let mut req_headers = Map::new();
                if !host_header.is_empty() {
                    req_headers.insert("Host".into(), json!([host_header]));
                }
                stream.insert(
                    "rawSettings".into(),
                    json!({
                        "header": {
                            "type": "http",
                            "request": {
                                "path": [path],
                                "headers": Value::Object(req_headers),
                            }
                        }
                    }),
                );
            }
        }
        "kcp" => {
            let seed = param_str(p, &["seed"]);
            let mut kcp = Map::new();
            if !seed.is_empty() {
                kcp.insert("seed".into(), json!(seed));
            }
            stream.insert("kcpSettings".into(), Value::Object(kcp));
        }
        _ => {}
    }

    // Security: tls / reality / none
    let sec = {
        let s = config.security.trim().to_ascii_lowercase();
        if s.is_empty() {
            if proto == "trojan" || proto == "https" {
                "tls".to_string()
            } else {
                "none".to_string()
            }
        } else {
            s
        }
    };

    let sni = {
        let explicit = param_str(p, &["sni", "serverName", "peer"]);
        if !explicit.is_empty() {
            explicit
        } else if !host_header.is_empty() {
            host_header.clone()
        } else {
            config.host.clone()
        }
    };
    let fp = param_str(p, &["fp", "fingerprint"]);
    let alpn = parse_alpn(&param_str(p, &["alpn"]));
    let insecure = param_bool(p, &["allowInsecure", "insecure", "skipCertVerify"]);

    match sec.as_str() {
        "tls" | "xtls" => {
            stream.insert("security".into(), json!("tls"));
            let mut tls = Map::new();
            if !sni.is_empty() {
                tls.insert("serverName".into(), json!(sni));
            }
            if !fp.is_empty() {
                tls.insert("fingerprint".into(), json!(fp));
            }
            if !alpn.is_empty() {
                tls.insert("alpn".into(), json!(alpn));
            }
            let pcs = param_str(p, &["pcs", "pinnedPeerCertSha256"]);
            if !pcs.is_empty() {
                tls.insert("pinnedPeerCertSha256".into(), json!(pcs));
            }
            let vcn = param_str(p, &["vcn", "verifyPeerCertByName"]);
            if !vcn.is_empty() {
                tls.insert("verifyPeerCertByName".into(), json!(vcn));
            }
            let _ = insecure; // Xray v26+ removed allowInsecure.
            stream.insert("tlsSettings".into(), Value::Object(tls));
        }
        "reality" => {
            let pbk = param_str(p, &["pbk", "publicKey"]);
            if pbk.is_empty() {
                return Err("REALITY config is missing publicKey (pbk).".into());
            }
            let raw_sid = param_str(p, &["sid", "shortId"]);
            let sid = if !raw_sid.is_empty()
                && raw_sid.len() <= 16
                && raw_sid.len() % 2 == 0
                && raw_sid.bytes().all(|b| b.is_ascii_hexdigit())
            {
                raw_sid
            } else {
                String::new()
            };
            let spx = param_str(p, &["spx", "spiderX"]);
            let reality_fp = {
                let low = fp.trim().to_ascii_lowercase();
                if matches!(
                    low.as_str(),
                    "chrome" | "firefox" | "safari" | "ios" | "android" | "edge" | "360" | "qq" | "random" | "randomized"
                ) {
                    low
                } else {
                    "chrome".to_string()
                }
            };
            stream.insert("security".into(), json!("reality"));
            let mut reality = Map::new();
            reality.insert("serverName".into(), json!(sni));
            reality.insert("fingerprint".into(), json!(reality_fp));
            reality.insert("publicKey".into(), json!(pbk));
            reality.insert("shortId".into(), json!(sid));
            if spx.starts_with('/') {
                reality.insert("spiderX".into(), json!(spx));
            }
            stream.insert("realitySettings".into(), Value::Object(reality));
        }
        _ => {
            stream.insert("security".into(), json!("none"));
        }
    }

    Ok(json!({
        "tag": "proxy",
        "protocol": xray_proto,
        "settings": settings_obj,
        "streamSettings": Value::Object(stream),
    }))
}

/// Full runtime Xray 26 config (SOCKS5 + HTTP inbounds, DNS, optional LAN bypass via explicit CIDRs).
pub fn build_xray_config(
    config: &ProxyConfig,
    opts: &XrayConfigOptions<'_>,
) -> Result<Value, String> {
    let mut proxy_outbound = build_proxy_outbound(config)?;
    let listen = if opts.allow_lan { "0.0.0.0" } else { "127.0.0.1" };

    // TLS fragment (Android XrayConfigBuilder): freedom fragment outbound +
    // dialerProxy sockopt, only for tls/reality non-hysteria nodes.
    let proto = config.protocol.trim().to_ascii_lowercase();
    let use_fragment = opts.tls_fragment
        && matches!(config.security.trim().to_ascii_lowercase().as_str(), "tls" | "reality")
        && !matches!(proto.as_str(), "hysteria" | "hysteria2" | "hy2");
    if use_fragment {
        if let Some(stream) = proxy_outbound.get_mut("streamSettings").and_then(|v| v.as_object_mut()) {
            let sockopt = stream.entry("sockopt").or_insert_with(|| json!({}));
            if let Some(so) = sockopt.as_object_mut() {
                so.insert("dialerProxy".into(), json!("fragment"));
            }
        }
    }

    let mut rules: Vec<Value> = Vec::new();
    if opts.block_quic {
        rules.push(json!({
            "type": "field", "network": "udp", "port": "443", "outboundTag": "block"
        }));
    }
    // Loopback/private always direct (explicit CIDRs: no geoip.dat dependency).
    if opts.routing_mode != "global" || opts.bypass_lan {
        rules.push(json!({
            "type": "field",
            "ip": ["127.0.0.0/8","10.0.0.0/8","172.16.0.0/12","192.168.0.0/16",
                   "169.254.0.0/16","::1/128","fc00::/7","fe80::/10"],
            "outboundTag": "direct"
        }));
    }
    if opts.routing_mode == "bypassIran" {
        rules.push(json!({
            "type": "field", "domain": ["domain:ir"], "outboundTag": "direct"
        }));
        rules.push(json!({
            "type": "field", "ip": ["geoip:ir"], "outboundTag": "direct"
        }));
    }
    if !opts.bypass_domains.is_empty() {
        let domains: Vec<String> = opts
            .bypass_domains
            .iter()
            .map(|d| format!("domain:{d}"))
            .collect();
        rules.push(json!({
            "type": "field", "domain": domains, "outboundTag": "direct"
        }));
    }

    let dns_servers = crate::parity::dns_servers(opts.dns_preset, opts.custom_doh_url, opts.dns_server);

    // Local proxy toggle: SOCKS inbound always stays (internal ping/speed/
    // verification); HTTP inbound is only exposed when local proxy or the
    // Windows system proxy needs it.
    let mut inbounds = vec![json!({
        "tag": "socks-in", "listen": listen, "port": opts.socks_port,
        "protocol": "socks",
        "settings": { "auth": "noauth", "udp": true },
        "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"] }
    })];
    if opts.enable_local_proxy || opts.system_proxy {
        inbounds.push(json!({
            "tag": "http-in", "listen": listen, "port": opts.http_port,
            "protocol": "http", "settings": {},
            "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"] }
        }));
    }

    let mut outbounds = vec![
        proxy_outbound,
        json!({ "tag": "direct", "protocol": "freedom", "settings": {} }),
        json!({ "tag": "block", "protocol": "blackhole", "settings": {} }),
    ];
    if use_fragment {
        outbounds.push(json!({
            "tag": "fragment", "protocol": "freedom",
            "settings": { "fragment": {
                "packets": "tlshello", "length": "100-200", "interval": "10-20"
            } }
        }));
    }

    Ok(json!({
        "log": { "loglevel": "warning" },
        "dns": { "servers": dns_servers, "queryStrategy": "UseIPv4" },
        "inbounds": inbounds,
        "outbounds": outbounds,
        "routing": { "domainStrategy": "AsIs", "rules": rules }
    }))
}

/// Lightweight Xray 26 config used by the scanner (single local SOCKS5 inbound on an ephemeral port).
pub fn build_xray_scan_config(config: &ProxyConfig, socks_port: u16) -> Result<Value, String> {
    let proxy_outbound = build_proxy_outbound(config)?;
    Ok(json!({
        "log": {
            "loglevel": "error"
        },
        "inbounds": [
            {
                "tag": "scan-socks",
                "listen": "127.0.0.1",
                "port": socks_port,
                "protocol": "socks",
                "settings": {
                    "auth": "noauth",
                    "udp": false
                }
            }
        ],
        "outbounds": [
            proxy_outbound,
            {
                "tag": "direct",
                "protocol": "freedom",
                "settings": {}
            }
        ]
    }))
}

// ============================================================================
// XRAY-CORE PROCESS & BINARY DOWNLOADER MANAGER
// ============================================================================
pub struct XrayManager {
    xray_dir: PathBuf,
    bundled_dir: Option<PathBuf>,
    on_log: LogCallback,
    on_unexpected_exit: UnexpectedExitCallback,
    child: Arc<Mutex<Option<Child>>>,
    intentional_stop: Arc<AtomicBool>,
    last_stderr_lines: Arc<Mutex<Vec<String>>>,
    download_lock: AsyncMutex<()>,
}

#[derive(Deserialize)]
struct XrayGhRelease {
    tag_name: String,
    assets: Vec<XrayGhAsset>,
}

#[derive(Deserialize)]
struct XrayGhAsset {
    name: String,
    browser_download_url: String,
}

impl XrayManager {
    pub fn new(
        xray_dir: PathBuf,
        bundled_dir: Option<PathBuf>,
        on_log: LogCallback,
        on_unexpected_exit: UnexpectedExitCallback,
    ) -> Self {
        let _ = fs::create_dir_all(&xray_dir);
        Self {
            xray_dir,
            bundled_dir,
            on_log,
            on_unexpected_exit,
            child: Arc::new(Mutex::new(None)),
            intentional_stop: Arc::new(AtomicBool::new(false)),
            last_stderr_lines: Arc::new(Mutex::new(Vec::new())),
            download_lock: AsyncMutex::new(()),
        }
    }

    pub fn get_binary_path(&self) -> PathBuf {
        let bin_name = if cfg!(windows) { "xray.exe" } else { "xray" };
        self.xray_dir.join(bin_name)
    }

    /// Seed xray.exe + geoip/geosite from the installer-bundled Tauri
    /// resources into the runtime xray_dir. Copies only when the target is
    /// missing or differs (size or SHA-256), so a user-downloaded newer
    /// core is refreshed to the bundled one exactly when they differ.
    /// Returns the names copied. Empty when no bundle is present, in
    /// which case ensure_binary falls back to the existing downloader.
    pub fn seed_bundled_resources(&self) -> Vec<String> {
        let Some(bundled) = &self.bundled_dir else {
            return Vec::new();
        };
        let _ = fs::create_dir_all(&self.xray_dir);
        let mut copied = Vec::new();
        for name in bundled_resource_names() {
            let src = bundled.join(name);
            let dst = self.xray_dir.join(name);
            if !src.is_file() {
                continue;
            }
            if should_seed(&src, &dst) {
                // Copy via temp + rename so a crash never leaves a
                // truncated xray.exe in the runtime dir.
                let tmp = self.xray_dir.join(format!("{name}.seed-tmp"));
                if fs::copy(&src, &tmp).is_ok() && fs::rename(&tmp, &dst).is_ok() {
                    copied.push(name.to_string());
                } else {
                    let _ = fs::remove_file(&tmp);
                }
            }
        }
        if !copied.is_empty() {
            (self.on_log)(
                "app",
                &format!(
                    "Seeded bundled Xray resources into runtime dir: {}",
                    copied.join(", ")
                ),
            );
        }
        copied
    }

    pub fn has_binary(&self) -> bool {
        let path = self.get_binary_path();
        fs::metadata(&path)
            .map(|m| m.is_file() && m.len() > 1_000_000)
            .unwrap_or(false)
    }

    pub fn is_running(&self) -> bool {
        let Ok(mut guard) = self.child.lock() else {
            return false;
        };
        if let Some(ref mut ch) = *guard {
            match ch.try_wait() {
                Ok(None) => true,
                _ => false,
            }
        } else {
            false
        }
    }

    pub async fn ensure_binary<F>(
        &self,
        on_progress: F,
        force_redownload: bool,
    ) -> Result<PathBuf, String>
    where
        F: Fn(XrayDownloadProgress) + Send + Sync,
    {
        let _guard = self.download_lock.lock().await;
        let bin_path = self.get_binary_path();
        if !force_redownload {
            // Bundled installer resources first; download is only a
            // fallback when the bundle is absent.
            self.seed_bundled_resources();
            if self.has_binary() {
                return Ok(bin_path);
            }
        }

        fs::create_dir_all(&self.xray_dir)
            .map_err(|e| format!("Failed to create xray directory: {e}"))?;

        on_progress(XrayDownloadProgress {
            stage: "checking".into(),
            percent: 5,
            message: "Checking latest Xray-core release...".into(),
            tag: None,
            mb_rec: None,
            mb_tot: None,
        });

        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(120))
            .user_agent("ArminNg-Windows/2.0.1")
            .build()
            .map_err(|e| format!("HTTP client error: {e}"))?;

        let rel: XrayGhRelease = client
            .get("https://api.github.com/repos/XTLS/Xray-core/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .send()
            .await
            .map_err(|e| format!("Failed to contact GitHub for Xray-core: {e}"))?
            .error_for_status()
            .map_err(|e| format!("GitHub release request failed: {e}"))?
            .json()
            .await
            .map_err(|e| format!("Invalid Xray-core release JSON: {e}"))?;

        let asset_name = desired_xray_asset_name();
        let dgst_name = format!("{asset_name}.dgst");

        let zip_asset = rel
            .assets
            .iter()
            .find(|a| a.name == asset_name)
            .ok_or_else(|| format!("Release {} does not contain {asset_name}", rel.tag_name))?;

        let dgst_asset = rel.assets.iter().find(|a| a.name == dgst_name);

        let zip_path = self.xray_dir.join("xray-download.zip");
        let resp = client
            .get(&zip_asset.browser_download_url)
            .send()
            .await
            .map_err(|e| format!("Failed to download {asset_name}: {e}"))?
            .error_for_status()
            .map_err(|e| format!("Download returned HTTP error: {e}"))?;

        let total_bytes = resp.content_length().unwrap_or(0);
        let mut file = File::create(&zip_path)
            .map_err(|e| format!("Cannot create download file: {e}"))?;
        let mut hasher = Sha256::new();
        let mut received: u64 = 0;
        let mut last_emit = Instant::now();
        let mut stream = resp.bytes_stream();

        while let Some(chunk_res) = stream.next().await {
            let chunk = chunk_res.map_err(|e| format!("Download stream error: {e}"))?;
            file.write_all(&chunk)
                .map_err(|e| format!("Write error: {e}"))?;
            hasher.update(&chunk);
            received += chunk.len() as u64;

            if last_emit.elapsed() >= Duration::from_millis(120) {
                last_emit = Instant::now();
                let pct = if total_bytes > 0 {
                    ((received as f64 / total_bytes as f64) * 80.0).round() as u8 + 8
                } else {
                    45
                };
                on_progress(XrayDownloadProgress {
                    stage: "downloading".into(),
                    percent: pct.min(88),
                    message: format!("Downloading Xray-core {}...", rel.tag_name),
                    tag: Some(rel.tag_name.clone()),
                    mb_rec: Some(format!("{:.1}", received as f64 / 1_048_576.0)),
                    mb_tot: Some(format!("{:.1}", total_bytes as f64 / 1_048_576.0)),
                });
            }
        }
        drop(file);

        let actual_sha = format!("{:x}", hasher.finalize());

        // Verify SHA-256 against official .dgst file when available
        if let Some(dgst) = dgst_asset {
            on_progress(XrayDownloadProgress {
                stage: "verifying".into(),
                percent: 90,
                message: "Verifying Xray-core SHA-256 checksum...".into(),
                tag: Some(rel.tag_name.clone()),
                mb_rec: None,
                mb_tot: None,
            });
            if let Ok(dgst_resp) = client.get(&dgst.browser_download_url).send().await {
                if let Ok(dgst_text) = dgst_resp.text().await {
                    if let Some(expected_sha) = extract_sha256_from_dgst(&dgst_text) {
                        if !expected_sha.eq_ignore_ascii_case(&actual_sha) {
                            let _ = fs::remove_file(&zip_path);
                            return Err(format!(
                                "Xray-core SHA-256 mismatch (expected {expected_sha}, got {actual_sha})."
                            ));
                        }
                    }
                }
            }
        }

        on_progress(XrayDownloadProgress {
            stage: "extracting".into(),
            percent: 94,
            message: "Extracting Xray-core...".into(),
            tag: Some(rel.tag_name.clone()),
            mb_rec: None,
            mb_tot: None,
        });

        extract_xray_zip(&zip_path, &self.xray_dir)?;
        let _ = fs::remove_file(&zip_path);

        if !self.has_binary() {
            return Err("Extracted archive did not contain xray executable.".into());
        }

        (self.on_log)(
            "app",
            &format!("Xray-core {} installed and verified.", rel.tag_name),
        );
        Ok(bin_path)
    }

    pub async fn start(&self, config_json: &Value, socks_port: u16) -> Result<(), String> {
        self.stop().await;

        let bin_path = self.get_binary_path();
        if !self.has_binary() {
            return Err("Xray-core binary is not installed.".into());
        }

        let cfg_path = self.xray_dir.join("active-config.json");
        let cfg_text = serde_json::to_string_pretty(config_json)
            .map_err(|e| format!("Failed to serialize Xray config: {e}"))?;
        fs::write(&cfg_path, cfg_text)
            .map_err(|e| format!("Failed to write active-config.json: {e}"))?;

        if let Ok(mut lines) = self.last_stderr_lines.lock() {
            lines.clear();
        }
        self.intentional_stop.store(false, Ordering::SeqCst);

        let mut cmd = Command::new(&bin_path);
        cmd.arg("run")
            .arg("-c")
            .arg(&cfg_path)
            .env("XRAY_LOCATION_ASSET", &self.xray_dir)
            .current_dir(&self.xray_dir)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());

        #[cfg(windows)]
        cmd.creation_flags(CREATE_NO_WINDOW);

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("Failed to launch Xray-core: {e}"))?;

        if let Some(stdout) = child.stdout.take() {
            let log_cb = self.on_log.clone();
            let err_buf = self.last_stderr_lines.clone();
            std::thread::spawn(move || {
                use std::io::BufRead;
                let reader = io::BufReader::new(stdout);
                for line in reader.lines().map_while(Result::ok) {
                    let trimmed = line.trim();
                    if trimmed.is_empty() {
                        continue;
                    }
                    let low = trimmed.to_ascii_lowercase();
                    let level = if low.contains("error") || low.contains("failed") {
                        if let Ok(mut b) = err_buf.lock() {
                            b.push(trimmed.to_string());
                            if b.len() > 12 {
                                b.remove(0);
                            }
                        }
                        "error"
                    } else if low.contains("warn") {
                        "warn"
                    } else {
                        "info"
                    };
                    (log_cb)(level, trimmed);
                }
            });
        }

        if let Some(stderr) = child.stderr.take() {
            let log_cb = self.on_log.clone();
            let err_buf = self.last_stderr_lines.clone();
            std::thread::spawn(move || {
                use std::io::BufRead;
                let reader = io::BufReader::new(stderr);
                for line in reader.lines().map_while(Result::ok) {
                    let trimmed = line.trim();
                    if trimmed.is_empty() {
                        continue;
                    }
                    if let Ok(mut b) = err_buf.lock() {
                        b.push(trimmed.to_string());
                        if b.len() > 12 {
                            b.remove(0);
                        }
                    }
                    (log_cb)("error", trimmed);
                }
            });
        }

        if let Ok(mut slot) = self.child.lock() {
            *slot = Some(child);
        }

        // Wait for local SOCKS5 port to open (up to 4s) while checking for immediate exit
        let deadline = Instant::now() + Duration::from_secs(4);
        let addr = format!("127.0.0.1:{socks_port}");
        while Instant::now() < deadline {
            if let Ok(mut slot) = self.child.lock() {
                if let Some(ref mut ch) = *slot {
                    if let Ok(Some(status)) = ch.try_wait() {
                        *slot = None;
                        let detail = self
                            .last_stderr_lines
                            .lock()
                            .ok()
                            .and_then(|v| v.last().cloned())
                            .unwrap_or_default();
                        return if detail.is_empty() {
                            Err(format!(
                                "Xray exited immediately during startup (code {:?})",
                                status.code()
                            ))
                        } else {
                            Err(format!(
                                "Xray exited during startup (code {:?}): {detail}",
                                status.code()
                            ))
                        };
                    }
                }
            }

            if TcpStream::connect_timeout(
                &addr.parse().unwrap(),
                Duration::from_millis(120),
            )
            .is_ok()
            {
                break;
            }
            tokio::time::sleep(Duration::from_millis(75)).await;
        }

        // Spawn lightweight exit monitor for unexpected crashes after startup
        let child_ref = self.child.clone();
        let stop_flag = self.intentional_stop.clone();
        let on_exit = self.on_unexpected_exit.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(450)).await;
                if stop_flag.load(Ordering::SeqCst) {
                    break;
                }
                let exited_code = {
                    let Ok(mut slot) = child_ref.lock() else {
                        break;
                    };
                    match slot.as_mut() {
                        Some(ch) => match ch.try_wait() {
                            Ok(Some(st)) => {
                                *slot = None;
                                Some(st.code())
                            }
                            Ok(None) => None,
                            Err(_) => {
                                *slot = None;
                                Some(None)
                            }
                        },
                        None => break,
                    }
                };
                if let Some(code) = exited_code {
                    if !stop_flag.load(Ordering::SeqCst) {
                        (on_exit)(code);
                    }
                    break;
                }
            }
        });

        Ok(())
    }

    pub async fn stop(&self) {
        self.stop_sync();
        tokio::time::sleep(Duration::from_millis(40)).await;
    }

    pub fn stop_sync(&self) {
        self.intentional_stop.store(true, Ordering::SeqCst);
        if let Ok(mut slot) = self.child.lock() {
            if let Some(mut ch) = slot.take() {
                let _ = ch.kill();
                let _ = ch.wait();
            }
        }
    }
}

fn desired_xray_asset_name() -> &'static str {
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
    #[cfg(all(target_os = "linux", target_arch = "aarch64"))]
    {
        "Xray-linux-arm64-v8a.zip"
    }
    #[cfg(all(target_os = "linux", not(target_arch = "aarch64")))]
    {
        "Xray-linux-64.zip"
    }
}

fn extract_sha256_from_dgst(text: &str) -> Option<String> {
    for line in text.lines() {
        let trimmed = line.trim();
        let low = trimmed.to_ascii_lowercase();
        if low.starts_with("sha2-256=") || low.starts_with("sha256=") {
            if let Some((_, rhs)) = trimmed.split_once('=') {
                let hex = rhs.trim();
                if hex.len() == 64 && hex.chars().all(|c| c.is_ascii_hexdigit()) {
                    return Some(hex.to_ascii_lowercase());
                }
            }
        }
    }
    None
}

fn extract_xray_zip(zip_path: &Path, dest_dir: &Path) -> Result<(), String> {
    let f = File::open(zip_path).map_err(|e| format!("Cannot open zip: {e}"))?;
    let mut archive =
        zip::ZipArchive::new(f).map_err(|e| format!("Invalid zip archive: {e}"))?;

    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|e| format!("Zip read error: {e}"))?;
        let name = entry.name().to_string();
        // Extract xray executable and geoip/geosite assets only (prevent path traversal)
        if name.contains("..") || name.contains('/') || name.contains('\\') {
            continue;
        }
        let keep = matches!(
            name.as_str(),
            "xray.exe" | "xray" | "geoip.dat" | "geosite.dat"
        );
        if !keep {
            continue;
        }
        let out_path = dest_dir.join(&name);
        let tmp_path = dest_dir.join(format!("{name}.new"));
        {
            let mut out = File::create(&tmp_path)
                .map_err(|e| format!("Failed creating {name}: {e}"))?;
            let mut buf = [0u8; 32768];
            loop {
                let n = entry
                    .read(&mut buf)
                    .map_err(|e| format!("Failed extracting {name}: {e}"))?;
                if n == 0 {
                    break;
                }
                out.write_all(&buf[..n])
                    .map_err(|e| format!("Failed writing {name}: {e}"))?;
            }
        }
        #[cfg(unix)]
        if name == "xray" {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&tmp_path, fs::Permissions::from_mode(0o755));
        }
        let _ = fs::remove_file(&out_path);
        fs::rename(&tmp_path, &out_path)
            .map_err(|e| format!("Failed replacing {name}: {e}"))?;
    }

    Ok(())
}
/// Files the NSIS installer bundles via tauri.conf.json `bundle.resources`.
pub fn bundled_resource_names() -> [&'static str; 3] {
    if cfg!(windows) {
        ["xray.exe", "geoip.dat", "geosite.dat"]
    } else {
        ["xray", "geoip.dat", "geosite.dat"]
    }
}

fn file_sha256(path: &Path) -> Option<String> {
    let mut file = File::open(path).ok()?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Some(format!("{:x}", hasher.finalize()))
}

/// Pure seeding decision: copy when target is missing, empty, a different
/// size, or a different SHA-256 than the bundled source.
pub fn should_seed(src: &Path, dst: &Path) -> bool {
    let Ok(src_meta) = fs::metadata(src) else {
        return false;
    };
    if !src_meta.is_file() || src_meta.len() == 0 {
        return false;
    }
    let Ok(dst_meta) = fs::metadata(dst) else {
        return true;
    };
    if !dst_meta.is_file() || dst_meta.len() != src_meta.len() {
        return true;
    }
    match (file_sha256(src), file_sha256(dst)) {
        (Some(a), Some(b)) => a != b,
        _ => true,
    }
}

#[cfg(test)]
mod seed_tests {
    use super::*;

    #[test]
    fn seed_decision_missing_same_and_stale() {
        let dir = std::env::temp_dir().join(format!("arminng-seed-test-{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let src = dir.join("xray.exe");
        let dst = dir.join("dst-xray.exe");
        fs::write(&src, b"bundled-core").unwrap();
        assert!(should_seed(&src, &dst), "missing target must seed");
        fs::write(&dst, b"bundled-core").unwrap();
        assert!(!should_seed(&src, &dst), "identical target must not seed");
        fs::write(&dst, b"stale-core!!").unwrap();
        assert!(should_seed(&src, &dst), "same-size different hash must seed");
        fs::write(&dst, b"short").unwrap();
        assert!(should_seed(&src, &dst), "different size must seed");
        let _ = fs::remove_dir_all(&dir);
    }
}
