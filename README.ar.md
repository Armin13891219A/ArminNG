<div align="center">

# 🚀 ArminNg 🛰️

### ماسح إعدادات وعميل VPN لأندرويد وويندوز — اختبار حقيقي للنفق، زمن تأخير صادق، تحديثات موقّعة ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B%20%C2%B7%20Windows%20x64-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Android](https://img.shields.io/badge/Android-1.5.5-success)](#install)
[![Windows](https://img.shields.io/badge/Windows-2.1.0-0078D4?logo=windows&logoColor=white)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/ArminDevA/ArminNG/total)](https://github.com/ArminDevA/ArminNG/releases)

[🚀](#install) • [💡](#features) • [🛠️](#build-from-source) • [❓](#faq)

[🇬🇧 English](README.md) • [🇮🇷 فارسی](README.fa.md) • [🇷🇺 Русский](README.ru.md) • [🇨🇳 中文](README.zh-CN.md) • **🇸🇦 العربية**

</div>

---

## 🤔 لماذا ArminNg؟

معظم قوائم الإعدادات مليئة بعقد ميتة، ومعظم أرقام «البينغ» وهمية. يختبر ArminNg **كل مرشح فعلياً عبر نفق حقيقي** قبل عرضه ✅

- ✅ **Verified exit IP & country** probed from inside the tunnel 🌍
- ✅ **Honest delay** — median warm HTTPS TTFB, no fake 1 ms ping 📶
- 🚀 **جديد في 1.4.x** — محرك ثالث: **mihomo** ‏(MetaCubeX) مع TUIC وAnyTLS وWireGuard/AmneziaWG وSSR وMieru واشتراكات Clash
- 🪟 **يوجد إصدار ويندوز أيضاً** — تطبيق سطح مكتب Tauri/Rust ‏(2.1.0) بنفس الواجهة والماسح
- ✅ **ثلاثة محركات** — Xray-core + mihomo + Firefox VPN / Fastly MASQUE مع Auto-Failover 🔀
- ✅ **Signed updates** — GitHub Releases + Ed25519 manifest + pinned signer ✍️

> 📌 الإصدارات: **أندرويد 1.5.5** ‏(versionCode 69) · **ويندوز 2.1.0** ‏(x64). يبقى `applicationId` لأندرويد `app.subscanner.android` لتوافق التحديثات والنسخ الاحتياطية.

<a id="features"></a>
## 💡 الميزات

- ⚡ Two-stage scan: TCP pre-check + real tunnel verification (Xray/mihomo), in-tunnel speed test, Material You widget, QR/file import
- 📋 Paste import: configs & `http/https` subscriptions; Base64, Double Base64, URL-encoded, JSON (Xray / Sing-box), Clash YAML
- 📊 Subscription usage / remaining / expiry, pin & batch test
- 🛠️ **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2** · **TUIC** · **AnyTLS** · **WireGuard/AmneziaWG** · **SSR** · **Mieru** · **SOCKS5/HTTP** ‏(TUIC وما بعده عبر محرك mihomo)؛ تبديل المحرك مباشرة وNext Node
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass, DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU, QS tile

### ✈️ تبويب تيليغرام (القنوات العامة عبر DNS)
- 📡 يقرأ تبويب **تيليغرام** في شريط التنقل السفلي **منشورات قنوات تيليغرام العامة** عبر استعلامات DNS عادية — دون نفق VPN ودون الحاجة إلى **تسجيل الدخول إلى تيليغرام**
- 🆘 صُمّم لأيام انقطاع الإنترنت: عندما لا يتبقى من الاتصال سوى ما يقارب DNS، تصل منشورات القنوات جزءاً بعد جزء
- 🧩 يعمل بمجموعة فرعية مدمجة لقراءة الخلاصات من [thefeed](https://github.com/sartoopjj/thefeed) ‏(MIT، مثبّتة عند الالتزام `97372e4`) تعمل كخدمة صغيرة على الجهاز نفسه — قنوات عامة فقط، دون حساب ودون مراسلة
- 🖼️ تُعرض مرفقات الوسائط حالياً كعناصر نائبة؛ أما نص المنشورات وقائمة القنوات والذاكرة المؤقتة دون اتصال فتعمل اليوم
- 🗒️ انتقلت السجلات من شريط التنقل السفلي — افتحها من أيقونة الطرفية في أعلى **الإعدادات**

- 🗄️ Android Keystore encrypted storage, password-encrypted backup, sanitized bug reports

<a id="install"></a>
## 🚀 التثبيت

**أندرويد** 🤖 نزّل APK الموقّع من [إصدار v1.5.5](https://github.com/ArminDevA/ArminNG/releases/tag/v1.5.5) ‏(`arm64-v8a` / `armeabi-v7a`، أندرويد 7.0+)، ثبّته، وافق على إذن VPN، الصق إعداداً أو اشتراكاً، امسح واتصل ✅

**ويندوز** 🪟 نزّل `ArminNg_2.1.0_x64-setup.exe` من [إصدار windows-v2.1.0](https://github.com/ArminDevA/ArminNG/releases/tag/windows-v2.1.0) ‏(x64، ويندوز 10/11)؛ إذا حذّر SmartScreen فلا تتابع إلا لملف من صفحة الإصدار الرسمية ⚠️

> 🔎 **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> Public verification keys, published on purpose. Private keys are never in this repository 🔐

## 🔄 التحديثات

تأتي التحديثات أولاً من **GitHub Releases** ومرآة Google Drive احتياطية؛ في الحالتين نفس البيان الموقّع بـ Ed25519. يختار محدّث أندرويد أحدث إصدار `vX.Y.Z` ‏(متجاهلاً `windows-*`) ولا يثبّت إلا إذا طابقت بصمة توقيع APK القيمة المثبّتة ⛔ ولويندوز بيانه الموقّع الخاص `windows-version-release.json`.

<a id="build-from-source"></a>
## 🛠️ البناء من المصدر

JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 Keep `app/libs/libv2ray.aar` in place — without it the Xray engine cannot compile or run. ملف نواة mihomo **ليس في git** — ابنِه أولاً بـ `tools/build_mihomo.sh` ‏(يحتاج Go + Android NDK). بناء ويندوز: [windows/README-WINDOWS.md](windows/README-WINDOWS.md).

Signed release: put credentials in `~/.subscanner-signing/signing.properties` (or `SUBSCANNER_SIGNING_PROPS`), never commit them 🚫🔑, then `gradle testDebugUnitTest assembleRelease`.

<a id="architecture"></a>
## 🏗️ البنية

Kotlin + Jetpack Compose: `core/` (parsing, Xray config, GeoIP/TTFB probe, secure storage, updater) · `scan/` (two-stage scan) · `vpn/` (VPN service, QS tile) · `firefox/` + `mihomo/` (engines) · `ui/` (Compose screens, FA/EN strings) · `windows/` (Tauri 2 + Rust) 🧱

<a id="faq"></a>
## ❓ الأسئلة الشائعة

**Real ping?** 📶 No — median warm HTTPS TTFB through the tunnel, labeled honestly.
**Updates?** 🔄 GitHub Releases first, Google Drive mirror as fallback — same Ed25519-signed manifest. **Windows?** 🪟 Yes, 2.1.0 x64 (Tauri/Rust).
**Build it myself?** 🛠️ Yes; your build uses your own signing key.
**Privacy?** 🛡️ Configs/subscriptions/pins stay encrypted on-device; traffic passes through the server you choose ⚠️

## 🤝 المساهمة

See [CONTRIBUTING.md](CONTRIBUTING.md); report vulnerabilities privately via [SECURITY.md](SECURITY.md) 🔐

## 📜 الترخيص

[GPL-3.0](LICENSE) ⚖️ يستخدم محرك mihomo نواة [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) ‏(GPL-3.0) المبنية من مصدر مثبّت (v1.19.36) عبر `tools/build_mihomo.sh`.
