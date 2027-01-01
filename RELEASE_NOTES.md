# ArminNg v1.5.6 (versionCode 70)

Automatic entry scan, interval-gated subscription update:

- **Scan always runs on app entry:** entering ArminNg now scans the
  configs already stored on the device every time (with only the
  existing 60-second rapid-re-entry/rotation debounce and no second
  concurrent scan). The subscription update interval no longer
  suppresses scanning.
- **Only subscription refresh is interval-gated:** «بازهٔ آپدیت ساب»
  in VPN settings controls how often subscription contents are
  fetched again (every entry, 1/3/6/12 hours, or daily; daily is
  still the default). Between refreshes, entry scans use each
  subscription's cached configs plus local/pasted sources and do not
  fetch subscription URLs or postpone the next refresh. When a
  refresh is due, subscriptions update first and the refreshed
  configs are scanned. Manual Scan All always refreshes and scans.

# ArminNg v1.5.5 (versionCode 69)

Multi-version delta updates + inline media player:

- **Skip versions without a full download:** every release manifest
  now carries exact SSDLT1 deltas from the last five versionCodes
  (this release: vc64–vc68) for both ABIs, each with GitHub and
  Drive URLs, size and SHA-256. The updater picks the delta that
  exactly matches the installed versionCode/base APK/signer and
  falls back to the full APK otherwise. The previous-version delta
  remains the primary entry for older updaters.
- **Inline voice/video playback:** downloaded audio and video posts
  play inside the Telegram tab with platform players (no new media
  dependency), play/pause and seek controls; files still save to
  Downloads as before.
- Release tooling now generates and round-trip-verifies all
  last-five deltas (`scripts/make_release_deltas.py`) and the
  process is documented in `docs/RELEASE_DELTAS.md`.

# ArminNg v1.5.4 (versionCode 68)

Notification opt-in, channel swipe, data saver, Telegram backup:

- **Notifications off by default:** new-post notifications are
  opt-in per channel (long-press a channel -> enable); enabled
  channels are listed in Telegram settings -> Notifications.
  Pinning no longer notifies; the old mute model and its data are
  removed, so nothing keeps notifying after the update.
- **Swipe between channels:** horizontal swipe in a channel moves
  to the previous/next visible channel (RTL-aware).
- **Data saver + cache breakdown:** caps auto-download at 100 KB,
  skips avatar refresh; downloaded size split into media /
  avatars / post cache.
- **Telegram data in app backup:** bookmarks, pins, hidden
  channels, notification opt-ins and Telegram settings ride the
  encrypted backup (format v3) and restore with it.

# ArminNg v1.5.3 (versionCode 67)

Back to the two original feed collections:

- **Extra collections removed:** the Twitter, messenger and
  telegram-proxy feed collections added in 1.5.2 are gone; the
  Telegram tab again carries only «اخبار و تحلیل» (news) and
  «فیلترشکن» (configs). If a removed collection was selected, the
  app falls back to the news collection and cleans up that
  collection's cache, pins, hidden/muted channels and bookmarks;
  the two kept collections and imported profiles are untouched.
- Everything else from 1.5.2 stays: optional offline translation,
  clear downloaded content, add-to-app-as-config, sectioned
  Telegram settings, widget RTL/LTR fix, AMOLED black and
  per-channel notification mute.

# ArminNg v1.5.2 (versionCode 66)

Offline translation, all feed collections, add-as-config:

- **Offline translation (optional, off by default):** enable it in
  Telegram settings and the Persian/English language packs download
  once (~30 MB each); after that, long-press → «Translate» renders
  the translation under the original post, fully on-device with
  zero network (ML Kit). Packs can be deleted from the same sheet.
- **All thefeed collections:** the profile picker now carries all
  five upstream default profiles — «اخبار و تحلیل», «فیلترشکن»,
  «توییتر», «پیامرسان | messenger» and «پروکسی تلگرام | telegram
  proxy» — read-only feed access over DNS like the first two.
- **Add to app as config:** long-pressing a post that contains
  config links (vless/vmess/trojan/ss/hysteria2/tuic/…) offers
  «Add to app as config», importing them straight into the single
  «Pasted» section with an added/duplicate count toast.
- **Clear downloaded content:** Telegram settings show the size of
  downloaded media + avatars + post cache and can clear them with
  confirmation; bookmarks, pins, hidden channels and settings stay.
- **AMOLED black** theme option for the Telegram tab only, and
  **per-channel notification mute** (long-press a channel; pinned
  new-post notifications respect the mute).
- **Widget direction fixed:** FA headlines right-aligned RTL, EN
  left-aligned LTR, header follows the app language.
- **Telegram settings reorganized** into collapsible sections:
  display & appearance, downloads & storage, translation,
  notifications, widget — nothing removed.

# ArminNg v1.5.1 (versionCode 65)

Media download fix + link menu + widget settings:

- **Media download actually works in the news profile:** the feed
  server only puts media ≤100 KB on the DNS relay; everything larger
  (97% of sampled news media) lives on the GitHub relay, which the
  app never implemented — tapping those files did nothing. The
  daemon now implements the GitHub relay (repo discovered over DNS,
  HMAC'd path segments, AES-GCM blob, CRC32-verified, adapted from
  upstream thefeed), falls back to DNS when available, and the size
  cap rises to 32 MB. Album posts parse all their media markers
  instead of leaking raw markers into the caption, and media that
  genuinely cannot download explains itself on tap instead of a
  silent no-op.
- **Timeline tap opens the post in its channel:** tapping a post in
  the All timeline (anywhere except its media/links) opens that
  channel scrolled to the exact post, highlighted; Back returns to
  the timeline at the same scroll position.
- **Auto-download photos setting** (Telegram display settings,
  **off by default**): when on, photos up to a chosen size cap
  (100 KB–2 MB) download automatically in channel/timeline.
- **Link tap menu:** tapping a link in a post opens a compact menu
  with «Open in browser» and «Copy link», like Telegram.
- **Widget fixed + real settings:** headline text is ellipsized to
  the widget width (it overflowed/clipped), the widget reads the
  selected profile's cache (not the newest cache of any profile),
  hidden channels are excluded, media-only posts show a label, and
  periodic update is enabled. New settings in the Telegram display
  sheet: channels shown (all / pinned / one channel), headline
  count, theme (follow app / light / dark), background opacity,
  auto-refresh interval, tap target (Telegram tab / All timeline /
  channel), plus a manual refresh button in the widget header and
  in settings.

Delta update from v1.5.0 (versionCode 64) is included below; Drive
fallback, Ed25519 manifest verification, SHA-256 and signer pinning
are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.5.1-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.5.1-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v64-to-v65.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v64-to-v65.ssdelta` — پچ دلتا
