package dnsbypass

import (
	"encoding/binary"
	"fmt"
	"sync"
	"testing"
	"time"
)

func flow(ip [4]byte, port uint16, outbound bool) []byte {
	p := make([]byte, 40)
	p[0] = 0x45
	p[9] = 6
	binary.BigEndian.PutUint16(p[2:4], 40)
	copy(p[12:16], []byte{10, 66, 66, 2})
	copy(p[16:20], ip[:])
	binary.BigEndian.PutUint16(p[20:22], 44555)
	binary.BigEndian.PutUint16(p[22:24], port)
	if !outbound {
		copy(p[12:16], ip[:])
		copy(p[16:20], []byte{10, 66, 66, 2})
		binary.BigEndian.PutUint16(p[20:22], port)
		binary.BigEndian.PutUint16(p[22:24], 44555)
	}
	return p
}
func TestCaptureIsExplicitBoundedAndIdempotent(t *testing.T) {
	c := NewTrafficCollector()
	p := flow([4]byte{203, 0, 113, 1}, 443, true)
	c.Record(p, true)
	if len(c.Snapshot().Entries) != 0 {
		t.Fatal("recorded without consent")
	}
	if c.Command("x", "bad") {
		t.Fatal("bad action accepted")
	}
	c.Command("start", "start")
	c.Record(p, true)
	c.Command("start", "start")
	r := c.Snapshot()
	if !r.Running || len(r.Entries) != 1 || r.Entries[0].Sent != 40 {
		t.Fatal(r)
	}
	c.Record(flow([4]byte{203, 0, 113, 1}, 443, false), false)
	r = c.Snapshot()
	if r.Entries[0].Received != 40 || r.Entries[0].Ports[0] != 443 {
		t.Fatal(r)
	}
	c.Command("stop", "stop")
	c.Record(p, true)
	if c.Snapshot().Entries[0].Sent != 40 {
		t.Fatal("recorded after stop")
	}
	c.Command("clear", "clear")
	if len(c.Snapshot().Entries) != 0 {
		t.Fatal("clear retained data")
	}
	c.Command("new", "start")
	c.deadline.Store(time.Now().Add(-time.Second).UnixNano())
	c.Record(p, true)
	if c.Snapshot().Running || len(c.Snapshot().Entries) != 0 {
		t.Fatal("expired capture still active")
	}
}
func TestCaptureDNSCorrelationWithoutGuessing(t *testing.T) {
	c := NewTrafficCollector()
	c.Command("start", "start")
	c.Record(dnsPacket(t, "api.ozon.ru", false), true)
	c.Record(dnsPacket(t, "api.ozon.ru", true, a("api.ozon.ru", [4]byte{203, 0, 113, 1}), a("unrelated.com", [4]byte{8, 8, 8, 8})), false)
	c.Record(flow([4]byte{203, 0, 113, 1}, 443, true), true)
	c.Record(flow([4]byte{8, 8, 8, 8}, 443, true), true)
	for _, e := range c.Snapshot().Entries {
		if e.IP == "203.0.113.1" && (len(e.Names) != 1 || e.Names[0] != "api.ozon.ru") {
			t.Fatal(e)
		}
		if e.IP == "8.8.8.8" && len(e.Names) != 0 {
			t.Fatal("unrelated DNS record trusted")
		}
	}
}
func TestCaptureLimitsRetentionAndCopies(t *testing.T) {
	c := NewTrafficCollector()
	c.Command("start", "start")
	for i := 0; i < 300; i++ {
		c.Record(flow([4]byte{185, 73, byte(i / 256), byte(i)}, 443, true), true)
	}
	r := c.Snapshot()
	if !r.Truncated || len(r.Entries) != TrafficLimit {
		t.Fatal("unbounded entries")
	}
	r.Entries[0].Ports[0] = 1
	if c.Snapshot().Entries[0].Ports[0] == 1 {
		t.Fatal("snapshot aliases internal slice")
	}
	c.Command("stop", "stop")
	c.retainUntil = time.Now().Add(-time.Second)
	if len(c.Snapshot().Entries) != 0 {
		t.Fatal("expired history retained")
	}
}
func TestCaptureConcurrentControlsAndPackets(t *testing.T) {
	c := NewTrafficCollector()
	var wg sync.WaitGroup
	for n := 0; n < 3; n++ {
		wg.Add(1)
		go func(n int) {
			defer wg.Done()
			for i := 0; i < 200; i++ {
				switch n {
				case 0:
					c.Command(fmt.Sprint(i), "start")
				case 1:
					c.Record(flow([4]byte{203, 0, 113, 1}, 443, true), true)
				case 2:
					c.Snapshot()
				}
			}
		}(n)
	}
	wg.Wait()
}
