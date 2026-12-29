use crate::state::ProxyConfig;
use base64::engine::general_purpose::{STANDARD, STANDARD_NO_PAD, URL_SAFE, URL_SAFE_NO_PAD};
use base64::Engine;
use serde_json::{json, Map, Value};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;
use url::Url;

pub const MAX_SUB_BYTES: usize = 10 * 1024 * 1024;

/// Exact default subscription preloaded on Android fresh install (`Models.kt`)
pub const DEFAULT_SUB_URL: &str =
    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/iran/configs_base64.txt";
pub const DEFAULT_SUB_NAME: &str = "0xRadikal · ایران";

static ID_SEQ: AtomicU64 = AtomicU64::new(1);

pub fn make_id(prefix: &str) -> String {
    let ts = crate::state::now_ms();
    let seq = ID_SEQ.fetch_add(1, Ordering::Relaxed);
    format!("{prefix}_{ts:x}_{seq:x}")
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SmartImportKind {
    ShareLinks,
    SubscriptionUrl,
    Base64Bundle,
    JsonConfig,
    ClashYaml,
    Sip008,
    WireguardConf,
    PlainList,
    OpenVpnProfile,
    Unknown,
}

#[derive(Debug, Clone)]
pub struct SmartImportDetection {
    pub kind: SmartImportKind,
    pub kind_label: &'static str,
    pub config_lines: Vec<String>,
    pub subscription_urls: Vec<String>,
    pub unsupported_reason: Option<String>,
}

const SUPPORTED_SCHEMES: &[&str] = &[
    "vless://",
    "vmess://",
    "trojan://",
    "ss://",
    "hy2://",
    "hysteria2://",
    "wireguard://",
    "wg://",
    "socks5://",
    "socks://",
];

pub fn validate_subscription_url(raw: &str) -> Result<Url, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("Subscription URL cannot be empty.".into());
    }
    let parsed = Url::parse(trimmed).map_err(|e| format!("Invalid URL: {e}"))?;
    match parsed.scheme() {
        "http" | "https" => {}
        other => {
            return Err(format!(
                "Unsupported URL scheme \"{other}\". Only http:// and https:// are allowed."
            ))
        }
    }
    if parsed.host_str().map(|h| h.is_empty()).unwrap_or(true) {
        return Err("Subscription URL is missing a hostname.".into());
    }
    Ok(parsed)
}

pub fn infer_source_name(url: &str) -> String {
    let clean = url.split('#').next().unwrap_or(url).trim();
    if clean.eq_ignore_ascii_case(DEFAULT_SUB_URL) {
        return DEFAULT_SUB_NAME.to_string();
    }
    if let Some((_, frag)) = url.split_once('#') {
        let dec = percent_decode(frag).trim().to_string();
        if !dec.is_empty() {
            return dec.chars().take(40).collect();
        }
    }
    if let Ok(parsed) = Url::parse(clean) {
        if let Some(host) = parsed.host_str() {
            let segs: Vec<&str> = parsed
                .path_segments()
                .map(|s| s.filter(|p| !p.is_empty()).collect())
                .unwrap_or_default();
            if host.eq_ignore_ascii_case("github.com") && segs.len() >= 2 {
                return format!("{}/{}", segs[0], segs[1].trim_end_matches(".git"));
            }
            if host.eq_ignore_ascii_case("raw.githubusercontent.com") && segs.len() >= 2 {
                return format!("{}/{}", segs[0], segs[1]);
            }
            if let Some(last) = segs.last() {
                let stem = last
                    .split('.')
                    .next()
                    .unwrap_or(last)
                    .replace(['_', '-'], " ");
                let stem = stem.trim();
                if stem.len() >= 3 {
                    return stem.chars().take(40).collect();
                }
            }
            return host.chars().take(40).collect();
        }
    }
    clean.chars().take(40).collect()
}

pub async fn fetch_subscription(url: &str) -> Result<String, String> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(20))
        .redirect(reqwest::redirect::Policy::limited(6))
        .user_agent("v2rayNG/1.9.30 ArminNg-Windows/2.0.1")
        .build()
        .map_err(|e| format!("HTTP client error: {e}"))?;

    let resp = client
        .get(url)
        .header("Accept", "*/*")
        .send()
        .await
        .map_err(|e| {
            if e.is_timeout() {
                "Subscription request timed out.".into()
            } else {
                format!("Network error: {e}")
            }
        })?;

    if !resp.status().is_success() {
        return Err(format!("Server returned HTTP {}", resp.status().as_u16()));
    }

    if let Some(cl) = resp.content_length() {
        if cl as usize > MAX_SUB_BYTES {
            return Err("Subscription exceeds 10 MB safety limit.".into());
        }
    }

    let bytes = resp
        .bytes()
        .await
        .map_err(|e| format!("Failed reading subscription body: {e}"))?;
    if bytes.len() > MAX_SUB_BYTES {
        return Err("Subscription exceeds 10 MB safety limit.".into());
    }

    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

// ============================================================================
// SMART IMPORT DETECTOR (MATCHING ANDROID ImportDetector.kt + WIREGUARD SUPPORT)
// ============================================================================
pub fn detect_smart_import(raw: &str) -> SmartImportDetection {
    let text = raw.trim_start_matches('\u{FEFF}').trim();
    if text.is_empty() {
        return SmartImportDetection {
            kind: SmartImportKind::Unknown,
            kind_label: "unknown",
            config_lines: Vec::new(),
            subscription_urls: Vec::new(),
            unsupported_reason: None,
        };
    }

    // 1. OpenVPN profile -> explicit honest unsupported error
    if is_openvpn_profile(text) {
        return SmartImportDetection {
            kind: SmartImportKind::OpenVpnProfile,
            kind_label: "openvpn",
            config_lines: Vec::new(),
            subscription_urls: Vec::new(),
            unsupported_reason: Some(
                "OpenVPN (.ovpn) profiles are not supported. Supported: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, WireGuard, Clash YAML, and subscription URLs."
                    .into(),
            ),
        };
    }

    // 2. WireGuard .conf -> convert directly into wireguard:// URI!
    if let Some(wg_uri) = parse_wireguard_conf_to_uri(text) {
        return SmartImportDetection {
            kind: SmartImportKind::WireguardConf,
            kind_label: "wireguard",
            config_lines: vec![wg_uri],
            subscription_urls: Vec::new(),
            unsupported_reason: None,
        };
    }

    // 3. JSON body (SIP008 or Xray / sing-box JSON)
    if text.starts_with('{') || text.starts_with('[') {
        if let Ok(val) = serde_json::from_str::<Value>(text) {
            if is_sip008_value(&val) {
                let lines = extract_sip008_uris(&val);
                if !lines.is_empty() {
                    return SmartImportDetection {
                        kind: SmartImportKind::Sip008,
                        kind_label: "sip008",
                        config_lines: lines,
                        subscription_urls: Vec::new(),
                        unsupported_reason: None,
                    };
                }
            }
            let lines = extract_json_config_uris(&val);
            if !lines.is_empty() {
                return SmartImportDetection {
                    kind: SmartImportKind::JsonConfig,
                    kind_label: "json",
                    config_lines: lines,
                    subscription_urls: Vec::new(),
                    unsupported_reason: None,
                };
            }
        }
    }

    // 4. Clash / Mihomo YAML
    if text.to_ascii_lowercase().contains("proxies:") {
        let lines = extract_clash_yaml_uris(text);
        if !lines.is_empty() {
            return SmartImportDetection {
                kind: SmartImportKind::ClashYaml,
                kind_label: "clash",
                config_lines: lines,
                subscription_urls: Vec::new(),
                unsupported_reason: None,
            };
        }
    }

    // 5. Direct share links or Base64 bundle
    let share_lines = extract_share_links(text);
    if !share_lines.is_empty() {
        let pure = is_pure_share_links(text);
        let sub_urls = extract_subscription_urls_outside_configs(text);
        return SmartImportDetection {
            kind: if pure {
                SmartImportKind::ShareLinks
            } else {
                SmartImportKind::PlainList
            },
            kind_label: if pure { "links" } else { "mixed" },
            config_lines: share_lines,
            subscription_urls: sub_urls,
            unsupported_reason: None,
        };
    }

    // 6. Whole-body Base64 bundle
    if let Some(decoded) = try_decode_base64_bundle(text) {
        let inner = detect_smart_import(&decoded);
        if !inner.config_lines.is_empty() {
            return SmartImportDetection {
                kind: SmartImportKind::Base64Bundle,
                kind_label: "base64",
                config_lines: inner.config_lines,
                subscription_urls: inner.subscription_urls,
                unsupported_reason: None,
            };
        }
    }

    // 7. Subscription URLs (http/https)
    let sub_urls = extract_subscription_urls_outside_configs(text);
    if !sub_urls.is_empty() {
        return SmartImportDetection {
            kind: SmartImportKind::SubscriptionUrl,
            kind_label: "subscription",
            config_lines: Vec::new(),
            subscription_urls: sub_urls,
            unsupported_reason: None,
        };
    }

    SmartImportDetection {
        kind: SmartImportKind::Unknown,
        kind_label: "unknown",
        config_lines: Vec::new(),
        subscription_urls: Vec::new(),
        unsupported_reason: None,
    }
}

fn is_openvpn_profile(text: &str) -> bool {
    let mut hits = 0usize;
    let mut has_inline = false;
    for line in text.lines() {
        let t = line.trim().to_ascii_lowercase();
        if t.starts_with("<ca>")
            || t.starts_with("<cert>")
            || t.starts_with("<key>")
            || t.starts_with("<tls-auth>")
            || t.starts_with("<tls-crypt>")
        {
            has_inline = true;
        }
        if t == "client"
            || t.starts_with("dev tun")
            || t.starts_with("dev tap")
            || t.starts_with("proto udp")
            || t.starts_with("proto tcp")
            || t.starts_with("remote ")
            || t.starts_with("persist-key")
            || t.starts_with("persist-tun")
            || t.starts_with("remote-cert-tls")
        {
            hits += 1;
        }
    }
    hits >= 3 || (hits >= 2 && has_inline)
}

fn parse_wireguard_conf_to_uri(text: &str) -> Option<String> {
    let low = text.to_ascii_lowercase();
    if !low.contains("[interface]") || !low.contains("[peer]") {
        return None;
    }
    let mut section = "";
    let mut priv_key = String::new();
    let mut address = String::new();
    let mut mtu = String::new();
    let mut pub_key = String::new();
    let mut psk = String::new();
    let mut endpoint = String::new();

    for raw_line in text.lines() {
        let line = raw_line.split('#').next().unwrap_or("").trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with('[') && line.ends_with(']') {
            section = if line.eq_ignore_ascii_case("[interface]") {
                "interface"
            } else if line.eq_ignore_ascii_case("[peer]") {
                "peer"
            } else {
                ""
            };
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            let key = k.trim().to_ascii_lowercase();
            let val = v.trim();
            match (section, key.as_str()) {
                ("interface", "privatekey") => priv_key = val.to_string(),
                ("interface", "address") => address = val.replace(' ', ""),
                ("interface", "mtu") => mtu = val.to_string(),
                ("peer", "publickey") => pub_key = val.to_string(),
                ("peer", "presharedkey") => psk = val.to_string(),
                ("peer", "endpoint") => endpoint = val.to_string(),
                _ => {}
            }
        }
    }

    if priv_key.is_empty() || pub_key.is_empty() || endpoint.is_empty() {
        return None;
    }

    let mut q = vec![format!("publickey={}", percent_encode(&pub_key))];
    if !address.is_empty() {
        q.push(format!("address={}", percent_encode(&address)));
    }
    if !mtu.is_empty() {
        q.push(format!("mtu={}", percent_encode(&mtu)));
    }
    if !psk.is_empty() {
        q.push(format!("presharedkey={}", percent_encode(&psk)));
    }

    Some(format!(
        "wireguard://{}@{}?{}#WireGuard",
        percent_encode(&priv_key),
        endpoint,
        q.join("&")
    ))
}

fn is_pure_share_links(text: &str) -> bool {
    let mut non_empty = 0usize;
    for line in text.lines() {
        let t = line.trim();
        if t.is_empty() || t.starts_with('#') || t.starts_with("//") {
            continue;
        }
        non_empty += 1;
        let low = t.to_ascii_lowercase();
        if !SUPPORTED_SCHEMES.iter().any(|s| low.starts_with(s)) {
            return false;
        }
    }
    non_empty > 0
}

fn extract_share_links(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();

    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with("//") {
            continue;
        }
        // Check if entire line is a direct share link
        let low = trimmed.to_ascii_lowercase();
        if SUPPORTED_SCHEMES.iter().any(|s| low.starts_with(s)) {
            let candidate = trimmed
                .split_whitespace()
                .next()
                .unwrap_or(trimmed)
                .trim_end_matches(&[',', ';', ')', ']', '"', '\''][..]);
            if seen.insert(candidate.to_string()) {
                out.push(candidate.to_string());
            }
            continue;
        }

        // Also scan inline occurrences inside prose/markdown
        for token in trimmed.split_whitespace() {
            let clean = token.trim_matches(&['<', '>', '"', '\'', '(', ')', '[', ']', ',', ';', '`'][..]);
            let t_low = clean.to_ascii_lowercase();
            if SUPPORTED_SCHEMES.iter().any(|s| t_low.starts_with(s)) {
                if seen.insert(clean.to_string()) {
                    out.push(clean.to_string());
                }
            }
        }
    }

    out
}

fn extract_subscription_urls_outside_configs(text: &str) -> Vec<String> {
    let mut urls = Vec::new();
    let mut seen = HashSet::new();

    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with("//") {
            continue;
        }
        let low = trimmed.to_ascii_lowercase();
        if SUPPORTED_SCHEMES.iter().any(|s| low.starts_with(s)) {
            continue;
        }
        for token in trimmed.split_whitespace() {
            let clean = token.trim_matches(&['<', '>', '"', '\'', '(', ')', '[', ']', ',', ';', '`'][..]);
            let c_low = clean.to_ascii_lowercase();
            if (c_low.starts_with("https://") || c_low.starts_with("http://"))
                && validate_subscription_url(clean).is_ok()
                && seen.insert(c_low)
            {
                urls.push(clean.to_string());
            }
        }
    }

    urls
}

pub fn decode_base64_lenient(input: &str) -> Option<Vec<u8>> {
    let cleaned: String = input
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect();
    if cleaned.is_empty() {
        return None;
    }
    let unpadded = cleaned.trim_end_matches('=');
    STANDARD_NO_PAD
        .decode(unpadded)
        .or_else(|_| URL_SAFE_NO_PAD.decode(unpadded))
        .or_else(|_| STANDARD.decode(&cleaned))
        .or_else(|_| URL_SAFE.decode(&cleaned))
        .ok()
}

fn try_decode_base64_bundle(text: &str) -> Option<String> {
    let joined: String = text
        .lines()
        .map(|l| l.trim())
        .filter(|l| !l.is_empty() && !l.starts_with('#') && !l.starts_with("//"))
        .collect();
    if joined.len() < 20 {
        return None;
    }
    if !joined
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '/' | '=' | '_' | '-'))
    {
        return None;
    }
    let bytes = decode_base64_lenient(&joined)?;
    let decoded = String::from_utf8(bytes).ok()?;
    let d_low = decoded.to_ascii_lowercase();
    if SUPPORTED_SCHEMES.iter().any(|s| d_low.contains(s))
        || decoded.trim_start().starts_with('{')
        || decoded.trim_start().starts_with('[')
        || d_low.contains("proxies:")
    {
        Some(decoded)
    } else {
        None
    }
}

// ============================================================================
// MAIN SUBSCRIPTION CONTENT PARSER
// ============================================================================
pub fn parse_subscription_content(raw: &str, source_id: &str) -> Vec<ProxyConfig> {
    let text = raw.trim_start_matches('\u{FEFF}').trim();
    if text.is_empty() {
        return Vec::new();
    }

    let mut lines: Vec<String> = Vec::new();

    // 1. Try WireGuard .conf
    if let Some(wg) = parse_wireguard_conf_to_uri(text) {
        lines.push(wg);
    }

    // 2. Try JSON (SIP008, Xray config, sing-box config, JSON array)
    if lines.is_empty() && (text.starts_with('{') || text.starts_with('[')) {
        if let Ok(val) = serde_json::from_str::<Value>(text) {
            if is_sip008_value(&val) {
                lines.extend(extract_sip008_uris(&val));
            }
            lines.extend(extract_json_config_uris(&val));
        }
    }

    // 3. Try Clash YAML
    if lines.is_empty() && text.to_ascii_lowercase().contains("proxies:") {
        lines.extend(extract_clash_yaml_uris(text));
    }

    // 4. Direct share links
    if lines.is_empty() {
        lines.extend(extract_share_links(text));
    }

    // 5. Base64 bundle fallback
    if lines.is_empty() {
        if let Some(decoded) = try_decode_base64_bundle(text) {
            return parse_subscription_content(&decoded, source_id);
        }
    }

    let mut out = Vec::new();
    let mut dedup = HashSet::new();

    for line in lines {
        if let Some(cfg) = parse_single_uri(&line, source_id) {
            let key = dedup_key(&cfg);
            if dedup.insert(key) {
                out.push(cfg);
            }
        }
    }

    out
}

fn dedup_key(c: &ProxyConfig) -> String {
    let id = c
        .params
        .get("uuid")
        .or_else(|| c.params.get("password"))
        .or_else(|| c.params.get("secretKey"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let sni = c
        .params
        .get("sni")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let path = c
        .params
        .get("path")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    format!(
        "{}|{}|{}|{}|{}|{}|{}|{}",
        c.protocol,
        c.host.to_ascii_lowercase(),
        c.port,
        id,
        c.transport,
        c.security,
        sni,
        path
    )
}

// ============================================================================
// INDIVIDUAL URI PARSERS (VMESS, VLESS, TROJAN, SS, HY2, WIREGUARD, SOCKS)
// ============================================================================
fn parse_single_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let trimmed = uri.trim();
    let low = trimmed.to_ascii_lowercase();
    if low.starts_with("vmess://") {
        parse_vmess_uri(trimmed, source_id)
    } else if low.starts_with("vless://") {
        parse_vless_uri(trimmed, source_id)
    } else if low.starts_with("trojan://") {
        parse_trojan_uri(trimmed, source_id)
    } else if low.starts_with("ss://") {
        parse_ss_uri(trimmed, source_id)
    } else if low.starts_with("hy2://") || low.starts_with("hysteria2://") {
        parse_hy2_uri(trimmed, source_id)
    } else if low.starts_with("wireguard://") || low.starts_with("wg://") {
        parse_wireguard_uri(trimmed, source_id)
    } else if low.starts_with("socks5://") || low.starts_with("socks://") {
        parse_socks_uri(trimmed, source_id)
    } else {
        None
    }
}

fn parse_vmess_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let payload = uri[8..].trim();
    if payload.is_empty() {
        return None;
    }

    // Standard v2rayN Base64 JSON format
    if !payload.contains('@') {
        let b64_part = payload.split('#').next().unwrap_or(payload);
        let decoded_bytes = decode_base64_lenient(b64_part)?;
        let decoded_str = String::from_utf8(decoded_bytes).ok()?;
        let obj: Value = serde_json::from_str(decoded_str.trim()).ok()?;

        let host = json_str(&obj, &["add", "address", "host"])?;
        let port = json_u16(&obj, &["port"])?;
        let uuid = json_str(&obj, &["id", "uuid"])?;

        let raw_name = json_str(&obj, &["ps", "remark", "name"])
            .unwrap_or_else(|| format!("{host}:{port}"));
        let transport = normalize_transport(
            json_str(&obj, &["net", "network"]).as_deref().unwrap_or("tcp"),
        );
        let tls_raw = json_str(&obj, &["tls"]).unwrap_or_default().to_ascii_lowercase();
        let security = if tls_raw == "tls" || tls_raw == "xtls" || tls_raw == "1" || tls_raw == "true" {
            "tls".to_string()
        } else {
            "none".to_string()
        };
        let host_header = json_str(&obj, &["host"]).unwrap_or_default();
        let sni = json_str(&obj, &["sni"])
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| {
                if !host_header.is_empty() {
                    host_header.clone()
                } else {
                    host.clone()
                }
            });
        let path = json_str(&obj, &["path"]).unwrap_or_else(|| "/".into());
        let cipher = json_str(&obj, &["scy", "security", "cipher"])
            .filter(|s| !s.is_empty() && !s.eq_ignore_ascii_case("tls"))
            .unwrap_or_else(|| "auto".into());
        let header_type = json_str(&obj, &["type"]).unwrap_or_else(|| "none".into());
        let fp = json_str(&obj, &["fp"]).unwrap_or_default();
        let alpn = json_str(&obj, &["alpn"]).unwrap_or_default();
        let insecure = json_bool(&obj, &["allowInsecure", "insecure", "skip-cert-verify"]);

        let (cc, cn) = detect_country(&raw_name, &host);

        let mut params = Map::new();
        params.insert("uuid".into(), json!(uuid));
        params.insert("cipher".into(), json!(cipher));
        params.insert("hostHeader".into(), json!(host_header));
        params.insert("path".into(), json!(path));
        params.insert("sni".into(), json!(sni));
        params.insert("headerType".into(), json!(header_type));
        params.insert("fp".into(), json!(fp));
        params.insert("alpn".into(), json!(alpn));
        params.insert("allowInsecure".into(), json!(insecure));
        if transport == "grpc" {
            params.insert(
                "serviceName".into(),
                json!(json_str(&obj, &["serviceName", "path"]).unwrap_or_default()),
            );
            params.insert("mode".into(), json!(header_type));
        }

        return Some(ProxyConfig {
            id: make_id("cfg"),
            source_id: source_id.to_string(),
            name: clean_remark(&raw_name, &host, port),
            protocol: "vmess".into(),
            host,
            port,
            transport,
            security,
            country_code: cc,
            country_name: cn,
            exit_ip: None,
            ping_ms: None,
            verified: false,
            last_tested_at: None,
            raw: uri.to_string(),
            params: Value::Object(params),
        });
    }

    // URI-style vmess://uuid@host:port?params#name
    let parsed = Url::parse(uri).ok()?;
    let host = clean_host(parsed.host_str()?);
    let port = parsed.port()?;
    let uuid = percent_decode(parsed.username());
    if uuid.is_empty() {
        return None;
    }
    let q = query_map(&parsed);
    let raw_name = parsed
        .fragment()
        .map(percent_decode)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));
    let transport = normalize_transport(q_get(&q, &["type", "net"]).unwrap_or("tcp"));
    let security = normalize_security(q_get(&q, &["security", "tls"]).unwrap_or("none"));
    let (cc, cn) = detect_country(&raw_name, &host);

    let params = build_common_query_params(&q, &host, &[("uuid", &uuid)]);

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "vmess".into(),
        host,
        port,
        transport,
        security,
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params,
    })
}

fn parse_vless_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let parsed = Url::parse(uri).ok()?;
    let host = clean_host(parsed.host_str()?);
    let port = parsed.port()?;
    let uuid = percent_decode(parsed.username());
    if host.is_empty() || uuid.is_empty() {
        return None;
    }
    let q = query_map(&parsed);
    let raw_name = parsed
        .fragment()
        .map(percent_decode)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));

    let transport = normalize_transport(q_get(&q, &["type", "net"]).unwrap_or("tcp"));
    let sec_hint = q_get(&q, &["security"]).unwrap_or_else(|| {
        if q_get(&q, &["pbk"]).is_some() {
            "reality"
        } else {
            "none"
        }
    });
    let security = normalize_security(sec_hint);
    let (cc, cn) = detect_country(&raw_name, &host);

    let mut params = build_common_query_params(&q, &host, &[("uuid", &uuid)]);
    if let Some(m) = params.as_object_mut() {
        m.insert(
            "encryption".into(),
            json!(q_get(&q, &["encryption"]).unwrap_or("none")),
        );
        if let Some(flow) = q_get(&q, &["flow"]) {
            m.insert("flow".into(), json!(flow));
        }
    }

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "vless".into(),
        host,
        port,
        transport,
        security,
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params,
    })
}

fn parse_trojan_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let parsed = Url::parse(uri).ok()?;
    let host = clean_host(parsed.host_str()?);
    let port = parsed.port().unwrap_or(443);
    let password = percent_decode(parsed.username());
    if host.is_empty() || password.is_empty() {
        return None;
    }
    let q = query_map(&parsed);
    let raw_name = parsed
        .fragment()
        .map(percent_decode)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));

    let transport = normalize_transport(q_get(&q, &["type", "net"]).unwrap_or("tcp"));
    let security = normalize_security(q_get(&q, &["security"]).unwrap_or("tls"));
    let (cc, cn) = detect_country(&raw_name, &host);
    let params = build_common_query_params(&q, &host, &[("password", &password)]);

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "trojan".into(),
        host,
        port,
        transport,
        security,
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params,
    })
}

fn parse_ss_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let without_scheme = uri[5..].trim();
    let (main_part, frag_part) = match without_scheme.split_once('#') {
        Some((a, b)) => (a, Some(percent_decode(b))),
        None => (without_scheme, None),
    };

    let (main_no_query, query_str) = match main_part.split_once('?') {
        Some((a, b)) => (a, Some(b)),
        None => (main_part, None),
    };

    let (method, password, host, port) = if let Some((userinfo, hostport)) = main_no_query.rsplit_once('@') {
        let decoded_ui = if userinfo.contains(':') {
            percent_decode(userinfo)
        } else {
            decode_base64_lenient(userinfo)
                .and_then(|b| String::from_utf8(b).ok())
                .unwrap_or_else(|| percent_decode(userinfo))
        };
        let (m, pw) = decoded_ui.split_once(':')?;
        let (h, p) = split_host_port(hostport)?;
        (m.trim().to_string(), pw.to_string(), h, p)
    } else {
        // Legacy full-base64 ss://base64(method:pass@host:port)
        let decoded_bytes = decode_base64_lenient(main_no_query)?;
        let decoded = String::from_utf8(decoded_bytes).ok()?;
        let (userinfo, hostport) = decoded.rsplit_once('@')?;
        let (m, pw) = userinfo.split_once(':')?;
        let (h, p) = split_host_port(hostport)?;
        (m.trim().to_string(), pw.to_string(), h, p)
    };

    if method.is_empty() || host.is_empty() || port == 0 {
        return None;
    }

    let raw_name = frag_part
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));
    let (cc, cn) = detect_country(&raw_name, &host);

    let mut params = Map::new();
    params.insert("method".into(), json!(method));
    params.insert("password".into(), json!(password));
    if let Some(qs) = query_str {
        if qs.to_ascii_lowercase().contains("uot=1") || qs.to_ascii_lowercase().contains("uot=true") {
            params.insert("uot".into(), json!(true));
        }
    }

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "ss".into(),
        host,
        port,
        transport: "tcp".into(),
        security: "none".into(),
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params: Value::Object(params),
    })
}

fn parse_hy2_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let normalized = if uri.to_ascii_lowercase().starts_with("hy2://") {
        format!("https://{}", &uri[6..])
    } else {
        format!("https://{}", &uri[12..])
    };
    let parsed = Url::parse(&normalized).ok()?;
    let host = clean_host(parsed.host_str()?);
    let port = parsed.port().unwrap_or(443);
    let password = if let Some(pw) = parsed.password() {
        format!("{}:{}", percent_decode(parsed.username()), percent_decode(pw))
    } else {
        percent_decode(parsed.username())
    };
    if host.is_empty() || password.is_empty() {
        return None;
    }

    let q = query_map(&parsed);
    let raw_name = parsed
        .fragment()
        .map(percent_decode)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));
    let (cc, cn) = detect_country(&raw_name, &host);

    let mut params = Map::new();
    params.insert("password".into(), json!(password));
    params.insert(
        "sni".into(),
        json!(q_get(&q, &["sni", "peer"]).unwrap_or(&host)),
    );
    params.insert(
        "insecure".into(),
        json!(matches!(
            q_get(&q, &["insecure", "allowInsecure"]).unwrap_or("0"),
            "1" | "true" | "yes"
        )),
    );
    if let Some(obfs) = q_get(&q, &["obfs"]) {
        params.insert("obfs".into(), json!(obfs));
    }
    if let Some(obfs_pw) = q_get(&q, &["obfs-password", "obfsPassword", "obfs_password"]) {
        params.insert("obfsPassword".into(), json!(obfs_pw));
    }

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "hysteria2".into(),
        host,
        port,
        transport: "hysteria".into(),
        security: "tls".into(),
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params: Value::Object(params),
    })
}

fn parse_wireguard_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let rest = if uri.to_ascii_lowercase().starts_with("wireguard://") {
        &uri[12..]
    } else {
        &uri[5..]
    };
    let parsed = Url::parse(&format!("https://{rest}")).ok()?;
    let host = clean_host(parsed.host_str()?);
    let port = parsed.port().unwrap_or(51820);
    let secret_key = percent_decode(parsed.username());
    let q = query_map(&parsed);
    let public_key = q_get(&q, &["publickey", "public_key", "peerpublickey"])
        .unwrap_or("")
        .to_string();
    if host.is_empty() || secret_key.is_empty() || public_key.is_empty() {
        return None;
    }

    let raw_name = parsed
        .fragment()
        .map(percent_decode)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));
    let (cc, cn) = detect_country(&raw_name, &host);

    let mut params = Map::new();
    params.insert("secretKey".into(), json!(secret_key));
    params.insert("publicKey".into(), json!(public_key));
    if let Some(addr) = q_get(&q, &["address", "ip"]) {
        params.insert("address".into(), json!(addr));
    }
    if let Some(mtu) = q_get(&q, &["mtu"]) {
        params.insert("mtu".into(), json!(mtu));
    }
    if let Some(psk) = q_get(&q, &["presharedkey", "psk"]) {
        params.insert("preSharedKey".into(), json!(psk));
    }
    if let Some(res) = q_get(&q, &["reserved"]) {
        params.insert("reserved".into(), json!(res));
    }

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "wireguard".into(),
        host,
        port,
        transport: "udp".into(),
        security: "noise".into(),
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params: Value::Object(params),
    })
}

fn parse_socks_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let rest = if uri.to_ascii_lowercase().starts_with("socks5://") {
        &uri[9..]
    } else {
        &uri[8..]
    };
    let parsed = Url::parse(&format!("http://{rest}")).ok()?;
    let host = clean_host(parsed.host_str()?);
    let port = parsed.port().unwrap_or(1080);
    if host.is_empty() {
        return None;
    }
    let user = percent_decode(parsed.username());
    let pass = parsed.password().map(percent_decode).unwrap_or_default();
    let raw_name = parsed
        .fragment()
        .map(percent_decode)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("{host}:{port}"));
    let (cc, cn) = detect_country(&raw_name, &host);

    let mut params = Map::new();
    if !user.is_empty() {
        params.insert("user".into(), json!(user));
        params.insert("pass".into(), json!(pass));
    }

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        name: clean_remark(&raw_name, &host, port),
        protocol: "socks".into(),
        host,
        port,
        transport: "tcp".into(),
        security: "none".into(),
        country_code: cc,
        country_name: cn,
        exit_ip: None,
        ping_ms: None,
        verified: false,
        last_tested_at: None,
        raw: uri.to_string(),
        params: Value::Object(params),
    })
}

// ============================================================================
// SIP008, JSON & CLASH YAML CONVERTERS
// ============================================================================
fn is_sip008_value(val: &Value) -> bool {
    val.get("version").and_then(|v| v.as_u64()) == Some(1)
        && val.get("servers").and_then(|v| v.as_array()).is_some()
}

fn extract_sip008_uris(val: &Value) -> Vec<String> {
    let mut out = Vec::new();
    if let Some(servers) = val.get("servers").and_then(|v| v.as_array()) {
        for srv in servers {
            let Some(host) = json_str(srv, &["server", "address"]) else { continue };
            let Some(port) = json_u16(srv, &["server_port", "port"]) else { continue };
            let Some(method) = json_str(srv, &["method"]) else { continue };
            let Some(pass) = json_str(srv, &["password"]) else { continue };
            let remark = json_str(srv, &["remarks", "name"]).unwrap_or_else(|| format!("{host}:{port}"));
            let cred = STANDARD_NO_PAD.encode(format!("{method}:{pass}"));
            out.push(format!("ss://{cred}@{host}:{port}#{}", percent_encode(&remark)));
        }
    }
    out
}

fn extract_json_config_uris(val: &Value) -> Vec<String> {
    let mut out = Vec::new();

    if let Some(arr) = val.as_array() {
        for item in arr {
            if let Some(s) = item.as_str() {
                out.extend(extract_share_links(s));
            } else {
                out.extend(extract_json_config_uris(item));
            }
        }
        return out;
    }

    // Xray / sing-box `outbounds` array
    if let Some(outbounds) = val.get("outbounds").and_then(|v| v.as_array()) {
        for ob in outbounds {
            if let Some(uri) = outbound_json_to_uri(ob) {
                out.push(uri);
            }
        }
    }

    // Single outbound JSON object
    if let Some(uri) = outbound_json_to_uri(val) {
        out.push(uri);
    }

    out
}

fn outbound_json_to_uri(ob: &Value) -> Option<String> {
    let proto = json_str(ob, &["protocol", "type"])?.to_ascii_lowercase();
    let tag = json_str(ob, &["tag", "name"]).unwrap_or_else(|| proto.clone());
    let settings = ob.get("settings").unwrap_or(ob);
    let stream = ob.get("streamSettings");

    match proto.as_str() {
        "vless" | "vmess" => {
            // Support both flat Xray 26 settings and legacy vnext[]
            let (host, port, uuid, extra_flow, extra_enc) =
                if let Some(vnext) = settings.get("vnext").and_then(|v| v.as_array()).and_then(|a| a.first()) {
                    let h = json_str(vnext, &["address"])?;
                    let p = json_u16(vnext, &["port"])?;
                    let u = vnext.get("users").and_then(|u| u.as_array()).and_then(|a| a.first())?;
                    let id = json_str(u, &["id"])?;
                    let fl = json_str(u, &["flow"]).unwrap_or_default();
                    let enc = json_str(u, &["encryption", "security"]).unwrap_or_else(|| "none".into());
                    (h, p, id, fl, enc)
                } else {
                    let h = json_str(settings, &["address", "server"])?;
                    let p = json_u16(settings, &["port", "server_port"])?;
                    let id = json_str(settings, &["id", "uuid"])?;
                    let fl = json_str(settings, &["flow"]).unwrap_or_default();
                    let enc = json_str(settings, &["encryption", "security"]).unwrap_or_else(|| "none".into());
                    (h, p, id, fl, enc)
                };

            let mut qp = Vec::new();
            if let Some(st) = stream {
                if let Some(net) = json_str(st, &["network"]) {
                    qp.push(format!("type={}", percent_encode(&net)));
                }
                if let Some(sec) = json_str(st, &["security"]) {
                    qp.push(format!("security={}", percent_encode(&sec)));
                }
                if let Some(ws) = st.get("wsSettings") {
                    if let Some(p) = json_str(ws, &["path"]) {
                        qp.push(format!("path={}", percent_encode(&p)));
                    }
                    if let Some(h) = json_str(ws, &["host"]).or_else(|| {
                        ws.get("headers").and_then(|hd| json_str(hd, &["Host", "host"]))
                    }) {
                        qp.push(format!("host={}", percent_encode(&h)));
                    }
                }
                if let Some(tls) = st.get("tlsSettings") {
                    if let Some(sni) = json_str(tls, &["serverName"]) {
                        qp.push(format!("sni={}", percent_encode(&sni)));
                    }
                    if let Some(fp) = json_str(tls, &["fingerprint"]) {
                        qp.push(format!("fp={}", percent_encode(&fp)));
                    }
                }
                if let Some(rl) = st.get("realitySettings") {
                    if let Some(sni) = json_str(rl, &["serverName"]) {
                        qp.push(format!("sni={}", percent_encode(&sni)));
                    }
                    if let Some(pbk) = json_str(rl, &["publicKey"]) {
                        qp.push(format!("pbk={}", percent_encode(&pbk)));
                    }
                    if let Some(sid) = json_str(rl, &["shortId"]) {
                        qp.push(format!("sid={}", percent_encode(&sid)));
                    }
                    if let Some(fp) = json_str(rl, &["fingerprint"]) {
                        qp.push(format!("fp={}", percent_encode(&fp)));
                    }
                }
            }
            if !extra_flow.is_empty() {
                qp.push(format!("flow={}", percent_encode(&extra_flow)));
            }
            if proto == "vless" {
                qp.push(format!("encryption={}", percent_encode(&extra_enc)));
                Some(format!(
                    "vless://{}@{}:{}?{}#{}",
                    percent_encode(&uuid),
                    host,
                    port,
                    qp.join("&"),
                    percent_encode(&tag)
                ))
            } else {
                Some(format!(
                    "vmess://{}@{}:{}?{}#{}",
                    percent_encode(&uuid),
                    host,
                    port,
                    qp.join("&"),
                    percent_encode(&tag)
                ))
            }
        }
        "trojan" => {
            let (host, port, pw) = if let Some(s) = settings.get("servers").and_then(|v| v.as_array()).and_then(|a| a.first()) {
                (json_str(s, &["address"])?, json_u16(s, &["port"])?, json_str(s, &["password"])?)
            } else {
                (
                    json_str(settings, &["address", "server"])?,
                    json_u16(settings, &["port", "server_port"])?,
                    json_str(settings, &["password"])?,
                )
            };
            Some(format!(
                "trojan://{}@{}:{}?security=tls#{}",
                percent_encode(&pw),
                host,
                port,
                percent_encode(&tag)
            ))
        }
        "shadowsocks" | "ss" => {
            let (host, port, method, pw) = if let Some(s) = settings.get("servers").and_then(|v| v.as_array()).and_then(|a| a.first()) {
                (
                    json_str(s, &["address"])?,
                    json_u16(s, &["port"])?,
                    json_str(s, &["method"])?,
                    json_str(s, &["password"])?,
                )
            } else {
                (
                    json_str(settings, &["address", "server"])?,
                    json_u16(settings, &["port", "server_port"])?,
                    json_str(settings, &["method", "cipher"])?,
                    json_str(settings, &["password"])?,
                )
            };
            let cred = STANDARD_NO_PAD.encode(format!("{method}:{pw}"));
            Some(format!("ss://{cred}@{host}:{port}#{}", percent_encode(&tag)))
        }
        _ => None,
    }
}

/// Lightweight, resilient Clash/Mihomo YAML parser supporting both block-style
/// and inline `{ name: ..., type: ..., server: ..., port: ... }` proxy lists.
fn extract_clash_yaml_uris(yaml: &str) -> Vec<String> {
    let mut proxies: Vec<HashMap<String, String>> = Vec::new();
    let mut in_proxies = false;
    let mut current: Option<HashMap<String, String>> = None;

    for raw_line in yaml.lines() {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let indent = raw_line.len() - raw_line.trim_start().len();

        if indent == 0 {
            if trimmed.eq_ignore_ascii_case("proxies:") {
                in_proxies = true;
                continue;
            } else if in_proxies && !trimmed.starts_with('-') {
                if let Some(m) = current.take() {
                    proxies.push(m);
                }
                in_proxies = false;
                continue;
            }
        }

        if !in_proxies {
            continue;
        }

        // Inline object: `- {name: Foo, type: vmess, server: 1.2.3.4, port: 443, ...}`
        if trimmed.starts_with("- {") || trimmed.starts_with("-{") {
            if let Some(m) = current.take() {
                proxies.push(m);
            }
            if let (Some(open), Some(close)) = (trimmed.find('{'), trimmed.rfind('}')) {
                if close > open {
                    let map = parse_inline_yaml_map(&trimmed[open + 1..close]);
                    if !map.is_empty() {
                        proxies.push(map);
                    }
                }
            }
            continue;
        }

        if let Some(rest) = trimmed.strip_prefix("- ") {
            if let Some(m) = current.take() {
                proxies.push(m);
            }
            let mut m = HashMap::new();
            if let Some((k, v)) = split_yaml_kv(rest) {
                m.insert(k, v);
            }
            current = Some(m);
        } else if let Some(ref mut m) = current {
            if let Some((k, v)) = split_yaml_kv(trimmed) {
                if !v.is_empty() && v != "{" && v != "[" {
                    m.insert(k, v);
                }
            }
        }
    }
    if let Some(m) = current.take() {
        proxies.push(m);
    }

    let mut out = Vec::new();
    for p in proxies {
        if let Some(uri) = clash_map_to_uri(&p) {
            out.push(uri);
        }
    }
    out
}

fn split_yaml_kv(s: &str) -> Option<(String, String)> {
    let (k, v) = s.split_once(':')?;
    let key = k.trim().trim_matches(&['"', '\''][..]).to_ascii_lowercase();
    let val = v
        .trim()
        .trim_matches(&['"', '\''][..])
        .trim()
        .to_string();
    if key.is_empty() {
        None
    } else {
        Some((key, val))
    }
}

fn parse_inline_yaml_map(body: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let mut depth = 0i32;
    let mut start = 0usize;
    let bytes = body.as_bytes();
    let mut i = 0usize;
    while i <= bytes.len() {
        let ch = if i < bytes.len() { bytes[i] as char } else { ',' };
        match ch {
            '{' | '[' => depth += 1,
            '}' | ']' => depth -= 1,
            ',' if depth == 0 => {
                let seg = body[start..i].trim();
                if let Some((k, v)) = split_yaml_kv(seg) {
                    if v.starts_with('{') && v.ends_with('}') {
                        for (nk, nv) in parse_inline_yaml_map(&v[1..v.len() - 1]) {
                            map.entry(nk).or_insert(nv);
                        }
                    } else {
                        map.insert(k, v);
                    }
                }
                start = i + 1;
            }
            _ => {}
        }
        i += 1;
    }
    map
}

fn clash_map_to_uri(p: &HashMap<String, String>) -> Option<String> {
    let ptype = p.get("type")?.to_ascii_lowercase();
    let server = p.get("server")?.trim();
    let port: u16 = p.get("port")?.trim().parse().ok()?;
    let name = p.get("name").map(|s| s.as_str()).unwrap_or(server);
    let net = p.get("network").map(|s| s.as_str()).unwrap_or("tcp");
    let tls = matches!(
        p.get("tls").map(|s| s.to_ascii_lowercase()).as_deref(),
        Some("true" | "1" | "tls")
    );
    let sni = p
        .get("servername")
        .or_else(|| p.get("sni"))
        .or_else(|| p.get("host"))
        .map(|s| s.as_str())
        .unwrap_or("");
    let path = p.get("path").map(|s| s.as_str()).unwrap_or("/");
    let host_hdr = p.get("host").map(|s| s.as_str()).unwrap_or("");
    let insecure = matches!(
        p.get("skip-cert-verify")
            .map(|s| s.to_ascii_lowercase())
            .as_deref(),
        Some("true" | "1")
    );

    match ptype.as_str() {
        "vmess" => {
            let uuid = p.get("uuid")?;
            let cipher = p.get("cipher").map(|s| s.as_str()).unwrap_or("auto");
            let obj = json!({
                "v": "2",
                "ps": name,
                "add": server,
                "port": port,
                "id": uuid,
                "aid": 0,
                "scy": cipher,
                "net": net,
                "type": "none",
                "host": host_hdr,
                "path": path,
                "tls": if tls { "tls" } else { "" },
                "sni": sni,
                "allowInsecure": insecure,
            });
            let b64 = STANDARD.encode(obj.to_string().as_bytes());
            Some(format!("vmess://{b64}"))
        }
        "vless" => {
            let uuid = p.get("uuid")?;
            let pbk = p.get("public-key").map(|s| s.as_str()).unwrap_or("");
            let sid = p.get("short-id").map(|s| s.as_str()).unwrap_or("");
            let sec = if !pbk.is_empty() {
                "reality"
            } else if tls {
                "tls"
            } else {
                "none"
            };
            let mut qp = vec![
                format!("type={}", percent_encode(net)),
                format!("security={sec}"),
                "encryption=none".into(),
            ];
            if !sni.is_empty() {
                qp.push(format!("sni={}", percent_encode(sni)));
            }
            if !host_hdr.is_empty() {
                qp.push(format!("host={}", percent_encode(host_hdr)));
            }
            if !path.is_empty() {
                qp.push(format!("path={}", percent_encode(path)));
            }
            if !pbk.is_empty() {
                qp.push(format!("pbk={}", percent_encode(pbk)));
            }
            if !sid.is_empty() {
                qp.push(format!("sid={}", percent_encode(sid)));
            }
            if let Some(fp) = p.get("client-fingerprint") {
                qp.push(format!("fp={}", percent_encode(fp)));
            }
            if let Some(flow) = p.get("flow") {
                qp.push(format!("flow={}", percent_encode(flow)));
            }
            if insecure {
                qp.push("allowInsecure=1".into());
            }
            Some(format!(
                "vless://{}@{}:{}?{}#{}",
                percent_encode(uuid),
                server,
                port,
                qp.join("&"),
                percent_encode(name)
            ))
        }
        "trojan" => {
            let pw = p.get("password")?;
            let mut qp = vec![
                format!("type={}", percent_encode(net)),
                "security=tls".into(),
            ];
            if !sni.is_empty() {
                qp.push(format!("sni={}", percent_encode(sni)));
            }
            if !host_hdr.is_empty() {
                qp.push(format!("host={}", percent_encode(host_hdr)));
            }
            if !path.is_empty() {
                qp.push(format!("path={}", percent_encode(path)));
            }
            if insecure {
                qp.push("allowInsecure=1".into());
            }
            Some(format!(
                "trojan://{}@{}:{}?{}#{}",
                percent_encode(pw),
                server,
                port,
                qp.join("&"),
                percent_encode(name)
            ))
        }
        "ss" | "shadowsocks" => {
            let cipher = p.get("cipher")?;
            let pw = p.get("password")?;
            let cred = STANDARD_NO_PAD.encode(format!("{cipher}:{pw}"));
            Some(format!("ss://{cred}@{server}:{port}#{}", percent_encode(name)))
        }
        "hysteria2" | "hy2" => {
            let pw = p.get("password")?;
            let mut qp = Vec::new();
            if !sni.is_empty() {
                qp.push(format!("sni={}", percent_encode(sni)));
            }
            if insecure {
                qp.push("insecure=1".into());
            }
            if let Some(obfs) = p.get("obfs") {
                qp.push(format!("obfs={}", percent_encode(obfs)));
            }
            if let Some(opw) = p.get("obfs-password") {
                qp.push(format!("obfs-password={}", percent_encode(opw)));
            }
            Some(format!(
                "hy2://{}@{}:{}?{}#{}",
                percent_encode(pw),
                server,
                port,
                qp.join("&"),
                percent_encode(name)
            ))
        }
        _ => None,
    }
}

// ============================================================================
// COUNTRY DETECTION (FLAG EMOJIS + ENGLISH/PERSIAN NAMES + CITIES + CODES)
// ============================================================================
pub fn country_name_en(code: &str) -> &'static str {
    match code {
        "DE" => "Germany",
        "NL" => "Netherlands",
        "US" => "United States",
        "GB" => "United Kingdom",
        "FR" => "France",
        "FI" => "Finland",
        "SE" => "Sweden",
        "CH" => "Switzerland",
        "TR" => "Turkey",
        "CA" => "Canada",
        "SG" => "Singapore",
        "JP" => "Japan",
        "KR" => "South Korea",
        "AU" => "Australia",
        "PL" => "Poland",
        "IT" => "Italy",
        "ES" => "Spain",
        "AT" => "Austria",
        "BE" => "Belgium",
        "NO" => "Norway",
        "DK" => "Denmark",
        "CZ" => "Czechia",
        "RO" => "Romania",
        "UA" => "Ukraine",
        "RU" => "Russia",
        "AE" => "United Arab Emirates",
        "IN" => "India",
        "HK" => "Hong Kong",
        "TW" => "Taiwan",
        "BR" => "Brazil",
        "IE" => "Ireland",
        "PT" => "Portugal",
        "GR" => "Greece",
        "HU" => "Hungary",
        "BG" => "Bulgaria",
        "LV" => "Latvia",
        "LT" => "Lithuania",
        "EE" => "Estonia",
        "MD" => "Moldova",
        "KZ" => "Kazakhstan",
        "AM" => "Armenia",
        "GE" => "Georgia",
        "IL" => "Israel",
        "ZA" => "South Africa",
        "MX" => "Mexico",
        "AR" => "Argentina",
        "CL" => "Chile",
        "LU" => "Luxembourg",
        "IS" => "Iceland",
        "SK" => "Slovakia",
        "RS" => "Serbia",
        "CY" => "Cyprus",
        "AL" => "Albania",
        "IR" => "Iran",
        "VN" => "Vietnam",
        "TH" => "Thailand",
        "MY" => "Malaysia",
        "ID" => "Indonesia",
        "PH" => "Philippines",
        "NZ" => "New Zealand",
        _ => "Unknown",
    }
}

pub fn detect_country(remark: &str, host: &str) -> (String, String) {
    // 1. Flag emoji regional indicators (U+1F1E6..U+1F1FF) inside remark
    let chars: Vec<char> = remark.chars().collect();
    for pair in chars.windows(2) {
        let a = pair[0] as u32;
        let b = pair[1] as u32;
        if (0x1F1E6..=0x1F1FF).contains(&a) && (0x1F1E6..=0x1F1FF).contains(&b) {
            let c1 = (b'A' + (a - 0x1F1E6) as u8) as char;
            let c2 = (b'A' + (b - 0x1F1E6) as u8) as char;
            let mut cc = format!("{c1}{c2}");
            if cc == "UK" {
                cc = "GB".into();
            }
            let name = country_name_en(&cc);
            if name != "Unknown" {
                return (cc, name.to_string());
            }
        }
    }

    // 2. Keyword & city matching (English + Persian)
    let hay = format!("{} {}", remark, host).to_ascii_lowercase();
    let hay_raw = remark;

    const KEYWORDS: &[(&str, &[&str])] = &[
        ("DE", &["germany", "deutschland", "frankfurt", "falkenstein", "nuremberg", "munich", "berlin", "hetzner", "آلمان", "المان"]),
        ("NL", &["netherlands", "holland", "amsterdam", "rotterdam", "هلند"]),
        ("US", &["united states", "america", "new york", "los angeles", "dallas", "ashburn", "chicago", "seattle", "miami", "san jose", "atlanta", "virginia", "silicon", "آمریکا", "امریکا"]),
        ("GB", &["united kingdom", "england", "britain", "london", "manchester", "انگلیس", "بریتانیا"]),
        ("FR", &["france", "paris", "marseille", "strasbourg", "gravelines", "فرانسه"]),
        ("FI", &["finland", "helsinki", "فنلاند"]),
        ("SE", &["sweden", "stockholm", "سوئد"]),
        ("CH", &["switzerland", "swiss", "zurich", "geneva", "سوئیس"]),
        ("TR", &["turkey", "turkiye", "istanbul", "ankara", "izmir", "ترکیه"]),
        ("CA", &["canada", "toronto", "montreal", "vancouver", "کانادا"]),
        ("SG", &["singapore", "سنگاپور"]),
        ("JP", &["japan", "tokyo", "osaka", "ژاپن"]),
        ("KR", &["south korea", "korea", "seoul", "کره"]),
        ("AU", &["australia", "sydney", "melbourne", "استرالیا"]),
        ("PL", &["poland", "warsaw", "لهستان"]),
        ("IT", &["italy", "milan", "rome", "ایتالیا"]),
        ("ES", &["spain", "madrid", "barcelona", "اسپانیا"]),
        ("AT", &["austria", "vienna", "اتریش"]),
        ("BE", &["belgium", "brussels", "بلژیک"]),
        ("NO", &["norway", "oslo", "نروژ"]),
        ("DK", &["denmark", "copenhagen", "دانمارک"]),
        ("CZ", &["czech", "prague", "چک"]),
        ("RO", &["romania", "bucharest", "رومانی"]),
        ("UA", &["ukraine", "kyiv", "kiev", "اوکراین"]),
        ("RU", &["russia", "moscow", "روسیه"]),
        ("AE", &["dubai", "emirates", "uae", "امارات", "دبی"]),
        ("IN", &["india", "mumbai", "bangalore", "هند"]),
        ("HK", &["hong kong", "hongkong", "هنگ کنگ"]),
        ("TW", &["taiwan", "taipei", "تایوان"]),
        ("BR", &["brazil", "sao paulo", "برزیل"]),
        ("IE", &["ireland", "dublin", "ایرلند"]),
        ("HU", &["hungary", "budapest", "مجارستان"]),
        ("BG", &["bulgaria", "sofia", "بلغارستان"]),
        ("LU", &["luxembourg", "لوکزامبورگ"]),
        ("EE", &["estonia", "tallinn", "استونی"]),
        ("LV", &["latvia", "riga", "لتونی"]),
        ("LT", &["lithuania", "vilnius", "لیتوانی"]),
        ("MD", &["moldova", "مولداوی"]),
        ("KZ", &["kazakhstan", "قزاقستان"]),
        ("AM", &["armenia", "yerevan", "ارمنستان"]),
        ("GE", &["georgia", "tbilisi", "گرجستان"]),
        ("IL", &["israel", "tel aviv", "اسرائیل"]),
        ("IR", &["iran", "tehran", "ایران"]),
    ];

    for &(cc, words) in KEYWORDS {
        for &w in words {
            if hay.contains(w) || hay_raw.contains(w) {
                return (cc.to_string(), country_name_en(cc).to_string());
            }
        }
    }

    // 3. Delimited unambiguous ISO-2 code tokens in remark (e.g., "[DE]", "NL-01", "| US |")
    const SAFE_CODES: &[&str] = &[
        "DE", "NL", "US", "GB", "UK", "FR", "FI", "SE", "CH", "TR", "CA", "SG", "JP", "KR", "AU",
        "PL", "ES", "AT", "BE", "DK", "CZ", "RO", "UA", "RU", "AE", "HK", "TW", "BR", "IE", "PT",
        "GR", "HU", "BG", "LV", "LT", "EE", "MD", "KZ", "GE", "IL", "ZA", "MX", "AR", "CL", "LU",
        "SK", "RS", "CY", "AL", "VN", "TH", "MY", "PH", "NZ",
    ];

    for token in remark.split(|c: char| !c.is_ascii_alphanumeric()) {
        if token.len() == 2 && token.chars().all(|c| c.is_ascii_alphabetic()) {
            let up = token.to_ascii_uppercase();
            if SAFE_CODES.contains(&up.as_str()) {
                let cc = if up == "UK" { "GB".to_string() } else { up };
                return (cc.clone(), country_name_en(&cc).to_string());
            }
        }
    }

    // 4. ccTLD fallback on hostname (e.g., node.example.de)
    if let Some(tld) = host.rsplit('.').next() {
        let up = tld.to_ascii_uppercase();
        if SAFE_CODES.contains(&up.as_str()) {
            let cc = if up == "UK" { "GB".to_string() } else { up };
            return (cc.clone(), country_name_en(&cc).to_string());
        }
    }

    ("XX".to_string(), "Unknown".to_string())
}

// ============================================================================
// SMALL HELPERS
// ============================================================================
fn build_common_query_params(
    q: &HashMap<String, String>,
    host: &str,
    extras: &[(&str, &str)],
) -> Value {
    let mut m = Map::new();
    for &(k, v) in extras {
        m.insert(k.into(), json!(v));
    }
    let host_hdr = q_get(q, &["host"]).unwrap_or("");
    let sni = q_get(q, &["sni", "peer", "serverName"])
        .filter(|s| !s.is_empty())
        .or_else(|| if !host_hdr.is_empty() { Some(host_hdr) } else { None })
        .unwrap_or(host);

    m.insert("hostHeader".into(), json!(host_hdr));
    m.insert("sni".into(), json!(sni));
    m.insert("path".into(), json!(q_get(q, &["path"]).unwrap_or("/")));
    m.insert(
        "headerType".into(),
        json!(q_get(q, &["headerType"]).unwrap_or("none")),
    );
    if let Some(sn) = q_get(q, &["serviceName"]) {
        m.insert("serviceName".into(), json!(sn));
    }
    if let Some(auth) = q_get(q, &["authority"]) {
        m.insert("authority".into(), json!(auth));
    }
    if let Some(mode) = q_get(q, &["mode"]) {
        m.insert("mode".into(), json!(mode));
    }
    if let Some(fp) = q_get(q, &["fp", "fingerprint"]) {
        m.insert("fp".into(), json!(fp));
    }
    if let Some(alpn) = q_get(q, &["alpn"]) {
        m.insert("alpn".into(), json!(alpn));
    }
    if let Some(pbk) = q_get(q, &["pbk", "publicKey"]) {
        m.insert("pbk".into(), json!(pbk));
    }
    if let Some(sid) = q_get(q, &["sid", "shortId"]) {
        m.insert("sid".into(), json!(sid));
    }
    if let Some(spx) = q_get(q, &["spx", "spiderX"]) {
        m.insert("spx".into(), json!(spx));
    }
    if let Some(seed) = q_get(q, &["seed"]) {
        m.insert("seed".into(), json!(seed));
    }
    let insecure = matches!(
        q_get(q, &["allowInsecure", "insecure", "skip-cert-verify"]).unwrap_or("0"),
        "1" | "true" | "yes"
    );
    m.insert("allowInsecure".into(), json!(insecure));
    Value::Object(m)
}

fn query_map(url: &Url) -> HashMap<String, String> {
    url.query_pairs()
        .map(|(k, v)| (k.into_owned(), v.into_owned()))
        .collect()
}

fn q_get<'a>(q: &'a HashMap<String, String>, keys: &[&str]) -> Option<&'a str> {
    for &k in keys {
        if let Some(v) = q.get(k) {
            let t = v.trim();
            if !t.is_empty() {
                return Some(t);
            }
        }
        // Case-insensitive fallback
        let low = k.to_ascii_lowercase();
        if let Some((_, v)) = q.iter().find(|(ek, _)| ek.to_ascii_lowercase() == low) {
            let t = v.trim();
            if !t.is_empty() {
                return Some(t);
            }
        }
    }
    None
}

fn normalize_transport(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "" | "tcp" | "raw" => "tcp".into(),
        "ws" | "websocket" => "ws".into(),
        "grpc" => "grpc".into(),
        "xhttp" | "splithttp" => "xhttp".into(),
        "httpupgrade" => "httpupgrade".into(),
        "kcp" | "mkcp" => "kcp".into(),
        "h2" | "http" => "xhttp".into(),
        other => other.to_string(),
    }
}

fn normalize_security(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "tls" | "xtls" | "1" | "true" => "tls".into(),
        "reality" => "reality".into(),
        _ => "none".into(),
    }
}

fn clean_host(raw: &str) -> String {
    raw.trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_string()
}

fn split_host_port(hp: &str) -> Option<(String, u16)> {
    let trimmed = hp.trim();
    if trimmed.starts_with('[') {
        let close = trimmed.find(']')?;
        let host = trimmed[1..close].to_string();
        let rest = trimmed[close + 1..].strip_prefix(':')?;
        let port = rest.parse::<u16>().ok()?;
        Some((host, port))
    } else {
        let (h, p) = trimmed.rsplit_once(':')?;
        let port = p.parse::<u16>().ok()?;
        Some((h.trim().to_string(), port))
    }
}

fn clean_remark(raw: &str, host: &str, port: u16) -> String {
    // Strip regional indicator flag emojis from display name so UI remains emoji-free
    let stripped: String = raw
        .chars()
        .filter(|&c| {
            let u = c as u32;
            !(0x1F1E6..=0x1F1FF).contains(&u)
                && !(0x1F300..=0x1FAFF).contains(&u)
                && !(0x2600..=0x27BF).contains(&u)
                && u != 0xFE0F
                && u != 0x200D
        })
        .collect();
    let clean = stripped.split_whitespace().collect::<Vec<_>>().join(" ");
    if clean.is_empty() {
        format!("{host}:{port}")
    } else {
        clean.chars().take(72).collect()
    }
}

fn json_str(obj: &Value, keys: &[&str]) -> Option<String> {
    for &k in keys {
        if let Some(v) = obj.get(k) {
            if let Some(s) = v.as_str() {
                let t = s.trim();
                if !t.is_empty() {
                    return Some(t.to_string());
                }
            } else if let Some(n) = v.as_i64() {
                return Some(n.to_string());
            }
        }
    }
    None
}

fn json_u16(obj: &Value, keys: &[&str]) -> Option<u16> {
    for &k in keys {
        if let Some(v) = obj.get(k) {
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

fn json_bool(obj: &Value, keys: &[&str]) -> bool {
    for &k in keys {
        if let Some(v) = obj.get(k) {
            if let Some(b) = v.as_bool() {
                return b;
            }
            if let Some(n) = v.as_i64() {
                return n != 0;
            }
            if let Some(s) = v.as_str() {
                if matches!(s.trim().to_ascii_lowercase().as_str(), "1" | "true" | "yes") {
                    return true;
                }
            }
        }
    }
    false
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((h << 4) | l);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn percent_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for b in input.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}