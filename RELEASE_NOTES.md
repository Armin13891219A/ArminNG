# ArminNg v1.4.3 (versionCode 58)

Telegram tab release. The bottom-nav **Telegram** tab reads **public
Telegram channel posts** over plain DNS queries — no VPN tunnel and no
Telegram login needed — built for internet shutdowns, when connectivity
is cut back to little more than DNS. It is powered by a vendored
feed-reader subset of [thefeed](https://github.com/sartoopjj/thefeed)
(MIT, pinned at commit `97372e4`) running as a small on-device daemon:
public channels only, no account, no messenger. Media attachments are
shown as placeholders for now; post text, channel list and offline
cache work today. Logs moved out of the bottom nav — open them from the
terminal icon at the top of **Settings**. Delta update from v1.4.2
(versionCode 57) is included below; Drive fallback, Ed25519 manifest
verification, SHA-256 and signer pinning are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.4.3-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.4.3-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v57-to-v58.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v57-to-v58.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
