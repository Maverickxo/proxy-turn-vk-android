package main

import (
	"encoding/binary"
	"testing"
	"time"
)

func trafficTestPacket(protocol byte, src, dst [4]byte, srcPort, dstPort int, payload []byte) []byte {
	header := 20
	transport := 8
	if protocol == 6 {
		transport = 20
	}
	p := make([]byte, header+transport+len(payload))
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	p[9] = protocol
	copy(p[12:16], src[:])
	copy(p[16:20], dst[:])
	binary.BigEndian.PutUint16(p[20:22], uint16(srcPort))
	binary.BigEndian.PutUint16(p[22:24], uint16(dstPort))
	if protocol == 6 {
		p[32] = 0x50
	}
	copy(p[header+transport:], payload)
	return p
}

func TestParseTrafficPacketDirections(t *testing.T) {
	p := trafficTestPacket(6, [4]byte{10, 66, 66, 2}, [4]byte{93, 184, 216, 34}, 53100, 443, nil)
	up, ok := parseTrafficPacket(p, true)
	if !ok || up.remoteIP != "93.184.216.34" || up.protocol != "TCP" || up.port != 443 {
		t.Fatalf("uplink metadata = %+v, ok=%v", up, ok)
	}
	down, ok := parseTrafficPacket(p, false)
	if !ok || down.remoteIP != "10.66.66.2" || down.port != 53100 {
		t.Fatalf("downlink metadata = %+v, ok=%v", down, ok)
	}
}

func TestParseDNSAnswerLabelsAddress(t *testing.T) {
	qname := []byte{7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0}
	msg := make([]byte, 12)
	msg[2], msg[3] = 0x81, 0x80
	binary.BigEndian.PutUint16(msg[4:6], 1)
	binary.BigEndian.PutUint16(msg[6:8], 1)
	msg = append(msg, qname...)
	msg = append(msg, 0, 1, 0, 1)
	msg = append(msg, 0xc0, 0x0c, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 93, 184, 216, 34)

	got := parseDNSAnswers(msg)
	if len(got["93.184.216.34"]) != 1 || got["93.184.216.34"][0] != "example.com" {
		t.Fatalf("DNS map = %#v", got)
	}
}

func TestTrafficCaptureCountsWithoutPayloadRetention(t *testing.T) {
	c := &TrafficCapture{entries: map[string]*trafficEntry{}, dnsNames: map[string]map[string]struct{}{}}
	c.mu.Lock()
	c.session = "test"
	c.running.Store(true)
	defer c.Command("clear")
	c.startedAt = time.Now()
	c.until = time.Now().Add(time.Minute)
	c.expiresAt = c.until.Add(trafficCaptureRetention)
	c.mu.Unlock()
	p := trafficTestPacket(17, [4]byte{10, 66, 66, 2}, [4]byte{1, 1, 1, 1}, 53000, 53, []byte{1, 2, 3})
	c.Observe(p, true)
	c.mu.Lock()
	snapshot := c.snapshotLocked(time.Now())
	c.mu.Unlock()
	if len(snapshot.Entries) != 1 || snapshot.Entries[0].IP != "1.1.1.1" || snapshot.Entries[0].Sent != uint64(len(p)) {
		t.Fatalf("snapshot = %+v", snapshot)
	}
}

func TestCaptureExpiryAndClearCancelPendingPublication(t *testing.T) {
	c := NewTrafficCapture()
	c.Command("start")
	defer c.Command("clear")
	p := trafficTestPacket(17, [4]byte{10, 66, 66, 2}, [4]byte{1, 1, 1, 1}, 53000, 53, []byte{1})
	c.Observe(p, true)
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.dirty || len(c.entries) != 1 {
		t.Fatal("expected one pending change")
	}
	c.until = time.Now().Add(-time.Second)
	c.prepareSnapshotLocked(time.Now())
	if c.running.Load() || c.dirty || len(c.entries) != 1 || c.timer == nil {
		t.Fatal("stop must retain data until the expiry deadline")
	}
	c.expiresAt = time.Now().Add(-time.Second)
	c.prepareSnapshotLocked(time.Now())
	if len(c.entries) != 0 || c.timer != nil {
		t.Fatal("expired capture must release both data and timer")
	}
}
