# ArminNg for Windows (Tauri 2 + Rust)

Native Windows desktop port of **ArminNg** ([Armin13891219A/ArminNG](https://github.com/Armin13891219A/ArminNG)), rebuilt on **Tauri 2**, **Rust**, and **Xray-core** for a sub-20 MB NSIS installer and lower memory footprint while preserving the exact Material You Expressive UI (Obsidian Dark, Paper Light, System theme, 5 wavy accent presets, Dastkhat Bar Persian typography, wide split-pane layout, and full EN/FA RTL support).

## Features

- **Honest VPN Connection State:** Launches Xray-core (`SOCKS5 127.0.0.1:10808` + `HTTP 127.0.0.1:10809`) and only reports **Connected** after a real Rust TLS/HTTPS probe through the active SOCKS5 tunnel succeeds. Failed connections surface the real error and stop cleanly.
- **Crash-Safe Windows System Proxy:** Saves your existing Windows `Internet Settings` proxy registry keys to `%APPDATA%\app.arminng.windows\proxy-backup.json` before enabling `127.0.0.1:10809`, notifies WinINet (`InternetSetOptionW`) immediately, and restores them automatically on disconnect, exit, or next startup after an unexpected crash.
- **SHA-256 Verified Xray-core Setup:** Automatically downloads the latest official Windows release from `XTLS/Xray-core`, verifies its SHA-256 checksum against the release digest, and extracts it into `%APPDATA%\app.arminng.windows\xray\` on first connect or HTTPS scan.
- **Subscriptions & Configs:** Fetch `http(s)://` subscriptions with SSRF protection (DNS/IP private-network blocking, redirect cap, 10 MB size limit), paste `vmess://`, `vless://`, `trojan://`, `ss://`, and `hy2://` / `hysteria2://` links, or import `.txt` / `.json` / Clash `.yaml` files.
- **Real Latency Scanner:** Supports both **HTTPS-through-proxy** (multi-outbound ephemeral Xray batches with Rust SOCKS5 + rustls probes) and **TCP connect** tests, Cold/Warm modes, configurable concurrency (`1–32`), search/filter, and pinned countries.
- **Desktop Polish:** Custom frameless theme-matched titlebar, morphing wavy polygon hero power button, live App + Xray log viewer, GitHub Releases `windows-v*` update checker, single-instance lock, optional launch-at-login autostart, and Windows system tray controls (`Open` / `Connect` / `Disconnect` / `Quit`).

## Prerequisites

- Windows 10 or Windows 11 (x64) with Microsoft Edge WebView2 Runtime (preinstalled on Windows 11)
- [Rust](https://rustup.rs/) 1.77+ (`x86_64-pc-windows-msvc` toolchain + MSVC Build Tools)
- [Node.js](https://nodejs.org/) 20 LTS or newer (for `@tauri-apps/cli`)

## Run in Development

```powershell
cd windows
npm install
npm run dev