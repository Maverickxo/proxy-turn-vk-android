// SPDX-License-Identifier: GPL-3.0-only

package proxy

import (
	"bytes"
	"testing"
	"time"
)

func TestRawKeepaliveMatchesQWDTTAndroidLayout(t *testing.T) {
	got := makeRawKeepalive("device-123", 19)
	if len(got) != 44 {
		t.Fatalf("length = %d, want 44", len(got))
	}
	if got[0] != 0xff {
		t.Fatalf("marker = %#x, want 0xff", got[0])
	}
	wantID := make([]byte, 16)
	copy(wantID, "device-123")
	if !bytes.Equal(got[1:17], wantID) {
		t.Fatalf("device field = %x, want %x", got[1:17], wantID)
	}
	if !bytes.Equal(got[17:], bytes.Repeat([]byte{0xff}, len(got)-17)) {
		t.Fatalf("filler = %x, want all ff", got[17:])
	}

	short := makeRawKeepalive("x", 0)
	if len(short) != 25 || short[1] != 'x' || !bytes.Equal(short[2:17], make([]byte, 15)) {
		t.Fatalf("short device id is not zero padded: %x", short)
	}
}

func TestRawTimersMatchClientAndServerContract(t *testing.T) {
	if rawKeepaliveInterval != 10*time.Second {
		t.Fatalf("keepalive = %s, qWDTT Android uses 10s", rawKeepaliveInterval)
	}
	if rawReadTimeout != 30*time.Minute {
		t.Fatalf("read timeout = %s, qWDTT Android uses 30m", rawReadTimeout)
	}
}
