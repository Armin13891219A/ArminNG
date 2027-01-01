# ArminNg v1.4.7 (versionCode 62)

Auto-scan + Telegram fixes and features, from Armin's feedback on 1.4.6:

- **Auto-scan actually rescans:** relaunching the app while its process
  stayed alive never rescanned (one-shot launch flag). Now it rescans
  when the last scan finished more than 30 minutes ago (never while a
  scan is running). A subscription fetch that returns empty/times out
  is retried once, then falls back to that sub's cached configs, so a
  flaky fetch no longer leaves a sub unscanned until a manual Scan All.
- **Telegram header alignment:** the @username under the channel title
  was forced to the left edge in Persian; it now sits on the same start
  edge as the title in both RTL and LTR, bidi-isolated.
- **Real channel titles:** the feed daemon now fetches the titles
  channel (0xFFF9) and shows real display names instead of @usernames
  where the server provides them.
- **Pin channels:** long-press a channel to pin/unpin it; pinned
  channels stay in their own section on top (persisted per profile).
- **Post actions:** long-press a post (or tap ⋯) to copy its text,
  share it, or open it in Telegram (t.me/<channel>/<id>).
- **Search in channel:** filter the loaded posts of the open channel,
  with a match count and highlighted matches.

Delta update from v1.4.6 (versionCode 61) is included below; Drive
fallback, Ed25519 manifest verification, SHA-256 and signer pinning
are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.4.7-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.4.7-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v61-to-v62.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v61-to-v62.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
