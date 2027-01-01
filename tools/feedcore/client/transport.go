package client

// Fallback transports (ArminNg addition, not upstream thefeed).
//
// The feed's native transport is plain UDP/53 straight to a bank of
// public resolver IPs. On some networks (observed on Iranian ISPs with
// the VPN off) direct UDP/53 to arbitrary resolvers is blocked or
// hijacked, while DNS through the network's own recursive resolver —
// and ordinary HTTPS — still work. So the same encoded TXT queries can
// ride three transports, in priority order:
//
//	direct  UDP/53 to the resolver bank (upstream behaviour)
//	system  UDP/53 to the OS/network recursive resolvers (passed in by
//	        the app from ConnectivityManager); they resolve the NS
//	        delegation themselves, so the query reaches the feed server
//	doh     DNS-over-HTTPS wireformat POST (RFC 8484) to a public DoH
//	        endpoint, for when only HTTPS gets through
//
// Protocol and crypto are identical on every transport: only the
// query send/receive step differs. Fallback endpoints join the
// resolver pool under pseudo-addresses ("sys:<ip:port>",
// "doh:<https-url>") so health probing, scoring, scatter and retries
// all keep working unchanged; exchangeTransport dispatches on the
// prefix. The resolver checker probes fallback endpoints first (they
// are few and fast) and composeActivePool keeps DoH out of the active
// pool while any UDP transport is healthy. If the active pool starts
// failing mid-session (e.g. the user toggles the VPN off), sustained
// failures promote the fallback endpoints into the pool and trigger a
// re-scan via the onDegraded callback.

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/miekg/dns"
)

// Transport names surfaced to the app (status line) and logs.
const (
	TransportDirect = "direct"
	TransportSystem = "system"
	TransportDoH    = "doh"
)

const (
	systemPrefix = "sys:"
	dohPrefix    = "doh:"
)

// DefaultDoHEndpoints are tried (in order) when the app does not pass
// its own list. Both speak RFC 8484 wireformat.
var DefaultDoHEndpoints = []string{
	"https://dns.google/dns-query",
	"https://cloudflare-dns.com/dns-query",
}

// TransportOf classifies a pool address (bank IP, sys:…, doh:…).
func TransportOf(addr string) string {
	switch {
	case strings.HasPrefix(addr, systemPrefix):
		return TransportSystem
	case strings.HasPrefix(addr, dohPrefix):
		return TransportDoH
	default:
		return TransportDirect
	}
}

// IsFallbackAddr reports whether addr is a system/DoH pseudo-address.
func IsFallbackAddr(addr string) bool {
	return TransportOf(addr) != TransportDirect
}

// systemAddr builds the pseudo-address for one system DNS server.
// Accepts a bare IP (v4 or v6) or an ip:port pair.
func systemAddr(server string) string {
	server = strings.TrimSpace(server)
	if server == "" {
		return ""
	}
	if _, _, err := net.SplitHostPort(server); err == nil {
		return systemPrefix + server
	}
	// Bare IP (possibly IPv6 without brackets).
	return systemPrefix + net.JoinHostPort(server, "53")
}

// dohAddr builds the pseudo-address for one DoH endpoint URL.
func dohAddr(url string) string {
	url = strings.TrimSpace(url)
	if !strings.HasPrefix(url, "https://") {
		return ""
	}
	return dohPrefix + url
}

// composeActivePool picks the active pool from the healthy set by
// transport priority: direct bank first, then system DNS, then DoH.
// Only the best healthy tier is active — lower tiers stay as probed
// standbys and are promoted by the degradation detector if the
// active tier dies mid-session. Order within a tier is preserved.
func composeActivePool(healthy []string) []string {
	for _, tier := range []string{TransportDirect, TransportSystem, TransportDoH} {
		var pool []string
		for _, addr := range healthy {
			if TransportOf(addr) == tier {
				pool = append(pool, addr)
			}
		}
		if len(pool) > 0 {
			return pool
		}
	}
	return nil
}

// partitionFallbacks splits a resolver list into fallback
// (system/DoH) and bank (direct) endpoints, preserving order.
func partitionFallbacks(resolvers []string) (fallback, bank []string) {
	for _, r := range resolvers {
		if IsFallbackAddr(r) {
			fallback = append(fallback, r)
		} else {
			bank = append(bank, r)
		}
	}
	return fallback, bank
}

// SetFallbackEndpoints registers the system-DNS servers and DoH
// endpoints as extra pool addresses. Call once at init, before the
// resolver checker starts. Empty dohURLs uses DefaultDoHEndpoints;
// pass a single empty string to disable DoH entirely.
func (f *Fetcher) SetFallbackEndpoints(systemDNS, dohURLs []string) {
	if dohURLs == nil {
		dohURLs = DefaultDoHEndpoints
	}
	var endpoints []string
	seen := make(map[string]bool)
	add := func(addr string) {
		if addr != "" && !seen[addr] {
			seen[addr] = true
			endpoints = append(endpoints, addr)
		}
	}
	for _, s := range systemDNS {
		add(systemAddr(s))
	}
	for _, u := range dohURLs {
		add(dohAddr(u))
	}
	f.mu.Lock()
	f.fallbackEndpoints = endpoints
	known := make(map[string]bool, len(f.allResolvers))
	for _, r := range f.allResolvers {
		known[r] = true
	}
	for _, e := range endpoints {
		if !known[e] {
			f.allResolvers = append(f.allResolvers, e)
		}
	}
	f.mu.Unlock()
	if len(endpoints) > 0 {
		f.log("fallback transports registered: %s", strings.Join(endpoints, ", "))
	}
}

// FallbackEndpoints returns the registered system/DoH pseudo-addresses.
func (f *Fetcher) FallbackEndpoints() []string {
	f.mu.RLock()
	defer f.mu.RUnlock()
	return append([]string(nil), f.fallbackEndpoints...)
}

// SetOnDegraded registers a callback fired (at most once per cooldown)
// when the active pool fails persistently and fallback endpoints have
// been promoted into it. The daemon uses it to trigger a resolver
// re-scan so pool composition catches up with the new network reality.
func (f *Fetcher) SetOnDegraded(fn func()) {
	f.onDegraded = fn
}

// CurrentTransport names the transport that is carrying the feed:
// the most recent successful query's transport while successes are
// fresh, otherwise the best tier present in the active pool. Empty
// when nothing is active yet.
func (f *Fetcher) CurrentTransport() string {
	if time.Now().Unix()-f.lastSuccessUnix.Load() < 120 {
		if t := f.lastTransport.Load(); t != nil {
			if s, ok := t.(string); ok && s != "" {
				return s
			}
		}
	}
	for _, tier := range []string{TransportDirect, TransportSystem, TransportDoH} {
		for _, addr := range f.Resolvers() {
			if TransportOf(addr) == tier {
				return tier
			}
		}
	}
	return ""
}

// noteQueryResult feeds the mid-session degradation detector. Called
// from RecordSuccess/RecordFailure for every real query and probe.
func (f *Fetcher) noteQueryResult(resolver string, ok bool) {
	if ok {
		f.consecFailures.Store(0)
		f.lastSuccessUnix.Store(time.Now().Unix())
		f.lastTransport.Store(TransportOf(resolver))
		return
	}
	fails := f.consecFailures.Add(1)
	// Promote fallbacks only on sustained failure with no recent
	// success: during a healthy bank scan, dead-bank probe failures
	// interleave with successes and never reach this. The 15s floor
	// also covers "never succeeded since init" (fetcher birth counts
	// as the last-success epoch) so a slow first scan is not mistaken
	// for a dead network.
	if fails < 12 {
		return
	}
	now := time.Now().Unix()
	if now-f.lastSuccessUnix.Load() < 15 {
		return
	}
	if now-f.lastPromoteUnix.Load() < 60 {
		return
	}
	fallbacks := f.FallbackEndpoints()
	if len(fallbacks) == 0 {
		return
	}
	f.mu.Lock()
	active := make(map[string]bool, len(f.activeResolvers))
	for _, r := range f.activeResolvers {
		active[r] = true
	}
	added := 0
	for _, e := range fallbacks {
		if !active[e] {
			f.activeResolvers = append(f.activeResolvers, e)
			added++
		}
	}
	f.mu.Unlock()
	f.lastPromoteUnix.Store(now)
	f.consecFailures.Store(0)
	if added > 0 {
		f.log("active pool failing (%d consecutive, no success for %ds): promoted %d fallback endpoint(s)",
			fails, now-f.lastSuccessUnix.Load(), added)
	}
	if f.onDegraded != nil {
		go f.onDegraded()
	}
}

// exchangeTransport is the fetcher's exchangeFn: one DNS message out,
// one back, over whichever transport the pool address names.
func (f *Fetcher) exchangeTransport(ctx context.Context, m *dns.Msg, addr string) (*dns.Msg, time.Duration, error) {
	switch TransportOf(addr) {
	case TransportDoH:
		return f.exchangeDoH(ctx, m, strings.TrimPrefix(addr, dohPrefix))
	case TransportSystem:
		return f.exchangeUDP(ctx, m, strings.TrimPrefix(addr, systemPrefix))
	default:
		return f.exchangeUDP(ctx, m, addr)
	}
}

func (f *Fetcher) exchangeUDP(ctx context.Context, m *dns.Msg, addr string) (*dns.Msg, time.Duration, error) {
	c := &dns.Client{Timeout: f.timeout, Net: "udp"}
	// ExchangeContext sets a socket deadline but does not interrupt an
	// already blocked read on cancellation. Each query owns its UDP socket.
	conn, err := c.DialContext(ctx, addr)
	if err != nil {
		return nil, 0, err
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	return c.ExchangeWithConnContext(ctx, m, conn)
}

// exchangeDoH sends the packed query as an RFC 8484 wireformat POST.
// The query ID is zeroed on the wire (cache-friendly, per RFC) and
// restored on the response so callers see a normal exchange.
func (f *Fetcher) exchangeDoH(ctx context.Context, m *dns.Msg, url string) (*dns.Msg, time.Duration, error) {
	wire := m.Copy()
	wire.Id = 0
	packed, err := wire.Pack()
	if err != nil {
		return nil, 0, fmt.Errorf("doh pack: %w", err)
	}
	reqCtx, cancel := context.WithTimeout(ctx, f.timeout)
	defer cancel()
	req, err := http.NewRequestWithContext(reqCtx, http.MethodPost, url, bytes.NewReader(packed))
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Accept", "application/dns-message")

	start := time.Now()
	resp, err := f.dohClient().Do(req)
	if err != nil {
		return nil, time.Since(start), fmt.Errorf("doh %s: %w", url, err)
	}
	defer resp.Body.Close()
	// A TXT answer with EDNS0 4096 fits well under 64 KiB; cap the read
	// so a hostile/broken endpoint cannot stream unbounded data at us.
	body, err := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
	latency := time.Since(start)
	if err != nil {
		return nil, latency, fmt.Errorf("doh %s read: %w", url, err)
	}
	if resp.StatusCode != http.StatusOK {
		return nil, latency, fmt.Errorf("doh %s: HTTP %d", url, resp.StatusCode)
	}
	out := new(dns.Msg)
	if err := out.Unpack(body); err != nil {
		return nil, latency, fmt.Errorf("doh %s unpack: %w", url, err)
	}
	out.Id = m.Id
	return out, latency, nil
}

// dohBootstrapIPs maps the default DoH hostnames to their well-known
// anycast IPs. The DoH transport must not depend on resolving its own
// hostname: on Android the Go resolver may have no usable
// /etc/resolv.conf, and on a censored network the hostname lookup is
// exactly what may be filtered. TLS still verifies against the
// hostname (the transport derives ServerName from the URL, not from
// the dialed IP).
var dohBootstrapIPs = map[string][]string{
	"dns.google":         {"8.8.8.8", "8.8.4.4"},
	"cloudflare-dns.com": {"1.1.1.1", "1.0.0.1"},
}

// dohDialContext dials bootstrap IPs for known DoH hostnames and
// falls back to normal resolution for anything else.
func dohDialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return nil, err
	}
	dialer := &net.Dialer{Timeout: 10 * time.Second}
	ips, known := dohBootstrapIPs[host]
	if !known {
		return dialer.DialContext(ctx, network, addr)
	}
	var lastErr error
	for _, ip := range ips {
		conn, err := dialer.DialContext(ctx, network, net.JoinHostPort(ip, port))
		if err == nil {
			return conn, nil
		}
		lastErr = err
	}
	return nil, lastErr
}

// dohClient is the shared HTTPS client for DoH. Keep-alives matter:
// media/avatar fetches issue many queries and a fresh TLS handshake
// per query would dominate on a slow link.
func (f *Fetcher) dohClient() *http.Client {
	f.dohOnce.Do(func() {
		f.dohHTTP = &http.Client{
			Transport: &http.Transport{
				Proxy:               nil, // never inherit a proxy env; direct HTTPS only
				DialContext:         dohDialContext,
				MaxIdleConns:        4,
				MaxIdleConnsPerHost: 2,
				IdleConnTimeout:     90 * time.Second,
				TLSHandshakeTimeout: 10 * time.Second,
			},
		}
	})
	return f.dohHTTP
}
