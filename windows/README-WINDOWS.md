# ArminNg for Windows

Desktop Windows port of **ArminNg** ([Armin13891219A/ArminNG](https://github.com/Armin13891219A/ArminNG)), built with Electron and **Xray-core**, recreating the Material You Expressive UI of the Android app (Obsidian Dark, Paper Light, System theme, 5 wavy accent presets, Dastkhat Bar Persian typography, and full EN/FA RTL support).

## Features

- **Honest VPN Connection State:** Launches Xray-core (`SOCKS5 127.0.0.1:10808` + `HTTP 127.0.0.1:10809`) and only reports **Connected** after a real HTTPS probe through the active SOCKS5 tunnel succeeds. Failed connections surface the real error and stop cleanly.
- **Crash-Safe Windows System Proxy:** Saves your existing Windows `Internet Settings` proxy registry keys to `%APPDATA%\arminng-windows\proxy-backup.json` before enabling `127.0.0.1:10809`, and restores them automatically on disconnect, exit, or next startup after an unexpected crash.
- **Automatic Xray-core Setup:** Downloads the latest official Windows release from `XTLS/Xray-core` into Electron `userData\xray\` on first connect or HTTPS scan.
- **Subscriptions & Configs:** Fetch `http(s)://` subscriptions (raw URIs, Base64, Clash YAML, JSON), paste `vmess://`, `vless://`, `trojan://`, `ss://`, and `hy2://` / `hysteria2://` links, or import `.txt` / `.json` / `.yaml` files.
- **Real Latency Scanner:** Supports both **HTTPS-through-proxy** (multi-outbound ephemeral Xray batches) and **TCP connect** tests, Cold/Warm modes, configurable concurrency (`1–32`), search/filter, and pinned countries.
- **Desktop Polish:** Custom frameless theme-matched titlebar, morphing wavy polygon hero power button, live App + Xray log viewer, GitHub Releases update checker, and Windows system tray controls (`Connect` / `Disconnect` / `Quit`).

## Prerequisites

- Windows 10 or Windows 11 (x64)
- [Node.js](https://nodejs.org/) 20 LTS or newer (includes `npm`)

## Run in Development

No TypeScript build step or bundler is required:

```powershell
npm install
npm start
```

## Package for Windows (NSIS Installer + Portable `.exe`)

Build both the NSIS installer and the portable executable into `dist/`:

```powershell
npm run dist:win
```

Build a single target:

```powershell
npm run dist:win-nsis
npm run dist:win-portable
```

## Project Structure

```text
├── package.json
├── main.js                      # Electron main process, tray, Windows proxy registry, IPC, updater
├── preload.js                   # contextBridge API (contextIsolation enabled)
├── core/
│   ├── configs.js               # Subscription fetcher, URI/Base64/Clash YAML/JSON parser, country detector
│   ├── scanner.js               # Real TCP connect & SOCKS5/TLS HTTPS-through-proxy batch scanner
│   └── xray.js                  # Xray outbound/config builder, first-run GitHub downloader, process manager
├── renderer/
│   └── index.html               # Full Material You Expressive UI, themes, accents, fa/en i18n
├── README-WINDOWS.md
└── .github/workflows/windows.yml
```

## Keyboard Shortcuts

- `Ctrl + 1` / `2` / `3` / `4` — Switch between Home, Configs, Logs, and Settings
- `Ctrl + K` — Focus Configs search filter
- `Esc` — Close open modal or country drawer

## Data Storage & Security

- Settings, sources, scan results, proxy backup, and `xray.exe` are stored in `%APPDATA%\arminng-windows\`.
- Renderer runs with `contextIsolation: true`, `nodeIntegration: false`, and `sandbox: true`.
- Subscription downloads enforce `http(s)` scheme validation, loopback/private-network blocking, redirect limits, and a 10 MB size cap.
- To manually revert Windows system proxy settings at any time, use **Settings → VPN → Restore previous proxy**.