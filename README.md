<div align="center">

# 🚀 ArminNg 🛰️

### اسکنر کانفیگ و کلاینت VPN اندروید ✨
### Android config scanner & VPN client ✨

[![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)](#-نصب)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)](#-معماری)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Release](https://img.shields.io/badge/release-1.1.5-success)](#-نصب)

**فارسی 🇮🇷 | [English](#-english)**

</div>

---

## 🌟 معرفی

**ArminNg** یک اپ اندرویدی برای پیدا کردن، آزمودن و وصل شدن به کانفیگ‌های VPN است 🔍📡
اپ اول کانفیگ‌ها را با یک پیش‌بررسی سریع TCP غربال می‌کند، بعد هر کاندید را واقعاً با موتور **Xray-core** تست می‌کند تا IP خروجی و کشورش مشخص شود 🌍✅ و در نهایت با همان نودِ تأییدشده وصل می‌شود 🔐

> 📌 نسخه منتشرشده فعلی **1.1.5** (versionCode 28) است.
> نام نمایشی برنامه **ArminNg** است؛ `applicationId` برای حفظ امکان آپدیت روی نصب‌های قبلی و سازگاری بکاپ‌ها همچنان `app.subscanner.android` باقی مانده است.

## ✨ قابلیت‌ها

### 🔍 اسکن و تست
- ⚡ اسکن دو مرحله‌ای: پیش‌بررسی TCP + تست واقعی تانل با Xray-core
- 🌍 تشخیص IP خروجی و کشور هر نود از داخل تانل
- 📶 اندازه‌گیری تأخیر به‌صورت **warm HTTPS TTFB** از داخل تانل (میانه چند نمونه) — عدد صادقانه، بدون پینگ جعلی
- 🧪 تست دسته‌ای نودهای پین‌شده و کانفیگ‌های شخصی

### 📥 ساب و کانفیگ
- 📋 ایمپورت یکپارچه با چسباندن: کانفیگ تکی/چندتایی و لینک ساب `http/https`
- 🧩 پشتیبانی از Base64 (حتی با BOM، فاصله و padding ناقص)، Double Base64، URL-encode، JSON ‏(Xray / Sing-box) و Clash YAML
- 📊 نمایش حجم مصرفی، باقی‌مانده و کل (GB) + روزهای باقی‌مانده تا انقضای ساب
- 📌 پین کردن، کپی و اتصال مستقیم از لیست کانفیگ‌ها

### 🔌 اتصال VPN
- 🛠️ پروتکل‌ها: **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2**
- 🔀 موتور دوم **Firefox VPN / Fastly MASQUE** در کنار Xray-core
- 🔄 Auto-Failover هنگام قطع شدن نود فعال
- ✂️ Split tunneling، دور زدن ترافیک ایران 🇮🇷 و LAN 🏠
- 🌐 تنظیم DNS / DoH، ‏TLS fragment، مسدودسازی QUIC و پروکسی محلی
- 🎛️ تنظیم MTU و کاشی Quick Settings برای اتصال سریع

### 🔐 امنیت و حریم خصوصی
- ✍️ آپدیت خودکار فقط با راستی‌آزمایی امضا: پین فینگرپرینت گواهی Release + بررسی امضای **Ed25519** مانیفست آپدیت
- 🧬 دلتا آپدیت فقط بین نسخه‌های هم‌امضا
- 🗄️ ذخیره‌سازی لینک‌ها، پین‌شده‌ها و ساب‌های شخصی با Android Keystore ‏(`AES-256-GCM`)
- 💾 بکاپ/بازیابی رمزدار (`PBKDF2WithHmacSHA256` + `AES-256-GCM`)
- 🧹 گزارش باگ پاک‌سازی‌شده، بدون افشای کانفیگ و سکرت

### 🎨 تجربه کاربری
- 🌑 طراحی AMOLED تمیز با فونت وزیرمتن
- 🎨 رنگ‌بندی Material You
- 🌍 رابط کاربری فارسی 🇮🇷 و انگلیسی 🇬🇧

## 📸 اسکرین‌شات‌ها

<!-- TODO: اسکرین‌شات‌ها را در docs/screenshots/ بگذارید و لینک‌ها را فعال کنید -->
| 🏠 خانه | 🌍 کشورها | ⚙️ تنظیمات |
|:---:|:---:|:---:|
| _به‌زودی_ 📷 | _به‌زودی_ 📷 | _به‌زودی_ 📷 |

<!--
![Home](docs/screenshots/home.png)
![Countries](docs/screenshots/countries.png)
![Settings](docs/screenshots/settings.png)
-->

## 📲 نصب

1. آخرین APK امضاشده را از بخش [Releases](../../releases) دانلود کنید ⬇️
2. معماری مناسب گوشی‌تان را انتخاب کنید: `arm64-v8a` برای بیشتر گوشی‌های جدید 📱 و `armeabi-v7a` برای دستگاه‌های قدیمی‌تر
3. نصب کنید و مجوز VPN اندروید را تأیید کنید ✅

> 🔎 **راستی‌آزمایی:** فقط APKهایی را نصب کنید که امضای Release آن‌ها با فینگرپرینت زیر یکی باشد:
>
> - **Release APK Signer SHA-256:**
>   `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
> - **Update Manifest Ed25519 Public Key (hex):**
>   `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
>
> این‌ها کلید **عمومی** راستی‌آزمایی‌اند و انتشارشان عمدی است؛ کلید خصوصی و رمز امضا هرگز داخل مخزن نیستند 🔐

**پیش‌نیاز:** اندروید 7.0 ‏(API 24) یا بالاتر 🤖

## 🛠️ بیلد از سورس

**پیش‌نیازها:** JDK 17 ☕ · Android SDK 35 🤖 · Gradle

> 📦 **درباره `libv2ray.aar`:** این فایل (63MB) از سقف آپلود وب گیت‌هاب بزرگ‌تر است، پس به [Release v1.1.4](https://github.com/Armin13891219A/ArminNG/releases/tag/v1.1.4) پیوست شده است. CI آن را خودکار در `app/libs/` دانلود می‌کند؛ برای بیلد محلی، آن را از [این لینک](https://github.com/Armin13891219A/ArminNG/releases/download/v1.1.4/libv2ray.aar) بگیرید و قبل از بیلد در مسیر `app/libs/libv2ray.aar` قرار دهید.

```bash
# تست واحد + بیلد دیباگ 🧪
gradle testDebugUnitTest assembleDebug
```

### ✍️ بیلد Release امضاشده

اعتبارنامه امضا **خارج از مخزن** نگه داشته می‌شود و هرگز کامیت نمی‌شود 🚫🔑
فایل `signing.properties` را در `~/.subscanner-signing/` بسازید (یا مسیرش را با متغیر محیطی `SUBSCANNER_SIGNING_PROPS` بدهید):

```properties
storeFile=/path/to/release.jks
storePassword=YOUR_PASSWORD
keyAlias=release
keyPassword=YOUR_PASSWORD
```

```bash
gradle testDebugUnitTest assembleRelease 🚀
```

> ⚠️ اگر فایل امضا نباشد، بیلد Release بدون امضای رسمی ساخته می‌شود و آپدیتر آن را به‌عنوان نسخه رسمی قبول نمی‌کند.

### 📦 ابزارهای انتشار

```bash
# بسته‌بندی سورس تمیز، بدون رمزها و خروجی بیلد 🧹
python3 scripts/pack_source.py ArminNg-source.zip

# امضای مانیفست آپدیت با کلید خصوصی Ed25519 (خارج از مخزن) ✍️
python3 scripts/sign_manifest.py /path/to/manifest_ed25519_priv.pem raw_manifest.json version-release.json
```

## 🏗️ معماری

اپ با **Kotlin** و **Jetpack Compose** نوشته شده و منطق اصلی‌اش در چند لایه جدا قرار دارد 🧱

```text
app/src/main/java/app/subscanner/android/
├── core/       # 🧠 مدل‌ها، پارس ساب/کانفیگ، ساخت کانفیگ Xray، پروب GeoIP/TTFB،
│               #    ذخیره امن، بکاپ، آپدیتر و راستی‌آزمایی Ed25519
├── scan/       # 🔍 مدیریت اسکن دو مرحله‌ای و سرویس پیش‌زمینه اسکن
├── vpn/        # 🔌 سرویس VPN اندروید، مدیریت اتصال و کاشی Quick Settings
├── firefox/    # 🦊 موتور دوم Firefox VPN / Fastly MASQUE
└── ui/         # 🎨 صفحه‌ها و کامپوننت‌های Compose، تم و رشته‌های فارسی/انگلیسی
```

- 🔍 **مرحله ۱ اسکن:** حل DNS و پیش‌بررسی TCP برای حذف سریع میزبان‌های مرده
- 🛰️ **مرحله ۲ اسکن:** اجرای واقعی هر کاندید در Xray-core و پروب HTTPS از داخل تانل برای IP خروجی، کشور و تأخیر
- 🔐 **آپدیت:** مانیفست با Ed25519 امضا می‌شود و APK فقط وقتی پذیرفته می‌شود که فینگرپرینت امضایش با مقدار پین‌شده یکی باشد

## 🔄 آپدیت خودکار و راستی‌آزمایی امضا

1. 📥 اپ مانیفست نسخه جدید را می‌گیرد
2. ✍️ امضای Ed25519 مانیفست با کلید عمومی بالا بررسی می‌شود
3. 🧬 اگر دلتا آپدیت ممکن باشد، فقط تکه‌های تغییرکرده دانلود می‌شوند
4. 🔎 فینگرپرینت گواهی APK نهایی با مقدار پین‌شده مقایسه می‌شود؛ ناهم‌خوانی یعنی توقف آپدیت ⛔

## 🛡️ حریم خصوصی

- 🗄️ کانفیگ‌ها، ساب‌های شخصی و پین‌شده‌ها روی خود دستگاه و رمزنگاری‌شده با Android Keystore نگه داشته می‌شوند
- 💾 بکاپ‌ها با رمز عبور کاربر رمزنگاری می‌شوند
- 🧹 گزارش باگ قبل از اشتراک پاک‌سازی می‌شود تا کانفیگ و سکرت لو نرود
- 🌐 مثل هر کلاینت VPN، ترافیک شما از سروری که خودتان انتخاب می‌کنید عبور می‌کند؛ فقط به کانفیگ‌ها و ساب‌هایی وصل شوید که به آن‌ها اعتماد دارید ⚠️

## 🤝 مشارکت

مشارکت خوش‌آمد است! 🎉 قبل از PR لطفاً [CONTRIBUTING.md](CONTRIBUTING.md) را بخوانید و برای گزارش آسیب‌پذیری امنیتی به‌جای issue عمومی، [SECURITY.md](SECURITY.md) را دنبال کنید 🔐

## 📜 مجوز

تحت مجوز [GPL-3.0](LICENSE) منتشر شده است ⚖️

---

<div align="center">

## 🇬🇧 English

</div>

**ArminNg** is an Android app for finding, testing, and connecting to VPN configs 🔍📡
It first screens configs with a fast TCP pre-check, then really tests each candidate through **Xray-core** to learn its exit IP and country 🌍✅, and finally connects with the verified node 🔐

> 📌 Current released version: **1.1.5** (versionCode 28).
> The display name is **ArminNg**; `applicationId` intentionally remains `app.subscanner.android` so updates and backups keep working.

### ✨ Features

- ⚡ Two-stage scan: TCP pre-check + real Xray tunnel test with exit-IP/country detection
- 📶 Honest delay measurement: median warm HTTPS TTFB through the tunnel — no fake ping
- 📋 Unified paste import: single/multiple configs and `http/https` subscription links
- 🧩 Base64 (incl. BOM, whitespace, missing padding), Double Base64, URL-encoded, JSON (Xray / Sing-box), and Clash YAML subscriptions
- 📊 Subscription usage, remaining/total traffic (GB), and days until expiry
- 🛠️ Protocols: **VLESS** · **VMess** · **Trojan** · **Shadowsocks** · **Hysteria2**
- 🔀 Second engine: **Firefox VPN / Fastly MASQUE**, plus auto-failover
- ✂️ Split tunneling, Iran 🇮🇷 / LAN 🏠 bypass, DNS/DoH, TLS fragment, QUIC blocking, local proxy, MTU setting, Quick Settings tile
- ✍️ Signature-verified auto-update: pinned release-certificate fingerprint + **Ed25519**-signed update manifest, delta updates between same-signer builds only
- 🗄️ Android Keystore encrypted storage (`AES-256-GCM`), password-encrypted backup/restore, sanitized bug reports
- 🌑 AMOLED-friendly Compose UI, Vazirmatn font, Material You colors, Persian 🇮🇷 / English 🇬🇧

### 📲 Install

Download the signed APK from [Releases](../../releases) ⬇️ — `arm64-v8a` for most modern phones 📱, `armeabi-v7a` for older devices. Requires Android 7.0 (API 24)+ 🤖
Verify the release signer SHA-256 fingerprint shown in the Persian section above before installing 🔎

### 🛠️ Build

Requires JDK 17 ☕, Android SDK 35 🤖, and Gradle:

> 📦 **About `libv2ray.aar`:** at 63MB it exceeds GitHub's web-upload limit, so it is attached to [Release v1.1.4](https://github.com/Armin13891219A/ArminNG/releases/tag/v1.1.4). CI downloads it into `app/libs/` automatically; for a local build, download it from [here](https://github.com/Armin13891219A/ArminNG/releases/download/v1.1.4/libv2ray.aar) and place it at `app/libs/libv2ray.aar` before building.

```bash
gradle testDebugUnitTest assembleDebug 🧪
```

Release signing credentials live **outside** the repository in `~/.subscanner-signing/signing.properties` (or the path in `SUBSCANNER_SIGNING_PROPS`) and are never committed 🚫🔑 See the Persian build section for the file format, then run `gradle testDebugUnitTest assembleRelease` 🚀

### 🤝 Contributing & 📜 License

Contributions are welcome 🎉 — see [CONTRIBUTING.md](CONTRIBUTING.md), and report vulnerabilities via [SECURITY.md](SECURITY.md) instead of a public issue 🔐
Licensed under [GPL-3.0](LICENSE) ⚖️

---

<div align="center">

ساخته‌شده با ❤️ و کلی ☕ — Made with ❤️ and lots of ☕

⭐ اگر ArminNg به کارتان آمد، به ریپو ستاره بدهید! ⭐

</div>
