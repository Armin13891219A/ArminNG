mod configs;
mod delta;
mod parity;
mod firefox;
mod proxy;
mod scanner;
mod state;
mod traffic;
mod updater;
mod xray;

use configs::{
    detect_smart_import, fetch_subscription, infer_source_name, make_id,
    parse_subscription_content, validate_subscription_url, SmartImportKind, DEFAULT_SUB_NAME,
    DEFAULT_SUB_URL, MAX_SUB_BYTES,
};
use firefox::FirefoxManager;
use scanner::{
    probe_geo_through_socks5, probe_through_socks5, probe_through_socks5_mode, scan_configs,
    ScanOptions,
};
use serde::Deserialize;
use serde_json::{json, Value};
use state::{
    load_state, now_ms, save_state, FirefoxAccount, FirefoxAccountPublic, FirefoxPublicState,
    LogEntry, PersistedState, ProxyConfig, PublicState, ScanState, SettingsPatch, SourceItem,
    SpeedTestState, TrafficSample,
    VpnStatus, XrayDownloadProgress, MAX_LOG_ENTRIES,
};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::net::UdpSocket;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;
use tauri::image::Image;
use tauri::menu::{MenuBuilder, MenuItemBuilder};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, RunEvent, Theme, WebviewWindow, WindowEvent};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt as AutostartExt};
use tauri_plugin_dialog::DialogExt;
use tauri_plugin_opener::OpenerExt;
use tokio::sync::watch;
use traffic::{pick_free_local_port, TrafficCounters, TrafficRelay};
use xray::{build_xray_config, XrayConfigOptions, XrayManager};

const GITHUB_OWNER: &str = "ArminDevA";
const GITHUB_REPO: &str = "ArminNG";
const TRAY_ID: &str = "main-tray";

struct AppRuntime {
    data_dir: PathBuf,
    state_path: PathBuf,
    proxy_backup_path: PathBuf,
    persisted: StdMutex<PersistedState>,
    vpn_status: StdMutex<VpnStatus>,
    scan_state: StdMutex<ScanState>,
    firefox_pinging: AtomicBool,
    firefox_last_error: StdMutex<Option<String>>,
    logs: StdMutex<Vec<LogEntry>>,
    scan_cancel: StdMutex<Option<watch::Sender<bool>>>,
    is_quitting: AtomicBool,
    connect_gen: AtomicU64,
    speed_state: StdMutex<SpeedTestState>,
    speed_cancel: AtomicBool,
    failed_nodes: StdMutex<HashSet<String>>,
    last_auto_scan_ms: AtomicU64,
    traffic: Arc<TrafficCounters>,
    xray_relay: Arc<TrafficRelay>,
    staged_update: StdMutex<Option<updater::StagedUpdate>>,
    xray: Arc<XrayManager>,
    firefox: Arc<FirefoxManager>,
}

impl AppRuntime {
    fn add_log(&self, app: &AppHandle, source: &str, level: &str, message: &str) {
        let msg = message.trim();
        if msg.is_empty() {
            return;
        }
        let entry = LogEntry {
            ts: now_ms(),
            source: source.to_string(),
            level: level.to_string(),
            message: msg.to_string(),
        };
        if let Ok(mut logs) = self.logs.lock() {
            logs.push(entry.clone());
            if logs.len() > MAX_LOG_ENTRIES {
                let excess = logs.len() - MAX_LOG_ENTRIES;
                logs.drain(0..excess);
            }
        }
        let _ = app.emit("event:log", &entry);
    }

    fn firefox_public_state(&self, persisted: &PersistedState) -> FirefoxPublicState {
        let accounts: Vec<FirefoxAccountPublic> = persisted
            .firefox
            .accounts
            .iter()
            .map(FirefoxAccountPublic::from_account)
            .collect();
        let last_error = self
            .firefox_last_error
            .lock()
            .ok()
            .and_then(|g| g.clone());

        // Legacy builds stored invented "proxy token" accounts and a
        // fake mozaws relay catalog. Neither can ever connect, so do
        // not present them as real accounts/servers; real state is
        // mirrored from the Firefox core daemon (see sync below).
        let accounts: Vec<FirefoxAccountPublic> = accounts
            .into_iter()
            .filter(|a| !a.id.starts_with("fxacc"))
            .collect();
        let servers: Vec<_> = persisted
            .firefox
            .servers
            .iter()
            .filter(|srv| !srv.host.ends_with("mozaws.net"))
            .cloned()
            .collect();
        FirefoxPublicState {
            has_account: !accounts.is_empty(),
            accounts,
            active_account_id: persisted.firefox.active_account_id.clone(),
            selected_server_id: persisted.firefox.selected_server_id.clone(),
            servers,
            pinging: self.firefox_pinging.load(Ordering::SeqCst),
            core_installed: self.firefox.core_installed(&self.data_dir),
            core_status: self.firefox.core_status_label(&self.data_dir),
            last_error,
        }
    }

    fn public_state(&self, app: &AppHandle) -> PublicState {
        let persisted = self
            .persisted
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let vpn_status = self
            .vpn_status
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let scan_state = self
            .scan_state
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let firefox = self.firefox_public_state(&persisted);

        let (system_dark, is_maximized) = app
            .get_webview_window("main")
            .map(|w| {
                let dark = w
                    .theme()
                    .map(|t| matches!(t, Theme::Dark))
                    .unwrap_or(true);
                let max = w.is_maximized().unwrap_or(false);
                (dark, max)
            })
            .unwrap_or((true, false));

        PublicState {
            settings: persisted.settings,
            sources: persisted.sources,
            configs: persisted.configs,
            pinned_countries: persisted.pinned_countries,
            selected_config_id: persisted.selected_config_id,
            vpn_status,
            scan_state,
            speed_test: self
                .speed_state
                .lock()
                .map(|g| g.clone())
                .unwrap_or_default(),
            firefox,
            has_proxy_backup: self.proxy_backup_path.exists(),
            system_dark,
            is_maximized,
        }
    }

    fn save_and_emit_state(&self, app: &AppHandle) {
        let snapshot = self.persisted.lock().ok().map(|g| g.clone());
        if let Some(st) = snapshot {
            if let Err(err) = save_state(&self.state_path, &st) {
                self.add_log(app, "app", "error", &err);
            }
        }
        let pub_state = self.public_state(app);
        let _ = app.emit("event:stateUpdated", &pub_state);
    }

    fn emit_state_only(&self, app: &AppHandle) {
        let pub_state = self.public_state(app);
        let _ = app.emit("event:stateUpdated", &pub_state);
    }

    fn set_vpn_status(&self, app: &AppHandle, status: VpnStatus) {
        if let Ok(mut guard) = self.vpn_status.lock() {
            *guard = status.clone();
        }
        let _ = app.emit("event:vpnStatus", &status);
        update_tray_menu(app, self);
    }

    fn pick_target_config(&self, requested_id: Option<&str>) -> Option<ProxyConfig> {
        let guard = self.persisted.lock().ok()?;
        if let Some(req) = requested_id.filter(|s| !s.is_empty()) {
            if let Some(found) = guard.configs.iter().find(|c| c.id == req) {
                return Some(found.clone());
            }
        }
        if let Some(ref sel) = guard.selected_config_id {
            if let Some(found) = guard.configs.iter().find(|c| c.id == *sel) {
                return Some(found.clone());
            }
        }
        guard
            .configs
            .iter()
            .filter(|c| c.verified && c.ping_ms.map(|p| p > 0).unwrap_or(false))
            .min_by_key(|c| c.ping_ms.unwrap_or(u64::MAX))
            .cloned()
            .or_else(|| guard.configs.first().cloned())
    }
}

// ============================================================================
// PROGRAMMATIC ROUNDED-CORNER ARMINNG ICON (RGBA — taskbar, window & tray)
// Anti-aliased superellipse-like rounded square: black canvas, subtle bevel,
// white reticle ring + center dot, 4 amber ticks.
// ============================================================================
pub fn create_armin_icon_rgba(size: u32) -> Image<'static> {
    let s = size as usize;
    let mut buf = vec![0u8; s * s * 4];
    let sf = size as f64;
    let cx = (sf - 1.0) / 2.0;
    let cy = (sf - 1.0) / 2.0;
    let pad = (sf * 0.03).max(0.5);
    let half = sf / 2.0 - pad;
    let r_corner = sf * 0.24;
    let ring_r = sf * 0.21;
    let ring_half = (sf * 0.035).max(1.3);
    let dot_r = sf * 0.082;
    let tick_thick = (sf * 0.038).max(1.4);
    let tick_inner = sf * 0.255;
    let tick_outer = sf * 0.405;

    for y in 0..s {
        for x in 0..s {
            let idx = (y * s + x) * 4;
            let xf = x as f64;
            let yf = y as f64;
            let dx = (xf - cx).abs();
            let dy = (yf - cy).abs();

            let qx = dx - (half - r_corner);
            let qy = dy - (half - r_corner);
            let dist_rect = qx.max(0.0).hypot(qy.max(0.0)) + qx.max(qy).min(0.0) - r_corner;

            if dist_rect > 0.85 {
                continue;
            }

            let alpha_f = (0.65 - dist_rect).clamp(0.0, 1.0);
            let a: u8 = (alpha_f * 255.0).round() as u8;

            // Subtle dark radial vignette inside rounded tile
            let dist_center = (xf - cx).hypot(yf - cy);
            let mut r: f64 = 12.0;
            let mut g: f64 = 13.0;
            let mut b: f64 = 18.0;

            // Crisp hairline border along rounded contour
            if dist_rect > -1.75 {
                let border_t = ((dist_rect + 1.75) / 1.75).clamp(0.0, 1.0);
                r += 34.0 * border_t;
                g += 36.0 * border_t;
                b += 46.0 * border_t;
            }

            // 4 amber compass ticks with soft AA
            let v_cov = ((tick_thick - dx + 0.5).clamp(0.0, 1.0))
                * ((dy - tick_inner + 0.5).clamp(0.0, 1.0))
                * ((tick_outer - dy + 0.5).clamp(0.0, 1.0));
            let h_cov = ((tick_thick - dy + 0.5).clamp(0.0, 1.0))
                * ((dx - tick_inner + 0.5).clamp(0.0, 1.0))
                * ((tick_outer - dx + 0.5).clamp(0.0, 1.0));
            let tick_cov = v_cov.max(h_cov);
            if tick_cov > 0.0 {
                r = r * (1.0 - tick_cov) + 245.0 * tick_cov;
                g = g * (1.0 - tick_cov) + 197.0 * tick_cov;
                b = b * (1.0 - tick_cov) + 24.0 * tick_cov;
            }

            // White reticle ring with soft AA
            let ring_dist = (dist_center - ring_r).abs();
            let ring_cov = (ring_half - ring_dist + 0.6).clamp(0.0, 1.0);
            if ring_cov > 0.0 {
                r = r * (1.0 - ring_cov) + 244.0 * ring_cov;
                g = g * (1.0 - ring_cov) + 241.0 * ring_cov;
                b = b * (1.0 - ring_cov) + 232.0 * ring_cov;
            }

            // White center dot with soft AA
            let dot_cov = (dot_r - dist_center + 0.6).clamp(0.0, 1.0);
            if dot_cov > 0.0 {
                r = r * (1.0 - dot_cov) + 244.0 * dot_cov;
                g = g * (1.0 - dot_cov) + 241.0 * dot_cov;
                b = b * (1.0 - dot_cov) + 232.0 * dot_cov;
            }

            buf[idx] = r.round().clamp(0.0, 255.0) as u8;
            buf[idx + 1] = g.round().clamp(0.0, 255.0) as u8;
            buf[idx + 2] = b.round().clamp(0.0, 255.0) as u8;
            buf[idx + 3] = a;
        }
    }

    Image::new_owned(buf, size, size)
}

// ============================================================================
// TRAY SETUP & MENU UPDATES
// ============================================================================
fn show_main_window(app: &AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.unminimize();
        let _ = win.show();
        let _ = win.set_focus();
    }
}

fn build_tray_menu(
    app: &AppHandle,
    rt: &AppRuntime,
) -> Result<(tauri::menu::Menu<tauri::Wry>, String), tauri::Error> {
    let vpn = rt.vpn_status.lock().map(|g| g.clone()).unwrap_or_default();
    let connected = vpn.state == "connected";
    let connecting = vpn.state == "connecting";

    let target_name = vpn
        .active_config_snapshot
        .as_ref()
        .map(|c| c.name.clone())
        .or_else(|| {
            let cid = vpn.config_id.as_deref()?;
            rt.persisted
                .lock()
                .ok()?
                .configs
                .iter()
                .find(|c| c.id == cid)
                .map(|c| c.name.clone())
        })
        .unwrap_or_else(|| {
            if vpn.engine == "firefox" {
                "Firefox Relay".to_string()
            } else {
                "Active".to_string()
            }
        });

    let engine_tag = if vpn.engine == "firefox" {
        "Firefox"
    } else {
        "Xray"
    };

    let status_line = if connected {
        let ping = vpn
            .ping_ms
            .map(|p| p.to_string())
            .unwrap_or_else(|| "--".to_string());
        format!("Connected [{engine_tag}]: {target_name} ({ping}ms)")
    } else if connecting {
        format!("Connecting [{engine_tag}]...")
    } else {
        "Not connected".to_string()
    };

    let status_item = MenuItemBuilder::with_id("tray_status", &status_line)
        .enabled(false)
        .build(app)?;
    let open_item = MenuItemBuilder::with_id("tray_open", "Open ArminNg").build(app)?;
    let toggle_label = if connected || connecting {
        "Disconnect"
    } else {
        "Connect"
    };
    let toggle_item = MenuItemBuilder::with_id("tray_toggle", toggle_label).build(app)?;
    let quit_item = MenuItemBuilder::with_id("tray_quit", "Quit ArminNg").build(app)?;

    let menu = MenuBuilder::new(app)
        .item(&status_item)
        .separator()
        .item(&open_item)
        .item(&toggle_item)
        .separator()
        .item(&quit_item)
        .build()?;

    Ok((menu, status_line))
}

fn update_tray_menu(app: &AppHandle, rt: &AppRuntime) {
    let Some(tray) = app.tray_by_id(TRAY_ID) else {
        return;
    };
    if let Ok((menu, status_line)) = build_tray_menu(app, rt) {
        let _ = tray.set_menu(Some(menu));
        let _ = tray.set_tooltip(Some(format!("ArminNg — {status_line}")));
    }
}

fn setup_tray(app: &AppHandle, rt: &Arc<AppRuntime>) -> Result<(), tauri::Error> {
    let (menu, status_line) = build_tray_menu(app, rt)?;
    let icon = create_armin_icon_rgba(64);

    TrayIconBuilder::with_id(TRAY_ID)
        .icon(icon)
        .tooltip(format!("ArminNg — {status_line}"))
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_main_window(tray.app_handle());
            }
        })
        .on_menu_event(|app, event| match event.id().as_ref() {
            "tray_open" => {
                show_main_window(app);
            }
            "tray_toggle" => {
                let app_clone = app.clone();
                tauri::async_runtime::spawn(async move {
                    let rt = app_clone.state::<Arc<AppRuntime>>().inner().clone();
                    let active = rt
                        .vpn_status
                        .lock()
                        .map(|v| v.state == "connected" || v.state == "connecting")
                        .unwrap_or(false);
                    if active {
                        let _ = disconnect_vpn_impl(&app_clone, &rt, false).await;
                    } else {
                        let _ = connect_vpn_impl(&app_clone, &rt, None).await;
                    }
                });
            }
            "tray_quit" => {
                let app_clone = app.clone();
                tauri::async_runtime::spawn(async move {
                    let rt = app_clone.state::<Arc<AppRuntime>>().inner().clone();
                    rt.is_quitting.store(true, Ordering::SeqCst);
                    let _ = disconnect_vpn_impl(&app_clone, &rt, true).await;
                    app_clone.exit(0);
                });
            }
            _ => {}
        })
        .build(app)?;

    Ok(())
}

// ============================================================================
// CORE VPN CONNECT / DISCONNECT (XRAY 26 + FIREFOX ENGINE, HONEST VERIFICATION)
// ============================================================================
async fn connect_vpn_impl(
    app: &AppHandle,
    rt: &Arc<AppRuntime>,
    requested_config_id: Option<String>,
) -> Value {
    connect_vpn_impl_preempt(app, rt, requested_config_id, false).await
}

/// `preempt=true` (Next Node / reload) cancels an in-flight Connecting
/// attempt via the connect generation counter instead of refusing.
async fn connect_vpn_impl_preempt(
    app: &AppHandle,
    rt: &Arc<AppRuntime>,
    requested_config_id: Option<String>,
    preempt: bool,
) -> Value {
    let already_connecting = rt
        .vpn_status
        .lock()
        .map(|v| v.state == "connecting")
        .unwrap_or(false);
    if already_connecting && !preempt {
        return json!({ "ok": false, "error": "Connection attempt already in progress." });
    }

    let settings = rt
        .persisted
        .lock()
        .map(|p| p.settings.clone())
        .unwrap_or_default();

    if settings.vpn_engine == "firefox" && requested_config_id.is_none() {
        return connect_firefox_impl(app, rt).await;
    }

    // If user explicitly picked a config from Configs list while on Firefox engine, switch to Xray cleanly
    if settings.vpn_engine == "firefox" && requested_config_id.is_some() {
        if let Ok(mut p) = rt.persisted.lock() {
            p.settings.vpn_engine = "xray".into();
        }
        rt.save_and_emit_state(app);
    }

    let Some(target) = rt.pick_target_config(requested_config_id.as_deref()) else {
        let msg = "No server configs available. Add a subscription or paste a config link first.";
        rt.set_vpn_status(
            app,
            VpnStatus {
                state: "error".into(),
                engine: "xray".into(),
                error: Some(msg.into()),
                ..VpnStatus::default()
            },
        );
        rt.add_log(app, "app", "warn", msg);
        return json!({ "ok": false, "error": msg });
    };

    if let Ok(mut p) = rt.persisted.lock() {
        p.selected_config_id = Some(target.id.clone());
    }
    rt.save_and_emit_state(app);

    if rt.xray.is_running() || rt.firefox.is_running() {
        disconnect_vpn_impl(app, rt, true).await;
    }

    let my_gen = rt.connect_gen.fetch_add(1, Ordering::SeqCst) + 1;

    rt.set_vpn_status(
        app,
        VpnStatus {
            state: "connecting".into(),
            engine: "xray".into(),
            config_id: Some(target.id.clone()),
            active_config_snapshot: Some(target.clone()),
            exit_ip: target.exit_ip.clone(),
            country_code: Some(target.country_code.clone()),
            country_name: Some(target.country_name.clone()),
            ..VpnStatus::default()
        },
    );
    rt.add_log(
        app,
        "app",
        "info",
        &format!(
            "Connecting via Xray to {} ({} · {}:{})...",
            target.name,
            target.protocol.to_ascii_uppercase(),
            target.host,
            target.port
        ),
    );

    let settings = rt
        .persisted
        .lock()
        .map(|p| p.settings.clone())
        .unwrap_or_default();

    let result: Result<(u64, String, Option<String>, Option<String>, Option<String>), String> =
        async {
            let app_dl = app.clone();
            let xray_path = rt
                .xray
                .ensure_binary(
                    move |prog| {
                        let _ = app_dl.emit("event:xrayDownload", &prog);
                    },
                    false,
                )
                .await?;

            let _ = app.emit(
                "event:xrayDownload",
                &XrayDownloadProgress {
                    stage: "ready".into(),
                    percent: 100,
                    message: String::new(),
                    tag: None,
                    mb_rec: None,
                    mb_tot: None,
                },
            );

            if rt.connect_gen.load(Ordering::SeqCst) != my_gen {
                return Err("__CANCELED__".into());
            }

            let internal_socks = pick_free_local_port(
                settings.socks_port.saturating_add(100),
                &[settings.socks_port, settings.http_port],
            );
            let internal_http = pick_free_local_port(
                settings.http_port.saturating_add(100),
                &[settings.socks_port, settings.http_port, internal_socks],
            );
            let cfg_obj = build_xray_config(
                &target,
                &XrayConfigOptions {
                    socks_port: internal_socks,
                    http_port: internal_http,
                    allow_lan: false,
                    bypass_lan: settings.bypass_lan,
                    dns_server: &settings.dns_server,
                    routing_mode: &settings.routing_mode,
                    dns_preset: &settings.dns_preset,
                    custom_doh_url: &settings.custom_doh_url,
                    bypass_domains: &settings.bypass_domains,
                    block_quic: settings.block_quic,
                    tls_fragment: settings.tls_fragment,
                    enable_local_proxy: settings.enable_local_proxy,
                    system_proxy: settings.system_proxy,
                },
            )?;

            rt.traffic.reset();
            rt.xray.start(&cfg_obj, internal_socks).await?;
            let bind_ip = if settings.allow_lan { "0.0.0.0" } else { "127.0.0.1" };
            let http_ports = if settings.enable_local_proxy || settings.system_proxy {
                Some((settings.http_port, internal_http))
            } else {
                None
            };
            rt.xray_relay
                .start(
                    bind_ip,
                    settings.socks_port,
                    http_ports,
                    internal_socks,
                    rt.traffic.clone(),
                )
                .await?;

            if rt.connect_gen.load(Ordering::SeqCst) != my_gen {
                return Err("__CANCELED__".into());
            }

            let probe_url = if settings.scan_test_url.is_empty() {
                "https://www.gstatic.com/generate_204".to_string()
            } else {
                settings.scan_test_url.clone()
            };
            rt.add_log(
                app,
                "app",
                "info",
                &format!(
                    "Verifying live tunnel via SOCKS5 127.0.0.1:{} -> {}",
                    settings.socks_port, probe_url
                ),
            );

            let probe_timeout = settings.scan_timeout_ms.max(8000);
            let probe =
                probe_through_socks5("127.0.0.1", settings.socks_port, &probe_url, probe_timeout)
                    .await;

            if rt.connect_gen.load(Ordering::SeqCst) != my_gen {
                return Err("__CANCELED__".into());
            }

            if !probe.ok {
                let reason = probe.error.unwrap_or_else(|| "Unknown probe failure".into());
                return Err(format!("Tunnel verification failed: {reason}"));
            }

            if !rt.xray.is_running() {
                return Err("Xray process exited right after startup.".into());
            }

            // Enrich exit IP and country via real in-tunnel GeoIP lookup (best-effort, never fails a working tunnel)
            let geo = probe_geo_through_socks5("127.0.0.1", settings.socks_port, 4500).await;
            let (exit_ip, geo_cc, geo_cn) = match geo {
                Some((ip, cc, cn, _geo_ms)) => (Some(ip), Some(cc), Some(cn)),
                None => (None, None, None),
            };

            let latency_ms = probe.latency_ms.unwrap_or(1);
            let status_code = probe.status_code.unwrap_or(204);

            let proxy_active = if settings.system_proxy {
                match proxy::enable_windows_system_proxy(&rt.proxy_backup_path, settings.http_port)
                {
                    Ok(true) => {
                        rt.add_log(
                            app,
                            "app",
                            "info",
                            &format!(
                                "Windows system proxy enabled -> 127.0.0.1:{}",
                                settings.http_port
                            ),
                        );
                        true
                    }
                    Ok(false) => {
                        rt.add_log(
                            app,
                            "app",
                            "info",
                            &format!(
                                "Non-Windows platform: system proxy skipped (HTTP 127.0.0.1:{} ready)",
                                settings.http_port
                            ),
                        );
                        false
                    }
                    Err(e) => {
                        rt.add_log(
                            app,
                            "app",
                            "warn",
                            &format!("Could not enable Windows system proxy: {e}"),
                        );
                        false
                    }
                }
            } else {
                false
            };

            let mut updated_snapshot = target.clone();
            updated_snapshot.ping_ms = Some(latency_ms);
            updated_snapshot.verified = true;
            updated_snapshot.last_tested_at = Some(now_ms());
            if let Some(ref ip) = exit_ip {
                updated_snapshot.exit_ip = Some(ip.clone());
            }
            if let Some(ref cc) = geo_cc {
                if cc != "XX" {
                    updated_snapshot.country_code = cc.clone();
                    if let Some(ref cn) = geo_cn {
                        updated_snapshot.country_name = cn.clone();
                    }
                }
            }

            if let Ok(mut p) = rt.persisted.lock() {
                if let Some(c) = p.configs.iter_mut().find(|c| c.id == target.id) {
                    c.ping_ms = Some(latency_ms);
                    c.verified = true;
                    c.last_tested_at = updated_snapshot.last_tested_at;
                    c.exit_ip = updated_snapshot.exit_ip.clone();
                    c.country_code = updated_snapshot.country_code.clone();
                    c.country_name = updated_snapshot.country_name.clone();
                }
            }
            rt.save_and_emit_state(app);

            rt.set_vpn_status(
                app,
                VpnStatus {
                    state: "connected".into(),
                    engine: "xray".into(),
                    config_id: Some(target.id.clone()),
                    active_config_snapshot: Some(updated_snapshot.clone()),
                    ping_ms: Some(latency_ms),
                    exit_ip: updated_snapshot.exit_ip.clone(),
                    country_code: Some(updated_snapshot.country_code.clone()),
                    country_name: Some(updated_snapshot.country_name.clone()),
                    system_proxy_active: proxy_active,
                    connected_at: Some(now_ms()),
                    ..VpnStatus::default()
                },
            );
            rt.add_log(
                app,
                "app",
                "info",
                &format!(
                    "Connected honestly! In-tunnel HTTPS probe succeeded in {latency_ms}ms (HTTP {status_code})."
                ),
            );
            spawn_connection_monitor(app.clone(), rt.clone(), my_gen);
            spawn_traffic_emitter(app.clone(), rt.clone(), my_gen);

            Ok((
                latency_ms,
                xray_path.to_string_lossy().into_owned(),
                updated_snapshot.exit_ip,
                Some(updated_snapshot.country_code),
                Some(updated_snapshot.country_name),
            ))
        }
        .await;

    match result {
        Ok((ping_ms, xray_path, exit_ip, cc, cn)) => json!({
            "ok": true,
            "engine": "xray",
            "configId": target.id,
            "pingMs": ping_ms,
            "xrayPath": xray_path,
            "exitIp": exit_ip,
            "countryCode": cc,
            "countryName": cn,
        }),
        Err(err) if err == "__CANCELED__" => {
            // Only tear down if no newer attempt (Next Node) took over.
            let superseded = rt
                .vpn_status
                .lock()
                .map(|v| {
                    (v.state == "connecting" || v.state == "connected")
                        && v.config_id.as_deref() != Some(target.id.as_str())
                })
                .unwrap_or(false);
            if !superseded {
                rt.xray_relay.stop();
                rt.traffic.reset();
                rt.xray.stop().await;
                let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
            }
            json!({ "ok": false, "canceled": true })
        }
        Err(message) => {
            rt.add_log(app, "app", "error", &format!("Connect failed: {message}"));
            rt.xray_relay.stop();
            rt.traffic.reset();
            rt.xray.stop().await;
            if let Ok(true) = proxy::restore_windows_system_proxy(&rt.proxy_backup_path) {
                rt.add_log(
                    app,
                    "app",
                    "info",
                    "Restored previous Windows system proxy (connect-failed)",
                );
            }
            rt.set_vpn_status(
                app,
                VpnStatus {
                    state: "error".into(),
                    engine: "xray".into(),
                    config_id: Some(target.id.clone()),
                    active_config_snapshot: Some(target),
                    error: Some(message.clone()),
                    ..VpnStatus::default()
                },
            );
            json!({ "ok": false, "error": message })
        }
    }
}

/// Mirror the daemon's accounts/locations into persisted state so the
/// existing public-state shape (and renderer) shows real Firefox data.
/// Passwords/session tokens are never stored here; the daemon owns the
/// session. Returns (accounts, locations).
async fn sync_firefox_from_daemon(
    rt: &Arc<AppRuntime>,
) -> Result<(Vec<firefox::FxAccount>, Vec<firefox::FxLocation>), String> {
    let accounts = rt.firefox.accounts().await?;
    let locations = rt.firefox.locations().await.unwrap_or_default();
    let status = rt.firefox.status().await.unwrap_or(Value::Null);
    let selection = status
        .get("selection")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    if let Ok(mut p) = rt.persisted.lock() {
        p.firefox.accounts = accounts
            .iter()
            .map(|a| FirefoxAccount {
                id: a.id.clone(),
                label: if a.email.is_empty() { a.name.clone() } else { a.email.clone() },
                token: String::new(),
                added_at: now_ms(),
            })
            .collect();
        p.firefox.active_account_id = accounts
            .iter()
            .find(|a| a.active)
            .or_else(|| accounts.iter().find(|a| a.enabled))
            .or_else(|| accounts.first())
            .map(|a| a.id.clone());
        if !locations.is_empty() {
            let prev_pings: std::collections::HashMap<String, (Option<u64>, bool)> = p
                .firefox
                .servers
                .iter()
                .map(|srv| (srv.id.clone(), (srv.ping_ms, srv.reachable)))
                .collect();
            p.firefox.servers = locations
                .iter()
                .map(|l| {
                    let (ping_ms, reachable) =
                        prev_pings.get(&l.code).copied().unwrap_or((l.ping_ms, l.ping_ms.is_some()));
                    state::FirefoxServer {
                        id: l.code.clone(),
                        host: "Firefox VPN".to_string(),
                        port: 443,
                        city: l.city.clone(),
                        country_code: l.code.clone(),
                        country_name: if l.name.is_empty() { l.code.clone() } else { l.name.clone() },
                        ping_ms: l.ping_ms.or(ping_ms),
                        reachable,
                    }
                })
                .collect();
        }
        if !selection.is_empty()
            && p.firefox.servers.iter().any(|srv| srv.id.eq_ignore_ascii_case(&selection))
        {
            p.firefox.selected_server_id = Some(selection);
        }
    }
    Ok((accounts, locations))
}

async fn connect_firefox_impl(app: &AppHandle, rt: &Arc<AppRuntime>) -> Value {
    let settings = match rt.persisted.lock() {
        Ok(p) => p.settings.clone(),
        Err(_) => return json!({ "ok": false, "error": "State lock failed." }),
    };

    if rt.xray.is_running() || rt.firefox.is_running() {
        disconnect_vpn_impl(app, rt, true).await;
    }
    let my_gen = rt.connect_gen.fetch_add(1, Ordering::SeqCst) + 1;

    let fail = |rt: &Arc<AppRuntime>, app: &AppHandle, message: String, needs_account: bool| {
        if let Ok(mut err) = rt.firefox_last_error.lock() {
            *err = Some(message.clone());
        }
        rt.set_vpn_status(
            app,
            VpnStatus {
                state: "error".into(),
                engine: "firefox".into(),
                error: Some(message.clone()),
                ..VpnStatus::default()
            },
        );
        rt.add_log(app, "firefox", "error", &message);
        rt.emit_state_only(app);
        json!({ "ok": false, "needsAccount": needs_account, "error": message })
    };

    // 1) Core daemon up (adopt or spawn), exactly like Android.
    if let Err(e) = rt.firefox.ensure_running(&rt.data_dir).await {
        return fail(rt, app, e, false);
    }
    // 2) Real account required — from the daemon, not a pasted token.
    let (accounts, _locations) = match sync_firefox_from_daemon(rt).await {
        Ok(v) => v,
        Err(e) => return fail(rt, app, e, false),
    };
    if accounts.is_empty() {
        return fail(
            rt,
            app,
            "No Firefox account signed in. Open Firefox settings and sign in with your Firefox account first.".into(),
            true,
        );
    }
    rt.save_and_emit_state(app);

    let server = rt.persisted.lock().ok().and_then(|p| {
        p.firefox
            .selected_server_id
            .as_deref()
            .and_then(|id| p.firefox.servers.iter().find(|srv| srv.id == id))
            .or_else(|| p.firefox.servers.first())
            .cloned()
    });

    let snap = ProxyConfig {
        id: format!(
            "fx:{}",
            server.as_ref().map(|srv| srv.id.clone()).unwrap_or_else(|| "fastest".into())
        ),
        source_id: "firefox".into(),
        name: match &server {
            Some(srv) => format!("Firefox · {} ({})", srv.city, srv.country_code),
            None => "Firefox VPN".into(),
        },
        protocol: "firefox".into(),
        host: "Firefox VPN".into(),
        port: 443,
        transport: "masque".into(),
        security: "tls".into(),
        country_code: server.as_ref().map(|srv| srv.country_code.clone()).unwrap_or_default(),
        country_name: server.as_ref().map(|srv| srv.country_name.clone()).unwrap_or_default(),
        exit_ip: None,
        ping_ms: server.as_ref().and_then(|srv| srv.ping_ms),
        verified: false,
        last_tested_at: None,
        raw: String::new(),
        params: Value::Null,
    };
    rt.traffic.reset();
    rt.set_vpn_status(
        app,
        VpnStatus {
            state: "connecting".into(),
            engine: "firefox".into(),
            config_id: Some(snap.id.clone()),
            active_config_snapshot: Some(snap.clone()),
            country_code: Some(snap.country_code.clone()),
            country_name: Some(snap.country_name.clone()),
            ..VpnStatus::default()
        },
    );
    rt.add_log(app, "firefox", "info", &format!("Connecting Firefox VPN ({})...", snap.name));

    let result: Result<(u64, Option<String>, String, String), String> = async {
        if let Some(srv) = &server {
            rt.firefox.set_location(&srv.id).await?;
        }
        rt.firefox.set_power(true).await?;
        let (proxy_host, proxy_port) = rt
            .firefox
            .wait_for_proxy(Duration::from_secs(22))
            .await
            .ok_or_else(|| {
                "Firefox core did not reach running state (check account/quota in Firefox settings)"
                    .to_string()
            })?;
        if rt.connect_gen.load(Ordering::SeqCst) != my_gen {
            return Err("__CANCELED__".into());
        }
        rt.firefox
            .start_bridge(&proxy_host, proxy_port, settings.socks_port, settings.http_port, settings.allow_lan)
            .await?;

        let probe_url = if settings.scan_test_url.is_empty() {
            "https://www.gstatic.com/generate_204".to_string()
        } else {
            settings.scan_test_url.clone()
        };
        let probe = probe_through_socks5(
            "127.0.0.1",
            settings.socks_port,
            &probe_url,
            settings.scan_timeout_ms.max(8000),
        )
        .await;
        if rt.connect_gen.load(Ordering::SeqCst) != my_gen {
            return Err("__CANCELED__".into());
        }
        if !probe.ok {
            let reason = probe.error.unwrap_or_else(|| "Firefox probe failed".into());
            return Err(format!("Firefox connection verification failed: {reason}"));
        }
        let latency_ms = probe.latency_ms.unwrap_or(1);
        let geo = probe_geo_through_socks5("127.0.0.1", settings.socks_port, 4500).await;
        let (exit_ip, cc, cn) = match geo {
            Some((ip, cc, cn, _)) => (Some(ip), cc, cn),
            None => (None, snap.country_code.clone(), snap.country_name.clone()),
        };
        let proxy_active = if settings.system_proxy {
            match proxy::enable_windows_system_proxy(&rt.proxy_backup_path, settings.http_port) {
                Ok(ok) => ok,
                Err(e) => {
                    rt.add_log(app, "firefox", "warn", &format!("Could not enable Windows system proxy: {e}"));
                    false
                }
            }
        } else {
            false
        };
        let mut connected_snap = snap.clone();
        connected_snap.ping_ms = Some(latency_ms);
        connected_snap.verified = true;
        connected_snap.exit_ip = exit_ip.clone();
        connected_snap.country_code = cc.clone();
        connected_snap.country_name = cn.clone();
        if let Ok(mut err) = rt.firefox_last_error.lock() {
            *err = None;
        }
        rt.set_vpn_status(
            app,
            VpnStatus {
                state: "connected".into(),
                engine: "firefox".into(),
                config_id: Some(connected_snap.id.clone()),
                active_config_snapshot: Some(connected_snap),
                ping_ms: Some(latency_ms),
                exit_ip: exit_ip.clone(),
                country_code: Some(cc.clone()),
                country_name: Some(cn.clone()),
                system_proxy_active: proxy_active,
                connected_at: Some(now_ms()),
                ..VpnStatus::default()
            },
        );
        rt.add_log(
            app,
            "firefox",
            "info",
            &format!("Firefox VPN connected. Probe latency: {latency_ms}ms."),
        );
        spawn_traffic_emitter(app.clone(), rt.clone(), my_gen);
        Ok((latency_ms, exit_ip, cc, cn))
    }
    .await;

    match result {
        Ok((ping_ms, exit_ip, cc, cn)) => json!({
            "ok": true,
            "engine": "firefox",
            "pingMs": ping_ms,
            "exitIp": exit_ip,
            "countryCode": cc,
            "countryName": cn,
        }),
        Err(err) if err == "__CANCELED__" => {
            rt.traffic.reset();
            rt.firefox.stop().await;
            let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
            json!({ "ok": false, "canceled": true })
        }
        Err(message) => {
            rt.traffic.reset();
            rt.firefox.stop().await;
            let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
            fail(rt, app, message, false)
        }
    }
}

async fn disconnect_vpn_impl(app: &AppHandle, rt: &Arc<AppRuntime>, silent: bool) -> Value {
    rt.connect_gen.fetch_add(1, Ordering::SeqCst);
    rt.speed_cancel.store(true, Ordering::SeqCst);
    if let Ok(mut f) = rt.failed_nodes.lock() {
        f.clear();
    }
    rt.xray_relay.stop();
    rt.traffic.reset();
    rt.xray.stop().await;
    rt.firefox.stop().await;

    match proxy::restore_windows_system_proxy(&rt.proxy_backup_path) {
        Ok(true) => {
            rt.add_log(
                app,
                "app",
                "info",
                "Restored previous Windows system proxy (disconnect)",
            );
        }
        Ok(false) => {}
        Err(e) => {
            rt.add_log(
                app,
                "app",
                "error",
                &format!("Failed to restore Windows system proxy: {e}"),
            );
        }
    }

    let current_engine = rt
        .persisted
        .lock()
        .map(|p| p.settings.vpn_engine.clone())
        .unwrap_or_else(|_| "xray".into());

    rt.set_vpn_status(
        app,
        VpnStatus {
            engine: current_engine,
            ..VpnStatus::default()
        },
    );
    if !silent {
        rt.add_log(app, "app", "info", "Disconnected.");
    }
    rt.save_and_emit_state(app);
    json!({ "ok": true })
}

// ============================================================================
// NETWORK INFO & GITHUB RELEASES UPDATE CHECKER (windows-v* RELEASES)
// ============================================================================
fn detect_local_ipv4() -> String {
    UdpSocket::bind("0.0.0.0:0")
        .and_then(|sock| {
            sock.connect("1.1.1.1:80")?;
            sock.local_addr()
        })
        .map(|addr| addr.ip().to_string())
        .unwrap_or_else(|_| "127.0.0.1".to_string())
}

fn parse_semver(tag: &str) -> (u64, u64, u64) {
    let cleaned = tag
        .trim()
        .strip_prefix("windows-v")
        .or_else(|| tag.trim().strip_prefix("WINDOWS-V"))
        .or_else(|| tag.trim().strip_prefix('v'))
        .or_else(|| tag.trim().strip_prefix('V'))
        .unwrap_or(tag.trim());
    let base = cleaned.split('-').next().unwrap_or(cleaned);
    let mut parts = base.split('.').map(|p| p.parse::<u64>().unwrap_or(0));
    (
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
    )
}

#[derive(Deserialize)]
struct GhReleaseListItem {
    tag_name: Option<String>,
    draft: Option<bool>,
    prerelease: Option<bool>,
    html_url: Option<String>,
    published_at: Option<String>,
    body: Option<String>,
    assets: Option<Vec<GhReleaseAsset>>,
}

#[derive(Deserialize)]
struct GhReleaseAsset {
    name: Option<String>,
    browser_download_url: Option<String>,
}

async fn check_github_updates_impl(installed_version: &str) -> Value {
    // GitHub-primary + Drive fallback with Ed25519-signed manifest,
    // mirroring Android AppUpdater. See updater.rs.
    updater::check_updates(installed_version).await
}

// ============================================================================
// SUBSCRIPTION REFRESH & ADD HELPERS
// ============================================================================
async fn refresh_single_source_impl(
    app: &AppHandle,
    rt: &Arc<AppRuntime>,
    source_id: &str,
) -> Value {
    let source_opt = rt
        .persisted
        .lock()
        .ok()
        .and_then(|p| p.sources.iter().find(|s| s.id == source_id).cloned());

    let Some(src) = source_opt else {
        return json!({ "ok": false, "error": "Source not found." });
    };
    if src.source_type != "sub" || src.url.is_empty() {
        return json!({ "ok": false, "error": "Only URL subscriptions can be refreshed." });
    }

    let fetch_res = async {
        let clean = validate_subscription_url(&src.url)?;
        fetch_subscription(clean.as_str()).await
    }
    .await;

    match fetch_res {
        Ok(body) => {
            let mut new_nodes = parse_subscription_content(&body, &src.id);
            if new_nodes.is_empty() {
                if let Ok(mut p) = rt.persisted.lock() {
                    if let Some(s) = p.sources.iter_mut().find(|s| s.id == source_id) {
                        s.last_error = Some("No valid configs in response".into());
                    }
                }
                rt.save_and_emit_state(app);
                return json!({ "ok": false, "error": "No valid configs in response" });
            }

            let count = new_nodes.len();
            if let Ok(mut p) = rt.persisted.lock() {
                let old_by_raw: HashMap<String, ProxyConfig> = p
                    .configs
                    .iter()
                    .filter(|c| c.source_id == src.id)
                    .map(|c| (c.raw.clone(), c.clone()))
                    .collect();

                for node in &mut new_nodes {
                    if let Some(prev) = old_by_raw.get(&node.raw) {
                        node.id = prev.id.clone();
                        node.ping_ms = prev.ping_ms;
                        node.verified = prev.verified;
                        node.last_tested_at = prev.last_tested_at;
                        if prev.exit_ip.is_some() {
                            node.exit_ip = prev.exit_ip.clone();
                        }
                        if prev.country_code != "XX" && node.country_code == "XX" {
                            node.country_code = prev.country_code.clone();
                            node.country_name = prev.country_name.clone();
                        }
                    }
                }

                let first_id = new_nodes.first().map(|c| c.id.clone());
                p.configs.retain(|c| c.source_id != src.id);
                p.configs.extend(new_nodes);
                if p.selected_config_id.is_none() {
                    p.selected_config_id = first_id;
                }
                if let Some(s) = p.sources.iter_mut().find(|s| s.id == source_id) {
                    s.updated_at = now_ms();
                    s.last_error = None;
                }
            }
            rt.save_and_emit_state(app);
            rt.add_log(
                app,
                "app",
                "info",
                &format!("Refreshed \"{}\": {} configs.", src.name, count),
            );
            json!({ "ok": true, "count": count })
        }
        Err(msg) => {
            if let Ok(mut p) = rt.persisted.lock() {
                if let Some(s) = p.sources.iter_mut().find(|s| s.id == source_id) {
                    s.last_error = Some(msg.clone());
                }
            }
            rt.save_and_emit_state(app);
            rt.add_log(
                app,
                "app",
                "error",
                &format!("Refresh \"{}\" failed: {msg}", src.name),
            );
            json!({ "ok": false, "error": msg })
        }
    }
}

async fn add_subscription_impl(
    app: &AppHandle,
    rt: &Arc<AppRuntime>,
    name: Option<String>,
    url: String,
) -> Value {
    let clean_url = match validate_subscription_url(&url) {
        Ok(u) => u.to_string(),
        Err(e) => {
            rt.add_log(
                app,
                "app",
                "error",
                &format!("Add subscription failed: {e}"),
            );
            return json!({ "ok": false, "error": e });
        }
    };

    // If subscription URL already exists, refresh it instead of creating a duplicate
    let existing_id = rt.persisted.lock().ok().and_then(|p| {
        p.sources
            .iter()
            .find(|s| s.source_type == "sub" && s.url.eq_ignore_ascii_case(&clean_url))
            .map(|s| s.id.clone())
    });
    if let Some(eid) = existing_id {
        return refresh_single_source_impl(app, rt, &eid).await;
    }

    let source_name = name
        .as_deref()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .map(|s| s.chars().take(60).collect::<String>())
        .unwrap_or_else(|| infer_source_name(&clean_url));

    rt.add_log(
        app,
        "app",
        "info",
        &format!("Fetching subscription \"{source_name}\" from {clean_url}..."),
    );

    let body = match fetch_subscription(&clean_url).await {
        Ok(b) => b,
        Err(e) => {
            rt.add_log(
                app,
                "app",
                "error",
                &format!("Add subscription failed: {e}"),
            );
            return json!({ "ok": false, "error": e });
        }
    };

    let source_id = make_id("src");
    let parsed_nodes = parse_subscription_content(&body, &source_id);
    if parsed_nodes.is_empty() {
        return json!({
            "ok": false,
            "error": "Subscription downloaded, but no supported vmess/vless/trojan/ss/hysteria2 configs were found."
        });
    }

    let count = parsed_nodes.len();
    let source = SourceItem {
        id: source_id,
        name: source_name.clone(),
        source_type: "sub".into(),
        badge: None,
        url: clean_url,
        updated_at: now_ms(),
        last_error: None,
    };

    if let Ok(mut p) = rt.persisted.lock() {
        p.sources.insert(0, source.clone());
        let first_id = parsed_nodes.first().map(|c| c.id.clone());
        p.configs.extend(parsed_nodes);
        if p.selected_config_id.is_none() {
            p.selected_config_id = first_id;
        }
    }
    rt.save_and_emit_state(app);
    rt.add_log(
        app,
        "app",
        "info",
        &format!("Added subscription \"{source_name}\" with {count} configs."),
    );
    json!({ "ok": true, "source": source, "count": count })
}

// ============================================================================
// ANDROID PARITY: NEXT NODE / RELOAD / PING / SPEED / MONITOR / BACKUP
// ============================================================================

/// Auto-failover + idle-disconnect monitor. Spawned on each successful
/// Xray connect; exits when the connect generation moves on (disconnect,
/// next node, reload) so stale monitors never act.
fn spawn_traffic_emitter(app: AppHandle, rt: Arc<AppRuntime>, gen: u64) {
    tauri::async_runtime::spawn(async move {
        let mut prev_up = rt.traffic.snapshot().0;
        let mut prev_down = rt.traffic.snapshot().1;
        let mut history: Vec<TrafficSample> = Vec::with_capacity(30);
        let mut last_tick = std::time::Instant::now();
        loop {
            tokio::time::sleep(Duration::from_millis(1000)).await;
            if rt.connect_gen.load(Ordering::SeqCst) != gen || rt.is_quitting.load(Ordering::SeqCst) {
                return;
            }
            let now = std::time::Instant::now();
            let elapsed = now.duration_since(last_tick).as_secs_f64().max(0.2);
            last_tick = now;
            let (cur_up, cur_down) = rt.traffic.snapshot();
            let up_bps = (cur_up.saturating_sub(prev_up) as f64 / elapsed).round() as u64;
            let down_bps = (cur_down.saturating_sub(prev_down) as f64 / elapsed).round() as u64;
            prev_up = cur_up;
            prev_down = cur_down;

            history.push(TrafficSample {
                download_bps: down_bps,
                upload_bps: up_bps,
            });
            if history.len() > 30 {
                history.remove(0);
            }

            let updated = rt.vpn_status.lock().ok().and_then(|mut v| {
                if v.state != "connected" {
                    return None;
                }
                v.download_bps = down_bps;
                v.upload_bps = up_bps;
                v.download_bytes = cur_down;
                v.upload_bytes = cur_up;
                v.traffic_history = history.clone();
                Some(v.clone())
            });
            if let Some(snap) = updated {
                let _ = app.emit("event:vpnStatus", &snap);
            } else {
                return;
            }
        }
    });
}

fn spawn_connection_monitor(app: AppHandle, rt: Arc<AppRuntime>, gen: u64) {
    tauri::async_runtime::spawn(async move {
        let mut consecutive_failures = 0u32;
        loop {
            tokio::time::sleep(Duration::from_secs(30)).await;
            if rt.connect_gen.load(Ordering::SeqCst) != gen || rt.is_quitting.load(Ordering::SeqCst)
            {
                return;
            }
            let (settings, status) = {
                let settings = rt
                    .persisted
                    .lock()
                    .map(|p| p.settings.clone())
                    .unwrap_or_default();
                let status = rt.vpn_status.lock().map(|v| v.clone()).unwrap_or_default();
                (settings, status)
            };
            if status.state != "connected" {
                return;
            }
            if settings.idle_disconnect_min > 0 {
                if let Some(connected_at) = status.connected_at {
                    let idle_ms = settings.idle_disconnect_min as u64 * 60_000;
                    if now_ms().saturating_sub(connected_at) >= idle_ms {
                        rt.add_log(&app, "app", "info", "Idle disconnect timer reached; disconnecting.");
                        disconnect_vpn_impl(&app, &rt, false).await;
                        return;
                    }
                }
            }
            if !settings.auto_failover {
                consecutive_failures = 0;
                continue;
            }
            let probe = probe_through_socks5(
                "127.0.0.1",
                settings.socks_port,
                "https://www.gstatic.com/generate_204",
                8000,
            )
            .await;
            if rt.connect_gen.load(Ordering::SeqCst) != gen {
                return;
            }
            if probe.ok {
                consecutive_failures = 0;
            } else {
                consecutive_failures += 1;
                rt.add_log(
                    &app,
                    "app",
                    "warn",
                    &format!("Auto-failover health check failed ({consecutive_failures}/2)."),
                );
                if consecutive_failures >= 2 {
                    rt.add_log(&app, "app", "warn", "Auto-failover: switching to next node.");
                    let _ = next_node_impl(&app, &rt).await;
                    return;
                }
            }
        }
    });
}

async fn next_node_impl(app: &AppHandle, rt: &Arc<AppRuntime>) -> Value {
    let status = rt.vpn_status.lock().map(|v| v.clone()).unwrap_or_default();
    if status.state != "connected" && status.state != "connecting" {
        return json!({ "ok": false, "error": "Next Node needs a connected or connecting tunnel." });
    }
    if status.engine == "firefox" {
        // Firefox: pick next reachable server excluding the current one.
        let current = status
            .config_id
            .as_deref()
            .and_then(|id| id.strip_prefix("fx:"))
            .unwrap_or("")
            .to_string();
        let next = {
            let Ok(p) = rt.persisted.lock() else {
                return json!({ "ok": false, "error": "State lock failed." });
            };
            p.firefox
                .servers
                .iter()
                .filter(|s| s.id != current && s.reachable && s.ping_ms.is_some())
                .min_by_key(|s| s.ping_ms.unwrap_or(u64::MAX))
                .or_else(|| p.firefox.servers.iter().find(|s| s.id != current))
                .map(|s| s.id.clone())
        };
        let Some(server_id) = next else {
            return json!({ "ok": false, "error": "No other Firefox server available; current connection left untouched." });
        };
        if let Ok(mut p) = rt.persisted.lock() {
            p.firefox.selected_server_id = Some(server_id.clone());
        }
        rt.save_and_emit_state(app);
        rt.connect_gen.fetch_add(1, Ordering::SeqCst); // cancel in-flight attempt
        let res = connect_firefox_impl(app, rt).await;
        return json!({ "ok": res.get("ok").cloned().unwrap_or(json!(false)),
                       "engine": "firefox", "serverId": server_id, "connect": res });
    }

    let current_id = status.config_id.clone().unwrap_or_default();
    let mut exclude: HashSet<String> = rt
        .failed_nodes
        .lock()
        .map(|f| f.clone())
        .unwrap_or_default();
    if !current_id.is_empty() {
        exclude.insert(current_id.clone());
    }
    let candidate = {
        let Ok(p) = rt.persisted.lock() else {
            return json!({ "ok": false, "error": "State lock failed." });
        };
        let cands: Vec<(String, bool, Option<u64>)> = p
            .configs
            .iter()
            .map(|c| (c.id.clone(), c.verified, c.ping_ms))
            .collect();
        parity::pick_next_id(&cands, &exclude)
    };
    let Some(next_id) = candidate else {
        // Honest no-candidate: current attempt/connection stays untouched.
        return json!({ "ok": false, "error": "No other node available; current connection left untouched." });
    };
    if let Ok(mut f) = rt.failed_nodes.lock() {
        if !current_id.is_empty() {
            f.insert(current_id.clone());
        }
    }
    rt.add_log(app, "app", "info", "Next Node: switching to the next best node.");
    let res = connect_vpn_impl_preempt(app, rt, Some(next_id.clone()), true).await;
    let ok = res.get("ok").and_then(|v| v.as_bool()).unwrap_or(false);
    if !ok {
        if let Ok(mut f) = rt.failed_nodes.lock() {
            f.insert(next_id.clone());
        }
    }
    json!({ "ok": ok, "engine": "xray", "configId": next_id,
            "previousConfigId": current_id, "connect": res })
}

async fn ping_test_impl(app: &AppHandle, rt: &Arc<AppRuntime>) -> Value {
    let status = rt.vpn_status.lock().map(|v| v.clone()).unwrap_or_default();
    if status.state != "connected" {
        return json!({ "ok": false, "error": "Ping test needs a connected tunnel." });
    }
    let _ = app.emit("event:pingTest", &json!({ "phase": "testing", "testedAtMs": now_ms() }));
    let settings = rt
        .persisted
        .lock()
        .map(|p| p.settings.clone())
        .unwrap_or_default();
    let snap = status.active_config_snapshot.clone();
    let use_tcp = settings.delay_test_type == "tcp"
        && snap
            .as_ref()
            .map(|c| !matches!(c.protocol.to_ascii_lowercase().as_str(), "hysteria" | "hysteria2" | "hy2" | "firefox"))
            .unwrap_or(false);

    let (ok, ping_ms, error, method): (bool, Option<u64>, Option<String>, &str) = if use_tcp {
        let c = snap.clone().unwrap();
        let t0 = std::time::Instant::now();
        match tokio::time::timeout(
            Duration::from_millis(settings.scan_timeout_ms.max(3000)),
            tokio::net::TcpStream::connect((c.host.as_str(), c.port)),
        )
        .await
        {
            Ok(Ok(_stream)) => (true, Some(t0.elapsed().as_millis().max(1) as u64), None, "tcp"),
            Ok(Err(e)) => (false, None, Some(format!("TCP connect failed: {e}")), "tcp"),
            Err(_) => (false, None, Some("TCP connect timed out".into()), "tcp"),
        }
    } else {
        let probe = probe_through_socks5_mode(
            "127.0.0.1",
            settings.socks_port,
            "https://www.gstatic.com/generate_204",
            settings.scan_timeout_ms.max(8000),
            &settings.delay_test_mode,
        )
        .await;
        (probe.ok, probe.latency_ms, probe.error, "https")
    };

    if ok {
        if let Some(ms) = ping_ms {
            let mut vpn = status.clone();
            vpn.ping_ms = Some(ms);
            if let Some(s) = vpn.active_config_snapshot.as_mut() {
                s.ping_ms = Some(ms);
                s.last_tested_at = Some(now_ms());
            }
            rt.set_vpn_status(app, vpn);
            if let (Ok(mut p), Some(cid)) = (rt.persisted.lock(), status.config_id.clone()) {
                if let Some(c) = p.configs.iter_mut().find(|c| c.id == cid) {
                    c.ping_ms = Some(ms);
                    c.verified = true;
                    c.last_tested_at = Some(now_ms());
                }
            }
            rt.save_and_emit_state(app);
        }
    }
    let result = json!({ "ok": ok, "pingMs": ping_ms, "method": method,
            "mode": settings.delay_test_mode, "error": error,
            "testedAtMs": now_ms() });
    let _ = app.emit("event:pingTest", &json!({
        "phase": if ok { "done" } else { "error" },
        "ok": ok, "pingMs": ping_ms, "method": method,
        "mode": settings.delay_test_mode, "error": error,
        "testedAtMs": now_ms(),
    }));
    result
}

fn set_speed_state(app: &AppHandle, rt: &Arc<AppRuntime>, st: SpeedTestState) {
    if let Ok(mut g) = rt.speed_state.lock() {
        *g = st.clone();
    }
    let _ = app.emit("event:speedTest", &st);
    rt.emit_state_only(app);
}

async fn speed_stream_download(
    client: &reqwest::Client,
    host: &str,
    bytes: u64,
    rt: &Arc<AppRuntime>,
    count_progress: bool,
) -> Result<(u64, u64, u64), String> {
    use futures_util::StreamExt;
    let url = format!("https://{host}/__down?bytes={bytes}");
    let resp = tokio::time::timeout(
        Duration::from_millis(parity::SPEED_ROUND_DEADLINE_MS),
        client.get(&url).send(),
    )
    .await
    .map_err(|_| "Speed test download timed out".to_string())?
    .map_err(|e| format!("Speed test download failed: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Speed test server replied HTTP {}", resp.status().as_u16()));
    }
    let mut stream = resp.bytes_stream();
    let mut received: u64 = 0;
    let mut first_ms: u64 = 0;
    let start = std::time::Instant::now();
    while received < bytes {
        if rt.speed_cancel.load(Ordering::SeqCst) {
            return Err("__CANCELED__".into());
        }
        let chunk = tokio::time::timeout(Duration::from_millis(3000), stream.next())
            .await
            .map_err(|_| "Speed test download stalled".to_string())?;
        let Some(chunk) = chunk else { break };
        let chunk = chunk.map_err(|e| format!("Speed test download failed: {e}"))?;
        if first_ms == 0 {
            first_ms = now_ms();
        }
        let take = (chunk.len() as u64).min(bytes - received);
        received += take;
        if count_progress {
            if let Ok(mut g) = rt.speed_state.lock() {
                g.bytes_transferred += take;
            }
        }
        if start.elapsed().as_millis() as u64 > parity::SPEED_ROUND_DEADLINE_MS {
            break;
        }
    }
    Ok((received, if first_ms == 0 { now_ms() } else { first_ms }, now_ms()))
}

async fn speed_stream_upload(
    client: &reqwest::Client,
    host: &str,
    bytes: u64,
    rt: &Arc<AppRuntime>,
) -> Result<(u64, u64, u64), String> {
    // Body is yielded in chunks so cancel/progress are real; bytes only
    // count as measured once the server answers 200 (Android rule).
    let rt_body = rt.clone();
    let mut sent: u64 = 0;
    let body_stream = futures_util::stream::poll_fn(move |_| {
        if rt_body.speed_cancel.load(Ordering::SeqCst) || sent >= bytes {
            return std::task::Poll::Ready(None);
        }
        let n = (bytes - sent).min(16_384);
        sent += n;
        if let Ok(mut g) = rt_body.speed_state.lock() {
            g.bytes_transferred += n;
        }
        std::task::Poll::Ready(Some(Ok::<Vec<u8>, std::io::Error>(vec![0xA5u8; n as usize])))
    });
    let first_ms = now_ms();
    let url = format!("https://{host}/__up?bytes={bytes}");
    let resp = tokio::time::timeout(
        Duration::from_millis(parity::SPEED_ROUND_DEADLINE_MS),
        client
            .post(&url)
            .header("Content-Type", "application/octet-stream")
            .header("Content-Length", bytes.to_string())
            .body(reqwest::Body::wrap_stream(body_stream))
            .send(),
    )
    .await
    .map_err(|_| "Speed test upload timed out".to_string())?
    .map_err(|e| format!("Speed test upload failed: {e}"))?;
    if rt.speed_cancel.load(Ordering::SeqCst) {
        return Err("__CANCELED__".into());
    }
    if !resp.status().is_success() {
        return Err(format!("Speed test server replied HTTP {}", resp.status().as_u16()));
    }
    Ok((bytes, first_ms, now_ms()))
}

async fn speed_test_impl(app: &AppHandle, rt: &Arc<AppRuntime>) -> Value {
    let status = rt.vpn_status.lock().map(|v| v.clone()).unwrap_or_default();
    if status.state != "connected" {
        return json!({ "ok": false, "error": "Speed test needs a connected tunnel." });
    }
    let already = rt
        .speed_state
        .lock()
        .map(|g| g.phase == "downloading" || g.phase == "uploading")
        .unwrap_or(false);
    if already {
        return json!({ "ok": false, "error": "A speed test is already running." });
    }
    let settings = rt
        .persisted
        .lock()
        .map(|p| p.settings.clone())
        .unwrap_or_default();
    let proxy = match reqwest::Proxy::all(format!("socks5h://127.0.0.1:{}", settings.socks_port)) {
        Ok(p) => p,
        Err(e) => return json!({ "ok": false, "error": format!("Invalid SOCKS5 proxy: {e}") }),
    };
    let client = match reqwest::Client::builder()
        .proxy(proxy)
        .user_agent("ArminNg-SpeedTest")
        .build()
    {
        Ok(c) => c,
        Err(e) => return json!({ "ok": false, "error": format!("HTTP client error: {e}") }),
    };

    rt.speed_cancel.store(false, Ordering::SeqCst);
    set_speed_state(app, rt, SpeedTestState {
        phase: "downloading".into(),
        ..SpeedTestState::default()
    });
    // Live progress heartbeat: bytes_transferred moves during the
    // streams, but set_speed_state only fires on phase changes.
    {
        let app_hb = app.clone();
        let rt_hb = rt.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(500)).await;
                let st = rt_hb.speed_state.lock().map(|g| g.clone()).unwrap_or_default();
                if st.phase != "downloading" && st.phase != "uploading" {
                    break;
                }
                let _ = app_hb.emit("event:speedTest", &st);
            }
        });
    }

    // Warm-up (25 KB, discarded) then 2x225 KB down, 2x225 KB up.
    // Planned body bytes 925_000 <= 1_000_000 budget, same as Android.
    let _ = speed_stream_download(&client, parity::SPEED_SERVER_HOST, parity::SPEED_WARMUP_BYTES, rt, false).await;

    let run_phase = |samples: Vec<Result<(u64, u64, u64), String>>| -> Result<(u64, f64), String> {
        let mut ok_samples: Vec<(u64, u64, u64)> = Vec::new();
        let mut last_err: Option<String> = None;
        for s in samples {
            match s {
                Ok(v) => ok_samples.push(v),
                Err(e) => {
                    if e == "__CANCELED__" {
                        return Err(e);
                    }
                    last_err = Some(e);
                }
            }
        }
        let bytes: u64 = ok_samples.iter().map(|s| s.0).sum();
        let rate = parity::aggregate_mbps(&ok_samples);
        if bytes < parity::SPEED_MIN_MEASURED_BYTES || rate <= 0.0 {
            return Err(last_err.unwrap_or_else(|| "Speed test moved too little data".into()));
        }
        Ok((bytes, rate))
    };

    let (d1, d2) = tokio::join!(
        speed_stream_download(&client, parity::SPEED_STREAM_HOSTS[0], parity::SPEED_DOWNLOAD_STREAM_BYTES, rt, true),
        speed_stream_download(&client, parity::SPEED_STREAM_HOSTS[1], parity::SPEED_DOWNLOAD_STREAM_BYTES, rt, true)
    );
    let (download_bytes, download_mbps) = match run_phase(vec![d1, d2]) {
        Ok(v) => v,
        Err(e) => return finish_speed_error(app, rt, e),
    };

    {
        let mut st = rt.speed_state.lock().map(|g| g.clone()).unwrap_or_default();
        st.phase = "uploading".into();
        st.download_mbps = Some(download_mbps);
        set_speed_state(app, rt, st);
    }
    let (u1, u2) = tokio::join!(
        speed_stream_upload(&client, parity::SPEED_STREAM_HOSTS[0], parity::SPEED_UPLOAD_STREAM_BYTES, rt),
        speed_stream_upload(&client, parity::SPEED_STREAM_HOSTS[1], parity::SPEED_UPLOAD_STREAM_BYTES, rt)
    );
    let (upload_bytes, upload_mbps) = match run_phase(vec![u1, u2]) {
        Ok(v) => v,
        Err(e) => return finish_speed_error(app, rt, e),
    };

    let tested_at = now_ms();
    let total = download_bytes + upload_bytes;
    set_speed_state(app, rt, SpeedTestState {
        phase: "done".into(),
        download_mbps: Some(download_mbps),
        upload_mbps: Some(upload_mbps),
        bytes_transferred: total,
        tested_at_ms: Some(tested_at),
        error: None,
    });
    rt.add_log(app, "app", "info", &format!(
        "Speed test through tunnel: down {download_mbps:.1} Mbps, up {upload_mbps:.1} Mbps ({total} bytes)."
    ));
    json!({ "ok": true, "downloadMbps": download_mbps, "uploadMbps": upload_mbps,
            "downloadBytes": download_bytes, "uploadBytes": upload_bytes,
            "bytesTransferred": total, "testedAtMs": tested_at,
            "serverHost": parity::SPEED_SERVER_HOST,
            "budgetBytes": parity::SPEED_TOTAL_BUDGET_BYTES })
}

fn finish_speed_error(app: &AppHandle, rt: &Arc<AppRuntime>, err: String) -> Value {
    if err == "__CANCELED__" {
        set_speed_state(app, rt, SpeedTestState {
            phase: "canceled".into(),
            ..SpeedTestState::default()
        });
        return json!({ "ok": false, "canceled": true });
    }
    set_speed_state(app, rt, SpeedTestState {
        phase: "error".into(),
        error: Some(err.clone()),
        ..SpeedTestState::default()
    });
    rt.add_log(app, "app", "error", &format!("Speed test failed: {err}"));
    json!({ "ok": false, "error": err })
}

// ============================================================================
// TAURI IPC COMMANDS
// ============================================================================
#[tauri::command]
fn win_minimize(window: WebviewWindow) {
    let _ = window.minimize();
}

#[tauri::command]
fn win_maximize(window: WebviewWindow) -> bool {
    let currently_max = window.is_maximized().unwrap_or(false);
    if currently_max {
        let _ = window.unmaximize();
        false
    } else {
        let _ = window.maximize();
        true
    }
}

#[tauri::command]
fn win_close(app: AppHandle, window: WebviewWindow) {
    let rt = app.state::<Arc<AppRuntime>>();
    let min_to_tray = rt
        .persisted
        .lock()
        .map(|p| p.settings.minimize_to_tray)
        .unwrap_or(true);
    if min_to_tray {
        let _ = window.hide();
    } else {
        rt.is_quitting.store(true, Ordering::SeqCst);
        let app_clone = app.clone();
        tauri::async_runtime::spawn(async move {
            let rt_arc = app_clone.state::<Arc<AppRuntime>>().inner().clone();
            let _ = disconnect_vpn_impl(&app_clone, &rt_arc, true).await;
            app_clone.exit(0);
        });
    }
}

#[tauri::command]
fn open_external(app: AppHandle, url: String) -> bool {
    let trimmed = url.trim();
    if trimmed.to_ascii_lowercase().starts_with("https://")
        || trimmed.to_ascii_lowercase().starts_with("http://")
    {
        app.opener().open_url(trimmed, None::<&str>).is_ok()
    } else {
        false
    }
}

#[tauri::command]
fn open_data_dir(app: AppHandle) -> bool {
    let rt = app.state::<Arc<AppRuntime>>();
    let _ = fs::create_dir_all(&rt.data_dir);
    app.opener()
        .open_path(rt.data_dir.to_string_lossy().as_ref(), None::<&str>)
        .is_ok()
}

#[tauri::command]
fn get_initial_state(app: AppHandle) -> PublicState {
    let rt = app.state::<Arc<AppRuntime>>();
    rt.public_state(&app)
}

#[tauri::command]
fn get_network_info(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    let settings = rt
        .persisted
        .lock()
        .map(|p| p.settings.clone())
        .unwrap_or_default();
    json!({
        "localIp": detect_local_ipv4(),
        "ifaceName": "LAN",
        "dns": settings.dns_server,
        "socksPort": settings.socks_port,
        "httpPort": settings.http_port,
        "vpnEngine": settings.vpn_engine,
    })
}

#[tauri::command]
fn get_app_info(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    let version = app.package_info().version.to_string();
    json!({
        "version": version,
        "runtime": "Tauri 2 · Rust",
        "tauri": tauri::VERSION,
        "platform": std::env::consts::OS,
        "arch": std::env::consts::ARCH,
        "xrayInstalled": rt.xray.has_binary(),
        "xrayPath": rt.xray.get_binary_path().to_string_lossy(),
        "firefoxCoreStatus": rt.firefox.core_status_label(&rt.data_dir),
        "userData": rt.data_dir.to_string_lossy(),
    })
}

#[tauri::command]
async fn update_settings(app: AppHandle, patch: SettingsPatch) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();

    let (prev, next, xray_relevant_changed, engine_changed) = {
        let Ok(mut guard) = rt.persisted.lock() else {
            return json!({ "ok": false, "error": "State lock failed." });
        };
        let prev = guard.settings.clone();
        let s = &mut guard.settings;

        if let Some(v) = patch.theme {
            if matches!(v.as_str(), "obsidian" | "paper" | "system") {
                s.theme = v;
            }
        }
        if let Some(v) = patch.accent {
            if matches!(
                v.as_str(),
                "materialYou" | "blue" | "emerald" | "violet" | "rose" | "amber" | "cyan"
                    | "monochrome"
            ) {
                s.accent = v;
            }
        }
        if let Some(v) = patch.language {
            if matches!(v.as_str(), "en" | "fa") {
                s.language = v;
            }
        }
        if let Some(v) = patch.vpn_engine {
            if matches!(v.as_str(), "xray" | "firefox") {
                s.vpn_engine = v;
            }
        }
        if let Some(v) = patch.system_proxy {
            s.system_proxy = v;
        }
        if let Some(v) = patch.minimize_to_tray {
            s.minimize_to_tray = v;
        }
        if let Some(v) = patch.autostart {
            s.autostart = v;
        }
        if let Some(v) = patch.allow_lan {
            s.allow_lan = v;
        }
        if let Some(v) = patch.bypass_lan {
            s.bypass_lan = v;
        }
        if let Some(v) = patch.socks_port {
            s.socks_port = v;
        }
        if let Some(v) = patch.http_port {
            s.http_port = v;
        }
        if let Some(v) = patch.dns_server {
            s.dns_server = v;
        }
        if let Some(v) = patch.scan_method {
            if matches!(v.as_str(), "https" | "tcp") {
                s.scan_method = v;
            }
        }
        if let Some(v) = patch.scan_mode {
            if matches!(v.as_str(), "warm" | "cold") {
                s.scan_mode = v;
            }
        }
        if let Some(v) = patch.scan_concurrency {
            s.scan_concurrency = v;
        }
        if let Some(v) = patch.scan_timeout_ms {
            s.scan_timeout_ms = v;
        }
        if let Some(v) = patch.scan_test_url {
            s.scan_test_url = v;
        }
        if let Some(v) = patch.auto_failover {
            s.auto_failover = v;
        }
        if let Some(v) = patch.routing_mode {
            if matches!(v.as_str(), "global" | "bypassLan" | "bypassIran") {
                s.routing_mode = v;
            }
        }
        if let Some(v) = patch.dns_preset {
            if matches!(v.as_str(), "cloudflare" | "google" | "quad9" | "adguard" | "custom") {
                s.dns_preset = v;
            }
        }
        if let Some(v) = patch.custom_doh_url {
            s.custom_doh_url = v;
        }
        if let Some(v) = patch.bypass_domains {
            s.bypass_domains = v;
        }
        if let Some(v) = patch.block_quic {
            s.block_quic = v;
        }
        if let Some(v) = patch.tls_fragment {
            s.tls_fragment = v;
        }
        if let Some(v) = patch.enable_local_proxy {
            s.enable_local_proxy = v;
        }
        if let Some(v) = patch.idle_disconnect_min {
            s.idle_disconnect_min = v;
        }
        if let Some(v) = patch.auto_scan_interval_min {
            s.auto_scan_interval_min = v;
        }
        if let Some(v) = patch.skip_private_hosts {
            s.skip_private_hosts = v;
        }
        if let Some(v) = patch.batch_concurrency {
            s.batch_concurrency = v;
        }
        // Delay-test aliases stay synced with the scan equivalents.
        if let Some(v) = patch.delay_test_mode {
            if matches!(v.as_str(), "warm" | "cold") {
                s.delay_test_mode = v.clone();
                s.scan_mode = v;
            }
        }
        if let Some(v) = patch.delay_test_type {
            if matches!(v.as_str(), "https" | "tcp") {
                s.delay_test_type = v.clone();
                s.scan_method = v;
            }
        }
        s.delay_test_mode = s.scan_mode.clone();
        s.delay_test_type = s.scan_method.clone();

        s.sanitize();

        let engine_diff = prev.vpn_engine != s.vpn_engine;
        let xray_changed = prev.socks_port != s.socks_port
            || prev.http_port != s.http_port
            || prev.allow_lan != s.allow_lan
            || prev.bypass_lan != s.bypass_lan
            || prev.dns_server != s.dns_server
            || prev.routing_mode != s.routing_mode
            || prev.dns_preset != s.dns_preset
            || prev.custom_doh_url != s.custom_doh_url
            || prev.bypass_domains != s.bypass_domains
            || prev.block_quic != s.block_quic
            || prev.tls_fragment != s.tls_fragment
            || prev.enable_local_proxy != s.enable_local_proxy;

        (prev, s.clone(), xray_changed, engine_diff)
    };

    if prev.autostart != next.autostart {
        let auto = app.autolaunch();
        let res = if next.autostart {
            auto.enable()
        } else {
            auto.disable()
        };
        if let Err(e) = res {
            rt.add_log(
                &app,
                "app",
                "warn",
                &format!("Failed updating autostart setting: {e}"),
            );
            if let Ok(mut guard) = rt.persisted.lock() {
                guard.settings.autostart = prev.autostart;
            }
        }
    }

    let is_connected = rt
        .vpn_status
        .lock()
        .map(|v| v.state == "connected" || v.state == "connecting")
        .unwrap_or(false);
    let active_config_id = rt.vpn_status.lock().ok().and_then(|v| v.config_id.clone());

    let mut reconnected = false;
    let mut live_error: Option<String> = None;

    if engine_changed {
        if is_connected {
            // Live engine switch: stop the old engine, start the new
            // one and probe before claiming Connected (connect_*_impl
            // do the probe; failure surfaces as an honest error).
            disconnect_vpn_impl(&app, &rt, true).await;
            rt.save_and_emit_state(&app);
            let conn_res = if next.vpn_engine == "firefox" {
                connect_firefox_impl(&app, &rt).await
            } else {
                connect_vpn_impl(&app, &rt, active_config_id.clone()).await
            };
            reconnected = conn_res.get("ok").and_then(|v| v.as_bool()).unwrap_or(false);
            if !reconnected && !conn_res.get("canceled").and_then(|v| v.as_bool()).unwrap_or(false) {
                live_error = conn_res
                    .get("error")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string());
                if conn_res.get("needsAccount").and_then(|v| v.as_bool()).unwrap_or(false) {
                    return json!({
                        "ok": false,
                        "error": live_error,
                        "needsAccount": true,
                        "reconnected": false,
                        "settings": rt.persisted.lock().map(|p| p.settings.clone()).unwrap_or(next),
                    });
                }
            }
        } else if let Ok(mut v) = rt.vpn_status.lock() {
            v.engine = next.vpn_engine.clone();
            let snap = v.clone();
            drop(v);
            rt.set_vpn_status(&app, snap);
        }
        rt.save_and_emit_state(&app);
    } else if is_connected && xray_relevant_changed {
        rt.save_and_emit_state(&app);
        let conn_res = if next.vpn_engine == "firefox" {
            connect_firefox_impl(&app, &rt).await
        } else {
            connect_vpn_impl(&app, &rt, active_config_id).await
        };
        reconnected = conn_res.get("ok").and_then(|v| v.as_bool()).unwrap_or(false);
        if !reconnected {
            live_error = conn_res
                .get("error")
                .and_then(|v| v.as_str())
                .map(|s| s.to_string());
        }
    } else if is_connected && prev.system_proxy != next.system_proxy {
        let mut vpn = rt.vpn_status.lock().map(|g| g.clone()).unwrap_or_default();
        if next.system_proxy {
            match proxy::enable_windows_system_proxy(&rt.proxy_backup_path, next.http_port) {
                Ok(ok) => {
                    vpn.system_proxy_active = ok;
                    if ok {
                        rt.add_log(
                            &app,
                            "app",
                            "info",
                            &format!(
                                "Windows system proxy enabled -> 127.0.0.1:{}",
                                next.http_port
                            ),
                        );
                    }
                }
                Err(e) => {
                    vpn.system_proxy_active = false;
                    live_error = Some(e);
                }
            }
        } else {
            let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
            vpn.system_proxy_active = false;
            rt.add_log(
                &app,
                "app",
                "info",
                "Restored previous Windows system proxy (toggle-off)",
            );
        }
        rt.set_vpn_status(&app, vpn);
        rt.save_and_emit_state(&app);
    } else {
        rt.save_and_emit_state(&app);
    }

    let final_settings = rt
        .persisted
        .lock()
        .map(|p| p.settings.clone())
        .unwrap_or(next);

    json!({
        "ok": live_error.is_none(),
        "error": live_error,
        "reconnected": reconnected,
        "settings": final_settings,
    })
}

#[tauri::command]
async fn vpn_connect(app: AppHandle, config_id: Option<String>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    connect_vpn_impl(&app, &rt, config_id).await
}

#[tauri::command]
async fn vpn_disconnect(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    disconnect_vpn_impl(&app, &rt, false).await
}

#[tauri::command]
async fn vpn_next_node(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    next_node_impl(&app, &rt).await
}

#[tauri::command]
async fn vpn_reload(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let status = rt.vpn_status.lock().map(|v| v.clone()).unwrap_or_default();
    if status.engine == "firefox" {
        rt.connect_gen.fetch_add(1, Ordering::SeqCst);
        return connect_firefox_impl(&app, &rt).await;
    }
    match status.config_id.clone() {
        Some(cid) => connect_vpn_impl_preempt(&app, &rt, Some(cid), true).await,
        None => json!({ "ok": false, "error": "Nothing to reload; no node was connected." }),
    }
}

#[tauri::command]
async fn vpn_ping_test(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    ping_test_impl(&app, &rt).await
}

#[tauri::command]
async fn vpn_speed_test(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    speed_test_impl(&app, &rt).await
}

#[tauri::command]
fn vpn_speed_test_cancel(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    rt.speed_cancel.store(true, Ordering::SeqCst);
    json!({ "ok": true })
}

/// Windows JSON backup (settings + sources + configs + pins).
/// Firefox account tokens are deliberately excluded. This is NOT the
/// Android AES-GCM encrypted envelope; see PARITY_FA.md.
#[tauri::command]
fn backup_export(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let Ok(p) = rt.persisted.lock() else {
        return json!({ "ok": false, "error": "State lock failed." });
    };
    let payload = json!({
        "format": "arminng-windows-backup",
        "version": 1,
        "exportedAtMs": now_ms(),
        "settings": p.settings,
        "sources": p.sources,
        "configs": p.configs,
        "pinnedCountries": p.pinned_countries,
        "selectedConfigId": p.selected_config_id,
    });
    json!({ "ok": true, "backup": payload.to_string(),
            "sources": p.sources.len(), "configs": p.configs.len() })
}

#[tauri::command]
async fn backup_import(app: AppHandle, backup_text: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let parsed: Value = match serde_json::from_str(&backup_text) {
        Ok(v) => v,
        Err(e) => return json!({ "ok": false, "error": format!("Invalid backup JSON: {e}") }),
    };
    if parsed.get("format").and_then(|v| v.as_str()) != Some("arminng-windows-backup") {
        return json!({ "ok": false, "error": "Not an ArminNg Windows backup (Android encrypted backups are not importable here)." });
    }
    let settings: crate::state::AppSettings = match parsed
        .get("settings")
        .cloned()
        .map(serde_json::from_value)
        .transpose()
    {
        Ok(Some(s)) => s,
        _ => return json!({ "ok": false, "error": "Backup settings are missing or invalid." }),
    };
    let sources: Vec<SourceItem> = parsed
        .get("sources")
        .cloned()
        .and_then(|v| serde_json::from_value(v).ok())
        .unwrap_or_default();
    let configs: Vec<ProxyConfig> = parsed
        .get("configs")
        .cloned()
        .and_then(|v| serde_json::from_value(v).ok())
        .unwrap_or_default();
    let pinned: Vec<String> = parsed
        .get("pinnedCountries")
        .cloned()
        .and_then(|v| serde_json::from_value(v).ok())
        .unwrap_or_default();
    let selected = parsed
        .get("selectedConfigId")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    disconnect_vpn_impl(&app, &rt, true).await;
    let (ns, nc) = (sources.len(), configs.len());
    if let Ok(mut p) = rt.persisted.lock() {
        p.settings = settings;
        p.settings.sanitize();
        p.sources = sources;
        p.configs = configs;
        p.pinned_countries = pinned;
        p.selected_config_id = selected.filter(|id| p.configs.iter().any(|c| &c.id == id));
    }
    rt.save_and_emit_state(&app);
    rt.add_log(&app, "app", "info", &format!("Backup imported: {ns} sources, {nc} configs."));
    json!({ "ok": true, "sources": ns, "configs": nc })
}

/// Export raw config links (Android ResultsExporter equivalent).
#[tauri::command]
fn configs_export_text(app: AppHandle, source_id: Option<String>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let Ok(p) = rt.persisted.lock() else {
        return json!({ "ok": false, "error": "State lock failed." });
    };
    let links: Vec<&str> = p
        .configs
        .iter()
        .filter(|c| source_id.as_deref().map(|sid| c.source_id == sid).unwrap_or(true))
        .map(|c| c.raw.trim())
        .filter(|r| !r.is_empty())
        .collect();
    json!({ "ok": true, "count": links.len(), "text": links.join("\n") })
}

#[tauri::command]
fn config_select(app: AppHandle, config_id: Option<String>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    if let Ok(mut p) = rt.persisted.lock() {
        p.selected_config_id = config_id.filter(|s| !s.is_empty());
    }
    rt.save_and_emit_state(&app);
    json!({ "ok": true })
}

#[tauri::command]
fn proxy_restore(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    match proxy::restore_windows_system_proxy(&rt.proxy_backup_path) {
        Ok(restored) => {
            if restored {
                rt.add_log(
                    &app,
                    "app",
                    "info",
                    "Restored previous Windows system proxy (manual-restore)",
                );
                if let Ok(mut vpn) = rt.vpn_status.lock() {
                    vpn.system_proxy_active = false;
                    let clone = vpn.clone();
                    drop(vpn);
                    rt.set_vpn_status(&app, clone);
                }
            }
            rt.save_and_emit_state(&app);
            json!({ "ok": true, "restored": restored })
        }
        Err(e) => {
            rt.add_log(
                &app,
                "app",
                "error",
                &format!("Manual proxy restore failed: {e}"),
            );
            json!({ "ok": false, "restored": false, "error": e })
        }
    }
}

#[tauri::command]
async fn xray_ensure(app: AppHandle, force_redownload: Option<bool>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let app_dl = app.clone();
    match rt
        .xray
        .ensure_binary(
            move |prog| {
                let _ = app_dl.emit("event:xrayDownload", &prog);
            },
            force_redownload.unwrap_or(false),
        )
        .await
    {
        Ok(bin) => {
            let _ = app.emit(
                "event:xrayDownload",
                &XrayDownloadProgress {
                    stage: "ready".into(),
                    percent: 100,
                    message: String::new(),
                    tag: None,
                    mb_rec: None,
                    mb_tot: None,
                },
            );
            json!({ "ok": true, "path": bin.to_string_lossy() })
        }
        Err(msg) => {
            let _ = app.emit(
                "event:xrayDownload",
                &XrayDownloadProgress {
                    stage: "error".into(),
                    percent: 0,
                    message: msg.clone(),
                    tag: None,
                    mb_rec: None,
                    mb_tot: None,
                },
            );
            rt.add_log(&app, "app", "error", &format!("Xray download failed: {msg}"));
            json!({ "ok": false, "error": msg })
        }
    }
}

#[tauri::command]
async fn source_add_sub(app: AppHandle, name: Option<String>, url: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    add_subscription_impl(&app, &rt, name, url).await
}

#[tauri::command]
async fn source_smart_import(app: AppHandle, raw_text: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let text = raw_text.trim();
    if text.is_empty() {
        return json!({ "ok": false, "kind": "unknown", "error": "Clipboard is empty." });
    }

    let det = detect_smart_import(text);
    if let Some(reason) = det.unsupported_reason {
        return json!({
            "ok": false,
            "kind": det.kind_label,
            "error": reason,
        });
    }

    let mut total_configs_added = 0usize;
    let mut subs_added = 0usize;
    let mut sub_errors: Vec<String> = Vec::new();
    let mut first_added_id: Option<String> = None;

    // 1. Direct / Base64 / Clash / JSON / SIP008 configs
    if !det.config_lines.is_empty() {
        let (src_name, src_badge) = match det.kind {
            SmartImportKind::ClashYaml => ("Clash YAML", "YAML"),
            SmartImportKind::JsonConfig => ("JSON Config", "JSON"),
            SmartImportKind::Sip008 => ("SIP008", "SS"),
            SmartImportKind::Base64Bundle => ("Pasted Bundle", "B64"),
            _ => ("Pasted Configs", "URI"),
        };

        let source_id = {
            let Ok(mut p) = rt.persisted.lock() else {
                return json!({ "ok": false, "error": "State lock failed." });
            };
            if let Some(existing) = p
                .sources
                .iter()
                .find(|s| s.source_type == "manual" && s.name == src_name)
            {
                existing.id.clone()
            } else {
                let new_src = SourceItem {
                    id: make_id("src"),
                    name: src_name.into(),
                    source_type: "manual".into(),
                    badge: Some(src_badge.into()),
                    url: String::new(),
                    updated_at: now_ms(),
                    last_error: None,
                };
                let id = new_src.id.clone();
                p.sources.insert(0, new_src);
                id
            }
        };

        let joined = det.config_lines.join("\n");
        let parsed = parse_subscription_content(&joined, &source_id);
        if !parsed.is_empty() {
            if let Ok(mut p) = rt.persisted.lock() {
                let existing_raws: HashSet<String> = p
                    .configs
                    .iter()
                    .filter(|c| c.source_id == source_id)
                    .map(|c| c.raw.clone())
                    .collect();
                let mut fresh: Vec<ProxyConfig> = parsed
                    .into_iter()
                    .filter(|c| !existing_raws.contains(&c.raw))
                    .collect();
                total_configs_added += fresh.len();
                if first_added_id.is_none() {
                    first_added_id = fresh.first().map(|c| c.id.clone());
                }
                if let Some(s) = p.sources.iter_mut().find(|s| s.id == source_id) {
                    s.updated_at = now_ms();
                    s.last_error = None;
                }
                fresh.append(&mut p.configs);
                p.configs = fresh;
                if p.selected_config_id.is_none() {
                    p.selected_config_id = first_added_id.clone();
                }
            }
            rt.save_and_emit_state(&app);
            rt.add_log(
                &app,
                "app",
                "info",
                &format!(
                    "Smart-imported {total_configs_added} config(s) ({}).",
                    det.kind_label
                ),
            );
        }
    }

    // 2. Subscription URLs (fetched cleanly)
    for sub_url in det.subscription_urls {
        let res = add_subscription_impl(&app, &rt, None, sub_url).await;
        if res.get("ok").and_then(|v| v.as_bool()).unwrap_or(false) {
            subs_added += 1;
            total_configs_added += res
                .get("count")
                .and_then(|v| v.as_u64())
                .unwrap_or(0) as usize;
        } else if let Some(err) = res.get("error").and_then(|v| v.as_str()) {
            sub_errors.push(err.to_string());
        }
    }

    if total_configs_added == 0 && subs_added == 0 {
        let err = sub_errors.into_iter().next().unwrap_or_else(|| {
            "No valid vmess/vless/trojan/ss/hy2 config, Clash YAML, or subscription URL detected."
                .into()
        });
        return json!({
            "ok": false,
            "kind": det.kind_label,
            "error": err,
        });
    }

    json!({
        "ok": true,
        "kind": det.kind_label,
        "addedConfigs": total_configs_added,
        "addedSubs": subs_added,
        "firstId": first_added_id,
        "errors": sub_errors,
    })
}

#[tauri::command]
async fn source_import_file(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let (tx, rx) = tokio::sync::oneshot::channel();

    app.dialog()
        .file()
        .set_title("Import Configs (.txt, .json, .yaml, .yml)")
        .add_filter("Config Files", &["txt", "json", "yaml", "yml", "conf"])
        .add_filter("All Files", &["*"])
        .pick_file(move |file_path| {
            let _ = tx.send(file_path);
        });

    let picked = match rx.await {
        Ok(Some(fp)) => fp,
        _ => return json!({ "ok": false, "canceled": true }),
    };

    let path = match picked.into_path() {
        Ok(p) => p,
        Err(e) => return json!({ "ok": false, "error": format!("Invalid file path: {e}") }),
    };

    let meta = match fs::metadata(&path) {
        Ok(m) => m,
        Err(e) => return json!({ "ok": false, "error": format!("Cannot read file: {e}") }),
    };
    if meta.len() as usize > MAX_SUB_BYTES {
        let mb = (meta.len() as f64 / 1024.0 / 1024.0).round() as u64;
        return json!({
            "ok": false,
            "error": format!("File exceeds 10 MB safety limit ({mb} MB).")
        });
    }

    let content = match fs::read_to_string(&path) {
        Ok(c) => c,
        Err(e) => return json!({ "ok": false, "error": format!("Failed to read file: {e}") }),
    };

    let det = detect_smart_import(&content);
    if let Some(reason) = det.unsupported_reason {
        return json!({ "ok": false, "error": reason });
    }

    let source_id = make_id("src");
    let parsed_nodes = parse_subscription_content(&content, &source_id);
    if parsed_nodes.is_empty() {
        return json!({ "ok": false, "error": "No supported proxy configs found in that file." });
    }

    let base_name = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("Imported")
        .to_string();
    let ext = path
        .extension()
        .and_then(|s| s.to_str())
        .map(|s| s.to_ascii_uppercase())
        .unwrap_or_else(|| "FILE".into());
    let file_name = path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("file")
        .to_string();

    let count = parsed_nodes.len();
    let source = SourceItem {
        id: source_id,
        name: base_name,
        source_type: "file".into(),
        badge: Some(ext),
        url: path.to_string_lossy().into_owned(),
        updated_at: now_ms(),
        last_error: None,
    };

    if let Ok(mut p) = rt.persisted.lock() {
        p.sources.insert(0, source.clone());
        let first_id = parsed_nodes.first().map(|c| c.id.clone());
        p.configs.extend(parsed_nodes);
        if p.selected_config_id.is_none() {
            p.selected_config_id = first_id;
        }
    }
    rt.save_and_emit_state(&app);
    rt.add_log(
        &app,
        "app",
        "info",
        &format!("Imported {count} configs from {file_name}."),
    );
    json!({ "ok": true, "source": source, "count": count })
}

#[tauri::command]
async fn source_add_manual(app: AppHandle, raw_text: String) -> Value {
    source_smart_import(app, raw_text).await
}

#[tauri::command]
fn source_rename(app: AppHandle, source_id: String, name: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    let clean: String = name.trim().chars().take(60).collect();
    if clean.is_empty() {
        return json!({ "ok": false, "error": "Name cannot be empty." });
    }
    let found = if let Ok(mut p) = rt.persisted.lock() {
        if let Some(src) = p.sources.iter_mut().find(|s| s.id == source_id) {
            src.name = clean;
            true
        } else {
            false
        }
    } else {
        false
    };
    if !found {
        return json!({ "ok": false, "error": "Source not found." });
    }
    rt.save_and_emit_state(&app);
    json!({ "ok": true })
}

#[tauri::command]
async fn source_refresh(app: AppHandle, source_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    refresh_single_source_impl(&app, &rt, &source_id).await
}

#[tauri::command]
async fn source_refresh_all(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let subs: Vec<(String, String)> = rt
        .persisted
        .lock()
        .map(|p| {
            p.sources
                .iter()
                .filter(|s| s.source_type == "sub" && !s.url.is_empty())
                .map(|s| (s.id.clone(), s.name.clone()))
                .collect()
        })
        .unwrap_or_default();

    if subs.is_empty() {
        return json!({ "ok": true, "refreshed": 0, "errors": [] });
    }

    let mut refreshed = 0usize;
    let mut errors: Vec<String> = Vec::new();
    for (id, name) in subs {
        let r = refresh_single_source_impl(&app, &rt, &id).await;
        if r.get("ok").and_then(|v| v.as_bool()).unwrap_or(false) {
            refreshed += 1;
        } else {
            let err = r
                .get("error")
                .and_then(|v| v.as_str())
                .unwrap_or("Refresh failed");
            errors.push(format!("{name}: {err}"));
        }
    }
    json!({
        "ok": errors.is_empty(),
        "refreshed": refreshed,
        "errors": errors,
    })
}

#[tauri::command]
async fn source_delete(app: AppHandle, source_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let (removed_ids, removed_count) = {
        let Ok(mut p) = rt.persisted.lock() else {
            return json!({ "ok": false, "error": "State lock failed." });
        };
        let ids: HashSet<String> = p
            .configs
            .iter()
            .filter(|c| c.source_id == source_id)
            .map(|c| c.id.clone())
            .collect();
        let count = ids.len();
        p.sources.retain(|s| s.id != source_id);
        p.configs.retain(|c| c.source_id != source_id);
        if p.selected_config_id
            .as_ref()
            .map(|sel| ids.contains(sel))
            .unwrap_or(false)
        {
            p.selected_config_id = p.configs.first().map(|c| c.id.clone());
        }
        (ids, count)
    };

    let need_disconnect = rt
        .vpn_status
        .lock()
        .map(|v| {
            v.state != "disconnected"
                && v.config_id
                    .as_ref()
                    .map(|id| removed_ids.contains(id))
                    .unwrap_or(false)
        })
        .unwrap_or(false);

    if need_disconnect {
        disconnect_vpn_impl(&app, &rt, false).await;
    }

    rt.save_and_emit_state(&app);
    rt.add_log(
        &app,
        "app",
        "info",
        &format!("Deleted source and {removed_count} configs."),
    );
    json!({ "ok": true })
}

#[tauri::command]
async fn config_delete(app: AppHandle, config_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if let Ok(mut p) = rt.persisted.lock() {
        p.configs.retain(|c| c.id != config_id);
        if p.selected_config_id.as_deref() == Some(config_id.as_str()) {
            p.selected_config_id = p.configs.first().map(|c| c.id.clone());
        }
    }

    let need_disconnect = rt
        .vpn_status
        .lock()
        .map(|v| v.state != "disconnected" && v.config_id.as_deref() == Some(config_id.as_str()))
        .unwrap_or(false);
    if need_disconnect {
        disconnect_vpn_impl(&app, &rt, false).await;
    }

    rt.save_and_emit_state(&app);
    json!({ "ok": true })
}

#[tauri::command]
fn country_toggle_pin(app: AppHandle, country_code: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    let cc = country_code.trim().to_ascii_uppercase();
    if cc.is_empty() {
        return json!({ "ok": false });
    }
    let pinned = if let Ok(mut p) = rt.persisted.lock() {
        if let Some(pos) = p.pinned_countries.iter().position(|x| x == &cc) {
            p.pinned_countries.remove(pos);
        } else {
            p.pinned_countries.push(cc);
        }
        p.pinned_countries.clone()
    } else {
        Vec::new()
    };
    rt.save_and_emit_state(&app);
    json!({ "ok": true, "pinnedCountries": pinned })
}

// ============================================================================
// FIREFOX ENGINE COMMANDS
// Accounts/locations live in the Firefox core daemon (same API Android
// uses); these commands are thin wrappers + a persisted mirror for UI.
// ============================================================================

fn fx_err(rt: &Arc<AppRuntime>, app: &AppHandle, message: String) -> Value {
    if let Ok(mut err) = rt.firefox_last_error.lock() {
        *err = Some(message.clone());
    }
    rt.add_log(app, "firefox", "error", &message);
    rt.emit_state_only(app);
    json!({ "ok": false, "error": message })
}

async fn fx_sync_and_emit(app: &AppHandle, rt: &Arc<AppRuntime>) -> Result<(), String> {
    sync_firefox_from_daemon(rt).await?;
    if let Ok(mut err) = rt.firefox_last_error.lock() {
        *err = None;
    }
    rt.save_and_emit_state(app);
    Ok(())
}

/// Refresh accounts/locations from the core (spawning it if needed).
#[tauri::command]
async fn firefox_refresh(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if let Err(e) = rt.firefox.ensure_running(&rt.data_dir).await {
        return fx_err(&rt, &app, e);
    }
    match fx_sync_and_emit(&app, &rt).await {
        Ok(()) => json!({ "ok": true }),
        Err(e) => fx_err(&rt, &app, e),
    }
}

/// Start adding a Firefox account. With a session token this is the
/// browser sign-in path; otherwise email+password direct sign-in.
/// Follow with firefox_signin_poll / firefox_signin_answer for
/// email-code, TOTP or captcha steps.
#[tauri::command]
async fn firefox_signin_start(
    app: AppHandle,
    email: String,
    password: Option<String>,
    session_token: Option<String>,
) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let email = email.trim().to_string();
    if !email.contains('@') {
        return json!({ "ok": false, "error": "Enter your Firefox account email." });
    }
    if let Err(e) = rt.firefox.ensure_running(&rt.data_dir).await {
        return fx_err(&rt, &app, e);
    }
    let token = session_token.unwrap_or_default();
    let result = if !token.trim().is_empty() {
        rt.firefox.signin_browser(&email, &token).await
    } else {
        let password = password.unwrap_or_default();
        if password.is_empty() {
            return json!({
                "ok": false,
                "error": "Enter your Firefox password, or paste a session token instead."
            });
        }
        rt.firefox.signin_direct(&email, &password).await
    };
    match result {
        Ok(state) => {
            rt.add_log(&app, "firefox", "info", &format!("Firefox sign-in started for {email} (step: {})", state.step));
            json!({ "ok": true, "signin": state.to_json() })
        }
        Err(e) => fx_err(&rt, &app, e),
    }
}

#[tauri::command]
async fn firefox_signin_poll(app: AppHandle, signin_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    match rt.firefox.signin_poll(&signin_id).await {
        Ok(state) => {
            if state.step == "done" {
                let _ = fx_sync_and_emit(&app, &rt).await;
                rt.add_log(&app, "firefox", "info", "Firefox account added.");
            }
            json!({ "ok": true, "signin": state.to_json() })
        }
        Err(e) => fx_err(&rt, &app, e),
    }
}

#[tauri::command]
async fn firefox_signin_answer(app: AppHandle, signin_id: String, value: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    match rt.firefox.signin_answer(&signin_id, value.trim()).await {
        Ok(state) => {
            if state.step == "done" {
                let _ = fx_sync_and_emit(&app, &rt).await;
                rt.add_log(&app, "firefox", "info", "Firefox account added.");
            }
            json!({ "ok": true, "signin": state.to_json() })
        }
        Err(e) => fx_err(&rt, &app, e),
    }
}

#[tauri::command]
async fn firefox_signin_cancel(app: AppHandle, signin_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    rt.firefox.signin_cancel(&signin_id).await;
    json!({ "ok": true })
}

/// Power on/off for the Firefox engine from its own panel (Android
/// parity): on = switch engine to Firefox and connect with probe;
/// off = disconnect. Never claims Connected before the probe passes
/// (connect_firefox_impl owns that).
#[tauri::command]
async fn firefox_set_power(app: AppHandle, on: bool) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if !on {
        return disconnect_vpn_impl(&app, &rt, false).await;
    }
    if let Ok(mut p) = rt.persisted.lock() {
        p.settings.vpn_engine = "firefox".into();
    }
    rt.save_and_emit_state(&app);
    connect_firefox_impl(&app, &rt).await
}

/// Web sign-in, same flow as Android (FirefoxSheet WebView +
/// FirefoxCoreManager WebChannel hook): open the official
/// accounts.firefox.com page in a separate window, answer
/// fxaccounts:fxa_status / can_link_account in-page, and capture the
/// sessionToken from fxaccounts:login. The token is handed straight
/// to the daemon (/api/signin/browser); it is never stored or logged.
/// Capture uses a blocked navigation to a reserved .invalid host with
/// the payload in the fragment, intercepted in on_navigation before
/// anything is loaded, so no token ever leaves the machine.
#[tauri::command]
async fn firefox_web_login(app: AppHandle, email: Option<String>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if let Err(e) = rt.firefox.ensure_running(&rt.data_dir).await {
        return fx_err(&rt, &app, e);
    }
    if let Some(win) = app.get_webview_window("fxa-login") {
        let _ = win.set_focus();
        return json!({ "ok": true, "alreadyOpen": true });
    }
    let email = email.unwrap_or_default().trim().to_string();
    let mut login_url =
        "https://accounts.firefox.com/?context=fx_desktop_v3&service=sync&action=email".to_string();
    if email.contains('@') {
        login_url.push_str(&format!("&email={}", urlencoding_simple(&email)));
    }
    let parsed = match login_url.parse::<tauri::Url>() {
        Ok(u) => u,
        Err(e) => return fx_err(&rt, &app, format!("Invalid Firefox login URL: {e}")),
    };
    let app_nav = app.clone();
    let rt_nav = rt.clone();
    let fallback_email = email.clone();
    let built = tauri::WebviewWindowBuilder::new(
        &app,
        "fxa-login",
        tauri::WebviewUrl::External(parsed),
    )
    .title("Sign in to Firefox — ArminNg")
    .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:145.0) Gecko/20100101 Firefox/145.0")
    .incognito(true)
    .inner_size(520.0, 740.0)
    .min_inner_size(400.0, 580.0)
    .center()
    .initialization_script(FXA_WEBCHANNEL_HOOK_JS)
    .on_navigation(move |url| {
        let host = url.host_str().unwrap_or_default().to_ascii_lowercase();
        if host == "fxa-capture.arminng.invalid" {
            let fragment = url.fragment().unwrap_or_default().to_string();
            let app2 = app_nav.clone();
            let rt2 = rt_nav.clone();
            let fallback = fallback_email.clone();
            tauri::async_runtime::spawn(async move {
                handle_fxa_capture(&app2, &rt2, &fragment, &fallback).await;
            });
            return false;
        }
        // Same allow-list as Android isAllowedAuthNavigationUrl.
        url.scheme() == "https"
            && (host == "accounts.firefox.com"
                || host.ends_with(".accounts.firefox.com")
                || host == "firefox.com"
                || host.ends_with(".firefox.com")
                || host == "mozilla.org"
                || host.ends_with(".mozilla.org")
                || host == "mozilla.net"
                || host.ends_with(".mozilla.net")
                || host == "challenges.cloudflare.com"
                || host == "www.google.com"
                || host == "www.gstatic.com"
                || host == "recaptcha.net"
                || host.ends_with(".recaptcha.net")
                || host == "hcaptcha.com"
                || host.ends_with(".hcaptcha.com"))
    })
    .build();
    match built {
        Ok(_) => {
            rt.add_log(&app, "firefox", "info", "Firefox web sign-in window opened.");
            json!({ "ok": true })
        }
        Err(e) => fx_err(&rt, &app, format!("Could not open Firefox web sign-in: {e}")),
    }
}

fn urlencoding_simple(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for b in raw.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' | b'@' => {
                out.push(b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

async fn handle_fxa_capture(
    app: &AppHandle,
    rt: &Arc<AppRuntime>,
    fragment: &str,
    fallback_email: &str,
) {
    let decoded = percent_decode(fragment);
    let payload: Value = serde_json::from_str(&decoded).unwrap_or(Value::Null);
    let token = payload
        .get("sessionToken")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .trim()
        .to_ascii_lowercase();
    let captured_email = payload
        .get("email")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .trim()
        .to_string();
    let email = if captured_email.is_empty() {
        fallback_email.trim().to_string()
    } else {
        captured_email
    };
    if !firefox::is_valid_session_token(&token) {
        rt.add_log(app, "firefox", "warn", "FxA web login ignored: invalid session token format.");
        return;
    }
    if email.is_empty() {
        let _ = app.emit(
            "event:firefoxWebLogin",
            json!({ "ok": false, "error": "Firefox web sign-in did not return an email. Use email + password instead." }),
        );
        return;
    }
    if let Some(win) = app.get_webview_window("fxa-login") {
        let _ = win.close();
    }
    // Token goes straight to the daemon; never persisted or logged.
    match rt.firefox.signin_browser(&email, &token).await {
        Ok(state) => {
            rt.add_log(app, "firefox", "info", "Firefox web sign-in captured; finishing with the core.");
            if state.step == "done" {
                let _ = fx_sync_and_emit(app, rt).await;
            }
            let _ = app.emit(
                "event:firefoxWebLogin",
                json!({ "ok": true, "signin": state.to_json() }),
            );
        }
        Err(e) => {
            let _ = fx_err(rt, app, e.clone());
            let _ = app.emit("event:firefoxWebLogin", json!({ "ok": false, "error": e }));
        }
    }
}

fn percent_decode(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).unwrap_or("");
            if let Ok(v) = u8::from_str_radix(hex, 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// WebChannel hook mirroring Android buildWebChannelHookJs: answers
/// fxa_status / can_link_account in-page and, on fxaccounts:login,
/// hands {email, sessionToken} to Rust via a blocked .invalid
/// navigation (intercepted before load). Only runs on the trusted
/// accounts.firefox.com origin.
const FXA_WEBCHANNEL_HOOK_JS: &str = r#"
(function () {
  function isFxa() {
    var h = (location.hostname || '').toLowerCase();
    return h === 'accounts.firefox.com' || h.endsWith('.accounts.firefox.com');
  }
  function getFallbackEmail() {
    try {
      var u = new URL(location.href);
      var q = (u.searchParams.get('email') || '').trim();
      if (q.indexOf('@') > 0) return q;
    } catch (e) {}
    try {
      var inp = document.querySelector('input[type="email"], input[name="email"], input[autocomplete="username"]');
      if (inp && inp.value && inp.value.indexOf('@') > 0) return inp.value.trim();
    } catch (e) {}
    return '';
  }
  function attach() {
    if (!isFxa() || window.__armanHooked) return;
    window.__armanHooked = true;
    var sent = '';
    var lastEmail = '';
    var rememberEmail = function () {
      var e = getFallbackEmail();
      if (e) lastEmail = e;
    };
    setInterval(rememberEmail, 400);
    var reply = function (id, messageId, command, data) {
      var detail = { id: id, message: { messageId: messageId, command: command, data: data } };
      window.dispatchEvent(new CustomEvent('WebChannelMessageToContent', { detail: detail }));
      document.dispatchEvent(new CustomEvent('WebChannelMessageToContent', { detail: detail }));
    };
    var emitCapture = function (email, tok) {
      if (!/^[0-9a-f]{64}$/.test(tok) || tok === sent) return;
      sent = tok;
      var finalEmail = String(email || lastEmail || getFallbackEmail() || '').trim();
      var payload = encodeURIComponent(JSON.stringify({ email: finalEmail, sessionToken: tok }));
      location.assign('https://fxa-capture.arminng.invalid/#' + payload);
    };
    var onChannel = function (e) {
      var d = e.detail;
      if (typeof d === 'string') { try { d = JSON.parse(d); } catch (err) { return; } }
      if (!d || !d.message) return;
      var cmd = d.message.command;
      var messageId = ('messageId' in d.message) ? d.message.messageId : null;
      if (cmd === 'fxaccounts:fxa_status') {
        reply(d.id, messageId, cmd, { capabilities: { multiService: false, choose_what_to_sync: false }, signedInUser: null });
      } else if (cmd === 'fxaccounts:can_link_account') {
        reply(d.id, messageId, cmd, { ok: true });
      } else if (cmd === 'fxaccounts:login' || cmd === 'fxaccounts:oauth_login' || cmd === 'fxaccounts:signed_in_user') {
        var data = d.message.data || {};
        var tok = String(data.sessionToken || data.token || '').trim().toLowerCase();
        var em = String(data.email || '');
        if (em) lastEmail = em;
        if (tok) emitCapture(em, tok);
      }
    };
    window.addEventListener('WebChannelMessageToChrome', onChannel, true);
    document.addEventListener('WebChannelMessageToChrome', onChannel, true);
  }
  attach();
  document.addEventListener('DOMContentLoaded', attach);
  window.addEventListener('load', attach);
})();
"#;

#[tauri::command]
async fn firefox_remove_account(app: AppHandle, account_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let should_disconnect = rt
        .vpn_status
        .lock()
        .map(|v| v.engine == "firefox" && v.state != "disconnected")
        .unwrap_or(false);
    if let Err(e) = rt.firefox.ensure_running(&rt.data_dir).await {
        return fx_err(&rt, &app, e);
    }
    if let Err(e) = rt.firefox.remove_account(&account_id).await {
        return fx_err(&rt, &app, e);
    }
    if should_disconnect {
        disconnect_vpn_impl(&app, &rt, false).await;
    }
    match fx_sync_and_emit(&app, &rt).await {
        Ok(()) => json!({ "ok": true }),
        Err(e) => fx_err(&rt, &app, e),
    }
}

#[tauri::command]
async fn firefox_select_account(app: AppHandle, account_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if let Err(e) = rt.firefox.ensure_running(&rt.data_dir).await {
        return fx_err(&rt, &app, e);
    }
    if let Err(e) = rt.firefox.activate_account(&account_id).await {
        return fx_err(&rt, &app, e);
    }
    match fx_sync_and_emit(&app, &rt).await {
        Ok(()) => json!({ "ok": true }),
        Err(e) => fx_err(&rt, &app, e),
    }
}

#[tauri::command]
async fn firefox_select_server(app: AppHandle, server_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if let Ok(mut p) = rt.persisted.lock() {
        p.firefox.selected_server_id = Some(server_id.clone());
    }
    // Apply immediately when the core is up; connect also applies it.
    if rt.firefox.ensure_running(&rt.data_dir).await.is_ok() {
        if let Err(e) = rt.firefox.set_location(&server_id).await {
            return fx_err(&rt, &app, e);
        }
        let _ = fx_sync_and_emit(&app, &rt).await;
    } else {
        rt.save_and_emit_state(&app);
    }
    json!({ "ok": true })
}

#[tauri::command]
async fn firefox_ping_servers(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if rt.firefox_pinging.swap(true, Ordering::SeqCst) {
        return json!({ "ok": false, "error": "Firefox location ping already in progress." });
    }
    rt.emit_state_only(&app);
    let result: Result<(usize, usize), String> = async {
        rt.firefox.ensure_running(&rt.data_dir).await?;
        let (_, locations) = sync_firefox_from_daemon(&rt).await?;
        let codes: Vec<String> = locations.iter().map(|l| l.code.clone()).collect();
        if codes.is_empty() {
            return Err("No Firefox locations available to test (sign in first).".to_string());
        }
        let pinged = rt.firefox.ping_locations(&codes).await?;
        let reachable = pinged.iter().filter(|l| l.ping_ms.is_some()).count();
        if let Ok(mut p) = rt.persisted.lock() {
            for l in &pinged {
                if let Some(srv) = p.firefox.servers.iter_mut().find(|srv| srv.id == l.code) {
                    srv.ping_ms = l.ping_ms;
                    srv.reachable = l.ping_ms.is_some();
                }
            }
            p.firefox.servers.sort_by(|a, b| match (a.ping_ms, b.ping_ms) {
                (Some(pa), Some(pb)) => pa.cmp(&pb),
                (Some(_), None) => std::cmp::Ordering::Less,
                (None, Some(_)) => std::cmp::Ordering::Greater,
                (None, None) => a.country_name.cmp(&b.country_name),
            });
        }
        Ok((reachable, codes.len()))
    }
    .await;
    rt.firefox_pinging.store(false, Ordering::SeqCst);
    match result {
        Ok((reachable, total)) => {
            rt.save_and_emit_state(&app);
            rt.add_log(
                &app,
                "firefox",
                "info",
                &format!("Firefox location ping done: {reachable}/{total} answered."),
            );
            json!({ "ok": true, "reachable": reachable, "total": total })
        }
        Err(e) => fx_err(&rt, &app, e),
    }
}

// ============================================================================
// SCANNER COMMANDS
// ============================================================================
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ScanFilter {
    source_id: Option<String>,
    country_code: Option<String>,
}

#[tauri::command]
async fn scan_start(app: AppHandle, filter: Option<ScanFilter>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let already_running = rt.scan_state.lock().map(|s| s.running).unwrap_or(false);
    if already_running {
        return json!({ "ok": false, "error": "A scan is already running." });
    }

    let (mut targets, settings) = {
        let Ok(p) = rt.persisted.lock() else {
            return json!({ "ok": false, "error": "State lock failed." });
        };
        (p.configs.clone(), p.settings.clone())
    };

    if let Some(f) = filter {
        if let Some(ref sid) = f.source_id {
            targets.retain(|c| c.source_id == *sid);
        }
        if let Some(ref cc) = f.country_code {
            targets.retain(|c| c.country_code == *cc);
        }
    }

    if settings.skip_private_hosts {
        targets.retain(|c| !parity::is_private_host(&c.host));
    }
    if targets.is_empty() {
        return json!({ "ok": false, "error": "No configs to scan." });
    }

    let xray_bin_path = if settings.scan_method == "https" {
        let app_dl = app.clone();
        match rt
            .xray
            .ensure_binary(
                move |prog| {
                    let _ = app_dl.emit("event:xrayDownload", &prog);
                },
                false,
            )
            .await
        {
            Ok(bin) => {
                let _ = app.emit(
                    "event:xrayDownload",
                    &XrayDownloadProgress {
                        stage: "ready".into(),
                        percent: 100,
                        message: String::new(),
                        tag: None,
                        mb_rec: None,
                        mb_tot: None,
                    },
                );
                Some(bin)
            }
            Err(e) => {
                let msg = format!("Cannot run HTTPS scan without Xray-core: {e}");
                rt.add_log(&app, "app", "error", &msg);
                return json!({ "ok": false, "error": msg });
            }
        }
    } else {
        None
    };

    let total = targets.len();
    let (cancel_tx, cancel_rx) = watch::channel(false);
    if let Ok(mut slot) = rt.scan_cancel.lock() {
        *slot = Some(cancel_tx);
    }

    let initial_stage = if settings.scan_method == "https" {
        "xray"
    } else {
        "tcp"
    };
    let initial_scan = ScanState {
        running: true,
        stage: initial_stage.into(),
        total,
        ..ScanState::default()
    };
    if let Ok(mut s) = rt.scan_state.lock() {
        *s = initial_scan.clone();
    }
    let _ = app.emit("event:scanProgress", &initial_scan);
    rt.add_log(
        &app,
        "app",
        "info",
        &format!(
            "Starting {} ({}) scan of {} configs (concurrency {})...",
            settings.scan_method.to_ascii_uppercase(),
            settings.scan_mode,
            total,
            settings.scan_concurrency
        ),
    );

    // Heartbeat: re-emit current progress every 500ms so the UI stays
    // live while a batch of slow HTTPS probes is still in flight.
    let scan_done = Arc::new(AtomicBool::new(false));
    {
        let app_hb = app.clone();
        let rt_hb = rt.clone();
        let done_hb = scan_done.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(500)).await;
                if done_hb.load(Ordering::SeqCst) {
                    break;
                }
                let snap = rt_hb.scan_state.lock().ok().map(|mut s| {
                    s.refresh();
                    s.clone()
                });
                match snap {
                    Some(s) if s.running => {
                        let _ = app_hb.emit("event:scanProgress", &s);
                    }
                    _ => break,
                }
            }
        });
    }

    let app_cb = app.clone();
    let rt_cb = rt.clone();
    let app_start = app.clone();
    let rt_start = rt.clone();
    scan_configs(
        targets,
        ScanOptions {
            method: settings.scan_method,
            mode: settings.scan_mode,
            concurrency: (settings.scan_concurrency.min(settings.batch_concurrency) as usize).max(1),
            timeout_ms: settings.scan_timeout_ms,
            test_url: settings.scan_test_url,
            xray_bin_path,
            temp_dir: rt.data_dir.join("scan-tmp"),
        },
        cancel_rx,
        move |started_id| {
            let snap = rt_start.scan_state.lock().ok().map(|mut s| {
                s.record_start(&started_id);
                s.clone()
            });
            if let Some(s) = snap {
                let _ = app_start.emit("event:scanProgress", &s);
            }
        },
        move |res| {
            if let Ok(mut p) = rt_cb.persisted.lock() {
                if let Some(cfg) = p.configs.iter_mut().find(|c| c.id == res.config_id) {
                    cfg.verified = res.ok;
                    cfg.ping_ms = if res.ok { res.latency_ms } else { None };
                    cfg.last_tested_at = Some(now_ms());
                    if let Some(ref ip) = res.exit_ip {
                        cfg.exit_ip = Some(ip.clone());
                    }
                    if let Some(ref cc) = res.country_code {
                        if cc != "XX" {
                            cfg.country_code = cc.clone();
                            if let Some(ref cn) = res.country_name {
                                cfg.country_name = cn.clone();
                            }
                        }
                    }
                }
            }
            let (prog_snapshot, should_emit_state) = {
                if let Ok(mut s) = rt_cb.scan_state.lock() {
                    s.record_result(res.ok, res.tcp_ok, res.latency_ms, res.country_code.as_deref());
                    s.current_id = Some(res.config_id.clone());
                    let emit = s.completed % 3 == 0 || s.completed == s.total;
                    (s.clone(), emit)
                } else {
                    (ScanState::default(), false)
                }
            };
            // After Stop, scan_stop already emitted the stopped state;
            // late in-flight results must not resurrect a running UI.
            let cancelled = rt_cb
                .scan_cancel
                .lock()
                .ok()
                .and_then(|g| g.as_ref().map(|tx| *tx.borrow()))
                .unwrap_or(false);
            if !cancelled {
                let _ = app_cb.emit("event:scanProgress", &prog_snapshot);
            }
            if should_emit_state {
                rt_cb.emit_state_only(&app_cb);
            }
        },
    )
    .await;
    scan_done.store(true, Ordering::SeqCst);

    let (verified, final_total) = {
        let was_stopped = rt
            .scan_cancel
            .lock()
            .ok()
            .and_then(|mut slot| slot.take().map(|tx| *tx.borrow()))
            .unwrap_or(false);

        if let Ok(mut s) = rt.scan_state.lock() {
            s.running = false;
            s.stage = if was_stopped { "stopped" } else { "done" }.into();
            s.current_id = None;
            s.refresh();
            let snap = s.clone();
            drop(s);
            let _ = app.emit("event:scanProgress", &snap);
            (snap.verified, snap.total)
        } else {
            (0, total)
        }
    };

    rt.save_and_emit_state(&app);
    rt.add_log(
        &app,
        "app",
        "info",
        &format!("Scan finished: {verified}/{final_total} verified."),
    );
    json!({ "ok": true, "verified": verified, "total": final_total })
}

#[tauri::command]
async fn scan_single(app: AppHandle, config_id: String) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let (cfg_opt, settings) = {
        let Ok(p) = rt.persisted.lock() else {
            return json!({ "ok": false, "error": "State lock failed." });
        };
        (
            p.configs.iter().find(|c| c.id == config_id).cloned(),
            p.settings.clone(),
        )
    };

    let Some(cfg) = cfg_opt else {
        return json!({ "ok": false, "error": "Config not found." });
    };

    let xray_bin_path = if settings.scan_method == "https" {
        let app_dl = app.clone();
        match rt
            .xray
            .ensure_binary(
                move |prog| {
                    let _ = app_dl.emit("event:xrayDownload", &prog);
                },
                false,
            )
            .await
        {
            Ok(bin) => {
                let _ = app.emit(
                    "event:xrayDownload",
                    &XrayDownloadProgress {
                        stage: "ready".into(),
                        percent: 100,
                        message: String::new(),
                        tag: None,
                        mb_rec: None,
                        mb_tot: None,
                    },
                );
                Some(bin)
            }
            Err(e) => return json!({ "ok": false, "error": e }),
        }
    } else {
        None
    };

    let (_tx, rx) = watch::channel(false);
    let captured = Arc::new(StdMutex::new(None));
    let cap_cb = captured.clone();
    let rt_cb = rt.clone();

    scan_configs(
        vec![cfg],
        ScanOptions {
            method: settings.scan_method,
            mode: settings.scan_mode,
            concurrency: 1,
            timeout_ms: settings.scan_timeout_ms,
            test_url: settings.scan_test_url,
            xray_bin_path,
            temp_dir: rt.data_dir.join("scan-tmp"),
        },
        rx,
        |_started_id| {},
        move |res| {
            if let Ok(mut p) = rt_cb.persisted.lock() {
                if let Some(c) = p.configs.iter_mut().find(|c| c.id == res.config_id) {
                    c.verified = res.ok;
                    c.ping_ms = if res.ok { res.latency_ms } else { None };
                    c.last_tested_at = Some(now_ms());
                    if let Some(ref ip) = res.exit_ip {
                        c.exit_ip = Some(ip.clone());
                    }
                    if let Some(ref cc) = res.country_code {
                        if cc != "XX" {
                            c.country_code = cc.clone();
                            if let Some(ref cn) = res.country_name {
                                c.country_name = cn.clone();
                            }
                        }
                    }
                }
            }
            if let Ok(mut g) = cap_cb.lock() {
                *g = Some(res);
            }
        },
    )
    .await;

    rt.save_and_emit_state(&app);
    let result = captured.lock().ok().and_then(|g| g.clone());
    match result {
        Some(r) => serde_json::to_value(r).unwrap_or_else(|_| json!({ "ok": false })),
        None => json!({ "ok": false, "latencyMs": Value::Null, "error": "No result" }),
    }
}

#[tauri::command]
fn scan_stop(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    if let Ok(guard) = rt.scan_cancel.lock() {
        if let Some(ref tx) = *guard {
            let _ = tx.send(true);
            rt.add_log(&app, "app", "info", "Scan cancelled by user.");
        }
    }
    // Emit the stopped state immediately with current completed/percent;
    // in-flight probes may take seconds to unwind, and their late
    // results no longer emit progress (see scan_start callback).
    if let Ok(mut s) = rt.scan_state.lock() {
        if s.running {
            s.refresh();
            let mut snap = s.clone();
            snap.running = false;
            snap.stage = "stopped".into();
            snap.current_id = None;
            drop(s);
            let _ = app.emit("event:scanProgress", &snap);
        }
    }
    json!({ "ok": true })
}

#[tauri::command]
fn logs_get(app: AppHandle) -> Vec<LogEntry> {
    let rt = app.state::<Arc<AppRuntime>>();
    rt.logs.lock().map(|g| g.clone()).unwrap_or_default()
}

#[tauri::command]
fn logs_clear(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>();
    if let Ok(mut logs) = rt.logs.lock() {
        logs.clear();
    }
    json!({ "ok": true })
}

#[tauri::command]
async fn app_check_updates(app: AppHandle, source: Option<String>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let installed = app.package_info().version.to_string();
    let prefer_drive = source.as_deref() == Some("drive");
    rt.add_log(
        &app,
        "app",
        "info",
        if prefer_drive {
            "Checking Google Drive mirror for updates..."
        } else {
            "Checking GitHub Releases (with Google Drive fallback) for updates..."
        },
    );
    let res = updater::check_updates_with_source(&installed, source.as_deref()).await;
    if res.get("ok").and_then(|v| v.as_bool()).unwrap_or(false) {
        let latest = res
            .get("latestVersion")
            .and_then(|v| v.as_str())
            .unwrap_or(&installed);
        let src = res
            .get("source")
            .and_then(|v| v.as_str())
            .unwrap_or("github");
        rt.add_log(
            &app,
            "app",
            "info",
            &format!("Latest Windows release via {src}: v{latest} (installed: v{installed})"),
        );
    } else {
        let err = res
            .get("error")
            .and_then(|v| v.as_str())
            .unwrap_or("Unknown error");
        rt.add_log(&app, "app", "warn", &format!("Update check failed: {err}"));
    }
    res
}

#[tauri::command]
fn results_clear(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    if let Ok(mut p) = rt.persisted.lock() {
        for cfg in p.configs.iter_mut() {
            cfg.verified = false;
            cfg.ping_ms = None;
            cfg.exit_ip = None;
        }
    }
    rt.add_log(&app, "app", "info", "Cleared scan results.");
    rt.save_and_emit_state(&app);
    json!({ "ok": true })
}

#[tauri::command]
async fn app_install_update(app: AppHandle, source: Option<String>) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let installed = app.package_info().version.to_string();
    let app_ev = app.clone();
    let res = updater::download_and_stage_update(
        &rt.data_dir,
        &installed,
        source.as_deref(),
        move |prog| {
            let _ = app_ev.emit("event:updateProgress", &prog);
        },
    )
    .await;
    match res {
        Ok(staged) => {
            let is_delta = staged.is_delta;
            let version = staged.version.clone();
            let path_name = staged
                .path
                .file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_default();
            if let Ok(mut slot) = rt.staged_update.lock() {
                *slot = Some(staged);
            }
            let _ = app.emit(
                "event:updateProgress",
                json!({
                    "phase": "ready",
                    "isDelta": is_delta,
                    "version": version,
                    "file": path_name,
                    "progress": 1.0,
                }),
            );
            rt.add_log(
                &app,
                "app",
                "info",
                &format!(
                    "Update v{version} verified and staged ({}).",
                    if is_delta { "delta patch" } else { "silent in-place installer" }
                ),
            );
            json!({ "ok": true, "isDelta": is_delta, "version": version, "file": path_name })
        }
        Err(err) => {
            let _ = app.emit("event:updateProgress", json!({ "phase": "error", "error": err }));
            rt.add_log(&app, "app", "error", &format!("Update download failed: {err}"));
            json!({ "ok": false, "error": err })
        }
    }
}

#[tauri::command]
fn app_apply_update(app: AppHandle) -> Value {
    let rt = app.state::<Arc<AppRuntime>>().inner().clone();
    let staged = rt.staged_update.lock().ok().and_then(|mut s| s.take());
    let Some(staged) = staged else {
        return json!({ "ok": false, "error": "No staged update ready to apply." });
    };
    if let Err(err) = updater::launch_staged_update(&staged) {
        if let Ok(mut s) = rt.staged_update.lock() {
            *s = Some(staged);
        }
        rt.add_log(&app, "app", "error", &format!("Apply update failed: {err}"));
        return json!({ "ok": false, "error": err });
    }
    rt.xray_relay.stop();
    rt.xray.stop_sync();
    rt.firefox.stop_sync();
    let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
    rt.is_quitting.store(true, Ordering::SeqCst);
    let app_exit = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(std::time::Duration::from_millis(180));
        app_exit.exit(0);
    });
    json!({ "ok": true })
}

// ============================================================================
// TAURI APPLICATION BOOTSTRAP
// ============================================================================
pub fn run() {
    let _ = rustls::crypto::ring::default_provider().install_default();
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            show_main_window(app);
        }))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_autostart::init(
            MacosLauncher::LaunchAgent,
            None,
        ))
        .setup(|app| {
            let app_handle = app.handle().clone();
            let data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("arminng-windows"));
            let _ = fs::create_dir_all(&data_dir);

            let state_path = data_dir.join("state.json");
            let proxy_backup_path = data_dir.join("proxy-backup.json");
            let xray_dir = data_dir.join("xray");

            let mut startup_logs: Vec<(&'static str, String)> = Vec::new();

            // Apply rounded-corner app icon to main window & Windows taskbar
            if let Some(win) = app.get_webview_window("main") {
                let _ = win.set_icon(create_armin_icon_rgba(128));
            }

            // Crash recovery: restore previous Windows system proxy if left behind by an unclean exit
            if proxy_backup_path.exists() {
                startup_logs.push((
                    "warn",
                    "Detected leftover system proxy state from an unclean exit — restoring previous Windows proxy...".into(),
                ));
                match proxy::restore_windows_system_proxy(&proxy_backup_path) {
                    Ok(true) => startup_logs.push((
                        "info",
                        "Restored previous Windows system proxy (crash-recovery)".into(),
                    )),
                    Ok(false) => {}
                    Err(e) => startup_logs.push((
                        "error",
                        format!("Failed to restore Windows system proxy on startup: {e}"),
                    )),
                }
            }

            let mut persisted = match load_state(&state_path) {
                Ok(s) => s,
                Err(e) => {
                    startup_logs.push((
                        "warn",
                        format!("Failed to load saved state, using defaults: {e}"),
                    ));
                    PersistedState::default()
                }
            };

            // Firefox servers/accounts are mirrored from the core
            // daemon; drop the legacy invented relay catalog.
            persisted
                .firefox
                .servers
                .retain(|srv| !srv.host.ends_with("mozaws.net"));
            persisted
                .firefox
                .accounts
                .retain(|a| !a.id.starts_with("fxacc"));

            // Seed Android's exact single default subscription on first run
            let mut default_sub_to_fetch: Option<String> = None;
            if !persisted.default_sub_seeded && persisted.sources.is_empty() {
                let sub_id = make_id("src");
                persisted.sources.push(SourceItem {
                    id: sub_id.clone(),
                    name: DEFAULT_SUB_NAME.to_string(),
                    source_type: "sub".to_string(),
                    badge: Some("SUB".to_string()),
                    url: DEFAULT_SUB_URL.to_string(),
                    updated_at: now_ms(),
                    last_error: None,
                });
                persisted.default_sub_seeded = true;
                let _ = save_state(&state_path, &persisted);
                default_sub_to_fetch = Some(sub_id);
                startup_logs.push((
                    "info",
                    format!("Seeded default subscription \"{DEFAULT_SUB_NAME}\" on first run."),
                ));
            } else if !persisted.default_sub_seeded {
                persisted.default_sub_seeded = true;
                let _ = save_state(&state_path, &persisted);
            }

            // Sync autostart toggle state with actual OS status
            if let Ok(enabled) = app.autolaunch().is_enabled() {
                persisted.settings.autostart = enabled;
            }

            let initial_engine = persisted.settings.vpn_engine.clone();

            let log_handle = app_handle.clone();
            let on_xray_log: xray::LogCallback = Arc::new(move |level, line| {
                if let Some(rt) = log_handle.try_state::<Arc<AppRuntime>>() {
                    rt.add_log(&log_handle, "xray", level, line);
                }
            });

            let exit_handle = app_handle.clone();
            let on_xray_exit: xray::UnexpectedExitCallback = Arc::new(move |code| {
                let h = exit_handle.clone();
                tauri::async_runtime::spawn(async move {
                    if let Some(rt) = h.try_state::<Arc<AppRuntime>>() {
                        let active = rt
                            .vpn_status
                            .lock()
                            .map(|v| {
                                v.engine == "xray"
                                    && (v.state == "connected" || v.state == "connecting")
                            })
                            .unwrap_or(false);
                        if active {
                            let code_str = code
                                .map(|c| c.to_string())
                                .unwrap_or_else(|| "unknown".into());
                            rt.add_log(
                                &h,
                                "xray",
                                "error",
                                &format!("Xray exited unexpectedly (code={code_str})"),
                            );
                            let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
                            let prev_cfg_id =
                                rt.vpn_status.lock().ok().and_then(|v| v.config_id.clone());
                            let prev_snap = rt
                                .vpn_status
                                .lock()
                                .ok()
                                .and_then(|v| v.active_config_snapshot.clone());
                            rt.set_vpn_status(
                                &h,
                                VpnStatus {
                                    state: "error".into(),
                                    engine: "xray".into(),
                                    config_id: prev_cfg_id,
                                    active_config_snapshot: prev_snap,
                                    ping_ms: None,
                                    exit_ip: None,
                                    country_code: None,
                                    country_name: None,
                                    error: Some(format!(
                                        "Xray core exited unexpectedly (code {code_str})"
                                    )),
                                    ..VpnStatus::default()
                                },
                            );
                        }
                    }
                });
            });

            let fx_log_handle = app_handle.clone();
            let on_fx_log: firefox::FirefoxLogCallback = Arc::new(move |level, line| {
                if let Some(rt) = fx_log_handle.try_state::<Arc<AppRuntime>>() {
                    rt.add_log(&fx_log_handle, "firefox", level, line);
                }
            });

            let bundled_xray_dir = app.path().resource_dir().ok();
            let xray_mgr = Arc::new(XrayManager::new(
                xray_dir,
                bundled_xray_dir,
                on_xray_log,
                on_xray_exit,
            ));
            xray_mgr.seed_bundled_resources();
            let traffic_counters = TrafficCounters::new();
            let xray_relay = TrafficRelay::new();
            let fx_mgr = Arc::new(FirefoxManager::new(on_fx_log, traffic_counters.clone()));
            fx_mgr.set_resource_dir(app.path().resource_dir().ok());
            let runtime = Arc::new(AppRuntime {
                data_dir,
                state_path,
                proxy_backup_path,
                persisted: StdMutex::new(persisted),
                vpn_status: StdMutex::new(VpnStatus {
                    engine: initial_engine,
                    ..VpnStatus::default()
                }),
                scan_state: StdMutex::new(ScanState::default()),
                firefox_pinging: AtomicBool::new(false),
                firefox_last_error: StdMutex::new(None),
                logs: StdMutex::new(Vec::new()),
                scan_cancel: StdMutex::new(None),
                is_quitting: AtomicBool::new(false),
                connect_gen: AtomicU64::new(0),
                speed_state: StdMutex::new(SpeedTestState::default()),
                speed_cancel: AtomicBool::new(false),
                failed_nodes: StdMutex::new(HashSet::new()),
                last_auto_scan_ms: AtomicU64::new(now_ms()),
                traffic: traffic_counters,
                xray_relay,
                staged_update: StdMutex::new(None),
                xray: xray_mgr,
                firefox: fx_mgr,
            });

            app.manage(runtime.clone());
            setup_tray(&app_handle, &runtime)?;

            for (lvl, msg) in startup_logs {
                runtime.add_log(&app_handle, "app", lvl, &msg);
            }

            let ver = app.package_info().version.to_string();
            runtime.add_log(
                &app_handle,
                "app",
                "info",
                &format!(
                    "ArminNg v{ver} (Tauri 2 + Rust) ready on {} ({}).",
                    std::env::consts::OS,
                    std::env::consts::ARCH
                ),
            );

            // Auto-fetch seeded default subscription on first run in background
            if let Some(sub_id) = default_sub_to_fetch {
                let app_bg = app_handle.clone();
                let rt_bg = runtime.clone();
                tauri::async_runtime::spawn(async move {
                    let _ = refresh_single_source_impl(&app_bg, &rt_bg, &sub_id).await;
                });
            }

            // Auto-scan interval loop (Android autoIntervalMin): checks
            // every minute; runs a normal scan when the interval elapses.
            {
                let app_bg = app_handle.clone();
                let rt_bg = runtime.clone();
                tauri::async_runtime::spawn(async move {
                    loop {
                        tokio::time::sleep(Duration::from_secs(60)).await;
                        if rt_bg.is_quitting.load(Ordering::SeqCst) {
                            return;
                        }
                        let interval_min = rt_bg
                            .persisted
                            .lock()
                            .map(|p| p.settings.auto_scan_interval_min)
                            .unwrap_or(0);
                        if interval_min == 0 {
                            continue;
                        }
                        let due = now_ms().saturating_sub(rt_bg.last_auto_scan_ms.load(Ordering::SeqCst))
                            >= interval_min as u64 * 60_000;
                        let scanning = rt_bg.scan_state.lock().map(|s| s.running).unwrap_or(false);
                        if due && !scanning {
                            rt_bg.last_auto_scan_ms.store(now_ms(), Ordering::SeqCst);
                            rt_bg.add_log(&app_bg, "app", "info", "Auto-scan interval reached; scanning.");
                            let _ = scan_start(app_bg.clone(), None).await;
                        }
                    }
                });
            }

            Ok(())
        })
        .on_window_event(|window, event| match event {
            WindowEvent::CloseRequested { api, .. } => {
                let app = window.app_handle();
                if let Some(rt) = app.try_state::<Arc<AppRuntime>>() {
                    let quitting = rt.is_quitting.load(Ordering::SeqCst);
                    let min_to_tray = rt
                        .persisted
                        .lock()
                        .map(|p| p.settings.minimize_to_tray)
                        .unwrap_or(true);
                    if !quitting && min_to_tray {
                        api.prevent_close();
                        let _ = window.hide();
                    }
                }
            }
            WindowEvent::Resized(_) => {
                let maximized = window.is_maximized().unwrap_or(false);
                let _ = window
                    .app_handle()
                    .emit("event:windowState", json!({ "maximized": maximized }));
            }
            WindowEvent::ThemeChanged(theme) => {
                let dark = matches!(theme, Theme::Dark);
                let _ = window
                    .app_handle()
                    .emit("event:systemTheme", json!({ "dark": dark }));
            }
            _ => {}
        })
        .invoke_handler(tauri::generate_handler![
            win_minimize,
            win_maximize,
            win_close,
            open_external,
            open_data_dir,
            get_initial_state,
            get_network_info,
            get_app_info,
            update_settings,
            vpn_connect,
            vpn_disconnect,
            vpn_next_node,
            vpn_reload,
            vpn_ping_test,
            vpn_speed_test,
            vpn_speed_test_cancel,
            backup_export,
            backup_import,
            configs_export_text,
            results_clear,
            firefox_web_login,
            config_select,
            proxy_restore,
            xray_ensure,
            source_add_sub,
            source_smart_import,
            source_import_file,
            source_add_manual,
            source_rename,
            source_refresh,
            source_refresh_all,
            source_delete,
            config_delete,
            country_toggle_pin,
            firefox_refresh,
            firefox_signin_start,
            firefox_signin_poll,
            firefox_signin_answer,
            firefox_signin_cancel,
            firefox_remove_account,
            firefox_select_account,
            firefox_select_server,
            firefox_ping_servers,
            firefox_set_power,
            scan_start,
            scan_single,
            scan_stop,
            logs_get,
            logs_clear,
            app_check_updates,
            app_install_update,
            app_apply_update,
        ]);

    let app = builder
        .build(tauri::generate_context!())
        .expect("error while building ArminNg Tauri application");

    app.run(|app_handle, event| {
        if matches!(event, RunEvent::ExitRequested { .. } | RunEvent::Exit) {
            if let Some(rt) = app_handle.try_state::<Arc<AppRuntime>>() {
                if let Ok(guard) = rt.scan_cancel.lock() {
                    if let Some(ref tx) = *guard {
                        let _ = tx.send(true);
                    }
                }
                rt.xray_relay.stop();
                rt.xray.stop_sync();
                rt.firefox.stop_sync();
                let _ = proxy::restore_windows_system_proxy(&rt.proxy_backup_path);
            }
        }
    });
}