<div align="center">

# 🚀 ArminNg 🛰️

### Android config scanner & VPN client — real tunnel tests, honest delay, signed updates ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Version](https://img.shields.io/badge/version-1.1.8-success)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/Armin13891219A/ArminNG/total)](https://github.com/Armin13891219A/ArminNG/releases)

[🚀 Quick Start](#install) • [💡 Features](#features) • [📸 Screenshots](#screenshots) • [🛠️ Build](#build-from-source) • [❓ FAQ](#faq)

**🇬🇧 English** • [🇮🇷 فارسی](README.fa.md) • [🇷🇺 Русский](README.ru.md) • [🇨🇳 中文](README.zh-CN.md) • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 Why ArminNg?

Most config lists are full of dead nodes, and most "ping" numbers are fiction. ArminNg **actually tests every candidate through a real Xray tunnel** before showing it, so what you see is what connects ✅

- ✅ **Verified, not guessed** — exit IP and country are probed from inside the tunnel
- ✅ **Honest delay** — median warm HTTPS TTFB through the tunnel, no fake 1 ms ping
- ✅ **Two engines** — Xray-core + Firefox VPN / Fastly MASQUE, with auto-failover
- ✅ **Signed updates** — GitHub Releases + Ed25519 manifest + pinned signer fingerprint
- ✅ **Persian & English** — full FA/EN UI with Vazirmatn and Material You

> 📌 Current version **1.1.8** (versionCode 31). The display name is **ArminNg**; `applicationId` intentionally remains `app.subscanner.android` so updates and backups keep working.

## 🔄 How It Works

```text
Configs / subscriptions
        │
        ▼
Stage 1: DNS + TCP pre-check ──► dead hosts dropped fast ⚡
        │
        ▼
Stage 2: real Xray tunnel test ──► exit IP 🌍 + country + HTTPS TTFB 📶
        │
        ▼
Verified nodes, sorted by delay ──► one-tap connect 🔐 (+ auto-failover)
```

## 💡 Features

### 🔍 Scan & test
- ⚡ Two-stage scan: TCP pre-check + real Xray tunnel verification
- 🌍 Exit-IP and country detection from inside the tunnel
- 📶 Median warm HTTPS TTFB delay measurement — honest numbers only
- 🧪 Batch testing for pinned nodes and personal configs

### 📥 Subscriptions & configs
- 📋 Unified paste import: single/multiple configs and `http/https` subscription links
- 🧩 Base64 (incl. BOM, whitespace, missing padding), Double Base64, URL-encoded, JSON (Xray / Sing-box), Clash YAML
- 📊 Usage, remaining/total traffic (GB), and days until expiry
- 📌 Pin, copy, and connect straight from the config list

### 🔌 VPN connection
- 🛠️ Protocols: **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2**
- 🔀 Second engine: **Firefox VPN / Fastly MASQUE**
- 🔄 Auto-failover when the active node drops
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass
- 🌐 DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU setting
- 🎛️ Quick Settings tile for one-tap connect

### 🔐 Security & privacy
- ✍️ Signature-verified updates from **GitHub Releases** (Ed25519 manifest + pinned signer)
- 🧬 Delta updates only between same-signer builds
- 🗄️ Android Keystore encrypted storage (`AES-256-GCM`)
- 💾 Password-encrypted backup/restore (`PBKDF2WithHmacSHA256` + `AES-256-GCM`)
- 🧹 Sanitized bug reports — no configs or secrets leak

## 📸 Screenshots

| 🏠 Connected | 🌍 Configs | 📥 Subscription | 🛡️ Protection |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home-connected.png" width="200"> | <img src="docs/screenshots/configs.png" width="200"> | <img src="docs/screenshots/subscription.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> |

> 📸 UI mockups based on the current 1.1.8 interface and theme — labeled as mockups, not device captures.


<a id="install"></a>
## 🚀 Quick Start / Install

1. Download the signed APK from [GitHub Releases](https://github.com/Armin13891219A/ArminNG/releases) ⬇️
2. Pick your ABI: `arm64-v8a` for most modern phones 📱, `armeabi-v7a` for older devices
3. Install, approve the Android VPN permission, paste a config or subscription, scan, connect ✅

**Requires:** Android 7.0 (API 24)+ 🤖

> 🔎 **Verify before installing** — only trust APKs whose release signer matches:
> - **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> - **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> These are **public** verification keys, published on purpose. Private keys and signing passwords are never in this repository 🔐

## 🔄 Updates

Updates are distributed through **GitHub Releases** — the old Google Drive update path is gone. The in-app updater checks the Ed25519-signed manifest, downloads the release (delta when possible), and only installs it if the APK signer fingerprint matches the pinned value above ⛔

<a id="build-from-source"></a>
## 🛠️ Build from Source

**Requires:** JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 **Note:** the Xray engine ships as `app/libs/libv2ray.aar`. Keep that file in place when building; without it the app cannot compile or run its Xray engine.

### ✍️ Signed release build

Signing credentials live **outside** the repository and are never committed 🚫🔑
Create `~/.subscanner-signing/signing.properties` (or point `SUBSCANNER_SIGNING_PROPS` at your file):

```properties
storeFile=/path/to/release.jks
storePassword=YOUR_PASSWORD
keyAlias=release
keyPassword=YOUR_PASSWORD
```

```bash
gradle testDebugUnitTest assembleRelease 🚀
```

Release tooling:

```bash
python3 scripts/pack_source.py ArminNg-source.zip   # clean source pack 🧹
python3 scripts/sign_manifest.py /path/to/manifest_ed25519_priv.pem raw_manifest.json version-release.json  # sign update manifest ✍️
```

<a id="architecture"></a>
## 🏗️ Architecture

Kotlin + Jetpack Compose, layered by responsibility 🧱

```text
app/src/main/java/app/subscanner/android/
├── core/       # 🧠 models, sub/config parsing, Xray config builder, GeoIP/TTFB probe,
│               #    secure storage, backup, updater, Ed25519 verification
├── scan/       # 🔍 two-stage scan manager + foreground scan service
├── vpn/        # 🔌 Android VPN service, connection manager, QS tile
├── firefox/    # 🦊 Firefox VPN / Fastly MASQUE second engine
└── ui/         # 🎨 Compose screens/components, theme, FA/EN strings
```

<a id="faq"></a>
## ❓ FAQ

**Is the delay a real ping?** 📶
No — and the app says so. It is the median warm HTTPS time-to-first-byte through the tunnel to a GeoIP endpoint, which reflects real browsing delay better than an ICMP ping to the server.

**Why is `applicationId` still `app.subscanner.android`?** 🏷️
So existing installs update in place and backups stay compatible after the rename to ArminNg.

**Where do updates come from?** 🔄
GitHub Releases only, verified by Ed25519 manifest signature and the pinned signer fingerprint.

**Can I build it myself?** 🛠️
Yes — see Build from Source. Your own build will have your own signing key, so it will not accept official signed updates.

**Is my data collected?** 🛡️
Configs, subscriptions, and pins are stored encrypted on your device. As with any VPN client, your traffic passes through the server you choose — only connect to configs you trust ⚠️

## 🤝 Contributing

Contributions are welcome 🎉 Read [CONTRIBUTING.md](CONTRIBUTING.md) first, and report vulnerabilities privately via [SECURITY.md](SECURITY.md) 🔐

## 📜 License

Licensed under [GPL-3.0](LICENSE) ⚖️

---

<div align="center">

Made with ❤️ and lots of ☕ — ⭐ Star the repo if ArminNg helps you! ⭐

</div>
