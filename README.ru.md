<div align="center">

# 🚀 ArminNg 🛰️

### Сканер конфигураций и VPN-клиент для Android — реальные тесты туннеля, честная задержка, подписанные обновления ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Version](https://img.shields.io/badge/version-1.1.8-success)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/Armin13891219A/ArminNG/total)](https://github.com/Armin13891219A/ArminNG/releases)

[🚀](#install) • [💡](#features) • [📸](#screenshots) • [🛠️](#build-from-source) • [❓](#faq)

[🇬🇧 English](README.md) • [🇮🇷 فارسی](README.fa.md) • **🇷🇺 Русский** • [🇨🇳 中文](README.zh-CN.md) • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 Почему ArminNg?

Большинство списков конфигураций полны мёртвых узлов, а большинство цифр «пинга» выдуманы. ArminNg **реально тестирует каждого кандидата через туннель Xray**, прежде чем показать его ✅

- ✅ **Verified exit IP & country** probed from inside the tunnel 🌍
- ✅ **Honest delay** — median warm HTTPS TTFB, no fake 1 ms ping 📶
- ✅ **Two engines** — Xray-core + Firefox VPN / Fastly MASQUE, auto-failover 🔀
- ✅ **Signed updates** — GitHub Releases + Ed25519 manifest + pinned signer ✍️

> 📌 Version **1.1.8** (versionCode 31). `applicationId` remains `app.subscanner.android` for update/backup compatibility.

<a id="features"></a>
## 💡 Возможности

- ⚡ Two-stage scan: TCP pre-check + real Xray tunnel verification
- 📋 Paste import: configs & `http/https` subscriptions; Base64, Double Base64, URL-encoded, JSON (Xray / Sing-box), Clash YAML
- 📊 Subscription usage / remaining / expiry, pin & batch test
- 🛠️ **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2**
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass, DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU, QS tile
- 🗄️ Android Keystore encrypted storage, password-encrypted backup, sanitized bug reports

<a id="screenshots"></a>
## 📸 Скриншоты

| 🏠 Подключено | 🌍 Конфигурации | 📥 Подписка | 🛡️ Защита |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home-connected.png" width="200"> | <img src="docs/screenshots/configs.png" width="200"> | <img src="docs/screenshots/subscription.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> |

> 📸 Мокапы интерфейса на основе текущего UI и темы 1.1.8 — честно помечены как мокапы, а не снимки с устройства.


<a id="install"></a>
## 🚀 Установка

Download the signed APK from [GitHub Releases](https://github.com/Armin13891219A/ArminNG/releases) ⬇️ (`arm64-v8a` / `armeabi-v7a`, Android 7.0+ 🤖), install, approve the VPN permission, paste a config or subscription, scan, connect ✅

> 🔎 **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> Public verification keys, published on purpose. Private keys are never in this repository 🔐

## 🔄 Обновления

Updates come from **GitHub Releases** only — the old Google Drive path is gone. The updater verifies the Ed25519-signed manifest and installs only if the APK signer fingerprint matches the pinned value ⛔

<a id="build-from-source"></a>
## 🛠️ Сборка из исходников

JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 Keep `app/libs/libv2ray.aar` in place — without it the Xray engine cannot compile or run.

Signed release: put credentials in `~/.subscanner-signing/signing.properties` (or `SUBSCANNER_SIGNING_PROPS`), never commit them 🚫🔑, then `gradle testDebugUnitTest assembleRelease`.

<a id="architecture"></a>
## 🏗️ Архитектура

Kotlin + Jetpack Compose: `core/` (parsing, Xray config, GeoIP/TTFB probe, secure storage, updater) · `scan/` (two-stage scan) · `vpn/` (VPN service, QS tile) · `firefox/` (second engine) · `ui/` (Compose screens, FA/EN strings) 🧱

<a id="faq"></a>
## ❓ FAQ

**Real ping?** 📶 No — median warm HTTPS TTFB through the tunnel, labeled honestly.
**Updates?** 🔄 GitHub Releases, Ed25519-verified.
**Build it myself?** 🛠️ Yes; your build uses your own signing key.
**Privacy?** 🛡️ Configs/subscriptions/pins stay encrypted on-device; traffic passes through the server you choose ⚠️

## 🤝 Участие

See [CONTRIBUTING.md](CONTRIBUTING.md); report vulnerabilities privately via [SECURITY.md](SECURITY.md) 🔐

## 📜 Лицензия

[GPL-3.0](LICENSE) ⚖️
