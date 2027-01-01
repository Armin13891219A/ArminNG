# ArminNg v1.4.5 (versionCode 60)

Telegram tab polish, from Armin's feedback on 1.4.4: feed daemon logs
are no longer shown in the Logs screen at all; channel loading is
faster (feed warms up in the background after app start, healthy
resolvers from the last run seed the active pool so repeat launches
skip the full bank scan, and query rate/scatter/timeout are back to
upstream thefeed defaults 20 qps / scatter 3 / 8s instead of the
throttled 6/2/10); the bottom-nav Telegram icon is now a bold filled
paper plane. Media download is intentionally not in this release.
Delta update from v1.4.4 (versionCode 59) is included below; Drive
fallback, Ed25519 manifest verification, SHA-256 and signer pinning
are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.4.5-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.4.5-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v59-to-v60.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v59-to-v60.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
