# ArminNg v1.4.6 (versionCode 61)

Telegram tab speed + customization, from Armin's feedback on 1.4.5:
the 20 qps / scatter 3 tuning felt slower on his network, so the rate
is now a conservative 8 qps / scatter 2 / 8s timeout (qps also caps
in-flight chunk requests in the daemon), and posts for the first
visible channels are prefetched in the background after the channel
list loads, so opening them is instant from cache. Long-press a
channel to hide it (persisted per feed profile, unhide from the
hidden-channels list). Channels still come from the feed server
profile — a single channel cannot be added by username; importing a
thefeed:// config adds another server with its own channel set. The
bottom-nav Telegram icon is now the real Telegram logo glyph.
Media attachments download on tap over DNS (verified end-to-end:
CRC-checked FetchMedia; photos inline, files saved to Downloads,
20MB cap); no auto image loading.
Delta update from v1.4.5 (versionCode 60) is included below; Drive
fallback, Ed25519 manifest verification, SHA-256 and signer pinning
are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.4.6-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.4.6-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v60-to-v61.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v60-to-v61.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
