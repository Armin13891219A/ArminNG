# ArminNg for Windows

Desktop Windows port of **ArminNg** ([ArminDevA/ArminNG](https://github.com/ArminDevA/ArminNG)), built with Electron and **Xray-core**, recreating the Material You Expressive UI of the Android app (Obsidian Dark, Paper Light, System theme, 5 wavy accent presets, Dastkhat Bar Persian typography, and full EN/FA RTL support).

## Features

- **Honest VPN Connection State:** Launches Xray-core (`SOCKS5 127.0.0.1:10808` + `HTTP 127.0.0.1:10809`) and only reports **Connected** after a real HTTPS probe through the active SOCKS5 tunnel succeeds. Failed or cancelled connections stop cleanly without leaving stale state.
- **Crash-Safe Windows System Proxy:** Saves your existing Windows `Internet Settings` proxy registry keys (including `AutoConfigURL` PAC scripts) to `proxy-backup.json` before enabling `127.0.0.1:10809`, and restores them automatically on disconnect, exit, Windows shutdown/logoff, or next startup after an unexpected crash.
- **Automatic Xray-core Setup with SHA-256 Verification:** Downloads the latest official Windows release from `XTLS/Xray-core`, verifies its `.dgst` SHA-256 checksum, extracts safely into a staging folder, and routes downloads through the active tunnel when connected.
- **Subscriptions & Configs:** Fetch `http(s)://` subscriptions (raw URIs, Base64, Clash YAML, JSON), paste `vmess://`, `vless://`, `trojan://`, `ss://`, and `hy2://` / `hysteria2://` links, or import `.txt` / `.json` / `.yaml` files.
- **Real Latency Scanner:** Supports both **HTTPS-through-proxy** (multi-outbound ephemeral Xray batches with automatic isolation of broken configs) and **TCP connect** tests, Cold/Warm modes, configurable concurrency (`1–32`), search/filter, and pinned countries.
- **Desktop Polish:** Custom frameless theme-matched titlebar, morphing wavy polygon hero power button, live App + Xray log viewer, GitHub Releases `windows-v*` update checker, and localized Windows system tray controls (`Connect` / `Disconnect` / `Quit`).

## Prerequisites

- Windows 10 or Windows 11 (x64)
- [Node.js](https://nodejs.org/) 20 LTS or newer (includes `npm`)

## Run in Development

No TypeScript build step or bundler is required:

```powershell
npm install
npm start