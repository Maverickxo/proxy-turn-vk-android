package dnsbypass

// Passive ClientHello metadata only. Never decrypts traffic, blocks packets,
// performs lookups, or persists handshake bytes. Called under collector.mu.
import (
	"bytes"
	"encoding/binary"
	"net/netip"
	"strings"
	"time"
)

const maxHelloBytes = 16384
const maxHelloProbes = 32

type tlsProbe struct {
	seq     uint32
	data    []byte
	expires time.Time
}

func (c *TrafficCollector) observeTLS(p []byte, h int, ip string, now time.Time) {
	if p[9] != 6 || binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 || len(p) < h+20 {
		return
	}
	t := p[h:]
	n := int(t[12]>>4) * 4
	if n < 20 || n > len(t) {
		return
	}
	key := string(p[12:20]) + string(t[:4]) // Both IPs and ports; no cross-flow mixing.
	for k, v := range c.hellos {
		if !now.Before(v.expires) {
			delete(c.hellos, k)
		}
	}
	if t[13]&0x07 != 0 { // SYN, FIN, RST: discard a reused/closed tuple.
		delete(c.hellos, key)
		return
	}
	data := t[n:]
	if len(data) == 0 {
		return
	}
	seq := binary.BigEndian.Uint32(t[4:8])
	v := c.hellos[key]
	if v == nil {
		// Allow a split TLS header; only handshake records are candidates.
		if data[0] != 22 || len(c.hellos) >= maxHelloProbes {
			return
		}
		v = &tlsProbe{seq: seq, expires: now.Add(5 * time.Second)}
		c.hellos[key] = v
	}
	offset := int(int32(seq - v.seq)) // Handles TCP sequence wraparound.
	if offset < 0 || offset > len(v.data) || offset+len(data) > maxHelloBytes {
		delete(c.hellos, key)
		return // Gaps/oversize: unknown, never guess.
	}
	overlap := min(len(data), len(v.data)-offset)
	if !bytes.Equal(v.data[offset:offset+overlap], data[:overlap]) {
		delete(c.hellos, key)
		return
	}
	v.data = append(v.data, data[overlap:]...)
	host, done := tlsServerName(v.data)
	if !done {
		return
	}
	delete(c.hellos, key)
	if host == "" {
		return
	}
	if _, ok := c.names[ip]; !ok && len(c.names) >= 1024 {
		return
	}
	c.names[ip] = addName(c.names[ip], host, 4)
}

// done=false means more bytes are needed. Malformed/unsupported messages
// finish without a name. TLS records and TCP segments may split ClientHello.
func tlsServerName(wire []byte) (string, bool) {
	var hello []byte
	for len(wire) > 0 {
		if wire[0] != 22 {
			return "", true
		}
		if len(wire) < 5 {
			return "", false
		}
		if wire[1] != 3 || wire[2] > 3 {
			return "", true
		}
		n := int(binary.BigEndian.Uint16(wire[3:5]))
		if n == 0 || n > maxHelloBytes {
			return "", true
		}
		if len(wire) < 5+n {
			return "", false
		}
		hello = append(hello, wire[5:5+n]...)
		if len(hello) > maxHelloBytes {
			return "", true
		}
		wire = wire[5+n:]
		if len(hello) < 4 {
			continue
		}
		if hello[0] != 1 {
			return "", true
		}
		size := int(hello[1])<<16 | int(hello[2])<<8 | int(hello[3])
		if size > maxHelloBytes-4 {
			return "", true
		}
		if len(hello) >= size+4 {
			return clientHelloName(hello[4 : 4+size]), true
		}
	}
	return "", false
}

func clientHelloName(b []byte) string {
	if len(b) < 35 || b[0] != 3 {
		return ""
	}
	b = b[34:] // legacy version and random
	s := int(b[0])
	b = b[1:]
	if s > 32 || len(b) < s+2 {
		return ""
	}
	b = b[s:]
	n := int(binary.BigEndian.Uint16(b))
	b = b[2:]
	if n < 2 || n%2 != 0 || len(b) < n+1 {
		return ""
	}
	b = b[n:]
	n = int(b[0])
	b = b[1:]
	if n == 0 || len(b) < n+2 {
		return ""
	}
	b = b[n:]
	n = int(binary.BigEndian.Uint16(b))
	b = b[2:]
	if n != len(b) {
		return ""
	}
	host := ""
	seen := map[uint16]bool{}
	for len(b) > 0 {
		if len(b) < 4 {
			return ""
		}
		kind := binary.BigEndian.Uint16(b)
		n = int(binary.BigEndian.Uint16(b[2:4]))
		b = b[4:]
		if len(b) < n || seen[kind] {
			return ""
		}
		seen[kind] = true
		x := b[:n]
		b = b[n:]
		// ECH outer SNI can be a cover name, not the requested destination.
		// Also conservatively skips ECH GREASE rather than mislabeling it.
		if kind == 0xfe0d {
			return ""
		}
		if kind != 0 {
			continue
		}
		if len(x) < 5 || int(binary.BigEndian.Uint16(x)) != len(x)-2 {
			return ""
		}
		x = x[2:]
		for len(x) > 0 {
			if len(x) < 3 {
				return ""
			}
			typ := x[0]
			size := int(binary.BigEndian.Uint16(x[1:3]))
			x = x[3:]
			if size == 0 || size > len(x) {
				return ""
			}
			if typ == 0 {
				if host != "" {
					return ""
				}
				host = strings.ToLower(string(x[:size]))
				if !validTLSHostname(host) {
					return ""
				}
			}
			x = x[size:]
		}
	}
	return host
}

func validTLSHostname(s string) bool {
	if len(s) == 0 || len(s) > 253 || !strings.Contains(s, ".") {
		return false
	}
	if _, err := netip.ParseAddr(s); err == nil {
		return false
	}
	for _, label := range strings.Split(s, ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, ch := range label {
			if !(ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9' || ch == '-') {
				return false
			}
		}
	}
	return true
}
