<div align="center">

# 🚀 ArminNg 🛰️

### Android 与 Windows 配置扫描器与 VPN 客户端 — 真实隧道测试、诚实延迟、签名更新 ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B%20%C2%B7%20Windows%20x64-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Android](https://img.shields.io/badge/Android-1.4.8-success)](#install)
[![Windows](https://img.shields.io/badge/Windows-2.1.0-0078D4?logo=windows&logoColor=white)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/ArminDevA/ArminNG/total)](https://github.com/ArminDevA/ArminNG/releases)

[🚀](#install) • [💡](#features) • [🛠️](#build-from-source) • [❓](#faq)

[🇬🇧 English](README.md) • [🇮🇷 فارسی](README.fa.md) • [🇷🇺 Русский](README.ru.md) • **🇨🇳 中文** • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 为什么选择 ArminNg？

大多数配置列表里全是失效节点，大多数「延迟」数字也是假的。ArminNg 在显示之前会**通过真实隧道测试每个候选节点** ✅

- ✅ **Verified exit IP & country** probed from inside the tunnel 🌍
- ✅ **Honest delay** — median warm HTTPS TTFB, no fake 1 ms ping 📶
- 🚀 **1.4.x 新增** — 第三个引擎：**mihomo**（MetaCubeX），支持 TUIC、AnyTLS、WireGuard/AmneziaWG、SSR、Mieru 与 Clash 订阅
- 🪟 **也有 Windows 版** — Tauri/Rust 桌面应用（2.1.0），界面与扫描器一致
- ✅ **三个引擎** — Xray-core + mihomo + Firefox VPN / Fastly MASQUE，自动故障转移 🔀
- ✅ **Signed updates** — GitHub Releases + Ed25519 manifest + pinned signer ✍️

> 📌 当前版本：**Android 1.4.8**（versionCode 63）· **Windows 2.1.0**（x64）。Android 的 `applicationId` 仍为 `app.subscanner.android`，以保证更新与备份兼容。

<a id="features"></a>
## 💡 功能

- ⚡ Two-stage scan: TCP pre-check + real tunnel verification (Xray/mihomo), in-tunnel speed test, Material You widget, QR/file import
- 📋 Paste import: configs & `http/https` subscriptions; Base64, Double Base64, URL-encoded, JSON (Xray / Sing-box), Clash YAML
- 📊 Subscription usage / remaining / expiry, pin & batch test
- 🛠️ **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2** · **TUIC** · **AnyTLS** · **WireGuard/AmneziaWG** · **SSR** · **Mieru** · **SOCKS5/HTTP**（TUIC 及之后由 mihomo 引擎提供）；实时切换引擎、Next Node
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass, DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU, QS tile

### ✈️ Telegram 标签页（通过 DNS 读取公开频道）
- 📡 底部导航的 **Telegram** 标签页通过普通 DNS 查询读取 **Telegram 公开频道帖子** —— 无需 VPN 隧道，也**无需登录 Telegram**
- 🆘 为断网情形而设计：当连接只剩下 DNS 左右时，频道帖子仍能逐段传达
- 🧩 由内置的 [thefeed](https://github.com/sartoopjj/thefeed) 订阅阅读子集驱动（MIT，固定在提交 `97372e4`），作为设备上的小型守护进程运行 —— 仅限公开频道，无账号、无即时通讯
- 🖼️ 媒体附件目前以占位符显示；帖子文本、频道列表和离线缓存现已可用
- 🗒️ 日志已移出底部导航 —— 从**设置**顶部的终端图标打开

- 🗄️ Android Keystore encrypted storage, password-encrypted backup, sanitized bug reports

<a id="install"></a>
## 🚀 安装

**Android** 🤖 从 [v1.4.8 发布](https://github.com/ArminDevA/ArminNG/releases/tag/v1.4.8) 下载签名 APK（`arm64-v8a` / `armeabi-v7a`，Android 7.0+），安装、批准 VPN 权限、粘贴配置或订阅、扫描、连接 ✅

**Windows** 🪟 从 [windows-v2.1.0 发布](https://github.com/ArminDevA/ArminNG/releases/tag/windows-v2.1.0) 下载 `ArminNg_2.1.0_x64-setup.exe`（x64，Windows 10/11）；若 SmartScreen 警告，仅对官方发布页下载的文件继续 ⚠️

> 🔎 **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> Public verification keys, published on purpose. Private keys are never in this repository 🔐

## 🔄 更新

更新优先来自 **GitHub Releases**，Google Drive 镜像为备用；两种方式都是同一份 Ed25519 签名清单。Android 更新器选择最新的 `vX.Y.Z` 发布（忽略 `windows-*`），且仅当 APK 签名指纹与固定值一致时才安装 ⛔ Windows 使用自己的签名清单 `windows-version-release.json`。

<a id="build-from-source"></a>
## 🛠️ 从源码构建

JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 Keep `app/libs/libv2ray.aar` in place — without it the Xray engine cannot compile or run. mihomo 内核二进制**不在 git 中** — 先用 `tools/build_mihomo.sh` 构建（需要 Go + Android NDK）。Windows 构建见 [windows/README-WINDOWS.md](windows/README-WINDOWS.md)。

Signed release: put credentials in `~/.subscanner-signing/signing.properties` (or `SUBSCANNER_SIGNING_PROPS`), never commit them 🚫🔑, then `gradle testDebugUnitTest assembleRelease`.

<a id="architecture"></a>
## 🏗️ 架构

Kotlin + Jetpack Compose: `core/` (parsing, Xray config, GeoIP/TTFB probe, secure storage, updater) · `scan/` (two-stage scan) · `vpn/` (VPN service, QS tile) · `firefox/` + `mihomo/` (engines) · `ui/` (Compose screens, FA/EN strings) · `windows/` (Tauri 2 + Rust) 🧱

<a id="faq"></a>
## ❓ 常见问题

**Real ping?** 📶 No — median warm HTTPS TTFB through the tunnel, labeled honestly.
**Updates?** 🔄 GitHub Releases first, Google Drive mirror as fallback — same Ed25519-signed manifest. **Windows?** 🪟 Yes, 2.1.0 x64 (Tauri/Rust).
**Build it myself?** 🛠️ Yes; your build uses your own signing key.
**Privacy?** 🛡️ Configs/subscriptions/pins stay encrypted on-device; traffic passes through the server you choose ⚠️

## 🤝 参与贡献

See [CONTRIBUTING.md](CONTRIBUTING.md); report vulnerabilities privately via [SECURITY.md](SECURITY.md) 🔐

## 📜 许可证

[GPL-3.0](LICENSE) ⚖️ mihomo 引擎使用 [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) 内核（GPL-3.0），由 `tools/build_mihomo.sh` 从固定源码（v1.19.36）构建。
