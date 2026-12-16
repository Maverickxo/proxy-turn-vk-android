package proxy

import (
	"context"
	"path/filepath"
	"testing"
	"time"
)

func TestAuthenticatedPathGhostKeepsRemainingRelayQuota(t *testing.T) {
	cookieTestMode(t)
	ctx, cancel := context.WithCancel(context.Background())
	cp := newCredPool(ctx, 1, 2*time.Minute, "", nil)
	creds := &TURNCreds{
		Username:  futureUser("android-path-ghost"),
		Password:  "p",
		Address:   relayA,
		Addresses: []string{relayA},
	}
	cp.mu.Lock()
	cp.placeLocked(0, credPoolEntry{addr: relayA, addrs: []string{relayA}, creds: creds, ts: time.Now()})
	for i := 0; i < 4; i++ {
		cp.seatLocked(0, relayA)
	}
	cp.mu.Unlock()
	t.Cleanup(func() {
		cp.mu.Lock()
		if cp.pathGhostTimer != nil {
			cp.pathGhostTimer.Stop()
		}
		cp.mu.Unlock()
		cancel()
	})

	cp.MarkInUseSlotsForPathChange()
	cp.mu.Lock()
	cp.pauseAcquireUntil = time.Time{}
	if got := cp.ghostSeatsLocked(relayA, time.Now()); got != 4 {
		cp.mu.Unlock()
		t.Fatalf("old-path seats = %d, want 4", got)
	}
	if until := cp.markLocked(0, relayA); !until.IsZero() {
		cp.mu.Unlock()
		t.Fatalf("partial relay was fully benched until %v", until)
	}
	for i := 0; i < 6; i++ {
		if !cp.roomOnLocked(0, relayA) {
			cp.mu.Unlock()
			t.Fatalf("remaining relay headroom ended after %d new seats", i)
		}
		cp.seatLocked(0, relayA)
	}
	if cp.roomOnLocked(0, relayA) {
		cp.mu.Unlock()
		t.Fatal("relay accepted a seventh new seat beside four ghosts")
	}
	cp.mu.Unlock()
}

func TestAuthenticatedPathGhostSurvivesCacheReload(t *testing.T) {
	cookieTestMode(t)
	cache := filepath.Join(t.TempDir(), "creds-pool.json")
	ctx, cancel := context.WithCancel(context.Background())
	cp := newCredPool(ctx, 1, 2*time.Minute, cache, nil)
	creds := &TURNCreds{Username: futureUser("android-path-ghost-cache"), Password: "p", Address: relayA, Addresses: []string{relayA}}
	cp.mu.Lock()
	cp.placeLocked(0, credPoolEntry{addr: relayA, addrs: []string{relayA}, creds: creds, ts: time.Now()})
	for i := 0; i < 3; i++ {
		cp.seatLocked(0, relayA)
	}
	cp.mu.Unlock()
	cp.MarkInUseSlotsForPathChange()
	cp.saveToDisk()
	cancel()
	if cp.saverDone != nil {
		<-cp.saverDone
	}

	ctx2, cancel2 := context.WithCancel(context.Background())
	cp2 := newCredPool(ctx2, 1, 2*time.Minute, cache, nil)
	t.Cleanup(func() {
		cp2.mu.Lock()
		if cp2.pathGhostTimer != nil {
			cp2.pathGhostTimer.Stop()
		}
		cp2.mu.Unlock()
		cancel2()
		if cp2.saverDone != nil {
			<-cp2.saverDone
		}
	})
	cp2.mu.Lock()
	defer cp2.mu.Unlock()
	if got := cp2.ghostSeatsLocked(relayA, time.Now()); got != 3 {
		t.Fatalf("reloaded old-path seats = %d, want 3", got)
	}
}
