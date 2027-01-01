<div align="center">

# 🚀 ArminNg 🛰️

### Android & Windows config scanner & VPN client — real tunnel tests, honest delay, signed updates ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B%20%C2%B7%20Windows%20x64-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Android](https://img.shields.io/badge/Android-1.5.3-success)](#install)
[![Windows](https://img.shields.io/badge/Windows-2.1.0-0078D4?logo=windows&logoColor=white)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/ArminDevA/ArminNG/total)](https://github.com/ArminDevA/ArminNG/releases)

[🚀 Quick Start](#install) • [💡 Features](#features) • [🛠️ Build](#build-from-source) • [❓ FAQ](#faq)

**🇬🇧 English** • [🇮🇷 فارسی](README.fa.md) • [🇷🇺 Русский](README.ru.md) • [🇨🇳 中文](README.zh-CN.md) • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 Why ArminNg?

Most config lists are full of dead nodes, and most "ping" numbers are fiction. ArminNg **actually tests every candidate through a real tunnel** before showing it, so what you see is what connects ✅

- ✅ **Verified, not guessed** — exit IP and country are probed from inside the tunnel
- ✅ **Honest delay** — median warm HTTPS TTFB through the tunnel, no fake 1 ms ping
- 🚀 **New in 1.4.x** — third engine: **mihomo** (MetaCubeX) with TUIC, AnyTLS, WireGuard/AmneziaWG, SSR, Mieru and Clash subscriptions
- 🪟 **Windows too** — native Tauri/Rust desktop app (2.1.0) with the same look and scanner
- ✅ **Three engines** — Xray-core + mihomo + Firefox VPN / Fastly MASQUE, with auto-failover
- ✅ **Signed updates** — GitHub Releases + Ed25519 manifest + pinned signer fingerprint
- ✅ **Persian & English** — full FA/EN UI with Vazirmatn and Material You

> 📌 Current versions: **Android 1.5.3** (versionCode 67) · **Windows 2.1.0** (x64). The display name is **ArminNg**; Android `applicationId` intentionally remains `app.subscanner.android` so updates and backups keep working.

## 🔄 How It Works

```text
Configs / subscriptions
        │
        ▼
Stage 1: DNS + TCP pre-check ──► dead hosts dropped fast ⚡
        │
        ▼
Stage 2: real tunnel test (Xray/mihomo) ──► exit IP 🌍 + country + HTTPS TTFB 📶
        │
        ▼
Verified nodes, sorted by delay ──► one-tap connect 🔐 (+ auto-failover)
```

## 💡 Features

### 🔍 Scan & test
- ⚡ Two-stage scan: TCP pre-check + real tunnel verification (Xray/mihomo)
- 🚄 Real in-tunnel speed test + Material You widget (3 sizes)
- 🎚️ Latency test settings: cold/warm, HTTPS/TCP, concurrency 1–32
- 🌍 Exit-IP and country detection from inside the tunnel
- 📶 Median warm HTTPS TTFB delay measurement — honest numbers only
- 🧪 Batch testing for pinned nodes and personal configs

### 📥 Subscriptions & configs
- 📋 Unified paste import: single/multiple configs and `http/https` subscription links
- 🧩 Base64 (incl. BOM, whitespace, missing padding), Double Base64, URL-encoded, JSON (Xray / Sing-box), Clash YAML
- 📊 Usage, remaining/total traffic (GB), and days until expiry
- 📌 Pin, copy, and connect straight from the config list
- 📷 QR import (camera + gallery) and auto-detect file import (links/subs/Base64/Xray & sing-box JSON/Clash YAML/SIP008)

### 🔌 VPN connection
- 🛠️ Protocols: **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2** · **TUIC** · **AnyTLS** · **WireGuard/AmneziaWG** · **SSR** · **Mieru** · **SOCKS5/HTTP** (TUIC and beyond via the mihomo engine)
- 🔀 Engines: **Xray** · **mihomo** (MetaCubeX) · **Firefox VPN / Fastly MASQUE**
- 🔄 Auto-failover when the active node drops, live engine switching and Next Node while connecting
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass
- 🌐 DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU setting
- 🎛️ Quick Settings tile for one-tap connect

### ✈️ Telegram tab (public channels over DNS)
- 📡 The bottom-nav **Telegram** tab reads **public Telegram channel posts** over plain DNS queries — no VPN tunnel and **no Telegram login** needed
- 🆘 Built for internet shutdowns: when connectivity is cut back to little more than DNS, channel posts still get through, fragment by fragment
- 🧩 Powered by a vendored feed-reader subset of [thefeed](https://github.com/sartoopjj/thefeed) (MIT, pinned at commit `97372e4`) running as a small on-device daemon — public channels only, no account, no messenger
- 🖼️ Media attachments are shown as placeholders for now; post text, channel list and offline cache work today
- 🗒️ Logs moved out of the bottom nav — open them from the terminal icon at the top of **Settings**

### 🔐 Security & privacy
- ✍️ Signature-verified updates from **GitHub Releases** (Ed25519 manifest + pinned signer)
- 🧬 Delta updates only between same-signer builds
- 🗄️ Android Keystore encrypted storage (`AES-256-GCM`)
- 💾 Password-encrypted backup/restore (`PBKDF2WithHmacSHA256` + `AES-256-GCM`)
- 🧹 Sanitized bug reports — no configs or secrets leak

<a id="install"></a>
## 🚀 Quick Start / Install

**Android** 🤖
1. Download the signed APK from the [v1.5.3 release](https://github.com/ArminDevA/ArminNG/releases/tag/v1.5.3) ⬇️
2. Pick your ABI: `arm64-v8a` for most modern phones 📱, `armeabi-v7a` for older devices
3. Install, approve the Android VPN permission, paste a config or subscription, scan, connect ✅

**Requires:** Android 7.0 (API 24)+

**Windows** 🪟
1. Download `ArminNg_2.1.0_x64-setup.exe` from the [windows-v2.1.0 release](https://github.com/ArminDevA/ArminNG/releases/tag/windows-v2.1.0) ⬇️
2. Run the installer (x64, Windows 10/11). If SmartScreen warns, only continue for a file downloaded from this official release page ⚠️

> 🔎 **Verify before installing** — only trust APKs whose release signer matches:
> - **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> - **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> These are **public** verification keys, published on purpose. Private keys and signing passwords are never in this repository 🔐

## 🔄 Updates

Updates are distributed through **GitHub Releases** with a Google Drive mirror as fallback — both serve the same Ed25519-signed manifest. The Android updater picks the newest plain `vX.Y.Z` release (ignoring `windows-*` tags), downloads it (delta when possible), and only installs it if the APK signer fingerprint matches the pinned value above ⛔ Windows updates use their own signed `windows-version-release.json` manifest.

<a id="build-from-source"></a>
## 🛠️ Build from Source

**Requires:** JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 **Note:** the Xray engine ships as `app/libs/libv2ray.aar`. Keep that file in place when building; without it the app cannot compile or run its Xray engine. The mihomo core binary is **not committed** — build it first with `tools/build_mihomo.sh` (needs Go + Android NDK), which installs `libmihomo.so` into `jniLibs` for both ABIs.
>
> 🪟 **Windows build:** see [windows/README-WINDOWS.md](windows/README-WINDOWS.md) (Tauri 2 + Rust).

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
├── firefox/    # 🦊 Firefox VPN / Fastly MASQUE engine
├── mihomo/     # 🐱 mihomo (MetaCubeX) engine — loopback SOCKS bridge, Xray keeps TUN/routing
└── ui/         # 🎨 Compose screens/components, theme, FA/EN strings

windows/        # 🪟 Tauri 2 + Rust desktop app (renderer + src-tauri)
```

<a id="faq"></a>
## ❓ FAQ

**Is the delay a real ping?** 📶
No — and the app says so. It is the median warm HTTPS time-to-first-byte through the tunnel to a GeoIP endpoint, which reflects real browsing delay better than an ICMP ping to the server.

**Why is `applicationId` still `app.subscanner.android`?** 🏷️
So existing installs update in place and backups stay compatible after the rename to ArminNg.

**Where do updates come from?** 🔄
GitHub Releases first, Google Drive mirror as fallback — same Ed25519-signed manifest either way, plus the pinned signer fingerprint.

**Is there a Windows version?** 🪟
Yes — ArminNg 2.1.0 for Windows x64 (Tauri/Rust), in the `windows-v2.1.0` release above.

**Can I build it myself?** 🛠️
Yes — see Build from Source. Your own build will have your own signing key, so it will not accept official signed updates.

**Is my data collected?** 🛡️
Configs, subscriptions, and pins are stored encrypted on your device. As with any VPN client, your traffic passes through the server you choose — only connect to configs you trust ⚠️

## 🤝 Contributing

Contributions are welcome 🎉 Read [CONTRIBUTING.md](CONTRIBUTING.md) first, and report vulnerabilities privately via [SECURITY.md](SECURITY.md) 🔐

## 📜 License

Licensed under [GPL-3.0](LICENSE) ⚖️

The mihomo engine uses the upstream [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) core (GPL-3.0), built from pinned source (v1.19.36) by `tools/build_mihomo.sh` with tags (`with_gvisor,no_tailscale,no_zerotier,no_easytier`) that drop embedded stacks the app cannot reach; its source is available from that repository at the pinned version.

---

<div align="center">

Made with ❤️ and lots of ☕ — ⭐ Star the repo if ArminNg helps you! ⭐

</div>
