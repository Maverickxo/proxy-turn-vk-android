package proxy

import "time"

// relayGhost is a bounded reservation for a TURN allocation that belonged to
// the physical path before a network handover. The relay can keep that
// allocation alive after the local socket is gone, so reusing the same seat
// immediately can produce a 486 even though the local pool looks empty.
//
// The reservation is deliberately per relay and per lease, not per slot. A
// logged-in VK account shares a relay quota across all of its credentials.
type relayGhost struct {
	Seats int       `json:"seats"`
	Until time.Time `json:"until"`
}

type relayGhostCache struct {
	Seats int   `json:"seats"`
	Until int64 `json:"until"`
}

const (
	pathGhostLifetime = 600*time.Second + 30*time.Second
)

// ghostSeatsLocked returns the currently reserved old-path seats and lazily
// removes expired records. Caller holds cp.mu.
func (cp *credPool) ghostSeatsLocked(relay string, now time.Time) int {
	if relay == "" || len(cp.relayGhosts) == 0 {
		return 0
	}
	g, ok := cp.relayGhosts[relay]
	if !ok || g.Seats <= 0 || !now.Before(g.Until) {
		delete(cp.relayGhosts, relay)
		cp.clearGhostOutstandingRelayLocked(relay)
		return 0
	}
	return g.Seats
}

func (cp *credPool) clearGhostOutstandingRelayLocked(relay string) {
	for key, byRelay := range cp.ghostOutstanding {
		delete(byRelay, relay)
		if len(byRelay) == 0 {
			delete(cp.ghostOutstanding, key)
		}
	}
}

// ghostOutstandingLocked is the overlap between local leases and the
// persisted old-path reservation. It prevents counting the same lease twice
// while the connection is still winding down.
func (cp *credPool) ghostOutstandingLocked(slot int, relay string) int {
	if slot < 0 || slot >= len(cp.pool) || cp.pool[slot].creds == nil {
		return 0
	}
	return cp.ghostOutstanding[leaseKeyOf(slot, cp.pool[slot].creds)][relay]
}

// effectiveRelaySeatsLocked counts the relay's quota occupancy exactly once:
// current local seats, plus stranded old-path seats, minus their overlap.
// Caller holds cp.mu.
func (cp *credPool) effectiveRelaySeatsLocked(slot int, relay string, now time.Time) int {
	current := cp.seatsOnLocked(slot, relay)
	ghost := cp.ghostSeatsLocked(relay, now)
	if ghost == 0 {
		return current
	}
	overlap := cp.ghostOutstandingLocked(slot, relay)
	if overlap > current {
		overlap = current
	}
	return current - overlap + ghost
}

// capturePathGhostLocked snapshots the exact seats held by one credential on
// a relay before a path switch. Repeated path events only add newly acquired
// seats, so a dual PathMonitor event cannot double the reservation.
func (cp *credPool) capturePathGhostLocked(slot int, relay string, active int, until time.Time) bool {
	if !authenticatedCredMode(cp.mode) || relay == "" || active <= 0 || cp.override.unlimited(relay) ||
		slot < 0 || slot >= len(cp.pool) || cp.pool[slot].creds == nil {
		return false
	}
	if cp.ghostOutstanding == nil {
		cp.ghostOutstanding = make(map[leaseKey]map[string]int)
	}
	k := leaseKeyOf(slot, cp.pool[slot].creds)
	if cp.ghostOutstanding[k] == nil {
		cp.ghostOutstanding[k] = make(map[string]int)
	}
	old := cp.ghostOutstanding[k][relay]
	if active <= old {
		return false
	}
	delta := active - old
	cp.ghostOutstanding[k][relay] = active
	ghost := cp.relayGhosts[relay]
	ghost.Seats += delta
	if cap := cp.capOnLocked(relay); cap < unlimitedCap && ghost.Seats > cap {
		ghost.Seats = cap
	}
	if until.After(ghost.Until) {
		ghost.Until = until
	}
	if cp.relayGhosts == nil {
		cp.relayGhosts = make(map[string]relayGhost)
	}
	cp.relayGhosts[relay] = ghost
	cp.armPathGhostTimerLocked()
	return true
}

// releasePathGhostOutstandingLocked removes only the local overlap marker.
// The server-side ghost remains reserved until its lifetime expires; a local
// Refresh(0) is handled by the normal seat/deallocate path separately.
func (cp *credPool) releasePathGhostOutstandingLocked(k leaseKey, relay string) {
	byRelay := cp.ghostOutstanding[k]
	if byRelay == nil || byRelay[relay] <= 0 {
		return
	}
	byRelay[relay]--
	if byRelay[relay] == 0 {
		delete(byRelay, relay)
	}
	if len(byRelay) == 0 {
		delete(cp.ghostOutstanding, k)
	}
}

// armPathGhostTimerLocked wakes parked connections at the earliest expiry.
// Caller holds cp.mu.
func (cp *credPool) armPathGhostTimerLocked() {
	now := time.Now()
	var wake time.Time
	for relay, ghost := range cp.relayGhosts {
		if ghost.Seats <= 0 || !now.Before(ghost.Until) {
			delete(cp.relayGhosts, relay)
			cp.clearGhostOutstandingRelayLocked(relay)
			continue
		}
		if wake.IsZero() || ghost.Until.Before(wake) {
			wake = ghost.Until
		}
	}
	if wake.IsZero() {
		if cp.pathGhostTimer != nil {
			cp.pathGhostTimer.Stop()
			cp.pathGhostTimer = nil
		}
		cp.pathGhostWakeAt = time.Time{}
		return
	}
	if cp.pathGhostTimer != nil && cp.pathGhostWakeAt.Equal(wake) {
		return
	}
	if cp.pathGhostTimer != nil {
		cp.pathGhostTimer.Stop()
	}
	cp.pathGhostWakeAt = wake
	cp.pathGhostTimer = time.AfterFunc(time.Until(wake), func() {
		cp.mu.Lock()
		cp.pathGhostTimer = nil
		cp.pathGhostWakeAt = time.Time{}
		cp.armPathGhostTimerLocked()
		cp.mu.Unlock()
		cp.broadcastSlotAvailable()
	})
}
