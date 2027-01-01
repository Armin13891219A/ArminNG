// feedcore is ArminNg's Telegram-feed daemon: JSON-lines over stdin/stdout
// wrapping the vendored thefeed feed-reader subset (see ../../README.md).
// It only reads public Telegram channel posts over DNS — no login, no
// messenger, no X. Shipped as libfeedcore.so in jniLibs and exec'd by the
// app, mirroring how libmihomo.so is used.
package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"hash/crc32"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"arminng/feedcore/client"
	"arminng/feedcore/protocol"
)

type request struct {
	ID     int             `json:"id"`
	Method string          `json:"method"`
	Params json.RawMessage `json:"params"`
}

var (
	outMu sync.Mutex
	out   = bufio.NewWriter(os.Stdout)
)

func emit(v any) {
	b, err := json.Marshal(v)
	if err != nil {
		return
	}
	outMu.Lock()
	out.Write(b)
	out.WriteByte('\n')
	out.Flush()
	outMu.Unlock()
}

func logLine(msg string) {
	emit(map[string]string{"log": msg})
}

type daemon struct {
	fetcher  *client.Fetcher
	checker  *client.ResolverChecker
	cancel   context.CancelFunc
	ctx      context.Context
	scanDone atomic.Bool
	// Cached channel titles: fetched at most once per daemon/profile
	// (titles change rarely) so metadata refresh never waits on them.
	titlesCache   map[string]string
	titlesFetched time.Time
	// Cached profile-pic directory, same policy as titles.
	picsCache   []client.ProfilePicEntry
	picsFetched time.Time
	// Profile domain + passphrase, for the GitHub media relay
	// (HMAC path segments + blob decryption key). Never logged.
	domain string
	key    string
	// Cached relay discovery (GitHub repo), 1h TTL like upstream.
	relayRepo    string
	relayFetched time.Time
}

func (d *daemon) stopFetcher() {
	if d.cancel != nil {
		d.cancel()
		d.cancel = nil
	}
	d.fetcher = nil
	d.checker = nil
	d.ctx = nil
}

type initParams struct {
	Domain        string   `json:"domain"`
	Key           string   `json:"key"`
	ServerKey     string   `json:"serverKey"`
	ExtraDomains  []string `json:"extraDomains"`
	Resolvers     []string `json:"resolvers"`
	SeedResolvers []string `json:"seedResolvers"`
	// SystemDns: the network's recursive resolvers (from Android
	// ConnectivityManager), the second transport when direct UDP/53
	// to the bank is blocked. DohEndpoints overrides the default
	// DoH list; nil keeps defaults, [""] disables DoH.
	SystemDns    []string `json:"systemDns"`
	DohEndpoints []string `json:"dohEndpoints"`
	QPS          float64  `json:"qps"`
	TimeoutSec   int      `json:"timeoutSec"`
	Scatter      int      `json:"scatter"`
}

func (d *daemon) init(p initParams) error {
	if p.Domain == "" || p.Key == "" {
		return fmt.Errorf("init: domain and key are required")
	}
	resolvers := p.Resolvers
	if len(resolvers) == 0 {
		resolvers = defaultResolvers()
	}
	f, err := client.NewFetcher(p.Domain, p.Key, resolvers)
	if err != nil {
		return err
	}
	if len(p.ExtraDomains) > 0 {
		f.SetDomains(p.ExtraDomains)
	}
	if p.ServerKey != "" {
		if err := f.SetServerPublicKey(p.ServerKey); err != nil {
			return fmt.Errorf("init: serverKey: %w", err)
		}
	}
	qps := p.QPS
	if qps <= 0 {
		qps = 20
	}
	f.SetRateLimit(qps)
	timeout := p.TimeoutSec
	if timeout <= 0 {
		timeout = 8
	}
	f.SetTimeout(time.Duration(timeout) * time.Second)
	scatter := p.Scatter
	if scatter <= 0 {
		scatter = 3
	}
	f.SetScatter(scatter)
	f.SetLogFunc(logLine)
	// Fallback transports: system recursive DNS, then DoH. Registered
	// before the checker starts so they are probed first (see
	// client/transport.go).
	f.SetFallbackEndpoints(p.SystemDns, p.DohEndpoints)

	d.stopFetcher()
	d.domain = strings.TrimSuffix(p.Domain, ".")
	d.key = p.Key
	d.relayRepo = ""
	d.relayFetched = time.Time{}
	d.titlesCache = nil
	d.titlesFetched = time.Time{}
	d.picsCache = nil
	d.picsFetched = time.Time{}
	ctx, cancel := context.WithCancel(context.Background())
	d.ctx, d.cancel, d.fetcher = ctx, cancel, f
	f.Start(ctx)
	// Seed the active pool with resolvers that were healthy last run so
	// the first metadata fetch does not wait for the full bank scan.
	// The checker still runs in the background and replaces the pool
	// with freshly probed healthy resolvers when its pass completes.
	if len(p.SeedResolvers) > 0 {
		known := make(map[string]bool, len(resolvers))
		for _, r := range resolvers {
			known[r] = true
		}
		var seeds []string
		for _, r := range p.SeedResolvers {
			if known[r] {
				seeds = append(seeds, r)
			}
		}
		if len(seeds) > 0 {
			f.SetActiveResolvers(seeds)
		}
	}
	// The fetcher starts with no active resolvers; the checker health-probes
	// the bank and fills the active pool (upstream does the same). The first
	// healthy resolver activates immediately so metadata need not wait for
	// the whole pass.
	checker := client.NewResolverChecker(f, time.Duration(timeout)*time.Second)
	checker.SetLogFunc(logLine)
	checker.SetAutoScan(true)
	d.checker = checker
	d.scanDone.Store(false)
	checker.SetOnScanDone(func(healthy []string) { d.scanDone.Store(true) })
	checker.SetOnFirstHealthy(func(healthy []string) {
		// Activate immediately when nothing is active yet, and
		// upgrade a lower-tier pool (system/DoH, activated by the
		// fallback pre-probe) as soon as a better tier proves
		// healthy. Never downgrade a working direct pool.
		rank := func(addrs []string) int {
			best := 3
			for _, addr := range addrs {
				switch client.TransportOf(addr) {
				case client.TransportDirect:
					return 0
				case client.TransportSystem:
					if best > 1 {
						best = 1
					}
				case client.TransportDoH:
					if best > 2 {
						best = 2
					}
				}
			}
			return best
		}
		if rank(healthy) < rank(f.Resolvers()) {
			f.SetActiveResolvers(healthy)
		}
	})
	// Mid-session degradation (e.g. VPN toggled off, direct UDP dies):
	// fallbacks are already promoted into the pool by the fetcher;
	// re-scan so pool composition catches up with the new network.
	f.SetOnDegraded(func() {
		logLine("transport degraded: re-scanning resolvers and fallbacks")
		checker.CheckNow(ctx)
	})
	checker.StartAndNotify(ctx, nil)
	return nil
}

// waitActive blocks until the resolver checker has found at least one
// healthy resolver (or the deadline passes), so a metadata/channel call
// right after init does not fail with "no active resolvers".
func (d *daemon) waitActive(deadline time.Duration, minResolvers int, softWait time.Duration) error {
	start := time.Now()
	end := start.Add(deadline)
	for len(d.fetcher.Resolvers()) < minResolvers && !d.scanDone.Load() {
		// Soft cap: with at least one healthy resolver and softWait elapsed,
		// proceed rather than holding the first channel fetch hostage to the
		// full bank scan.
		if softWait > 0 && len(d.fetcher.Resolvers()) >= 1 && time.Since(start) > softWait {
			return nil
		}
		if time.Now().After(end) {
			return fmt.Errorf("no healthy resolvers found yet (scan still running or all resolvers unreachable)")
		}
		select {
		case <-d.ctx.Done():
			return fmt.Errorf("daemon shutting down")
		case <-time.After(250 * time.Millisecond):
		}
	}
	return nil
}

func defaultResolvers() []string {
	var rs []string
	for _, line := range strings.Split(defaultProfileResolvers, "\n") {
		line = strings.TrimSpace(line)
		if line != "" {
			rs = append(rs, line)
		}
	}
	return rs
}

func (d *daemon) handle(req request) (any, error) {
	switch req.Method {
	case "hello":
		profiles := make([]profile, len(defaultProfiles))
		for i, p := range defaultProfiles {
			if p.ExtraDomains == nil {
				p.ExtraDomains = []string{}
			}
			profiles[i] = p
		}
		return map[string]any{
			"version":   "1",
			"profiles":  profiles,
			"resolvers": defaultResolvers(),
		}, nil

	case "init":
		var p initParams
		if err := json.Unmarshal(req.Params, &p); err != nil {
			return nil, fmt.Errorf("init: bad params: %w", err)
		}
		if err := d.init(p); err != nil {
			return nil, err
		}
		return map[string]any{"ok": true}, nil

	case "metadata":
		if d.fetcher == nil {
			return nil, fmt.Errorf("metadata: not initialized")
		}
		if err := d.waitActive(120*time.Second, 1, 0); err != nil {
			return nil, err
		}
		meta, err := d.fetcher.FetchMetadata(d.ctx)
		if err != nil {
			return nil, err
		}
		// Real channel titles from TitlesChannel (0xFFF9). Optional and
		// strictly non-blocking for refresh: cached after the first
		// success, and a fetch is capped at 8s. In 1.4.7 this ran
		// uncapped (FetchTitles allows itself a minute) on EVERY
		// metadata refresh; on slow DNS that pushed the app's metadata
		// request past its timeout, refresh failed, and the tab kept
		// showing stale cached posts. Titles must never do that again:
		// any failure just falls back to @usernames.
		titles := d.titlesCache
		if len(titles) == 0 || time.Since(d.titlesFetched) > 30*time.Minute {
			titlesCtx, cancelTitles := context.WithTimeout(d.ctx, 8*time.Second)
			fetched, _ := d.fetcher.FetchTitles(titlesCtx)
			cancelTitles()
			if len(fetched) > 0 {
				d.titlesCache = fetched
				d.titlesFetched = time.Now()
				titles = fetched
			} else if titles == nil {
				titles = map[string]string{}
			}
		}
		type channel struct {
			Index       int    `json:"index"`
			Name        string `json:"name"`
			DisplayName string `json:"displayName"`
			Blocks      int    `json:"blocks"`
			LastMsgID   uint32 `json:"lastMsgId"`
			ContentHash uint32 `json:"contentHash"`
		}
		channels := []channel{}
		for i, ch := range meta.Channels {
			if ch.ChatType != protocol.ChatTypeChannel {
				continue // public Telegram channels only
			}
			displayName := ch.DisplayName
			if displayName == "" {
				displayName = titles[ch.Name]
			}
			if displayName == "" {
				displayName = titles[strings.TrimPrefix(ch.Name, "@")]
			}
			if displayName == "" {
				displayName = titles["@"+strings.TrimPrefix(ch.Name, "@")]
			}
			channels = append(channels, channel{
				// Wire channel numbers are 1-based: channel 0 is metadata
				// itself, metadata.Channels[i] is fetched as channel i+1.
				Index:       i + 1,
				Name:        ch.Name,
				DisplayName: displayName,
				Blocks:      int(ch.Blocks),
				LastMsgID:   ch.LastMsgID,
				ContentHash: ch.ContentHash,
			})
		}
		return map[string]any{
			"nextFetch":   meta.NextFetch,
			"channels":    channels,
			"titlesCount": len(titles),
			"transport":   d.fetcher.CurrentTransport(),
		}, nil

	case "profilePics":
		if d.fetcher == nil {
			return nil, fmt.Errorf("profilePics: not initialized")
		}
		if err := d.waitActive(120*time.Second, 1, 0); err != nil {
			return nil, err
		}
		// Directory is cached like titles: avatars change rarely and
		// this must never block the tab. Only entries reachable over
		// DNS are returned; avatar bytes come via the media method
		// (channel=mediaChannel, blocks, crc32, size, path).
		entries := d.picsCache
		if entries == nil || time.Since(d.picsFetched) > 30*time.Minute {
			picsCtx, cancelPics := context.WithTimeout(d.ctx, 45*time.Second)
			dir, err := d.fetcher.FetchProfilePicDirectory(picsCtx)
			cancelPics()
			if err != nil {
				if entries == nil {
					return nil, err
				}
			} else {
				entries = dir.Entries
				d.picsCache = entries
				d.picsFetched = time.Now()
			}
		}
		type picEntry struct {
			Username     string `json:"username"`
			MediaChannel int    `json:"mediaChannel"`
			Blocks       int    `json:"blocks"`
			Size         uint32 `json:"size"`
			CRC32        uint32 `json:"crc32"`
			Mime         string `json:"mime"`
		}
		out := []picEntry{}
		for _, e := range entries {
			if e.DNSChannel == 0 || e.DNSBlocks == 0 || e.Size == 0 {
				continue
			}
			out = append(out, picEntry{
				Username:     e.Username,
				MediaChannel: int(e.DNSChannel),
				Blocks:       int(e.DNSBlocks),
				Size:         e.Size,
				CRC32:        e.CRC,
				Mime:         e.MimeString(),
			})
		}
		return map[string]any{"entries": out, "total": len(entries)}, nil

	case "channel":
		if d.fetcher == nil {
			return nil, fmt.Errorf("channel: not initialized")
		}
		var p struct {
			Index       int    `json:"index"`
			Blocks      int    `json:"blocks"`
			ContentHash uint32 `json:"contentHash"`
		}
		if err := json.Unmarshal(req.Params, &p); err != nil {
			return nil, fmt.Errorf("channel: bad params: %w", err)
		}
		if err := d.waitActive(240*time.Second, 8, 15*time.Second); err != nil {
			return nil, err
		}
		var msgs []protocol.Message
		var err error
		if p.ContentHash != 0 {
			msgs, err = d.fetcher.FetchChannelVerified(d.ctx, p.Index, p.Blocks, p.ContentHash)
		} else {
			msgs, err = d.fetcher.FetchChannel(d.ctx, p.Index, p.Blocks)
		}
		if err != nil {
			return nil, err
		}
		type message struct {
			ID        uint32 `json:"id"`
			Timestamp uint32 `json:"timestamp"`
			Text      string `json:"text"`
		}
		out := make([]message, 0, len(msgs))
		for _, m := range msgs {
			out = append(out, message{ID: m.ID, Timestamp: m.Timestamp, Text: m.Text})
		}
		return map[string]any{"messages": out}, nil

	case "media":
		if d.fetcher == nil {
			return nil, fmt.Errorf("media: not initialized")
		}
		var p struct {
			Channel     int    `json:"channel"`
			Blocks      int    `json:"blocks"`
			CRC32       uint32 `json:"crc32"`
			Size        int64  `json:"size"`
			RelayDNS    bool   `json:"relayDns"`
			RelayGitHub bool   `json:"relayGitHub"`
			Path        string `json:"path"`
		}
		if err := json.Unmarshal(req.Params, &p); err != nil {
			return nil, fmt.Errorf("media: bad params: %w", err)
		}
		// GitHub relay carries up to ~30MB; DNS relay only <=100KB
		// (server-side cap). 32MB ceiling for both.
		if p.Size > 32*1024*1024 {
			return nil, fmt.Errorf("media: file too large (%d bytes, cap 32MB)", p.Size)
		}
		if p.Path == "" {
			return nil, fmt.Errorf("media: path is required")
		}
		dnsOK := p.Blocks > 0 && p.Channel > 0
		if !dnsOK && !p.RelayGitHub {
			return nil, fmt.Errorf("media: no relay available for this file")
		}
		progress := func(done, total int) {
			emit(map[string]any{"progress": map[string]int{"done": done, "total": total}})
		}
		var data []byte
		var relayErr error
		// GitHub relay first when flagged: it is the only path for
		// >100KB media and far faster than DNS blocks for the rest.
		if p.RelayGitHub && p.Size > 0 && p.CRC32 != 0 {
			data, relayErr = d.fetchGitHubRelay(p.Size, p.CRC32, progress)
			if relayErr != nil {
				logLine("media: github relay failed, falling back: " + relayErr.Error())
			}
		}
		if data == nil && dnsOK {
			if err := d.waitActive(240*time.Second, 8, 15*time.Second); err != nil {
				return nil, err
			}
			var err error
			data, err = d.fetcher.FetchMedia(d.ctx, uint16(p.Channel), uint16(p.Blocks), p.CRC32, progress)
			if err != nil {
				if relayErr != nil {
					return nil, fmt.Errorf("media: github relay: %v; dns relay: %w", relayErr, err)
				}
				return nil, err
			}
		}
		if data == nil {
			if relayErr != nil {
				return nil, fmt.Errorf("media: github relay: %w", relayErr)
			}
			return nil, fmt.Errorf("media: no relay available for this file")
		}
		if int64(len(data)) > 32*1024*1024 {
			return nil, fmt.Errorf("media: downloaded file too large (%d bytes)", len(data))
		}
		tmp := p.Path + ".tmp"
		if err := os.WriteFile(tmp, data, 0o600); err != nil {
			return nil, err
		}
		if err := os.Rename(tmp, p.Path); err != nil {
			return nil, err
		}
		return map[string]any{"bytes": len(data), "path": p.Path}, nil

	case "stats":
		if d.fetcher == nil {
			return nil, fmt.Errorf("stats: not initialized")
		}
		responses, errs := d.fetcher.QueryTotals()
		return map[string]any{
			"responses": responses,
			"errors":    errs,
			"resolvers": d.fetcher.ResolverScoreboard(),
			"transport": d.fetcher.CurrentTransport(),
		}, nil

	case "shutdown":
		return map[string]any{"ok": true}, nil
	}
	return nil, fmt.Errorf("unknown method %q", req.Method)
}


// fetchGitHubRelay downloads one media blob from the profile's GitHub
// relay repo. Adapted from upstream thefeed internal/web/relay_info.go
// (MIT, sartoopjj/thefeed @97372e4): repo discovered over DNS
// (RelayInfoChannel), path segments HMAC'd with the passphrase, blob
// is AES-256-GCM(nonce||ct||tag), verified by size + CRC32.
func (d *daemon) fetchGitHubRelay(size int64, crc uint32, progress func(done, total int)) ([]byte, error) {
	if d.domain == "" || d.key == "" {
		return nil, fmt.Errorf("relay: profile domain/key unknown")
	}
	repo := d.relayRepo
	if repo == "" || time.Since(d.relayFetched) > time.Hour {
		if err := d.waitActive(120*time.Second, 1, 10*time.Second); err != nil {
			return nil, err
		}
		ctx, cancel := context.WithTimeout(d.ctx, 60*time.Second)
		info, err := d.fetcher.FetchRelayInfo(ctx)
		cancel()
		if err != nil {
			return nil, fmt.Errorf("relay info: %w", err)
		}
		repo = info.GitHubRepo
		d.relayRepo = repo
		d.relayFetched = time.Now()
	}
	if repo == "" {
		return nil, fmt.Errorf("relay: server has no GitHub relay")
	}
	relayKey, err := protocol.DeriveRelayKey(d.key)
	if err != nil {
		return nil, err
	}
	url := fmt.Sprintf("https://api.github.com/repos/%s/contents/%s/%s",
		repo,
		protocol.RelayDomainSegment(d.domain, d.key),
		protocol.RelayObjectName(size, crc, d.key))
	const aeadOverhead = protocol.NonceSize + 16
	enc, err := fetchGitHubRaw(url, size+int64(aeadOverhead), func(read int64) {
		// Report percent-scale progress (done/total bytes of plaintext).
		done := read * size / (size + int64(aeadOverhead))
		if done > size {
			done = size
		}
		progress(int(done), int(size))
	})
	if err != nil {
		d.relayRepo = ""
		d.relayFetched = time.Time{}
		return nil, err
	}
	body, err := protocol.DecryptRelayBlob(relayKey, enc)
	if err != nil {
		return nil, fmt.Errorf("relay decrypt: %w", err)
	}
	if int64(len(body)) != size || crc32.ChecksumIEEE(body) != crc {
		return nil, fmt.Errorf("relay: hash/size mismatch")
	}
	progress(int(size), int(size))
	return body, nil
}

var relayHTTPClient = &http.Client{
	Timeout: 180 * time.Second,
	Transport: &http.Transport{
		DialContext: (&net.Dialer{
			Timeout:   8 * time.Second,
			KeepAlive: 30 * time.Second,
		}).DialContext,
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          4,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   8 * time.Second,
		ResponseHeaderTimeout: 15 * time.Second,
	},
}

func fetchGitHubRaw(url string, expectedSize int64, onProgress func(read int64)) ([]byte, error) {
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "git-client/1.0")
	req.Header.Set("Accept", "application/vnd.github.raw")
	resp, err := relayHTTPClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode/100 != 2 {
		errBody, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
		if resp.StatusCode == http.StatusForbidden &&
			resp.Header.Get("X-RateLimit-Remaining") == "0" {
			return nil, fmt.Errorf("github rate limit, try again later")
		}
		return nil, fmt.Errorf("github relay: %s — %s",
			resp.Status, strings.TrimSpace(string(errBody)))
	}
	var src io.Reader = resp.Body
	if onProgress != nil {
		src = &progressReader{r: resp.Body, cb: onProgress}
	}
	target := resp.ContentLength
	if target <= 0 {
		target = expectedSize
	}
	if target > 0 && target <= expectedSize+1 {
		body := make([]byte, target)
		if _, err := io.ReadFull(src, body); err != nil {
			return nil, err
		}
		return body, nil
	}
	body, err := io.ReadAll(io.LimitReader(src, expectedSize+1))
	if err != nil {
		return nil, err
	}
	if int64(len(body)) > expectedSize {
		return nil, fmt.Errorf("github relay: body exceeds expected size")
	}
	return body, nil
}

type progressReader struct {
	r    io.Reader
	read int64
	cb   func(read int64)
}

func (pr *progressReader) Read(p []byte) (int, error) {
	n, err := pr.r.Read(p)
	if n > 0 {
		pr.read += int64(n)
		if pr.cb != nil {
			pr.cb(pr.read)
		}
	}
	return n, err
}

func main() {
	d := &daemon{}
	scanner := bufio.NewScanner(os.Stdin)
	scanner.Buffer(make([]byte, 0, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		var req request
		if err := json.Unmarshal([]byte(line), &req); err != nil {
			emit(map[string]any{"id": 0, "error": "bad request: " + err.Error()})
			continue
		}
		result, err := d.handle(req)
		if err != nil {
			emit(map[string]any{"id": req.ID, "error": err.Error()})
		} else {
			emit(map[string]any{"id": req.ID, "result": result})
		}
		if req.Method == "shutdown" {
			d.stopFetcher()
			return
		}
	}
	d.stopFetcher()
}
