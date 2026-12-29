use crate::state::ProxyConfig;
use base64::engine::general_purpose::{STANDARD, STANDARD_NO_PAD, URL_SAFE, URL_SAFE_NO_PAD};
use base64::Engine;
use futures_util::StreamExt;
use rand::RngCore;
use serde_json::{json, Map, Value};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::time::Duration;
use url::Url;

pub const MAX_SUB_BYTES: usize = 10 * 1024 * 1024; // 10 MB hard cap
const MAX_REDIRECTS: usize = 5;
const FETCH_TIMEOUT_SECS: u64 = 20;

struct CountryEntry {
    code: &'static str,
    name: &'static str,
    aliases: &'static [&'static str],
}

const COUNTRIES: &[CountryEntry] = &[
    CountryEntry { code: "DE", name: "Germany", aliases: &["germany", "deutschland", "frankfurt", "berlin", "munich", "nuremberg", "falkenstein", "آلمان"] },
    CountryEntry { code: "FI", name: "Finland", aliases: &["finland", "helsinki", "tuusula", "فنلاند"] },
    CountryEntry { code: "TR", name: "Turkey", aliases: &["turkey", "turkiye", "türkiye", "istanbul", "ankara", "izmir", "ترکیه"] },
    CountryEntry { code: "NL", name: "Netherlands", aliases: &["netherlands", "holland", "amsterdam", "rotterdam", "هلند"] },
    CountryEntry { code: "US", name: "United States", aliases: &["united states", "usa", "america", "new york", "los angeles", "dallas", "miami", "seattle", "chicago", "san jose", "ashburn", "virginia", "california", "آمریکا"] },
    CountryEntry { code: "GB", name: "United Kingdom", aliases: &["united kingdom", "britain", "england", "london", "manchester", "انگلیس", "بریتانیا"] },
    CountryEntry { code: "FR", name: "France", aliases: &["france", "paris", "marseille", "strasbourg", "فرانسه"] },
    CountryEntry { code: "CA", name: "Canada", aliases: &["canada", "toronto", "montreal", "vancouver", "کانادا"] },
    CountryEntry { code: "SE", name: "Sweden", aliases: &["sweden", "stockholm", "سوئد"] },
    CountryEntry { code: "CH", name: "Switzerland", aliases: &["switzerland", "zurich", "zürich", "geneva", "سوئیس"] },
    CountryEntry { code: "SG", name: "Singapore", aliases: &["singapore", "سنگاپور"] },
    CountryEntry { code: "JP", name: "Japan", aliases: &["japan", "tokyo", "osaka", "ژاپن"] },
    CountryEntry { code: "KR", name: "South Korea", aliases: &["south korea", "korea", "seoul", "کره"] },
    CountryEntry { code: "AU", name: "Australia", aliases: &["australia", "sydney", "melbourne", "استرالیا"] },
    CountryEntry { code: "PL", name: "Poland", aliases: &["poland", "warsaw", "لهستان"] },
    CountryEntry { code: "IT", name: "Italy", aliases: &["italy", "milan", "rome", "ایتالیا"] },
    CountryEntry { code: "ES", name: "Spain", aliases: &["spain", "madrid", "barcelona", "اسپانیا"] },
    CountryEntry { code: "AT", name: "Austria", aliases: &["austria", "vienna", "اتریش"] },
    CountryEntry { code: "BE", name: "Belgium", aliases: &["belgium", "brussels", "بلژیک"] },
    CountryEntry { code: "NO", name: "Norway", aliases: &["norway", "oslo", "نروژ"] },
    CountryEntry { code: "DK", name: "Denmark", aliases: &["denmark", "copenhagen", "دانمارک"] },
    CountryEntry { code: "CZ", name: "Czechia", aliases: &["czech", "czechia", "prague", "چک"] },
    CountryEntry { code: "RO", name: "Romania", aliases: &["romania", "bucharest", "رومانی"] },
    CountryEntry { code: "UA", name: "Ukraine", aliases: &["ukraine", "kyiv", "kiev", "اوکراین"] },
    CountryEntry { code: "RU", name: "Russia", aliases: &["russia", "moscow", "saint petersburg", "روسیه"] },
    CountryEntry { code: "AE", name: "UAE", aliases: &["uae", "emirates", "dubai", "abu dhabi", "امارات", "دبی"] },
    CountryEntry { code: "IN", name: "India", aliases: &["india", "mumbai", "bangalore", "delhi", "هند"] },
    CountryEntry { code: "HK", name: "Hong Kong", aliases: &["hong kong", "hongkong", "هنگ کنگ"] },
    CountryEntry { code: "TW", name: "Taiwan", aliases: &["taiwan", "taipei", "تایوان"] },
    CountryEntry { code: "BR", name: "Brazil", aliases: &["brazil", "sao paulo", "برزیل"] },
    CountryEntry { code: "IE", name: "Ireland", aliases: &["ireland", "dublin", "ایرلند"] },
    CountryEntry { code: "PT", name: "Portugal", aliases: &["portugal", "lisbon", "پرتغال"] },
    CountryEntry { code: "GR", name: "Greece", aliases: &["greece", "athens", "یونان"] },
    CountryEntry { code: "HU", name: "Hungary", aliases: &["hungary", "budapest", "مجارستان"] },
    CountryEntry { code: "BG", name: "Bulgaria", aliases: &["bulgaria", "sofia", "بلغارستان"] },
    CountryEntry { code: "LV", name: "Latvia", aliases: &["latvia", "riga", "لتونی"] },
    CountryEntry { code: "LT", name: "Lithuania", aliases: &["lithuania", "vilnius", "لیتوانی"] },
    CountryEntry { code: "EE", name: "Estonia", aliases: &["estonia", "tallinn", "استونی"] },
    CountryEntry { code: "MD", name: "Moldova", aliases: &["moldova", "chisinau", "مولداوی"] },
    CountryEntry { code: "KZ", name: "Kazakhstan", aliases: &["kazakhstan", "almaty", "قزاقستان"] },
    CountryEntry { code: "AM", name: "Armenia", aliases: &["armenia", "yerevan", "ارمنستان"] },
    CountryEntry { code: "GE", name: "Georgia", aliases: &["georgia", "tbilisi", "گرجستان"] },
    CountryEntry { code: "IL", name: "Israel", aliases: &["israel", "tel aviv"] },
    CountryEntry { code: "ZA", name: "South Africa", aliases: &["south africa", "johannesburg"] },
    CountryEntry { code: "MX", name: "Mexico", aliases: &["mexico"] },
    CountryEntry { code: "AR", name: "Argentina", aliases: &["argentina", "buenos aires"] },
    CountryEntry { code: "CL", name: "Chile", aliases: &["chile", "santiago"] },
    CountryEntry { code: "LU", name: "Luxembourg", aliases: &["luxembourg", "لوکزامبورگ"] },
    CountryEntry { code: "IS", name: "Iceland", aliases: &["iceland", "reykjavik", "ایسلند"] },
    CountryEntry { code: "SK", name: "Slovakia", aliases: &["slovakia", "bratislava"] },
    CountryEntry { code: "RS", name: "Serbia", aliases: &["serbia", "belgrade"] },
    CountryEntry { code: "CY", name: "Cyprus", aliases: &["cyprus", "قبرس"] },
    CountryEntry { code: "AL", name: "Albania", aliases: &["albania", "tirana"] },
    CountryEntry { code: "IR", name: "Iran", aliases: &["iran", "tehran", "ایران"] },
    CountryEntry { code: "VN", name: "Vietnam", aliases: &["vietnam", "hanoi", "ho chi minh"] },
    CountryEntry { code: "TH", name: "Thailand", aliases: &["thailand", "bangkok"] },
    CountryEntry { code: "MY", name: "Malaysia", aliases: &["malaysia", "kuala lumpur"] },
    CountryEntry { code: "ID", name: "Indonesia", aliases: &["indonesia", "jakarta"] },
    CountryEntry { code: "PH", name: "Philippines", aliases: &["philippines", "manila"] },
    CountryEntry { code: "NZ", name: "New Zealand", aliases: &["new zealand", "auckland"] },
];

const AMBIGUOUS_ISO: &[&str] = &[
    "IN", "ID", "IS", "IT", "OR", "TO", "WS", "GR", "AL", "AM", "AT", "BE", "NO", "ME",
];

fn lookup_country(code: &str) -> Option<&'static str> {
    COUNTRIES
        .iter()
        .find(|c| c.code.eq_ignore_ascii_case(code))
        .map(|c| c.name)
}

fn contains_ascii_word(haystack: &str, needle: &str) -> bool {
    let h = haystack.as_bytes();
    let n = needle.as_bytes();
    if n.is_empty() || n.len() > h.len() {
        return false;
    }
    let mut start = 0;
    while let Some(pos) = haystack[start..].find(needle) {
        let abs = start + pos;
        let before_ok = abs == 0 || !h[abs - 1].is_ascii_alphabetic();
        let after_idx = abs + n.len();
        let after_ok = after_idx >= h.len() || !h[after_idx].is_ascii_alphabetic();
        if before_ok && after_ok {
            return true;
        }
        start = abs + 1;
    }
    false
}

pub fn detect_country(name: &str, host: &str) -> (String, String) {
    let combined = format!("{name} {host}");

    // 1. Unicode Regional Indicator Emoji Flag (e.g. 🇩🇪 -> DE)
    let chars: Vec<char> = combined.chars().collect();
    for i in 0..chars.len().saturating_sub(1) {
        let c1 = chars[i] as u32;
        let c2 = chars[i + 1] as u32;
        if (0x1F1E6..=0x1F1FF).contains(&c1) && (0x1F1E6..=0x1F1FF).contains(&c2) {
            let a = (b'A' + (c1 - 0x1F1E6) as u8) as char;
            let b = (b'A' + (c2 - 0x1F1E6) as u8) as char;
            let code = format!("{a}{b}");
            if let Some(cname) = lookup_country(&code) {
                return (code, cname.to_string());
            }
            return (code.clone(), code);
        }
    }

    // 2. Explicit country / city names (EN + FA)
    let lower = combined.to_lowercase();
    for entry in COUNTRIES {
        for alias in entry.aliases {
            if alias.is_ascii() && alias.bytes().all(|b| b.is_ascii_alphabetic() || b == b' ') {
                if contains_ascii_word(&lower, alias) {
                    return (entry.code.to_string(), entry.name.to_string());
                }
            } else if combined.contains(alias) || lower.contains(alias) {
                return (entry.code.to_string(), entry.name.to_string());
            }
        }
    }

    // 3. Explicit bracketed ISO code like [DE], (NL), | FI |
    let name_chars: Vec<char> = name.chars().collect();
    for i in 0..name_chars.len() {
        if matches!(name_chars[i], '[' | '(' | '|') {
            let mut j = i + 1;
            while j < name_chars.len() && name_chars[j].is_whitespace() {
                j += 1;
            }
            if j + 2 <= name_chars.len()
                && name_chars[j].is_ascii_uppercase()
                && name_chars[j + 1].is_ascii_uppercase()
            {
                let mut k = j + 2;
                while k < name_chars.len() && name_chars[k].is_whitespace() {
                    k += 1;
                }
                if k < name_chars.len() && matches!(name_chars[k], ']' | ')' | '|') {
                    let code = format!("{}{}", name_chars[j], name_chars[j + 1]);
                    if let Some(cname) = lookup_country(&code) {
                        return (code, cname.to_string());
                    }
                }
            }
        }
    }

    // 4. Standalone ISO2 token like "DE-01", "NL_2", "FI 110ms"
    for i in 0..name_chars.len().saturating_sub(1) {
        if name_chars[i].is_ascii_uppercase() && name_chars[i + 1].is_ascii_uppercase() {
            let prev_ok = i == 0
                || matches!(
                    name_chars[i - 1],
                    ' ' | '\t' | '-' | '_' | '|' | '/'
                );
            let next_ok = i + 2 == name_chars.len()
                || matches!(
                    name_chars[i + 2],
                    ' ' | '\t' | '-' | '_' | '|' | '/'
                )
                || name_chars[i + 2].is_ascii_digit();
            if prev_ok && next_ok {
                let code = format!("{}{}", name_chars[i], name_chars[i + 1]);
                if !AMBIGUOUS_ISO.contains(&code.as_str()) {
                    if let Some(cname) = lookup_country(&code) {
                        return (code, cname.to_string());
                    }
                }
            }
        }
    }

    // 5. UK shorthand -> GB
    if contains_ascii_word(&name.to_lowercase(), "uk") {
        return ("GB".to_string(), "United Kingdom".to_string());
    }

    ("XX".to_string(), "Unknown".to_string())
}

pub fn make_id(prefix: &str) -> String {
    let mut bytes = [0u8; 6];
    rand::thread_rng().fill_bytes(&mut bytes);
    format!("{}_{}", prefix, hex::encode(bytes))
}

pub fn decode_base64_flexible(input: &str) -> Option<String> {
    let cleaned: String = input
        .chars()
        .filter(|c| !c.is_whitespace())
        .map(|c| match c {
            '-' => '+',
            '_' => '/',
            other => other,
        })
        .collect();
    if cleaned.is_empty() {
        return None;
    }
    let pad = (4 - (cleaned.len() % 4)) % 4;
    let padded = format!("{}{}", cleaned, "=".repeat(pad));

    let bytes = STANDARD
        .decode(&padded)
        .or_else(|_| STANDARD_NO_PAD.decode(&cleaned))
        .or_else(|_| URL_SAFE.decode(&padded))
        .or_else(|_| URL_SAFE_NO_PAD.decode(&cleaned))
        .ok()?;
    String::from_utf8(bytes).ok()
}

pub fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| input.to_string())
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn percent_encode_component(input: &str) -> String {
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

// ============================================================================
// SUBSCRIPTION URL VALIDATION & FETCHING (SSRF + DNS CHECK + SIZE/REDIRECT CAP)
// ============================================================================
fn is_private_v4(ip: Ipv4Addr) -> bool {
    let o = ip.octets();
    ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || ip.is_unspecified()
        || ip.is_broadcast()
        || ip.is_multicast()
        || (o[0] == 100 && (64..=127).contains(&o[1])) // CGNAT 100.64.0.0/10
        || (o[0] == 192 && o[1] == 0 && (o[2] == 0 || o[2] == 2))
        || (o[0] == 198 && (o[1] == 18 || o[1] == 19))
        || o[0] >= 240
}

fn is_private_v6(ip: Ipv6Addr) -> bool {
    if let Some(v4) = ip.to_ipv4_mapped() {
        return is_private_v4(v4);
    }
    let segs = ip.segments();
    ip.is_loopback()
        || ip.is_unspecified()
        || ip.is_multicast()
        || (segs[0] & 0xfe00) == 0xfc00 // fc00::/7 ULA
        || (segs[0] & 0xffc0) == 0xfe80 // fe80::/10 link-local
}

pub fn is_private_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_private_v4(v4),
        IpAddr::V6(v6) => is_private_v6(v6),
    }
}

pub fn is_private_host(hostname: &str) -> bool {
    let h = hostname
        .trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_ascii_lowercase();
    if h.is_empty()
        || h == "localhost"
        || h.ends_with(".localhost")
        || h.ends_with(".local")
        || h.ends_with(".internal")
    {
        return true;
    }
    if let Ok(ip) = h.parse::<IpAddr>() {
        return is_private_ip(ip);
    }
    false
}

pub fn validate_subscription_url(raw_url: &str) -> Result<Url, String> {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() {
        return Err("Subscription URL is empty.".into());
    }
    let parsed = Url::parse(trimmed)
        .map_err(|_| "Invalid URL format. Expected https:// or http:// link.".to_string())?;
    let scheme = parsed.scheme();
    if scheme != "https" && scheme != "http" {
        return Err(format!(
            "Unsupported URL scheme \"{scheme}:\". Only http:// and https:// are allowed."
        ));
    }
    let host = parsed
        .host_str()
        .ok_or_else(|| "Subscription URL is missing a host.".to_string())?;
    if is_private_host(host) {
        return Err("Local or private network URLs are blocked for security.".into());
    }
    Ok(parsed)
}

pub fn infer_source_name(url_str: &str) -> String {
    let Ok(u) = Url::parse(url_str) else {
        return "Subscription".into();
    };
    let host = u.host_str().unwrap_or("Subscription");
    let host = host.strip_prefix("www.").unwrap_or(host);
    let segs: Vec<&str> = u.path().split('/').filter(|s| !s.is_empty()).collect();
    if host.contains("github") && segs.len() >= 2 {
        return format!("{}/{}", segs[0], segs[1])
            .chars()
            .take(32)
            .collect();
    }
    if let Some(last) = segs.last() {
        let stripped = last
            .trim_end_matches(".txt")
            .trim_end_matches(".yaml")
            .trim_end_matches(".yml")
            .trim_end_matches(".json");
        if !stripped.is_empty() && stripped.len() <= 24 {
            return stripped.to_string();
        }
    }
    host.chars().take(32).collect()
}

pub async fn fetch_subscription(url_str: &str) -> Result<String, String> {
    let mut current_url = validate_subscription_url(url_str)?;

    let client = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(FETCH_TIMEOUT_SECS))
        .user_agent("ArminNg/2.0.0 (Windows; Xray)")
        .build()
        .map_err(|e| format!("Failed to initialize HTTP client: {e}"))?;

    for redirect_count in 0..=MAX_REDIRECTS {
        let host = current_url
            .host_str()
            .ok_or_else(|| "Missing host".to_string())?
            .trim_start_matches('[')
            .trim_end_matches(']')
            .to_string();
        let port = current_url.port_or_known_default().unwrap_or(443);

        // Resolve DNS and block any private/loopback IP (SSRF protection)
        let addrs = tokio::net::lookup_host((host.as_str(), port))
            .await
            .map_err(|e| format!("DNS resolution failed for {host}: {e}"))?;
        let mut saw_addr = false;
        for addr in addrs {
            saw_addr = true;
            if is_private_ip(addr.ip()) {
                return Err(
                    "Resolved IP is in a private or loopback range and was blocked for security."
                        .into(),
                );
            }
        }
        if !saw_addr {
            return Err(format!("Could not resolve host {host}."));
        }

        let resp = client
            .get(current_url.clone())
            .header("Accept", "*/*")
            .send()
            .await
            .map_err(|e| {
                if e.is_timeout() {
                    "Subscription download timed out.".to_string()
                } else {
                    format!("Subscription request failed: {e}")
                }
            })?;

        let status = resp.status();
        if status.is_redirection() {
            if redirect_count >= MAX_REDIRECTS {
                return Err("Too many HTTP redirects while fetching subscription.".into());
            }
            let loc = resp
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| "Redirect response missing Location header.".to_string())?;
            let next = current_url
                .join(loc)
                .map_err(|_| "Invalid redirect URL.".to_string())?;
            current_url = validate_subscription_url(next.as_str())?;
            continue;
        }

        if !status.is_success() {
            return Err(format!("Server responded with HTTP {}", status.as_u16()));
        }

        if let Some(len) = resp.content_length() {
            if len as usize > MAX_SUB_BYTES {
                return Err(format!(
                    "Subscription exceeds {} MB size cap.",
                    MAX_SUB_BYTES / 1024 / 1024
                ));
            }
        }

        let mut stream = resp.bytes_stream();
        let mut body = Vec::new();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|e| format!("Error reading subscription stream: {e}"))?;
            if body.len() + chunk.len() > MAX_SUB_BYTES {
                return Err(format!(
                    "Subscription exceeded {} MB size cap.",
                    MAX_SUB_BYTES / 1024 / 1024
                ));
            }
            body.extend_from_slice(&chunk);
        }

        return Ok(String::from_utf8_lossy(&body).into_owned());
    }

    Err("Too many HTTP redirects while fetching subscription.".into())
}

// ============================================================================
// PROTOCOL PARSERS (vmess, vless, trojan, ss, hysteria2, Clash YAML, JSON)
// ============================================================================
fn val_to_string(v: Option<&Value>) -> String {
    match v {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        _ => String::new(),
    }
}

fn val_to_u16(v: Option<&Value>) -> Option<u16> {
    match v {
        Some(Value::Number(n)) => n.as_u64().and_then(|x| u16::try_from(x).ok()),
        Some(Value::String(s)) => s.trim().parse::<u16>().ok(),
        _ => None,
    }
}

fn val_to_bool(v: Option<&Value>) -> bool {
    match v {
        Some(Value::Bool(b)) => *b,
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
        Some(Value::String(s)) => matches!(s.trim().to_ascii_lowercase().as_str(), "1" | "true"),
        _ => false,
    }
}

fn parse_vmess_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let payload = uri.get(8..)?.trim();
    let json_str = decode_base64_flexible(payload)?;
    let obj: Value = serde_json::from_str(&json_str).ok()?;

    let host = val_to_string(obj.get("add")).trim().to_string();
    let port = val_to_u16(obj.get("port"))?;
    let uuid = val_to_string(obj.get("id")).trim().to_string();
    if host.is_empty() || port == 0 || uuid.is_empty() {
        return None;
    }

    let transport = {
        let t = val_to_string(obj.get("net")).trim().to_ascii_lowercase();
        if t.is_empty() { "tcp".to_string() } else { t }
    };
    let tls = if val_to_string(obj.get("tls"))
        .trim()
        .eq_ignore_ascii_case("tls")
    {
        "tls".to_string()
    } else {
        "none".to_string()
    };
    let ps = val_to_string(obj.get("ps")).trim().to_string();
    let name = if ps.is_empty() {
        format!("{host}:{port}")
    } else {
        ps
    };
    let (country_code, country_name) = detect_country(&name, &host);

    let alter_id = val_to_string(obj.get("aid")).parse::<i64>().unwrap_or(0);
    let security = {
        let s = val_to_string(obj.get("scy"));
        if s.is_empty() { "auto".to_string() } else { s }
    };
    let header_type = {
        let s = val_to_string(obj.get("type"));
        if s.is_empty() { "none".to_string() } else { s }
    };
    let h_host = val_to_string(obj.get("host"));
    let path = val_to_string(obj.get("path"));
    let sni = {
        let s = val_to_string(obj.get("sni"));
        if s.is_empty() { h_host.clone() } else { s }
    };
    let alpn: Vec<String> = val_to_string(obj.get("alpn"))
        .split(',')
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect();
    let fingerprint = val_to_string(obj.get("fp"));
    let allow_insecure =
        val_to_bool(obj.get("insecure")) || val_to_bool(obj.get("skipCertVerify"));

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        protocol: "vmess".to_string(),
        name,
        host,
        port,
        transport: transport.clone(),
        tls: tls.clone(),
        country_code,
        country_name,
        raw: uri.to_string(),
        parsed: json!({
            "uuid": uuid,
            "alterId": alter_id,
            "security": security,
            "network": transport,
            "headerType": header_type,
            "host": h_host,
            "path": path,
            "tls": tls,
            "sni": sni,
            "alpn": alpn,
            "fingerprint": fingerprint,
            "allowInsecure": allow_insecure,
        }),
        ping_ms: None,
        verified: false,
        last_tested_at: None,
    })
}

fn query_map(u: &Url) -> HashMap<String, String> {
    u.query_pairs()
        .map(|(k, v)| (k.into_owned(), v.into_owned()))
        .collect()
}

fn parse_vless_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let u = Url::parse(uri).ok()?;
    let uuid = percent_decode(u.username());
    let host = u
        .host_str()?
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_string();
    let port = u.port().unwrap_or(443);
    if uuid.is_empty() || host.is_empty() || port == 0 {
        return None;
    }

    let q = query_map(&u);
    let transport = q
        .get("type")
        .map(|s| s.to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "tcp".to_string());
    let security = q
        .get("security")
        .map(|s| s.to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "none".to_string());
    let frag = u
        .fragment()
        .map(percent_decode)
        .unwrap_or_default()
        .trim()
        .to_string();
    let name = if frag.is_empty() {
        format!("{host}:{port}")
    } else {
        frag
    };
    let (country_code, country_name) = detect_country(&name, &host);

    let q_host = q.get("host").cloned().unwrap_or_default();
    let sni = q
        .get("sni")
        .filter(|s| !s.is_empty())
        .cloned()
        .unwrap_or_else(|| q_host.clone());
    let alpn: Vec<String> = q
        .get("alpn")
        .map(|s| {
            s.split(',')
                .map(|x| x.trim().to_string())
                .filter(|x| !x.is_empty())
                .collect()
        })
        .unwrap_or_default();
    let allow_insecure = q.get("allowInsecure").map(|s| s == "1").unwrap_or(false)
        || q.get("insecure").map(|s| s == "1").unwrap_or(false);

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        protocol: "vless".to_string(),
        name,
        host,
        port,
        transport: transport.clone(),
        tls: security.clone(),
        country_code,
        country_name,
        raw: uri.to_string(),
        parsed: json!({
            "uuid": uuid,
            "encryption": q.get("encryption").cloned().unwrap_or_else(|| "none".to_string()),
            "flow": q.get("flow").cloned().unwrap_or_default(),
            "network": transport,
            "headerType": q.get("headerType").cloned().unwrap_or_else(|| "none".to_string()),
            "host": q_host,
            "path": q.get("path").map(|s| percent_decode(s)).unwrap_or_default(),
            "serviceName": q.get("serviceName").map(|s| percent_decode(s)).unwrap_or_default(),
            "mode": q.get("mode").cloned().unwrap_or_default(),
            "security": security,
            "sni": sni,
            "alpn": alpn,
            "fingerprint": q.get("fp").filter(|s| !s.is_empty()).cloned().unwrap_or_else(|| "chrome".to_string()),
            "pbk": q.get("pbk").cloned().unwrap_or_default(),
            "sid": q.get("sid").cloned().unwrap_or_default(),
            "spx": q.get("spx").map(|s| percent_decode(s)).unwrap_or_default(),
            "allowInsecure": allow_insecure,
        }),
        ping_ms: None,
        verified: false,
        last_tested_at: None,
    })
}

fn parse_trojan_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let u = Url::parse(uri).ok()?;
    let password = percent_decode(u.username());
    let host = u
        .host_str()?
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_string();
    let port = u.port().unwrap_or(443);
    if password.is_empty() || host.is_empty() || port == 0 {
        return None;
    }

    let q = query_map(&u);
    let transport = q
        .get("type")
        .map(|s| s.to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "tcp".to_string());
    let security = q
        .get("security")
        .map(|s| s.to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "tls".to_string());
    let frag = u
        .fragment()
        .map(percent_decode)
        .unwrap_or_default()
        .trim()
        .to_string();
    let name = if frag.is_empty() {
        format!("{host}:{port}")
    } else {
        frag
    };
    let (country_code, country_name) = detect_country(&name, &host);

    let q_host = q.get("host").cloned().unwrap_or_default();
    let sni = q
        .get("sni")
        .or_else(|| q.get("peer"))
        .or_else(|| q.get("host"))
        .filter(|s| !s.is_empty())
        .cloned()
        .unwrap_or_else(|| host.clone());
    let alpn: Vec<String> = q
        .get("alpn")
        .map(|s| {
            s.split(',')
                .map(|x| x.trim().to_string())
                .filter(|x| !x.is_empty())
                .collect()
        })
        .unwrap_or_default();
    let allow_insecure = q.get("allowInsecure").map(|s| s == "1").unwrap_or(false)
        || q.get("insecure").map(|s| s == "1").unwrap_or(false);

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        protocol: "trojan".to_string(),
        name,
        host,
        port,
        transport: transport.clone(),
        tls: security.clone(),
        country_code,
        country_name,
        raw: uri.to_string(),
        parsed: json!({
            "password": password,
            "network": transport,
            "headerType": q.get("headerType").cloned().unwrap_or_else(|| "none".to_string()),
            "host": q_host,
            "path": q.get("path").map(|s| percent_decode(s)).unwrap_or_default(),
            "serviceName": q.get("serviceName").map(|s| percent_decode(s)).unwrap_or_default(),
            "security": security,
            "sni": sni,
            "alpn": alpn,
            "fingerprint": q.get("fp").cloned().unwrap_or_default(),
            "pbk": q.get("pbk").cloned().unwrap_or_default(),
            "sid": q.get("sid").cloned().unwrap_or_default(),
            "allowInsecure": allow_insecure,
        }),
        ping_ms: None,
        verified: false,
        last_tested_at: None,
    })
}

fn split_host_port(host_port: &str) -> (String, u16) {
    let s = host_port.trim();
    if let Some(rest) = s.strip_prefix('[') {
        if let Some(end) = rest.find(']') {
            let host = rest[..end].to_string();
            let port = rest[end + 1..]
                .strip_prefix(':')
                .and_then(|p| p.parse::<u16>().ok())
                .unwrap_or(0);
            return (host, port);
        }
        return (String::new(), 0);
    }
    if let Some(idx) = s.rfind(':') {
        let host = s[..idx].to_string();
        let port = s[idx + 1..].parse::<u16>().unwrap_or(0);
        return (host, port);
    }
    (s.to_string(), 0)
}

fn parse_shadowsocks_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let without_scheme = uri.get(5..)?.trim();
    let (before_hash, raw_name) = match without_scheme.find('#') {
        Some(idx) => (
            &without_scheme[..idx],
            percent_decode(&without_scheme[idx + 1..]).trim().to_string(),
        ),
        None => (without_scheme, String::new()),
    };
    let main_part = match before_hash.find('?') {
        Some(idx) => &before_hash[..idx],
        None => before_hash,
    };

    let (method, password, host, port) = if let Some(at_idx) = main_part.rfind('@') {
        let user_raw = &main_part[..at_idx];
        let host_port = &main_part[at_idx + 1..];
        let mut user_info = percent_decode(user_raw);
        if !user_info.contains(':') {
            user_info = decode_base64_flexible(user_raw)?;
        }
        let colon = user_info.find(':')?;
        let method = user_info[..colon].to_string();
        let password = user_info[colon + 1..].to_string();
        let (host, port) = split_host_port(host_port);
        (method, password, host, port)
    } else {
        let decoded = decode_base64_flexible(main_part)?;
        let at_idx = decoded.rfind('@')?;
        let user_info = &decoded[..at_idx];
        let host_port = &decoded[at_idx + 1..];
        let colon = user_info.find(':')?;
        let method = user_info[..colon].to_string();
        let password = user_info[colon + 1..].to_string();
        let (host, port) = split_host_port(host_port);
        (method, password, host, port)
    };

    if method.is_empty() || host.is_empty() || port == 0 {
        return None;
    }

    let name = if raw_name.is_empty() {
        format!("{host}:{port}")
    } else {
        raw_name
    };
    let (country_code, country_name) = detect_country(&name, &host);

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        protocol: "ss".to_string(),
        name,
        host,
        port,
        transport: "tcp".to_string(),
        tls: "none".to_string(),
        country_code,
        country_name,
        raw: uri.to_string(),
        parsed: json!({
            "method": method,
            "password": password,
        }),
        ping_ms: None,
        verified: false,
        last_tested_at: None,
    })
}

fn parse_hysteria2_uri(uri: &str, source_id: &str) -> Option<ProxyConfig> {
    let normalized = if uri.len() >= 6 && uri[..6].eq_ignore_ascii_case("hy2://") {
        format!("hysteria2://{}", &uri[6..])
    } else {
        uri.to_string()
    };
    let u = Url::parse(&normalized).ok()?;
    let auth = {
        let mut s = percent_decode(u.username());
        if let Some(pw) = u.password() {
            s.push(':');
            s.push_str(&percent_decode(pw));
        }
        s
    };
    let host = u
        .host_str()?
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_string();
    let port = u.port().unwrap_or(443);
    if host.is_empty() || port == 0 {
        return None;
    }

    let q = query_map(&u);
    let frag = u
        .fragment()
        .map(percent_decode)
        .unwrap_or_default()
        .trim()
        .to_string();
    let name = if frag.is_empty() {
        format!("{host}:{port}")
    } else {
        frag
    };
    let (country_code, country_name) = detect_country(&name, &host);

    let sni = q
        .get("sni")
        .filter(|s| !s.is_empty())
        .cloned()
        .unwrap_or_else(|| host.clone());
    let allow_insecure = q.get("insecure").map(|s| s == "1").unwrap_or(false)
        || q.get("allowInsecure").map(|s| s == "1").unwrap_or(false);

    Some(ProxyConfig {
        id: make_id("cfg"),
        source_id: source_id.to_string(),
        protocol: "hysteria2".to_string(),
        name,
        host,
        port,
        transport: "quic".to_string(),
        tls: "tls".to_string(),
        country_code,
        country_name,
        raw: uri.to_string(),
        parsed: json!({
            "password": auth,
            "sni": sni,
            "obfs": q.get("obfs").cloned().unwrap_or_default(),
            "obfsPassword": q.get("obfs-password").cloned().unwrap_or_default(),
            "allowInsecure": allow_insecure,
            "pinSHA256": q.get("pinSHA256").cloned().unwrap_or_default(),
        }),
        ping_ms: None,
        verified: false,
        last_tested_at: None,
    })
}

pub fn parse_single_uri(line: &str, source_id: &str) -> Option<ProxyConfig> {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("vmess://") {
        parse_vmess_uri(trimmed, source_id)
    } else if lower.starts_with("vless://") {
        parse_vless_uri(trimmed, source_id)
    } else if lower.starts_with("trojan://") {
        parse_trojan_uri(trimmed, source_id)
    } else if lower.starts_with("ss://") {
        parse_shadowsocks_uri(trimmed, source_id)
    } else if lower.starts_with("hy2://") || lower.starts_with("hysteria2://") {
        parse_hysteria2_uri(trimmed, source_id)
    } else {
        None
    }
}

// ============================================================================
// CLASH YAML PARSER (flow `{ ... }` and block-style `proxies:` sections)
// ============================================================================
fn clean_yaml_scalar(raw: &str) -> Value {
    let v = raw.trim();
    if v.len() >= 2
        && ((v.starts_with('"') && v.ends_with('"')) || (v.starts_with('\'') && v.ends_with('\'')))
    {
        return Value::String(v[1..v.len() - 1].to_string());
    }
    if v == "true" {
        return Value::Bool(true);
    }
    if v == "false" {
        return Value::Bool(false);
    }
    if !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()) {
        if let Ok(n) = v.parse::<i64>() {
            return Value::Number(n.into());
        }
    }
    Value::String(v.to_string())
}

fn parse_inline_yaml_object(input: &str) -> Value {
    let trimmed = input.trim();
    let inner = trimmed
        .strip_prefix('{')
        .unwrap_or(trimmed)
        .strip_suffix('}')
        .unwrap_or(trimmed);

    let mut map = Map::new();
    let mut key = String::new();
    let mut val = String::new();
    let mut in_key = true;
    let mut quote: Option<char> = None;
    let mut depth: i32 = 0;
    let mut prev_backslash = false;

    let commit = |map: &mut Map<String, Value>,
                  key: &mut String,
                  val: &mut String,
                  in_key: &mut bool| {
        let k = key
            .trim()
            .trim_matches(|c| c == '"' || c == '\'')
            .to_string();
        let v_str = val.trim();
        if !k.is_empty() {
            let parsed_val = if v_str.starts_with('{') && v_str.ends_with('}') {
                parse_inline_yaml_object(v_str)
            } else {
                clean_yaml_scalar(v_str)
            };
            map.insert(k, parsed_val);
        }
        key.clear();
        val.clear();
        *in_key = true;
    };

    for ch in inner.chars() {
        if let Some(q) = quote {
            if ch == q && !prev_backslash {
                quote = None;
            }
            if in_key {
                key.push(ch);
            } else {
                val.push(ch);
            }
            prev_backslash = ch == '\\' && !prev_backslash;
            continue;
        }
        prev_backslash = false;

        if ch == '"' || ch == '\'' {
            quote = Some(ch);
            if in_key {
                key.push(ch);
            } else {
                val.push(ch);
            }
            continue;
        }

        if ch == '{' || ch == '[' {
            depth += 1;
        } else if ch == '}' || ch == ']' {
            depth = (depth - 1).max(0);
        }

        if depth == 0 && ch == ':' && in_key {
            in_key = false;
            continue;
        }
        if depth == 0 && ch == ',' {
            commit(&mut map, &mut key, &mut val, &mut in_key);
            continue;
        }
        if in_key {
            key.push(ch);
        } else {
            val.push(ch);
        }
    }
    commit(&mut map, &mut key, &mut val, &mut in_key);
    Value::Object(map)
}

fn has_proxies_section(text: &str) -> bool {
    text.lines().any(|line| {
        let t = line.trim_end();
        t.len() >= 8
            && t[..7].eq_ignore_ascii_case("proxies")
            && t[7..].trim_start().starts_with(':')
    })
}

fn parse_clash_yaml(text: &str, source_id: &str) -> Vec<ProxyConfig> {
    if !has_proxies_section(text) {
        return Vec::new();
    }

    let mut raw_objects: Vec<Value> = Vec::new();
    let mut in_proxies = false;
    let mut current: Option<Map<String, Value>> = None;
    let mut sub_key: Option<String> = None;

    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }

        let indent = line.bytes().take_while(|b| *b == b' ' || *b == b'\t').count();
        if indent == 0
            && trimmed.len() >= 8
            && trimmed[..7].eq_ignore_ascii_case("proxies")
            && trimmed[7..].trim_start().starts_with(':')
        {
            in_proxies = true;
            continue;
        }

        if in_proxies && indent == 0 && !trimmed.starts_with('-') {
            break;
        }
        if !in_proxies {
            continue;
        }

        if let Some(after_dash) = trimmed.strip_prefix('-') {
            let rest = after_dash.trim();
            if rest.starts_with('{') && rest.ends_with('}') {
                if let Some(cur) = current.take() {
                    raw_objects.push(Value::Object(cur));
                }
                raw_objects.push(parse_inline_yaml_object(rest));
                sub_key = None;
                continue;
            }
            if !rest.is_empty() {
                if let Some(cur) = current.take() {
                    raw_objects.push(Value::Object(cur));
                }
                let mut map = Map::new();
                if let Some((k, v)) = rest.split_once(':') {
                    map.insert(k.trim().to_string(), clean_yaml_scalar(v));
                }
                current = Some(map);
                sub_key = None;
                continue;
            }
        }

        if let Some(cur) = current.as_mut() {
            if let Some((k_raw, v_raw)) = trimmed.split_once(':') {
                let k = k_raw.trim().to_string();
                let v_str = v_raw.trim();
                if indent >= 6 {
                    if let Some(ref sk) = sub_key {
                        if let Some(Value::Object(sub_map)) = cur.get_mut(sk) {
                            let val = if v_str.starts_with('{') && v_str.ends_with('}') {
                                parse_inline_yaml_object(v_str)
                            } else {
                                clean_yaml_scalar(v_str)
                            };
                            sub_map.insert(k, val);
                            continue;
                        }
                    }
                }
                if v_str.is_empty() {
                    cur.insert(k.clone(), Value::Object(Map::new()));
                    sub_key = Some(k);
                } else {
                    let val = if v_str.starts_with('{') && v_str.ends_with('}') {
                        parse_inline_yaml_object(v_str)
                    } else {
                        clean_yaml_scalar(v_str)
                    };
                    cur.insert(k, val);
                    sub_key = None;
                }
            }
        }
    }

    if let Some(cur) = current {
        raw_objects.push(Value::Object(cur));
    }

    raw_objects
        .iter()
        .filter_map(|p| clash_proxy_to_config(p, source_id))
        .collect()
}

fn clash_proxy_to_config(p: &Value, source_id: &str) -> Option<ProxyConfig> {
    let ptype = val_to_string(p.get("type")).trim().to_ascii_lowercase();
    let host = val_to_string(p.get("server")).trim().to_string();
    let port = val_to_u16(p.get("port"))?;
    if ptype.is_empty() || host.is_empty() || port == 0 {
        return None;
    }

    let raw_name = val_to_string(p.get("name")).trim().to_string();
    let name = if raw_name.is_empty() {
        format!("{host}:{port}")
    } else {
        raw_name
    };
    let (country_code, country_name) = detect_country(&name, &host);
    let ws_opts = p.get("ws-opts");
    let grpc_opts = p.get("grpc-opts");
    let reality_opts = p.get("reality-opts");

    let ws_host = ws_opts
        .and_then(|w| w.get("headers"))
        .and_then(|h| h.get("Host").or_else(|| h.get("host")))
        .map(|v| val_to_string(Some(v)))
        .unwrap_or_default();
    let ws_path = ws_opts
        .and_then(|w| w.get("path"))
        .map(|v| val_to_string(Some(v)))
        .unwrap_or_default();
    let grpc_svc = grpc_opts
        .and_then(|g| g.get("grpc-service-name"))
        .map(|v| val_to_string(Some(v)))
        .unwrap_or_default();
    let skip_cert = val_to_bool(p.get("skip-cert-verify"));
    let fp = val_to_string(p.get("client-fingerprint"));
    let enc_name = percent_encode_component(&name);

    match ptype.as_str() {
        "vmess" => {
            let uuid = val_to_string(p.get("uuid"));
            if uuid.is_empty() {
                return None;
            }
            let transport = {
                let n = val_to_string(p.get("network")).to_ascii_lowercase();
                if n.is_empty() { "tcp".to_string() } else { n }
            };
            let tls = if val_to_bool(p.get("tls")) {
                "tls".to_string()
            } else {
                "none".to_string()
            };
            let sni = {
                let a = val_to_string(p.get("servername"));
                if !a.is_empty() {
                    a
                } else {
                    val_to_string(p.get("sni"))
                }
            };
            let h_host = if !ws_host.is_empty() {
                ws_host
            } else {
                sni.clone()
            };
            let scy = {
                let c = val_to_string(p.get("cipher"));
                if c.is_empty() { "auto".to_string() } else { c }
            };
            let alter_id = val_to_string(p.get("alterId")).parse::<i64>().unwrap_or(0);

            Some(ProxyConfig {
                id: make_id("cfg"),
                source_id: source_id.to_string(),
                protocol: "vmess".to_string(),
                name,
                host: host.clone(),
                port,
                transport: transport.clone(),
                tls: tls.clone(),
                country_code,
                country_name,
                raw: format!("clash-vmess://{uuid}@{host}:{port}#{enc_name}"),
                parsed: json!({
                    "uuid": uuid,
                    "alterId": alter_id,
                    "security": scy,
                    "network": transport,
                    "headerType": "none",
                    "host": h_host,
                    "path": ws_path,
                    "tls": tls,
                    "sni": sni,
                    "alpn": [],
                    "fingerprint": fp,
                    "allowInsecure": skip_cert,
                }),
                ping_ms: None,
                verified: false,
                last_tested_at: None,
            })
        }
        "vless" => {
            let uuid = val_to_string(p.get("uuid"));
            if uuid.is_empty() {
                return None;
            }
            let transport = {
                let n = val_to_string(p.get("network")).to_ascii_lowercase();
                if n.is_empty() { "tcp".to_string() } else { n }
            };
            let pbk = reality_opts
                .and_then(|r| r.get("public-key"))
                .map(|v| val_to_string(Some(v)))
                .unwrap_or_default();
            let sid = reality_opts
                .and_then(|r| r.get("short-id"))
                .map(|v| val_to_string(Some(v)))
                .unwrap_or_default();
            let security = if !pbk.is_empty() {
                "reality".to_string()
            } else if val_to_bool(p.get("tls")) {
                "tls".to_string()
            } else {
                "none".to_string()
            };
            let sni = {
                let a = val_to_string(p.get("servername"));
                if !a.is_empty() {
                    a
                } else {
                    val_to_string(p.get("sni"))
                }
            };
            let h_host = if !ws_host.is_empty() {
                ws_host
            } else {
                sni.clone()
            };

            Some(ProxyConfig {
                id: make_id("cfg"),
                source_id: source_id.to_string(),
                protocol: "vless".to_string(),
                name,
                host: host.clone(),
                port,
                transport: transport.clone(),
                tls: security.clone(),
                country_code,
                country_name,
                raw: format!("clash-vless://{uuid}@{host}:{port}#{enc_name}"),
                parsed: json!({
                    "uuid": uuid,
                    "encryption": "none",
                    "flow": val_to_string(p.get("flow")),
                    "network": transport,
                    "headerType": "none",
                    "host": h_host,
                    "path": ws_path,
                    "serviceName": grpc_svc,
                    "mode": "",
                    "security": security,
                    "sni": sni,
                    "alpn": [],
                    "fingerprint": if fp.is_empty() { "chrome".to_string() } else { fp },
                    "pbk": pbk,
                    "sid": sid,
                    "spx": "",
                    "allowInsecure": skip_cert,
                }),
                ping_ms: None,
                verified: false,
                last_tested_at: None,
            })
        }
        "trojan" => {
            let password = val_to_string(p.get("password"));
            if password.is_empty() {
                return None;
            }
            let transport = {
                let n = val_to_string(p.get("network")).to_ascii_lowercase();
                if n.is_empty() { "tcp".to_string() } else { n }
            };
            let sni = {
                let a = val_to_string(p.get("sni"));
                let b = val_to_string(p.get("servername"));
                if !a.is_empty() {
                    a
                } else if !b.is_empty() {
                    b
                } else {
                    host.clone()
                }
            };
            let h_host = if !ws_host.is_empty() {
                ws_host
            } else {
                sni.clone()
            };
            let enc_pw = percent_encode_component(&password);

            Some(ProxyConfig {
                id: make_id("cfg"),
                source_id: source_id.to_string(),
                protocol: "trojan".to_string(),
                name,
                host: host.clone(),
                port,
                transport: transport.clone(),
                tls: "tls".to_string(),
                country_code,
                country_name,
                raw: format!("clash-trojan://{enc_pw}@{host}:{port}#{enc_name}"),
                parsed: json!({
                    "password": password,
                    "network": transport,
                    "headerType": "none",
                    "host": h_host,
                    "path": ws_path,
                    "serviceName": grpc_svc,
                    "security": "tls",
                    "sni": sni,
                    "alpn": [],
                    "fingerprint": fp,
                    "allowInsecure": skip_cert,
                }),
                ping_ms: None,
                verified: false,
                last_tested_at: None,
            })
        }
        "ss" | "shadowsocks" => {
            let cipher = val_to_string(p.get("cipher"));
            let password = val_to_string(p.get("password"));
            if cipher.is_empty() || password.is_empty() {
                return None;
            }
            Some(ProxyConfig {
                id: make_id("cfg"),
                source_id: source_id.to_string(),
                protocol: "ss".to_string(),
                name,
                host: host.clone(),
                port,
                transport: "tcp".to_string(),
                tls: "none".to_string(),
                country_code,
                country_name,
                raw: format!("clash-ss://{cipher}@{host}:{port}#{enc_name}"),
                parsed: json!({
                    "method": cipher,
                    "password": password,
                }),
                ping_ms: None,
                verified: false,
                last_tested_at: None,
            })
        }
        "hysteria2" | "hy2" => {
            let password = val_to_string(p.get("password"));
            if password.is_empty() {
                return None;
            }
            let sni = {
                let s = val_to_string(p.get("sni"));
                if s.is_empty() { host.clone() } else { s }
            };
            let enc_pw = percent_encode_component(&password);

            Some(ProxyConfig {
                id: make_id("cfg"),
                source_id: source_id.to_string(),
                protocol: "hysteria2".to_string(),
                name,
                host: host.clone(),
                port,
                transport: "quic".to_string(),
                tls: "tls".to_string(),
                country_code,
                country_name,
                raw: format!("hy2://{enc_pw}@{host}:{port}#{enc_name}"),
                parsed: json!({
                    "password": password,
                    "sni": sni,
                    "obfs": val_to_string(p.get("obfs")),
                    "obfsPassword": val_to_string(p.get("obfs-password")),
                    "allowInsecure": skip_cert,
                }),
                ping_ms: None,
                verified: false,
                last_tested_at: None,
            })
        }
        _ => None,
    }
}

// ============================================================================
// MASTER SUBSCRIPTION / FILE CONTENT PARSER
// ============================================================================
pub fn parse_subscription_content(raw_text: &str, source_id: &str) -> Vec<ProxyConfig> {
    let text = raw_text.trim();
    if text.is_empty() {
        return Vec::new();
    }

    let mut results = Vec::new();
    let mut seen = HashSet::new();

    fn push_unique(
        results: &mut Vec<ProxyConfig>,
        seen: &mut HashSet<String>,
        node: Option<ProxyConfig>,
    ) {
        if let Some(n) = node {
            let key = format!("{}|{}|{}|{}|{}", n.protocol, n.host, n.port, n.name, n.raw);
            if seen.insert(key) {
                results.push(n);
            }
        }
    }

    // 1. JSON array or Clash JSON
    if text.starts_with('[') || text.starts_with('{') {
        if let Ok(json_val) = serde_json::from_str::<Value>(text) {
            if let Some(arr) = json_val.as_array() {
                for item in arr {
                    if let Some(s) = item.as_str() {
                        push_unique(&mut results, &mut seen, parse_single_uri(s, source_id));
                    } else if item.is_object() {
                        if let Some(raw) = item.get("raw").and_then(|v| v.as_str()) {
                            push_unique(&mut results, &mut seen, parse_single_uri(raw, source_id));
                        } else {
                            push_unique(&mut results, &mut seen, clash_proxy_to_config(item, source_id));
                        }
                    }
                }
                if !results.is_empty() {
                    return results;
                }
            } else if let Some(proxies) = json_val.get("proxies").and_then(|v| v.as_array()) {
                for p in proxies {
                    push_unique(&mut results, &mut seen, clash_proxy_to_config(p, source_id));
                }
                if !results.is_empty() {
                    return results;
                }
            }
        }
    }

    // 2. Clash YAML
    if has_proxies_section(text) {
        let yaml_nodes = parse_clash_yaml(text, source_id);
        if !yaml_nodes.is_empty() {
            for n in yaml_nodes {
                push_unique(&mut results, &mut seen, Some(n));
            }
            return results;
        }
    }

    // 3. Direct URI lines
    for line in text.lines() {
        push_unique(&mut results, &mut seen, parse_single_uri(line, source_id));
    }
    if !results.is_empty() {
        return results;
    }

    // 4. Base64-encoded subscription body
    let looks_b64 = text.len() >= 16
        && text
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'/' | b'=' | b'_' | b'-') || b.is_ascii_whitespace());
    if looks_b64 {
        if let Some(decoded) = decode_base64_flexible(text) {
            let low = decoded.to_ascii_lowercase();
            if low.contains("vmess://")
                || low.contains("vless://")
                || low.contains("trojan://")
                || low.contains("ss://")
                || low.contains("hy2://")
                || low.contains("hysteria2://")
            {
                for line in decoded.lines() {
                    push_unique(&mut results, &mut seen, parse_single_uri(line, source_id));
                }
            } else if has_proxies_section(&decoded) {
                for n in parse_clash_yaml(&decoded, source_id) {
                    push_unique(&mut results, &mut seen, Some(n));
                }
            }
        }
    }

    results
}
