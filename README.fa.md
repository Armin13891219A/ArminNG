<div align="center">

# 🚀 ArminNg 🛰️

### اسکنر کانفیگ و کلاینت VPN اندروید — تست واقعی تانل، تأخیر صادقانه، آپدیت امضاشده ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Version](https://img.shields.io/badge/version-1.1.8-success)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/Armin13891219A/ArminNG/total)](https://github.com/Armin13891219A/ArminNG/releases)

[🚀 شروع سریع](#install) • [💡 قابلیت‌ها](#features) • [📸 اسکرین‌شات](#screenshots) • [🛠️ بیلد](#build-from-source) • [❓ پرسش‌ها](#faq)

[🇬🇧 English](README.md) • **🇮🇷 فارسی** • [🇷🇺 Русский](README.ru.md) • [🇨🇳 中文](README.zh-CN.md) • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 چرا ArminNg؟

بیشتر لیست‌های کانفیگ پر از نود مرده‌اند و بیشتر «پینگ»ها هم خیالی‌اند. ArminNg هر کاندید را **واقعاً از داخل تانل Xray تست می‌کند** و بعد نشانش می‌دهد؛ یعنی همان چیزی را می‌بینید که وصل می‌شود ✅

- ✅ **تأییدشده، نه حدسی** — IP خروجی و کشور از داخل تانل پروب می‌شوند
- ✅ **تأخیر صادقانه** — میانه warm HTTPS TTFB از داخل تانل، بدون پینگ جعلی 1ms
- ✅ **دو موتور** — Xray-core + ‏Firefox VPN / Fastly MASQUE با Auto-Failover
- ✅ **آپدیت امضاشده** — GitHub Releases + مانیفست Ed25519 + فینگرپرینت پین‌شده
- ✅ **فارسی و انگلیسی** — رابط کامل FA/EN با وزیرمتن و Material You

> 📌 نسخه فعلی **1.1.8** (versionCode 31) است. نام نمایشی **ArminNg** است؛ `applicationId` برای حفظ آپدیت روی نصب‌های قبلی و سازگاری بکاپ‌ها همچنان `app.subscanner.android` مانده است.

## 🔄 چطور کار می‌کند؟

```text
کانفیگ‌ها / ساب‌ها
        │
        ▼
مرحله ۱: DNS + پیش‌بررسی TCP ──► میزبان‌های مرده سریع حذف می‌شوند ⚡
        │
        ▼
مرحله ۲: تست واقعی تانل Xray ──► IP خروجی 🌍 + کشور + HTTPS TTFB 📶
        │
        ▼
نودهای تأییدشده، مرتب بر اساس تأخیر ──► اتصال یک‌ضربه‌ای 🔐 (+ Auto-Failover)
```

<a id="features"></a>
## 💡 قابلیت‌ها

### 🔍 اسکن و تست
- ⚡ اسکن دو مرحله‌ای: پیش‌بررسی TCP + تأیید واقعی تانل با Xray
- 🌍 تشخیص IP خروجی و کشور از داخل تانل
- 📶 اندازه‌گیری تأخیر با میانه warm HTTPS TTFB — فقط عدد صادقانه
- 🧪 تست دسته‌ای نودهای پین‌شده و کانفیگ‌های شخصی

### 📥 ساب و کانفیگ
- 📋 ایمپورت یکپارچه با چسباندن: کانفیگ تکی/چندتایی و لینک ساب `http/https`
- 🧩 Base64 ‏(حتی با BOM، فاصله و padding ناقص)، Double Base64، URL-encode، JSON ‏(Xray / Sing-box) و Clash YAML
- 📊 حجم مصرفی، باقی‌مانده/کل (GB) و روزهای تا انقضا
- 📌 پین، کپی و اتصال مستقیم از لیست کانفیگ‌ها

### 🔌 اتصال VPN
- 🛠️ پروتکل‌ها: **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2**
- 🔀 موتور دوم **Firefox VPN / Fastly MASQUE**
- 🔄 Auto-Failover هنگام قطع نود فعال
- ✂️ Split tunneling و دور زدن ایران 🇮🇷 / LAN 🏠
- 🌐 DNS/DoH، ‏TLS fragment، مسدودسازی QUIC، پروکسی محلی، تنظیم MTU
- 🎛️ کاشی Quick Settings برای اتصال سریع

### 🔐 امنیت و حریم خصوصی
- ✍️ آپدیت راستی‌آزمایی‌شده از **GitHub Releases** ‏(مانیفست Ed25519 + فینگرپرینت پین‌شده)
- 🧬 دلتا آپدیت فقط بین نسخه‌های هم‌امضا
- 🗄️ ذخیره‌سازی رمزنگاری‌شده با Android Keystore ‏(`AES-256-GCM`)
- 💾 بکاپ/بازیابی رمزدار (`PBKDF2WithHmacSHA256` + `AES-256-GCM`)
- 🧹 گزارش باگ پاک‌سازی‌شده — بدون افشای کانفیگ و سکرت

<a id="screenshots"></a>
## 📸 اسکرین‌شات‌ها

| 🏠 متصل | 🌍 کانفیگ‌ها | 📥 ساب | 🛡️ محافظت |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home-connected.png" width="200"> | <img src="docs/screenshots/configs.png" width="200"> | <img src="docs/screenshots/subscription.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> |

> 📸 موکاپ رابط کاربری بر اساس UI و تم فعلی 1.1.8 — صادقانه برچسب موکاپ خورده‌اند و اسکرین‌شات واقعی دستگاه نیستند.


<a id="install"></a>
## 🚀 شروع سریع / نصب

۱. APK امضاشده را از [GitHub Releases](https://github.com/Armin13891219A/ArminNG/releases) دانلود کنید ⬇️
۲. معماری مناسب را انتخاب کنید: `arm64-v8a` برای بیشتر گوشی‌های جدید 📱 و `armeabi-v7a` برای دستگاه‌های قدیمی‌تر
۳. نصب کنید، مجوز VPN را تأیید کنید، کانفیگ یا ساب را بچسبانید، اسکن و وصل شوید ✅

**پیش‌نیاز:** اندروید 7.0 ‏(API 24) یا بالاتر 🤖

> 🔎 **قبل از نصب راستی‌آزمایی کنید** — فقط به APKهایی اعتماد کنید که امضایشان با این‌ها یکی باشد:
> - **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> - **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> این‌ها کلید **عمومی** راستی‌آزمایی‌اند و انتشارشان عمدی است؛ کلید خصوصی و رمز امضا هرگز داخل مخزن نیستند 🔐

## 🔄 آپدیت‌ها

آپدیت‌ها از **GitHub Releases** می‌آیند و مسیر قدیمی گوگل درایو حذف شده است. آپدیتر داخلی امضای Ed25519 مانیفست را بررسی می‌کند، نسخه را دانلود می‌کند (در صورت امکان به‌صورت دلتا) و فقط وقتی نصبش می‌کند که فینگرپرینت امضای APK با مقدار پین‌شده بالا یکی باشد ⛔

<a id="build-from-source"></a>
## 🛠️ بیلد از سورس

**پیش‌نیازها:** JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 **نکته:** موتور Xray به‌صورت `app/libs/libv2ray.aar` همراه پروژه است. هنگام بیلد سر جایش نگهش دارید؛ بدون آن اپ کامپایل نمی‌شود و موتور Xray کار نمی‌کند.

### ✍️ بیلد Release امضاشده

اعتبارنامه امضا **خارج از مخزن** نگه داشته می‌شود و هرگز کامیت نمی‌شود 🚫🔑
فایل `~/.subscanner-signing/signing.properties` را بسازید (یا مسیرش را با `SUBSCANNER_SIGNING_PROPS` بدهید):

```properties
storeFile=/path/to/release.jks
storePassword=YOUR_PASSWORD
keyAlias=release
keyPassword=YOUR_PASSWORD
```

```bash
gradle testDebugUnitTest assembleRelease 🚀
```

ابزارهای انتشار:

```bash
python3 scripts/pack_source.py ArminNg-source.zip   # بسته‌بندی سورس تمیز 🧹
python3 scripts/sign_manifest.py /path/to/manifest_ed25519_priv.pem raw_manifest.json version-release.json  # امضای مانیفست آپدیت ✍️
```

<a id="architecture"></a>
## 🏗️ معماری

Kotlin + Jetpack Compose با لایه‌بندی بر اساس مسئولیت 🧱

```text
app/src/main/java/app/subscanner/android/
├── core/       # 🧠 مدل‌ها، پارس ساب/کانفیگ، ساخت کانفیگ Xray، پروب GeoIP/TTFB،
│               #    ذخیره امن، بکاپ، آپدیتر، راستی‌آزمایی Ed25519
├── scan/       # 🔍 مدیریت اسکن دو مرحله‌ای + سرویس پیش‌زمینه اسکن
├── vpn/        # 🔌 سرویس VPN اندروید، مدیریت اتصال، کاشی QS
├── firefox/    # 🦊 موتور دوم Firefox VPN / Fastly MASQUE
└── ui/         # 🎨 صفحه‌ها و کامپوننت‌های Compose، تم، رشته‌های FA/EN
```

<a id="faq"></a>
## ❓ پرسش‌های پرتکرار

**تأخیر نمایش‌داده‌شده پینگ واقعی است؟** 📶
نه — و اپ همین را می‌گوید. میانه warm HTTPS time-to-first-byte از داخل تانل تا endpoint ـه GeoIP است که تأخیر واقعی وب‌گردی را بهتر از ICMP ping به سرور نشان می‌دهد.

**چرا `applicationId` هنوز `app.subscanner.android` است؟** 🏷️
تا نصب‌های قبلی درجا آپدیت شوند و بکاپ‌ها بعد از تغییر نام به ArminNg سازگار بمانند.

**آپدیت‌ها از کجا می‌آیند؟** 🔄
فقط GitHub Releases، با راستی‌آزمایی امضای Ed25519 مانیفست و فینگرپرینت پین‌شده.

**خودم می‌توانم بیلد کنم؟** 🛠️
بله — بخش بیلد از سورس را ببینید. بیلد شما کلید امضای خودتان را دارد و آپدیت رسمی امضاشده را قبول نمی‌کند.

**داده‌هایم جمع‌آوری می‌شود؟** 🛡️
کانفیگ‌ها، ساب‌ها و پین‌شده‌ها رمزنگاری‌شده روی دستگاه خودتان نگه داشته می‌شوند. مثل هر کلاینت VPN، ترافیک از سروری که انتخاب می‌کنید عبور می‌کند؛ فقط به کانفیگ‌های مورد اعتماد وصل شوید ⚠️

## 🤝 مشارکت

مشارکت خوش‌آمد است 🎉 اول [CONTRIBUTING.md](CONTRIBUTING.md) را بخوانید و آسیب‌پذیری را خصوصی از راه [SECURITY.md](SECURITY.md) گزارش دهید 🔐

## 📜 مجوز

تحت مجوز [GPL-3.0](LICENSE) ⚖️

---

<div align="center">

ساخته‌شده با ❤️ و کلی ☕ — ⭐ اگر ArminNg به کارتان آمد ستاره بدهید! ⭐

</div>
