# ArminNg v1.5.0 (versionCode 64)

Telegram feed without VPN + profile pictures + post polish + Configs fixes:

- **Feed works with the VPN off:** the DNS feed now has three
  transports, auto-selected by health — direct UDP to the resolver
  bank, then the network's own recursive DNS (system resolvers),
  then DNS-over-HTTPS (dns.google / cloudflare-dns.com). On networks
  that block direct UDP/53 to arbitrary resolvers, the feed falls
  back automatically, including mid-session when the VPN is toggled
  off. The status line shows which transport is carrying the feed.
- **Channel profile pictures:** real avatars are fetched over DNS
  (thefeed profile-pics directory + media path), cached on disk and
  shown in the channel list, channel header and timeline, with the
  initial-letter disc as fallback.
- **Clean post menu + text selection:** long-press opens only our
  anchored, animated context menu (haptic, icon rows, never clipped
  by screen edges). «Select text» switches that post into selection
  mode with handles and the system copy toolbar; tap outside or
  back exits. No more double menu.
- **Rich formatting:** markdown links, bare URLs, @mentions (open
  t.me), #hashtags, bold/italic/strike/inline code/code blocks
  render properly; links are tappable; search highlighting composes
  with formatting.
- **Pasted configs in one section:** every manual paste now lands in
  the single «پیست‌شده‌ها / Pasted» section instead of opening a new
  sub-like section each time; existing paste sections are merged
  automatically without losing configs, and each pasted config can
  be deleted individually.
- **Scan All ping accuracy:** Scan All now probes with the same
  >=6s timeout floor and the same batch concurrency as per-sub ping
  (it previously used the raw 3s default timeout in batches of up to
  100), so measured delays match the per-sub path.
- **Sub auto-update is daily by default:** subscriptions no longer
  update+scan on every app entry; the default interval is now daily
  and it is configurable in VPN settings (every entry / 1h / 3h /
  6h / 12h / daily). Manual Scan All always works and resets the
  clock.
- **Telegram-style global search:** searching in the Telegram tab
  now matches channel names/@usernames and message text across all
  visible channels' cached posts and bookmarks, grouped into
  Channels and Messages with highlighted snippets; tapping a
  message opens its channel scrolled to that post.
- **Batch 3:** downloaded-media gallery per channel, home-screen
  headlines widget (latest cached posts, tap opens Telegram tab),
  and post text-size + bubble-style settings.

Delta update from v1.4.8 (versionCode 63) is included below; Drive
fallback, Ed25519 manifest verification, SHA-256 and signer pinning
are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.5.0-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.5.0-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v63-to-v64.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v63-to-v64.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`

---

# ArminNg v1.4.8 (versionCode 63)

Subscription auto-update on every entry + Telegram batch 2:

- **Subs update on every app entry:** cold start and every
  process-alive return to the app immediately refresh subscription
  contents and scan, so newly added configs are picked up at once.
  The only suppression is a scan already running or an
  entry-triggered scan started within the last 60 seconds (duplicate
  lifecycle callbacks / trivial rapid re-entries); rotation never
  retriggers. Existing results stay visible, and the empty/timeout
  fetch retry + cached-config fallback from 1.4.7 remain.
- **Telegram «All» timeline:** latest cached/prefetched posts across
  visible channels merged newest-first, with the source channel
  labelled on every post; tapping the label opens that channel.
- **Bookmarked posts:** long-press a post to bookmark/unbookmark it;
  bookmarks persist per feed profile in the «Saved» view with the
  full post text kept.
- **New-post notifications:** when a feed refresh/warm-up already
  fetched fresh metadata and a pinned channel has newer posts than
  seen/notified, one summary notification is posted (respecting the
  notification permission, suppressed while the Telegram tab is
  open, tap opens the Telegram tab). No periodic background polling.
- **Telegram refresh regression fixed:** channel titles are now
  cached in the daemon and capped at 8s, so they can never block a
  metadata refresh again (in 1.4.7 an uncapped titles fetch on every
  refresh could push metadata past its timeout on slow DNS and leave
  stale posts on screen). Opening a channel refreshes stale metadata
  first, and refresh failures over cached posts show a visible banner.
- **Telegram-style post menu:** long-press opens a compact anchored
  context menu at the post instead of a full-screen dialog.
- **Reply jump:** tapping a reply/quote block scrolls to the original
  message and highlights it; a toast appears if it is not loaded.
- Channel profile pictures are still skipped: the vendored thefeed
  client has no profile-pic index decoder and the wire format is not
  specified locally, so implementing it would be guessing.

Delta update from v1.4.7 (versionCode 62) is included below; Drive
fallback, Ed25519 manifest verification, SHA-256 and signer pinning
are unchanged.

## انتشار و میرور درایو
- فایل‌های مانیفست/APK/دلتا در گوگل درایو هر ریلیز «درجا» (replace in place) جایگزین می‌شوند تا آیدی فایل‌ها ثابت بماند؛ اپ همین آیدی‌های ثابت را به‌صورت داخلی دارد و مانیفست امضاشده هم `driveUrl` هر APK/دلتا را دارد.
- ترتیب انتشار: اول جایگزینی APKها و دلتاها در درایو، بعد مانیفست درایو، بعد ریلیز گیت‌هاب — تا پنجره میرور قدیمی پیش نیاید (اپ در هر حال SHA-256 را چک می‌کند و اگر میرور قدیمی باشد به گیت‌هاب برمی‌گردد).

## فایل‌های انتشار
- `ArminNg-1.4.8-arm64-v8a-release.apk` — گوشی‌های اندروید ۶۴ بیتی
- `ArminNg-1.4.8-armeabi-v7a-release.apk` — گوشی‌های اندروید ۳۲ بیتی
- `ArminNg-arm64-v8a-v62-to-v63.ssdelta` — پچ دلتا
- `ArminNg-armeabi-v7a-v62-to-v63.ssdelta` — پچ دلتا
- `version-release.json` — مانیفست آپدیت امضاشده با Ed25519 (شامل driveUrlها)
- `SHA256SUMS.txt` — هش‌های SHA-256 فایل‌ها

## راستی‌آزمایی امضا و کلید عمومی
- **Release Signer SHA-256:** `7a9cd99c9be36e9267ec879eb296e469110f68b695eea3ef623d1eae6ae64317`
- **Manifest Ed25519 Public Key (hex):** `cfd1e0fabf7d945c87b64565f244a6280e5afb3cbb1f64a8103e1e143caee4b1`
