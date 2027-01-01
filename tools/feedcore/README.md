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
  `scanner.go`, `media.go`
- `protocol/` ← upstream `internal/protocol/`: `protocol.go`,
  `crypto.go`, `dns.go`, `extrablock.go`, `media.go`,
  `media_header.go`, `metadata_ext.go`, `relay.go`
- `cmd/feedcore/profiles.go` ← first two default profiles
  («اخبار و تحلیل», «فیلترشکن») and the shared resolver preset from
  upstream `internal/web/defaultconfigs.go`. The X / messenger /
  telegram-proxy default profiles are deliberately NOT included.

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

No other changes. When bumping the pinned commit, re-copy the files
above and re-apply deviations 1–2.

## Daemon protocol

One JSON object per line. Request: `{"id":<int>,"method":...,"params":{...}}`
Response: `{"id":<int>,"result":{...}}` or `{"id":<int>,"error":"..."}`.
Log lines have no id: `{"log":"..."}`.

| Method | Params | Result |
|---|---|---|
| `hello` | — | `{version, profiles:[{nickname,domain,key,serverKey,extraDomains}], resolvers:[...]}` |
| `init` | `{domain,key,serverKey,extraDomains,resolvers,qps,timeoutSec,scatter}` | `{ok:true}` — starts resolver health scan; re-init replaces the fetcher |
| `metadata` | — | `{nextFetch, channels:[{index,name,displayName,blocks,lastMsgId,contentHash}]}` — Telegram channels only; `index` is the original channel number |
| `channel` | `{index,blocks,contentHash}` | `{messages:[{id,timestamp,text}]}` |
| `stats` | — | `{responses,errors,resolvers:[{addr,score,success,failure,avgMs}]}` |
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
