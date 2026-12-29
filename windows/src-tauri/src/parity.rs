//! Pure Android->Windows parity logic (no I/O): next-node selection,
//! speed-test budget/math (mirrors Android SpeedTest.kt caps), private-host
//! detection and bypass-domain sanitizing. Unit-tested below.

use std::collections::HashSet;

// --- Speed test budget: identical to Android SpeedTest.kt (1.2.2+) ---
pub const SPEED_TOTAL_BUDGET_BYTES: u64 = 1_000_000;
pub const SPEED_WARMUP_BYTES: u64 = 25_000;
pub const SPEED_DOWNLOAD_STREAMS: u64 = 2;
pub const SPEED_DOWNLOAD_STREAM_BYTES: u64 = 225_000;
pub const SPEED_UPLOAD_STREAMS: u64 = 2;
pub const SPEED_UPLOAD_STREAM_BYTES: u64 = 225_000;
pub const SPEED_MIN_MEASURED_BYTES: u64 = 50_000;
pub const SPEED_ROUND_DEADLINE_MS: u64 = 12_000;
pub const SPEED_SERVER_HOST: &str = "speed.cloudflare.com";
pub const SPEED_STREAM_HOSTS: [&str; 2] = ["t0.speed.cloudflare.com", "t1.speed.cloudflare.com"];

pub fn speed_planned_total_bytes() -> u64 {
    SPEED_WARMUP_BYTES
        + SPEED_DOWNLOAD_STREAMS * SPEED_DOWNLOAD_STREAM_BYTES
        + SPEED_UPLOAD_STREAMS * SPEED_UPLOAD_STREAM_BYTES
}

/// Megabits/sec for `bytes` moved in `duration_ms`; 0 when invalid.
pub fn mbps(bytes: u64, duration_ms: u64) -> f64 {
    if bytes == 0 || duration_ms == 0 {
        return 0.0;
    }
    bytes as f64 * 8.0 / (duration_ms as f64 / 1000.0) / 1_000_000.0
}

/// Aggregate parallel streams: total bytes over the wall-clock window from
/// earliest first-byte to latest finish (Android aggregateMbps).
pub fn aggregate_mbps(samples: &[(u64, u64, u64)]) -> f64 {
    // (bytes, first_byte_ms, end_ms)
    let usable: Vec<&(u64, u64, u64)> = samples
        .iter()
        .filter(|(b, first, end)| *b > 0 && end > first)
        .collect();
    if usable.is_empty() {
        return 0.0;
    }
    let bytes: u64 = usable.iter().map(|s| s.0).sum();
    let window = usable.iter().map(|s| s.2).max().unwrap()
        - usable.iter().map(|s| s.1).min().unwrap();
    mbps(bytes, window)
}

/// Pick the next node: best verified ping first, then any unverified,
/// always excluding current/failed ids. `None` = no candidate (caller must
/// leave the current attempt untouched and report honestly).
pub fn pick_next_id(
    candidates: &[(String, bool, Option<u64>)],
    exclude: &HashSet<String>,
) -> Option<String> {
    candidates
        .iter()
        .filter(|(id, verified, ping)| {
            !exclude.contains(id) && *verified && ping.map(|p| p > 0).unwrap_or(false)
        })
        .min_by_key(|(_, _, ping)| ping.unwrap_or(u64::MAX))
        .map(|(id, _, _)| id.clone())
        .or_else(|| {
            candidates
                .iter()
                .filter(|(id, _, _)| !exclude.contains(id))
                .map(|(id, _, _)| id.clone())
                .next()
        })
}

/// True for loopback/private/link-local IP literals and localhost names
/// (Android skipPrivateHosts).
pub fn is_private_host(host: &str) -> bool {
    let h = host.trim().trim_matches(|c| c == '[' || c == ']').to_ascii_lowercase();
    if h == "localhost" || h.ends_with(".local") || h.ends_with(".lan") || h == "::1" {
        return true;
    }
    if let Ok(ip) = h.parse::<std::net::IpAddr>() {
        return match ip {
            std::net::IpAddr::V4(v4) => {
                v4.is_private() || v4.is_loopback() || v4.is_link_local() || v4.is_unspecified()
            }
            std::net::IpAddr::V6(v6) => {
                v6.is_loopback() || v6.is_unspecified() || (v6.segments()[0] & 0xfe00) == 0xfc00
                    || (v6.segments()[0] & 0xffc0) == 0xfe80
            }
        };
    }
    false
}

/// Normalize user bypass-domain input (comma/space/newline separated, with
/// or without scheme/`*.`/`domain:` prefixes) into Xray `domain:` rules.
pub fn sanitize_bypass_domains(raw: &[String]) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for item in raw {
        for part in item.split(|c: char| c == ',' || c.is_whitespace()) {
            let mut d = part.trim().to_ascii_lowercase();
            for prefix in ["https://", "http://", "domain:", "*."] {
                if let Some(rest) = d.strip_prefix(prefix) {
                    d = rest.to_string();
                }
            }
            d = d.split('/').next().unwrap_or("").trim_matches('.').to_string();
            if d.len() >= 3
                && d.contains('.')
                && d.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '.')
                && !out.contains(&d)
            {
                out.push(d);
            }
        }
    }
    out.truncate(200);
    out
}

/// DNS server list for a preset, mirroring Android DnsPreset + custom DoH:
/// custom DoH (https, no whitespace) first, then preset DoH.
pub fn dns_servers(preset: &str, custom_doh: &str, legacy_ip: &str) -> Vec<String> {
    let preset_doh = match preset {
        "google" => "https://8.8.8.8/dns-query",
        "quad9" => "https://9.9.9.9/dns-query",
        "adguard" => "https://94.140.14.14/dns-query",
        "custom" => "",
        _ => "https://1.1.1.1/dns-query",
    };
    let clean = custom_doh.trim();
    let clean = if clean.starts_with("https://") && !clean.chars().any(char::is_whitespace) {
        clean
    } else {
        ""
    };
    let mut out: Vec<String> = Vec::new();
    if !clean.is_empty() {
        out.push(clean.to_string());
    }
    if !preset_doh.is_empty() && preset_doh != clean {
        out.push(preset_doh.to_string());
    }
    if out.is_empty() {
        let legacy = legacy_ip.trim();
        out.push(if legacy.is_empty() { "1.1.1.1".into() } else { legacy.to_string() });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cands() -> Vec<(String, bool, Option<u64>)> {
        vec![
            ("a".into(), true, Some(120)),
            ("b".into(), true, Some(80)),
            ("c".into(), false, None),
            ("d".into(), true, Some(200)),
        ]
    }

    #[test]
    fn next_picks_best_verified_excluding_current() {
        let ex: HashSet<String> = ["b".to_string()].into_iter().collect();
        assert_eq!(pick_next_id(&cands(), &ex).as_deref(), Some("a"));
    }

    #[test]
    fn next_skips_failed_then_unverified_then_none() {
        let ex: HashSet<String> = ["a", "b", "d"].iter().map(|s| s.to_string()).collect();
        assert_eq!(pick_next_id(&cands(), &ex).as_deref(), Some("c"));
        let all: HashSet<String> = ["a", "b", "c", "d"].iter().map(|s| s.to_string()).collect();
        assert_eq!(pick_next_id(&cands(), &all), None);
    }

    #[test]
    fn speed_budget_matches_android_cap() {
        assert_eq!(speed_planned_total_bytes(), 925_000);
        assert!(speed_planned_total_bytes() <= SPEED_TOTAL_BUDGET_BYTES);
    }

    #[test]
    fn mbps_and_aggregate_math() {
        assert!((mbps(125_000, 1000) - 1.0).abs() < 1e-9);
        assert_eq!(mbps(0, 1000), 0.0);
        // 2 streams, 225k each, window 1000..3000ms => 450k*8/2s = 1.8 Mbps
        let s = [(225_000, 1000, 3000), (225_000, 1200, 2900)];
        assert!((aggregate_mbps(&s) - 1.8).abs() < 1e-9);
        assert_eq!(aggregate_mbps(&[(0, 0, 10)]), 0.0);
    }

    #[test]
    fn private_hosts_detected() {
        for h in ["127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.0.9", "localhost", "::1", "fd00::1"] {
            assert!(is_private_host(h), "{h}");
        }
        for h in ["1.1.1.1", "example.com", "8.8.8.8"] {
            assert!(!is_private_host(h), "{h}");
        }
    }

    #[test]
    fn bypass_domains_sanitized() {
        let raw = vec!["https://*.Example.COM/path, domain:foo.ir".into(), "bad domain!".into(), "example.com".into()];
        assert_eq!(sanitize_bypass_domains(&raw), vec!["example.com", "foo.ir"]);
    }

    #[test]
    fn dns_preset_and_custom_doh() {
        assert_eq!(dns_servers("cloudflare", "", "1.1.1.1"), vec!["https://1.1.1.1/dns-query"]);
        assert_eq!(
            dns_servers("google", "https://dns.example/dns-query", ""),
            vec!["https://dns.example/dns-query", "https://8.8.8.8/dns-query"]
        );
        assert_eq!(dns_servers("custom", "not a url", "9.9.9.9"), vec!["9.9.9.9"]);
    }
}
