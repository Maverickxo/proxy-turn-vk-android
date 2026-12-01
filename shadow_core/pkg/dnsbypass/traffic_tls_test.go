package dnsbypass

import (
	"crypto/tls"
	"encoding/binary"
	"io"
	"net"
	"testing"
	"time"
)

// Actual Go TLS ClientHello; no external network or secrets.
func helloFixture(t *testing.T) []byte {
	t.Helper()
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	b.SetDeadline(time.Now().Add(time.Second))
	done := make(chan struct{})
	go func() { defer close(done); _ = tls.Client(a, &tls.Config{ServerName: "api.ozon.ru"}).Handshake() }()
	h := make([]byte, 5)
	if _, e := io.ReadFull(b, h); e != nil {
		t.Fatal(e)
	}
	p := make([]byte, int(binary.BigEndian.Uint16(h[3:])))
	if _, e := io.ReadFull(b, p); e != nil {
		t.Fatal(e)
	}
	b.Close()
	<-done
	return append(h, p...)
}

func tlsPacket(seq uint32, data []byte) []byte {
	p := flow([4]byte{185, 73, 192, 1}, 443, true)
	p[32] = 0x50
	p[33] = 0x18
	binary.BigEndian.PutUint32(p[24:28], seq)
	p = append(p, data...)
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	return p
}

func TestTLSCaptureWithoutDNS(t *testing.T) {
	w := helloFixture(t)
	if name, done := tlsServerName(w); !done || name != "api.ozon.ru" {
		t.Fatal(name, done)
	}
	for split := 1; split < len(w); split++ {
		c := NewTrafficCollector()
		c.Command("start", "start")
		c.Record(tlsPacket(0xfffffff0, w[:split]), true)
		// Retransmitted first segment must not corrupt assembly.
		c.Record(tlsPacket(0xfffffff0, w[:split]), true)
		c.Record(tlsPacket(uint32(0xfffffff0+uint64(split)), w[split:]), true)
		e := c.Snapshot().Entries[0]
		if len(e.Names) != 1 || e.Names[0] != "api.ozon.ru" {
			t.Fatalf("split %d: %+v", split, e)
		}
		if len(c.hellos) != 0 {
			t.Fatal("retained completed handshake")
		}
	}
}

func TestTLSRecordsMalformedECHAndBounds(t *testing.T) {
	w := helloFixture(t)
	// The handshake may span several TLS records, as well as TCP segments.
	part := func(b []byte) []byte {
		r := []byte{22, 3, 3, 0, 0}
		binary.BigEndian.PutUint16(r[3:], uint16(len(b)))
		return append(r, b...)
	}
	multi := append(part(w[5:13]), part(w[13:])...)
	if n, d := tlsServerName(multi); !d || n != "api.ozon.ru" {
		t.Fatal(n, d)
	}
	for i := 0; i < len(w); i++ {
		if n, _ := tlsServerName(w[:i]); n != "" {
			t.Fatalf("truncated %d", i)
		}
	}
	// Append ECH extension and adjust lengths: don't show its cover SNI.
	b := append([]byte{}, w[9:]...)
	o := 34
	o += 1 + int(b[o])
	o += 2 + int(binary.BigEndian.Uint16(b[o:]))
	o += 1 + int(b[o])
	extLen := binary.BigEndian.Uint16(b[o:])
	binary.BigEndian.PutUint16(b[o:], extLen+4)
	b = append(b, 0xfe, 0x0d, 0, 0)
	if n := clientHelloName(b); n != "" {
		t.Fatal("ECH cover name shown", n)
	}
	for _, s := range []string{"192.0.2.4", "bad name.ru", "a..ru", "-a.ru", "a.ru.", "a/ru", "a.рф"} {
		if validTLSHostname(s) {
			t.Fatal(s)
		}
	}
	c := NewTrafficCollector()
	c.Command("start", "start")
	for i := 0; i < maxHelloProbes+10; i++ {
		p := tlsPacket(1, w[:10])
		binary.BigEndian.PutUint16(p[20:], uint16(1000+i))
		c.Record(p, true)
	}
	if len(c.hellos) != maxHelloProbes {
		t.Fatal("probe cap", len(c.hellos))
	}
	c.Command("stop", "stop")
	if len(c.hellos) != 0 {
		t.Fatal("stop retained bytes")
	}
}

func TestTLSFlowIsolationGapAndExpiry(t *testing.T) {
	w := helloFixture(t)
	c := NewTrafficCollector()
	c.Command("start", "start")
	c.Record(tlsPacket(100, w[:10]), true)
	p := tlsPacket(110, w[10:])
	p[21]++ // A different client port.
	c.Record(p, true)
	if len(c.Snapshot().Entries[0].Names) != 0 {
		t.Fatal("cross-flow correlation")
	}
	c.Record(tlsPacket(111, w[10:]), true)
	if len(c.hellos) != 0 {
		t.Fatal("gap retained")
	}
	c.Record(tlsPacket(100, w[:10]), true)
	for _, v := range c.hellos {
		v.expires = time.Now().Add(-time.Second)
	}
	c.Record(tlsPacket(110, w[10:]), true)
	if len(c.Snapshot().Entries[0].Names) != 0 {
		t.Fatal("expired handshake used")
	}
	c.Record(tlsPacket(100, w[:10]), true)
	bad := append([]byte{}, w[:10]...)
	bad[6] ^= 1
	c.Record(tlsPacket(100, bad), true)
	if len(c.hellos) != 0 {
		t.Fatal("conflicting retransmit retained")
	}
}

func FuzzTLSServerName(f *testing.F) {
	f.Add([]byte{22, 3, 3, 0, 4, 1, 0, 0, 0})
	f.Fuzz(func(t *testing.T, b []byte) {
		if len(b) <= maxHelloBytes {
			tlsServerName(b)
		}
	})
}
