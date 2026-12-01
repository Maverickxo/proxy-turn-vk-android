package proxy

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

// p.linkID is derived once, in NewProxy (parseVKLinkID, the pool's own parser), and never written afterwards:
// Start runs on the bootstrap goroutine while RefreshCaptchaURL reads the
// field on Swift's thread with nothing ordering the two (the review of
// 2026-09-06). Sabotage seen red: the derivation moved back into Start (the
// field is "" before Start).
func TestLinkIDIsFixedAtConstruction(t *testing.T) {
	for link, want := range map[string]string{
		"https://vk.ru/call/join/abc123?x=1":   "abc123",
		"https://vk.com/call/join/abc123/tail": "abc123",
		"https://vk.ru/call/join/abc123#frag":  "abc123",
		"bare-id":                              "bare-id",
		"":                                     "",
	} {
		if got := parseVKLinkID(link); got != want {
			t.Errorf("parseVKLinkID(%q) = %q, want %q", link, got, want)
		}
	}
	p := NewProxy(Config{VKLink: "https://vk.ru/call/join/abc123?x=1", PeerAddr: "127.0.0.1:1"})
	defer p.StopWithTimeout(time.Second)
	if p.linkID != "abc123" {
		t.Fatalf("linkID before Start = %q, want abc123 — it must not depend on Start", p.linkID)
	}
}

func TestAnonymousMultiLinkRotation(t *testing.T) {
	p := NewProxy(Config{
		VKLink:   "https://vk.ru/call/join/one",
		VKLinks:  []string{"https://vk.ru/call/join/one", "two", "https://vk.com/call/join/three?x=1", "two"},
		PeerAddr: "127.0.0.1:1",
	})
	defer p.StopWithTimeout(time.Second)
	want := []string{"one", "two", "three", "one", "two", "three"}
	for slot, expected := range want {
		if got := p.linkIDForSlot(slot); got != expected {
			t.Fatalf("slot %d link = %q, want %q", slot, got, expected)
		}
	}
}

func TestAnonymousMultiLinkStatsExposeUsageWithoutHashes(t *testing.T) {
	SetVKCookieAuth(false, "", nil)
	t.Cleanup(func() { SetVKCookieAuth(false, "", nil) })
	p := NewProxy(Config{
		VKLinks:  []string{"secret-one", "secret-two", "secret-three", "secret-four"},
		PeerAddr: "127.0.0.1:1",
		NumConns: 30,
	})
	defer p.StopWithTimeout(time.Second)

	// The 12-slot production pool is mapped 1,2,3,4,1... . Simulate live
	// allocations without a network session and verify aggregation by call.
	p.credPool.mu.Lock()
	p.credPool.pool[0].active = 2
	p.credPool.pool[1].active = 1
	p.credPool.pool[4].active = 3
	p.credPool.mu.Unlock()

	rows := p.GetStats().VKHashes
	if len(rows) != 4 {
		t.Fatalf("got %d hash rows, want 4", len(rows))
	}
	if rows[0].AssignedSlots != 3 || rows[0].ActiveAllocations != 5 {
		t.Fatalf("hash 1 stats = %+v, want 3 assigned and 5 active", rows[0])
	}
	if rows[1].AssignedSlots != 3 || rows[1].ActiveAllocations != 1 {
		t.Fatalf("hash 2 stats = %+v, want 3 assigned and 1 active", rows[1])
	}
	for i, row := range rows {
		if row.HashIndex != int32(i) {
			t.Fatalf("row %d index = %d", i, row.HashIndex)
		}
	}

	b, err := json.Marshal(p.GetStats())
	if err != nil {
		t.Fatal(err)
	}
	for _, secret := range []string{"secret-one", "secret-two", "secret-three", "secret-four"} {
		if strings.Contains(string(b), secret) {
			t.Fatalf("stats JSON leaked call hash %q: %s", secret, b)
		}
	}
}
