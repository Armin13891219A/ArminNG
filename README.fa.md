<div align="center">

# 🚀 ArminNg 🛰️

### اسکنر کانفیگ و کلاینت VPN اندروید و ویندوز — تست واقعی تانل، تأخیر صادقانه، آپدیت امضاشده ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B%20%C2%B7%20Windows%20x64-3DDC84?logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Android](https://img.shields.io/badge/Android-1.4.8-success)](#install)
[![Windows](https://img.shields.io/badge/Windows-2.1.0-0078D4?logo=windows&logoColor=white)](#install)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/ArminDevA/ArminNG/total)](https://github.com/ArminDevA/ArminNG/releases)

[🚀 شروع سریع](#install) • [💡 قابلیت‌ها](#features) • [🛠️ بیلد](#build-from-source) • [❓ پرسش‌ها](#faq)

[🇬🇧 English](README.md) • **🇮🇷 فارسی** • [🇷🇺 Русский](README.ru.md) • [🇨🇳 中文](README.zh-CN.md) • [🇸🇦 العربية](README.ar.md)

</div>

---

## 🤔 چرا ArminNg؟

بیشتر لیست‌های کانفیگ پر از نود مرده‌اند و بیشتر «پینگ»ها هم خیالی‌اند. ArminNg هر کاندید را **واقعاً از داخل تانل تست می‌کند** و بعد نشانش می‌دهد؛ یعنی همان چیزی را می‌بینید که وصل می‌شود ✅

- ✅ **تأییدشده، نه حدسی** — IP خروجی و کشور از داخل تانل پروب می‌شوند
- ✅ **تأخیر صادقانه** — میانه warm HTTPS TTFB از داخل تانل، بدون پینگ جعلی 1ms
- 🚀 **تازه در 1.4.x** — موتور سوم: **mihomo** ‏(MetaCubeX) با TUIC، ‏AnyTLS، ‏WireGuard/AmneziaWG، ‏SSR، ‏Mieru و ساب‌های Clash
- 🪟 **نسخه ویندوز هم هست** — اپ دسکتاپ Tauri/Rust ‏(2.1.0) با همان ظاهر و اسکنر
- ✅ **سه موتور** — Xray-core + ‏mihomo + ‏Firefox VPN / Fastly MASQUE با Auto-Failover
- ✅ **آپدیت امضاشده** — GitHub Releases + مانیفست Ed25519 + فینگرپرینت پین‌شده
- ✅ **فارسی و انگلیسی** — رابط کامل FA/EN با وزیرمتن و Material You

> 📌 نسخه‌های فعلی: **اندروید 1.4.8** ‏(versionCode 63) · **ویندوز 2.1.0** ‏(x64). نام نمایشی **ArminNg** است؛ `applicationId` اندروید برای حفظ آپدیت روی نصب‌های قبلی و سازگاری بکاپ‌ها همچنان `app.subscanner.android` مانده است.

## 🔄 چطور کار می‌کند؟

```text
کانفیگ‌ها / ساب‌ها
        │
        ▼
مرحله ۱: DNS + پیش‌بررسی TCP ──► میزبان‌های مرده سریع حذف می‌شوند ⚡
        │
        ▼
مرحله ۲: تست واقعی تانل (Xray/mihomo) ──► IP خروجی 🌍 + کشور + HTTPS TTFB 📶
        │
        ▼
نودهای تأییدشده، مرتب بر اساس تأخیر ──► اتصال یک‌ضربه‌ای 🔐 (+ Auto-Failover)
```

<a id="features"></a>
## 💡 قابلیت‌ها

### 🔍 اسکن و تست
- ⚡ اسکن دو مرحله‌ای: پیش‌بررسی TCP + تأیید واقعی تانل (Xray/mihomo)
- 🚄 تست سرعت واقعی داخل تانل + ویجت Material You در ۳ اندازه
- 🎚️ تنظیمات تست تأخیر: سرد/گرم، ‏HTTPS/TCP، هم‌زمانی ۱ تا ۳۲
- 🌍 تشخیص IP خروجی و کشور از داخل تانل
- 📶 اندازه‌گیری تأخیر با میانه warm HTTPS TTFB — فقط عدد صادقانه
- 🧪 تست دسته‌ای نودهای پین‌شده و کانفیگ‌های شخصی

### 📥 ساب و کانفیگ
- 📋 ایمپورت یکپارچه با چسباندن: کانفیگ تکی/چندتایی و لینک ساب `http/https`
- 🧩 Base64 ‏(حتی با BOM، فاصله و padding ناقص)، Double Base64، URL-encode، JSON ‏(Xray / Sing-box) و Clash YAML
- 📊 حجم مصرفی، باقی‌مانده/کل (GB) و روزهای تا انقضا
- 📌 پین، کپی و اتصال مستقیم از لیست کانفیگ‌ها
- 📷 ایمپورت QR (دوربین + گالری) و ایمپورت فایل با تشخیص خودکار (لینک/ساب/Base64/‏JSON ـه Xray و sing-box/‏Clash YAML/‏SIP008)

### 🔌 اتصال VPN
- 🛠️ پروتکل‌ها: **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2** · **TUIC** · **AnyTLS** · **WireGuard/AmneziaWG** · **SSR** · **Mieru** · **SOCKS5/HTTP** ‏(TUIC به بعد با موتور mihomo)
- 🔀 موتورها: **Xray** · **mihomo** ‏(MetaCubeX) · **Firefox VPN / Fastly MASQUE**
- 🔄 Auto-Failover هنگام قطع نود فعال، تعویض زنده موتور و Next Node هنگام اتصال
- ✂️ Split tunneling و دور زدن ایران 🇮🇷 / LAN 🏠
- 🌐 DNS/DoH، ‏TLS fragment، مسدودسازی QUIC، پروکسی محلی، تنظیم MTU
- 🎛️ کاشی Quick Settings برای اتصال سریع

### ✈️ تب تلگرام (کانال‌های عمومی روی DNS)
- 📡 تب **تلگرام** در نوار پایین، **پست‌های کانال‌های عمومی تلگرام** را با کوئری‌های ساده DNS می‌خواند — بدون تانل VPN و بدون نیاز به **لاگین تلگرام**
- 🆘 برای روزهای قطعی اینترنت ساخته شده: وقتی اتصال به چیزی بیشتر از DNS نمی‌رسد، پست کانال‌ها تکه‌تکه باز هم می‌رسند
- 🧩 با زیرمجموعه فیدخوان [thefeed](https://github.com/sartoopjj/thefeed) ‏(MIT، پین‌شده روی کامیت `97372e4`) کار می‌کند که به‌صورت یک دیمن کوچک روی خود دستگاه اجرا می‌شود — فقط کانال عمومی، بدون اکانت و بدون پیام‌رسان
- 🖼️ مدیای پست‌ها فعلاً به‌صورت جای‌نگهدار (placeholder) نشان داده می‌شود؛ متن پست، لیست کانال‌ها و کش آفلاین همین حالا کار می‌کنند
- 🗒️ گزارش‌ها از نوار پایین منتقل شدند — از آیکون ترمینال بالای صفحه **تنظیمات** بازشان کنید

### 🔐 امنیت و حریم خصوصی
- ✍️ آپدیت راستی‌آزمایی‌شده از **GitHub Releases** ‏(مانیفست Ed25519 + فینگرپرینت پین‌شده)
- 🧬 دلتا آپدیت فقط بین نسخه‌های هم‌امضا
- 🗄️ ذخیره‌سازی رمزنگاری‌شده با Android Keystore ‏(`AES-256-GCM`)
- 💾 بکاپ/بازیابی رمزدار (`PBKDF2WithHmacSHA256` + `AES-256-GCM`)
- 🧹 گزارش باگ پاک‌سازی‌شده — بدون افشای کانفیگ و سکرت

<a id="install"></a>
## 🚀 شروع سریع / نصب

**اندروید** 🤖
۱. APK امضاشده را از [ریلیز v1.4.8](https://github.com/ArminDevA/ArminNG/releases/tag/v1.4.8) دانلود کنید ⬇️
۲. معماری مناسب را انتخاب کنید: `arm64-v8a` برای بیشتر گوشی‌های جدید 📱 و `armeabi-v7a` برای دستگاه‌های قدیمی‌تر
۳. نصب کنید، مجوز VPN را تأیید کنید، کانفیگ یا ساب را بچسبانید، اسکن و وصل شوید ✅

**پیش‌نیاز:** اندروید 7.0 ‏(API 24) یا بالاتر

**ویندوز** 🪟
۱. فایل `ArminNg_2.1.0_x64-setup.exe` را از [ریلیز windows-v2.1.0](https://github.com/ArminDevA/ArminNG/releases/tag/windows-v2.1.0) دانلود کنید ⬇️
۲. نصب‌کننده را اجرا کنید (x64، ویندوز ۱۰/۱۱). اگر SmartScreen هشدار داد، فقط برای فایلی ادامه دهید که از همین صفحه رسمی ریلیز دانلود شده باشد ⚠️

> 🔎 **قبل از نصب راستی‌آزمایی کنید** — فقط به APKهایی اعتماد کنید که امضایشان با این‌ها یکی باشد:
> - **Release APK Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> - **Update Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> این‌ها کلید **عمومی** راستی‌آزمایی‌اند و انتشارشان عمدی است؛ کلید خصوصی و رمز امضا هرگز داخل مخزن نیستند 🔐

## 🔄 آپدیت‌ها

آپدیت‌ها اول از **GitHub Releases** می‌آیند و میرور گوگل درایو پشتیبان آن است؛ هر دو همان مانیفست امضاشده با Ed25519 را می‌دهند. آپدیتر اندروید جدیدترین ریلیز `vX.Y.Z` را انتخاب می‌کند (تگ‌های `windows-*` را نادیده می‌گیرد)، نسخه را دانلود می‌کند (در صورت امکان به‌صورت دلتا) و فقط وقتی نصبش می‌کند که فینگرپرینت امضای APK با مقدار پین‌شده بالا یکی باشد ⛔ آپدیت ویندوز مانیفست امضاشده خودش (`windows-version-release.json`) را دارد.

<a id="build-from-source"></a>
## 🛠️ بیلد از سورس

**پیش‌نیازها:** JDK 17 ☕ · Android SDK 35 🤖 · Gradle

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

> 📦 **نکته:** موتور Xray به‌صورت `app/libs/libv2ray.aar` همراه پروژه است. هنگام بیلد سر جایش نگهش دارید؛ بدون آن اپ کامپایل نمی‌شود و موتور Xray کار نمی‌کند. باینری هسته mihomo **داخل گیت نیست** — اول با `tools/build_mihomo.sh` بسازیدش (Go + ‏Android NDK لازم دارد) تا `libmihomo.so` برای هر دو معماری داخل `jniLibs` قرار بگیرد.
>
> 🪟 **بیلد ویندوز:** [windows/README-WINDOWS.md](windows/README-WINDOWS.md) را ببینید (Tauri 2 + ‏Rust).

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
├── firefox/    # 🦊 موتور Firefox VPN / Fastly MASQUE
├── mihomo/     # 🐱 موتور mihomo ‏(MetaCubeX) — پل SOCKS لوکال، TUN/مسیریابی با Xray
└── ui/         # 🎨 صفحه‌ها و کامپوننت‌های Compose، تم، رشته‌های FA/EN

windows/        # 🪟 اپ دسکتاپ Tauri 2 + ‏Rust ‏(renderer + src-tauri)
```

<a id="faq"></a>
## ❓ پرسش‌های پرتکرار

**تأخیر نمایش‌داده‌شده پینگ واقعی است؟** 📶
نه — و اپ همین را می‌گوید. میانه warm HTTPS time-to-first-byte از داخل تانل تا endpoint ـه GeoIP است که تأخیر واقعی وب‌گردی را بهتر از ICMP ping به سرور نشان می‌دهد.

**چرا `applicationId` هنوز `app.subscanner.android` است؟** 🏷️
تا نصب‌های قبلی درجا آپدیت شوند و بکاپ‌ها بعد از تغییر نام به ArminNg سازگار بمانند.

**آپدیت‌ها از کجا می‌آیند؟** 🔄
اول GitHub Releases و میرور گوگل درایو به‌عنوان پشتیبان؛ در هر دو حالت همان مانیفست امضاشده با Ed25519 و فینگرپرینت پین‌شده بررسی می‌شود.

**نسخه ویندوز هم دارد؟** 🪟
بله — ArminNg 2.1.0 برای ویندوز x64 ‏(Tauri/Rust)، در ریلیز `windows-v2.1.0` بالا.

**خودم می‌توانم بیلد کنم؟** 🛠️
بله — بخش بیلد از سورس را ببینید. بیلد شما کلید امضای خودتان را دارد و آپدیت رسمی امضاشده را قبول نمی‌کند.

**داده‌هایم جمع‌آوری می‌شود؟** 🛡️
کانفیگ‌ها، ساب‌ها و پین‌شده‌ها رمزنگاری‌شده روی دستگاه خودتان نگه داشته می‌شوند. مثل هر کلاینت VPN، ترافیک از سروری که انتخاب می‌کنید عبور می‌کند؛ فقط به کانفیگ‌های مورد اعتماد وصل شوید ⚠️

## 🤝 مشارکت

مشارکت خوش‌آمد است 🎉 اول [CONTRIBUTING.md](CONTRIBUTING.md) را بخوانید و آسیب‌پذیری را خصوصی از راه [SECURITY.md](SECURITY.md) گزارش دهید 🔐

## 📜 مجوز

تحت مجوز [GPL-3.0](LICENSE) ⚖️

موتور mihomo از هسته بالادستی [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) ‏(GPL-3.0) استفاده می‌کند که از سورس پین‌شده (v1.19.36) با `tools/build_mihomo.sh` و تگ‌های (`with_gvisor,no_tailscale,no_zerotier,no_easytier`) ساخته می‌شود تا استک‌های داخلیِ غیرقابل‌دسترس برای اپ حذف شوند؛ سورسش در همان مخزن و نسخه پین‌شده در دسترس است.

---

<div align="center">

ساخته‌شده با ❤️ و کلی ☕ — ⭐ اگر ArminNg به کارتان آمد ستاره بدهید! ⭐

</div>
