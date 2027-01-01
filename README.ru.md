<div align="center">

# 🚀 ArminNg 🛰️

### Сканер конфигураций и VPN-клиент для Android и Windows — реальные тесты туннеля, честная задержка, подписанные обновления ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B%20%C2%B7%20Windows%20x64-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Android](https://img.shields.io/badge/Android-1.5.3-success)](#install)
[![Windows](https://img.shields.io/badge/Windows-2.1.0-0078D4?logo=windows&logoColor=white)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/ArminDevA/ArminNG/total)](https://github.com/ArminDevA/ArminNG/releases)

[🚀](#install) • [💡](#features) • [🛠️](#build-from-source) • [❓](#faq)

[🇬🇧 English](README.md) • [🇮🇷 فارسی](README.fa.md) • **🇷🇺 Русский** • [🇨🇳 中文](README.zh-CN.md) • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 Почему ArminNg?

Большинство списков конфигураций полны мёртвых узлов, а большинство цифр «пинга» выдуманы. ArminNg **реально тестирует каждого кандидата через реальный туннель**, прежде чем показать его ✅

- ✅ **Verified exit IP & country** probed from inside the tunnel 🌍
- ✅ **Honest delay** — median warm HTTPS TTFB, no fake 1 ms ping 📶
- 🚀 **Новое в 1.4.x** — третий движок: **mihomo** (MetaCubeX) с TUIC, AnyTLS, WireGuard/AmneziaWG, SSR, Mieru и подписками Clash
- 🪟 **Есть и Windows** — настольное приложение Tauri/Rust (2.1.0) с тем же интерфейсом и сканером
- ✅ **Три движка** — Xray-core + mihomo + Firefox VPN / Fastly MASQUE, auto-failover 🔀
- ✅ **Signed updates** — GitHub Releases + Ed25519 manifest + pinned signer ✍️

> 📌 Версии: **Android 1.5.3** (versionCode 67) · **Windows 2.1.0** (x64). `applicationId` Android остаётся `app.subscanner.android` для совместимости обновлений и бэкапов.

<a id="features"></a>
## 💡 Возможности

- ⚡ Two-stage scan: TCP pre-check + real tunnel verification (Xray/mihomo), in-tunnel speed test, Material You widget, QR/file import
- 📋 Paste import: configs & `http/https` subscriptions; Base64, Double Base64, URL-encoded, JSON (Xray / Sing-box), Clash YAML
- 📊 Subscription usage / remaining / expiry, pin & batch test
- 🛠️ **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2** · **TUIC** · **AnyTLS** · **WireGuard/AmneziaWG** · **SSR** · **Mieru** · **SOCKS5/HTTP** (TUIC и далее — движок mihomo); live engine switching, Next Node
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass, DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU, QS tile

### ✈️ Вкладка Telegram (публичные каналы через DNS)
- 📡 Вкладка **Telegram** в нижней навигации читает **посты публичных каналов Telegram** через обычные DNS-запросы — без VPN-туннеля и **без входа в Telegram**
- 🆘 Создана для отключений интернета: когда от соединения остаётся немногим больше, чем DNS, посты каналов всё равно проходят, фрагмент за фрагментом
- 🧩 Работает на встроенном подмножестве читалки лент [thefeed](https://github.com/sartoopjj/thefeed) (MIT, закреплено на коммите `97372e4`), запущенном как небольшой демон на самом устройстве — только публичные каналы, без аккаунта и без мессенджера
- 🖼️ Медиавложения пока показываются заглушками; текст постов, список каналов и офлайн-кэш работают уже сейчас
- 🗒️ Логи убраны из нижней навигации — открывайте их по значку терминала вверху **Настроек**

- 🗄️ Android Keystore encrypted storage, password-encrypted backup, sanitized bug reports

<a id="install"></a>
## 🚀 Установка

**Android** 🤖 подписанный APK из [релиза v1.5.2](https://github.com/ArminDevA/ArminNG/releases/tag/v1.5.3) (`arm64-v8a` / `armeabi-v7a`, Android 7.0+), установить, разрешить VPN, вставить конфиг или подписку, сканировать, подключиться ✅

**Windows** 🪟 `ArminNg_2.1.0_x64-setup.exe` из [релиза windows-v2.1.0](https://github.com/ArminDevA/ArminNG/releases/tag/windows-v2.1.0) (x64, Windows 10/11); если SmartScreen предупредит — продолжайте только для файла с официальной страницы релиза ⚠️

> 🔎 **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> Public verification keys, published on purpose. Private keys are never in this repository 🔐

## 🔄 Обновления

Обновления идут сначала с **GitHub Releases**, зеркало Google Drive — запасной вариант; в обоих случаях тот же манифест с подписью Ed25519. Апдейтер Android выбирает новейший релиз `vX.Y.Z` (игнорируя `windows-*`) и устанавливает только при совпадении отпечатка подписи APK с закреплённым значением ⛔ У Windows свой подписанный манифест `windows-version-release.json`.

<a id="build-from-source"></a>
## 🛠️ Сборка из исходников

JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 Keep `app/libs/libv2ray.aar` in place — without it the Xray engine cannot compile or run. Бинарник ядра mihomo **не в git** — сначала соберите его через `tools/build_mihomo.sh` (нужны Go + Android NDK). Сборка Windows: [windows/README-WINDOWS.md](windows/README-WINDOWS.md).

Signed release: put credentials in `~/.subscanner-signing/signing.properties` (or `SUBSCANNER_SIGNING_PROPS`), never commit them 🚫🔑, then `gradle testDebugUnitTest assembleRelease`.

<a id="architecture"></a>
## 🏗️ Архитектура

Kotlin + Jetpack Compose: `core/` (parsing, Xray config, GeoIP/TTFB probe, secure storage, updater) · `scan/` (two-stage scan) · `vpn/` (VPN service, QS tile) · `firefox/` + `mihomo/` (engines) · `ui/` (Compose screens, FA/EN strings) · `windows/` (Tauri 2 + Rust) 🧱

<a id="faq"></a>
## ❓ FAQ

**Real ping?** 📶 No — median warm HTTPS TTFB through the tunnel, labeled honestly.
**Updates?** 🔄 GitHub Releases first, Google Drive mirror as fallback — same Ed25519-signed manifest. **Windows?** 🪟 Yes, 2.1.0 x64 (Tauri/Rust).
**Build it myself?** 🛠️ Yes; your build uses your own signing key.
**Privacy?** 🛡️ Configs/subscriptions/pins stay encrypted on-device; traffic passes through the server you choose ⚠️

## 🤝 Участие

See [CONTRIBUTING.md](CONTRIBUTING.md); report vulnerabilities privately via [SECURITY.md](SECURITY.md) 🔐

## 📜 Лицензия

[GPL-3.0](LICENSE) ⚖️ Движок mihomo использует ядро [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) (GPL-3.0), собранное из закреплённого исходника (v1.19.36) скриптом `tools/build_mihomo.sh`.
