# ArminNg v1.4.4 (versionCode 59)

Hotfix release. Fixes the 1.4.3 launch crash (black screen, app exits on
every launch): the 47 new Telegram-tab fields flattened into the UI
`Strings` data class pushed its constructor invocation past ART's
argument-register limit, so the verifier rejected the class
(`VerifyError: expected 33 argument registers, method signature has 34
or more`). Telegram strings now live in a nested `TelegramStrings`
class held as one field. As hardening, enum UI state is also stored as
plain name strings, retained saved state is dropped when the app
version changes, and UI class names are pinned in R8. Everything else is identical to
1.4.3, including the Telegram tab (public channels over DNS). Delta
update from v1.4.3 (versionCode 58) is included below; Drive fallback,
Ed25519 manifest verification, SHA-256 and signer pinning are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.4.4-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.4.4-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v58-to-v59.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v58-to-v59.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
