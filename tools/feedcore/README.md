# feedcore — Telegram public-channel feed over DNS

`libfeedcore.so` is a small Go daemon (JSON-lines over stdin/stdout) that
reads **public Telegram channel posts over plain DNS**, for use during
internet shutdowns when only DNS gets through. It powers ArminNg's
Telegram tab. No Telegram login, no messenger, no X — public posts only.

## Provenance

Vendored subset of [thefeed](https://github.com/sartoopjj/thefeed)
(MIT License, Copyright (c) 2026 Sarto — see `LICENSE-thefeed`),
pinned at commit **97372e4**. Copied files:

- `client/` ← upstream `internal/client/`: `fetcher.go`, `resolver.go`,
  `scanner.go`, `media.go`, `profile_pics.go` (directory fetch;
  re-implemented in the same wire layout, 1.5.0)
- `protocol/` ← upstream `internal/protocol/`: `protocol.go`,
  `crypto.go`, `dns.go`, `extrablock.go`, `media.go`,
  `media_header.go`, `metadata_ext.go`, `relay.go`,
  `profile_pics.go` (directory encode/decode + entry verify;
  re-implemented in the same wire layout, 1.5.0)
- `cmd/feedcore/profiles.go` ← all five default profiles
  («اخبار و تحلیل», «فیلترشکن», «توییتر», «پیامرسان | messenger»,
  «پروکسی تلگرام | telegram proxy») and the shared resolver preset
  from upstream `internal/web/defaultconfigs.go` (1.5.2; the last
  three were added at the user's request — read-only feed access,
  no X/messenger client code is vendored).

Everything else upstream (web UI, messenger, MTProto-over-DNS login,
server, X fetching) is not vendored.

### Deviations from copied code

1. Import path `github.com/sartoopjj/thefeed/internal/protocol` →
   `arminng/feedcore/protocol` in `client/*.go` (module rename only).
2. `protocol/dns.go`: added the `ChatChannel` constant (0xFFF6, copied
   from upstream `chatwire.go`, which is not vendored) so
   `ChannelEligibleForSharedCache` compiles unchanged.
3. `cmd/feedcore/` is new ArminNg code (daemon + profile extraction
   wrapper); the profile/resolver literals inside `profiles.go` are
   verbatim upstream.
4. `client/transport.go` is new ArminNg code (1.5.0): fallback
   transports so the feed works with the VPN off on networks that
   block direct UDP/53 to the resolver bank. Same encoded queries,
   three send/receive paths in priority order — direct UDP to the
   bank, UDP to the system recursive resolvers (`sys:` pseudo-
   addresses, passed in via init `systemDns`), then DNS-over-HTTPS
   wireformat POST (`doh:` pseudo-addresses, default
   dns.google + cloudflare-dns.com with bootstrap IPs so hostname
   resolution is never required). The checker probes fallbacks
   first, the active pool is the best healthy tier, and sustained
   failure promotes fallbacks + triggers a re-scan mid-session.
   `fetcher.go`/`resolver.go` carry the minimal hooks (exchange
   dispatch, success/failure noting, fallback-first probing).
5. Profile pictures (1.5.0): directory on `ProfilePicsChannel`
   (0xFFF7), per-entry avatar bytes over the regular media path
   (`mediaChannel`/`blocks`/`crc32`/`size` from the `profilePics`
   method, fetched with the `media` method).

When bumping the pinned commit, re-copy the files above and
re-apply deviations 1–2 (4–5 are ArminNg additions).

## Daemon protocol

One JSON object per line. Request: `{"id":<int>,"method":...,"params":{...}}`
Response: `{"id":<int>,"result":{...}}` or `{"id":<int>,"error":"..."}`.
Log lines have no id: `{"log":"..."}`.

| Method | Params | Result |
|---|---|---|
| `hello` | — | `{version, profiles:[{nickname,domain,key,serverKey,extraDomains}], resolvers:[...]}` |
| `init` | `{domain,key,serverKey,extraDomains,resolvers,seedResolvers,systemDns,dohEndpoints,qps,timeoutSec,scatter}` | `{ok:true}` — starts resolver health scan (fallbacks probed first); re-init replaces the fetcher |
| `metadata` | — | `{nextFetch, channels:[{index,name,displayName,blocks,lastMsgId,contentHash}], titlesCount, transport}` — Telegram channels only; `index` is the original channel number; `transport` is `direct`/`system`/`doh` |
| `channel` | `{index,blocks,contentHash}` | `{messages:[{id,timestamp,text}]}` |
| `media` | `{channel,blocks,crc32,size,path}` | `{bytes,path}` — media/avatar bytes written to `path` (20 MB cap) |
| `profilePics` | — | `{entries:[{username,mediaChannel,blocks,size,crc32,mime}], total}` — DNS-reachable avatar entries, cached 30 min |
| `stats` | — | `{responses,errors,resolvers:[{addr,score,success,failure,avgMs}],transport}` |
| `shutdown` | — | `{ok:true}`, then exit 0 (stdin EOF also exits) |

Defaults when zero: qps 20, timeout 8s, scatter 3 (upstream's own
defaults are 30 / 10s / 6). `metadata` waits for the first healthy
resolver; `channel` waits for the initial resolver scan (soft-capped
at 15s once one resolver is healthy) so the active pool is usually
the full healthy set, not a single resolver. Channel `index` values
are the 1-based wire channel numbers (channel 0 is metadata itself);
pass them back to `channel` unchanged.

## Build

```bash
tools/build_feedcore.sh   # → app/src/main/jniLibs/<abi>/libfeedcore.so
```

Binaries are gitignored, mirroring `libmihomo.so`. Dependencies:
`github.com/miekg/dns`, `golang.org/x/crypto` (hkdf only).
