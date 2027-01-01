package client

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/miekg/dns"
)

func TestTransportOf(t *testing.T) {
	cases := map[string]string{
		"1.1.1.1:53":                       TransportDirect,
		"sys:192.168.1.1:53":               TransportSystem,
		"sys:[fd00::1]:53":                 TransportSystem,
		"doh:https://dns.google/dns-query": TransportDoH,
	}
	for addr, want := range cases {
		if got := TransportOf(addr); got != want {
			t.Errorf("TransportOf(%q) = %q, want %q", addr, got, want)
		}
	}
}

func TestSystemAddr(t *testing.T) {
	cases := map[string]string{
		"192.168.1.1":    "sys:192.168.1.1:53",
		"8.8.8.8:53":     "sys:8.8.8.8:53",
		"fd00::1":        "sys:[fd00::1]:53",
		"[fd00::1]:5353": "sys:[fd00::1]:5353",
		" 1.1.1.1 ":      "sys:1.1.1.1:53",
		"":               "",
	}
	for in, want := range cases {
		if got := systemAddr(in); got != want {
			t.Errorf("systemAddr(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestComposeActivePool(t *testing.T) {
	// Direct healthy → only direct active (system/DoH are standbys).
	got := composeActivePool([]string{"doh:https://x/dns-query", "1.1.1.1:53", "sys:192.168.1.1:53", "8.8.8.8:53"})
	if len(got) != 2 || got[0] != "1.1.1.1:53" || got[1] != "8.8.8.8:53" {
		t.Errorf("direct-healthy pool = %v, want 2 direct entries", got)
	}
	// No direct, system+DoH healthy → system only.
	got = composeActivePool([]string{"doh:https://x/dns-query", "sys:192.168.1.1:53"})
	if len(got) != 1 || got[0] != "sys:192.168.1.1:53" {
		t.Errorf("system-healthy pool = %v, want system only", got)
	}
	// Only DoH healthy → DoH active.
	got = composeActivePool([]string{"doh:https://x/dns-query", "doh:https://y/dns-query"})
	if len(got) != 2 {
		t.Errorf("doh-only pool = %v, want 2 entries", got)
	}
	// Only system healthy → system active (the no-VPN ISP case).
	got = composeActivePool([]string{"sys:192.168.1.1:53"})
	if len(got) != 1 || got[0] != "sys:192.168.1.1:53" {
		t.Errorf("system-only pool = %v", got)
	}
	if got := composeActivePool(nil); len(got) != 0 {
		t.Errorf("empty pool = %v", got)
	}
}

func TestPartitionFallbacks(t *testing.T) {
	fb, bank := partitionFallbacks([]string{"1.1.1.1:53", "sys:192.168.1.1:53", "doh:https://x/dns-query", "8.8.8.8:53"})
	if len(fb) != 2 || len(bank) != 2 {
		t.Fatalf("fb=%v bank=%v", fb, bank)
	}
	if fb[0] != "sys:192.168.1.1:53" || bank[0] != "1.1.1.1:53" {
		t.Errorf("order not preserved: fb=%v bank=%v", fb, bank)
	}
}

func TestSetFallbackEndpoints(t *testing.T) {
	f, err := NewFetcher("feed.example.com", "passphrase", []string{"1.1.1.1:53"})
	if err != nil {
		t.Fatal(err)
	}
	f.SetFallbackEndpoints([]string{"192.168.1.1", "192.168.1.1", "fd00::1"}, nil)
	fb := f.FallbackEndpoints()
	// 2 unique system + 2 default DoH.
	if len(fb) != 4 {
		t.Fatalf("fallback endpoints = %v, want 4", fb)
	}
	all := f.AllResolvers()
	if len(all) != 5 {
		t.Fatalf("all resolvers = %v, want bank+4", all)
	}
	// DoH disabled with [""].
	f2, _ := NewFetcher("feed.example.com", "passphrase", nil)
	f2.SetFallbackEndpoints([]string{"192.168.1.1"}, []string{""})
	if got := f2.FallbackEndpoints(); len(got) != 1 {
		t.Errorf("doh-disabled fallbacks = %v, want 1", got)
	}
	// Non-https DoH endpoints are rejected.
	f3, _ := NewFetcher("feed.example.com", "passphrase", nil)
	f3.SetFallbackEndpoints(nil, []string{"http://insecure.example/dns-query"})
	if got := f3.FallbackEndpoints(); len(got) != 0 {
		t.Errorf("http doh accepted: %v", got)
	}
}

func TestDegradationPromotion(t *testing.T) {
	f, err := NewFetcher("feed.example.com", "passphrase", []string{"1.1.1.1:53"})
	if err != nil {
		t.Fatal(err)
	}
	f.SetFallbackEndpoints([]string{"192.168.1.1"}, []string{"https://dns.google/dns-query"})
	f.SetActiveResolvers([]string{"1.1.1.1:53"})
	degraded := make(chan struct{}, 1)
	f.SetOnDegraded(func() { degraded <- struct{}{} })

	// Simulate a pool that worked long ago and now fails persistently
	// (VPN toggled off): last success 10 minutes ago.
	f.lastSuccessUnix.Store(time.Now().Add(-10 * time.Minute).Unix())
	for i := 0; i < 12; i++ {
		f.RecordFailure("1.1.1.1:53")
	}
	active := f.Resolvers()
	joined := strings.Join(active, ",")
	if !strings.Contains(joined, "sys:192.168.1.1:53") || !strings.Contains(joined, "doh:") {
		t.Fatalf("fallbacks not promoted into active pool: %v", active)
	}
	select {
	case <-degraded:
	case <-time.After(2 * time.Second):
		t.Fatal("onDegraded not fired")
	}

	// A success resets the detector and records the transport.
	f.RecordSuccess("sys:192.168.1.1:53", 40*time.Millisecond)
	if got := f.CurrentTransport(); got != TransportSystem {
		t.Errorf("CurrentTransport = %q, want system", got)
	}
	if f.consecFailures.Load() != 0 {
		t.Errorf("consecFailures not reset: %d", f.consecFailures.Load())
	}
}

func TestDegradationNotDuringHealthyScan(t *testing.T) {
	f, err := NewFetcher("feed.example.com", "passphrase", []string{"1.1.1.1:53"})
	if err != nil {
		t.Fatal(err)
	}
	f.SetFallbackEndpoints([]string{"192.168.1.1"}, nil)
	f.SetActiveResolvers([]string{"1.1.1.1:53"})
	// Fresh fetcher (birth = last success): 20 probe failures during
	// the first bank scan must not promote fallbacks early.
	for i := 0; i < 20; i++ {
		f.RecordFailure("9.9.9.9:53")
	}
	if got := f.Resolvers(); len(got) != 1 {
		t.Errorf("fallbacks promoted during initial scan: %v", got)
	}
}

// TestExchangeDoH runs the DoH transport against a local RFC 8484
// server: wireformat in, wireformat out, ID restored.
func TestExchangeDoH(t *testing.T) {
	var gotCT, gotAccept string
	var gotID uint16
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotCT = r.Header.Get("Content-Type")
		gotAccept = r.Header.Get("Accept")
		body, _ := io.ReadAll(r.Body)
		q := new(dns.Msg)
		if err := q.Unpack(body); err != nil {
			t.Errorf("server unpack: %v", err)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		gotID = q.Id
		resp := new(dns.Msg)
		resp.SetReply(q)
		resp.Answer = append(resp.Answer, &dns.TXT{
			Hdr: dns.RR_Header{Name: q.Question[0].Name, Rrtype: dns.TypeTXT, Class: dns.ClassINET, Ttl: 60},
			Txt: []string{"hello-feed"},
		})
		packed, _ := resp.Pack()
		w.Header().Set("Content-Type", "application/dns-message")
		w.Write(packed)
	}))
	defer srv.Close()

	f, err := NewFetcher("feed.example.com", "passphrase", nil)
	if err != nil {
		t.Fatal(err)
	}
	f.SetTimeout(5 * time.Second)
	// Point the shared client at the test server's CA.
	f.dohOnce.Do(func() { f.dohHTTP = srv.Client() })

	m := new(dns.Msg)
	m.SetQuestion("abc.feed.example.com.", dns.TypeTXT)
	m.RecursionDesired = true
	m.SetEdns0(4096, false)
	resp, _, err := f.exchangeTransport(context.Background(), m, dohPrefix+srv.URL+"/dns-query")
	if err != nil {
		t.Fatalf("doh exchange: %v", err)
	}
	if gotCT != "application/dns-message" || gotAccept != "application/dns-message" {
		t.Errorf("headers ct=%q accept=%q", gotCT, gotAccept)
	}
	if gotID != 0 {
		t.Errorf("wire query ID = %d, want 0 (RFC 8484)", gotID)
	}
	if resp.Id != m.Id {
		t.Errorf("response ID = %d, want restored %d", resp.Id, m.Id)
	}
	if len(resp.Answer) != 1 {
		t.Fatalf("answers = %v", resp.Answer)
	}
	txt, ok := resp.Answer[0].(*dns.TXT)
	if !ok || len(txt.Txt) != 1 || txt.Txt[0] != "hello-feed" {
		t.Errorf("answer = %v", resp.Answer[0])
	}
}
