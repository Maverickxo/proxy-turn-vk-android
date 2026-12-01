package dnsbypass

// Short, explicit, local capture of IPv4 destinations. No payload storage,
// reverse-DNS guesses or application attribution. Disabled on every new VPN
// session; the deadline is enforced in the packet path, not by the app's UI.
import (
	"encoding/binary"
	"net/netip"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

const TrafficLimit = 256

type TrafficEntry struct {
	IP        string   `json:"ip"`
	Names     []string `json:"names"`
	Ports     []uint16 `json:"ports"`
	Protocols []string `json:"protocols"`
	Sent      uint64   `json:"sent"`
	Received  uint64   `json:"received"`
	First     float64  `json:"first"`
	Last      float64  `json:"last"`
}
type TrafficSnapshot struct {
	ID        string         `json:"id"`
	Until     float64        `json:"until"`
	Running   bool           `json:"running"`
	Truncated bool           `json:"truncated"`
	Entries   []TrafficEntry `json:"entries"`
}
type TrafficCollector struct {
	deadline    atomic.Int64
	mu          sync.Mutex
	id          string
	until       time.Time
	retainUntil time.Time
	truncated   bool
	entries     map[string]*TrafficEntry
	queries     map[string]question
	names       map[string][]string
	hellos      map[string]*tlsProbe
}

func NewTrafficCollector() *TrafficCollector { return &TrafficCollector{} }

// A control request's identity makes repeat polling idempotent.
func (c *TrafficCollector) Command(id, action string) bool {
	if id == "" || len(id) > 64 {
		return false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.id == id {
		return true
	}
	now := time.Now()
	switch action {
	case "start":
		c.entries = map[string]*TrafficEntry{}
		c.queries = map[string]question{}
		c.names = map[string][]string{}
		c.hellos = map[string]*tlsProbe{}
		c.truncated = false
		c.until = now.Add(2 * time.Minute)
		c.retainUntil = c.until.Add(10 * time.Minute)
		c.deadline.Store(c.until.UnixNano())
	case "stop":
		c.deadline.Store(0)
		c.until = now
		c.retainUntil = now.Add(10 * time.Minute)
		c.queries = nil
		c.names = nil
		c.hellos = nil
	case "clear":
		c.deadline.Store(0)
		c.until = time.Time{}
		c.entries = nil
		c.queries = nil
		c.names = nil
		c.hellos = nil
		c.truncated = false
	default:
		return false
	}
	c.id = id
	return true
}
func (c *TrafficCollector) Snapshot() TrafficSnapshot {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := time.Now()
	if !c.retainUntil.IsZero() && now.After(c.retainUntil) {
		c.entries = nil
		c.queries = nil
		c.names = nil
		c.hellos = nil
		c.truncated = false
	}
	r := TrafficSnapshot{ID: c.id, Entries: []TrafficEntry{}, Truncated: c.truncated}
	if !c.until.IsZero() {
		r.Until = float64(c.until.UnixMilli()) / 1000
	}
	r.Running = c.deadline.Load() > now.UnixNano()
	if !r.Running {
		c.deadline.Store(0)
		c.queries = nil
		c.names = nil
		c.hellos = nil
	}
	for _, v := range c.entries {
		e := *v
		e.Names = append([]string{}, v.Names...)
		e.Ports = append([]uint16{}, v.Ports...)
		e.Protocols = append([]string{}, v.Protocols...)
		r.Entries = append(r.Entries, e)
	}
	sort.Slice(r.Entries, func(i, j int) bool {
		if r.Entries[i].First == r.Entries[j].First {
			return r.Entries[i].IP < r.Entries[j].IP
		}
		return r.Entries[i].First > r.Entries[j].First
	})
	return r
}

func addName(values []string, name string, limit int) []string {
	for _, v := range values {
		if v == name {
			return values
		}
	}
	if len(values) < limit {
		return append(values, name)
	}
	return values
}

func (c *TrafficCollector) Record(p []byte, outgoing bool) {
	end := c.deadline.Load()
	if end == 0 {
		return
	}
	now := time.Now()
	if now.UnixNano() >= end {
		return
	}
	if len(p) < 20 || p[0]>>4 != 4 {
		return
	}
	h := int(p[0]&15) * 4
	size := int(binary.BigEndian.Uint16(p[2:4]))
	if h < 20 || size < h || size > len(p) {
		return
	}
	addr := p[16:20]
	if !outgoing {
		addr = p[12:16]
	}
	ip := netip.AddrFrom4([4]byte{addr[0], addr[1], addr[2], addr[3]}).String()
	proto := "IP"
	if p[9] == 6 {
		proto = "TCP"
	}
	if p[9] == 17 {
		proto = "UDP"
	}
	if p[9] == 1 {
		proto = "ICMP"
	}
	var port uint16
	if size >= h+4 && (p[9] == 6 || p[9] == 17) && binary.BigEndian.Uint16(p[6:8])&0x1fff == 0 {
		pos := h + 2
		if !outgoing {
			pos = h
		}
		port = binary.BigEndian.Uint16(p[pos : pos+2])
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.deadline.Load() != end || now.UnixNano() >= end {
		return
	}
	c.observeDNS(p, outgoing, now)
	if outgoing {
		c.observeTLS(p[:size], h, ip, now)
	}
	e := c.entries[ip]
	// A response alone isn't evidence of a newly opened destination.
	if e == nil {
		if !outgoing {
			return
		}
		if len(c.entries) >= TrafficLimit {
			c.truncated = true
			return
		}
		e = &TrafficEntry{IP: ip, Names: []string{}, Ports: []uint16{}, Protocols: []string{}, First: float64(now.UnixMilli()) / 1000}
		c.entries[ip] = e
	}
	e.Last = float64(now.UnixMilli()) / 1000
	if outgoing {
		e.Sent += uint64(size)
	} else {
		e.Received += uint64(size)
	}
	e.Protocols = addName(e.Protocols, proto, 4)
	if port != 0 && len(e.Ports) < 8 {
		found := false
		for _, v := range e.Ports {
			if v == port {
				found = true
			}
		}
		if !found {
			e.Ports = append(e.Ports, port)
		}
	}
	for _, n := range c.names[ip] {
		e.Names = addName(e.Names, n, 4)
	}
}

func (c *TrafficCollector) observeDNS(p []byte, outgoing bool, now time.Time) {
	key, wire, ok := packet(p, !outgoing)
	if !ok {
		return
	}
	var m dnsmessage.Message
	if m.Unpack(wire) != nil || m.OpCode != 0 || len(m.Questions) != 1 {
		return
	}
	q := m.Questions[0]
	if q.Type != dnsmessage.TypeA || q.Class != dnsmessage.ClassINET {
		return
	}
	host := strings.ToLower(q.Name.String())
	if outgoing {
		if m.Response {
			return
		}
		for k, v := range c.queries {
			if now.After(v.expires) {
				delete(c.queries, k)
			}
		}
		if len(c.queries) < 512 {
			c.queries[key] = question{host, q.Type, now.Add(30 * time.Second)}
		}
		return
	}
	pending, ok := c.queries[key]
	if !ok || !m.Response || m.Truncated || m.RCode != 0 || pending.name != host || now.After(pending.expires) {
		return
	}
	delete(c.queries, key)
	chain := map[string]bool{host: true}
	for i := 0; i < 16; i++ {
		changed := false
		for _, r := range m.Answers {
			if v, ok := r.Body.(*dnsmessage.CNAMEResource); ok && r.Header.Class == dnsmessage.ClassINET && chain[strings.ToLower(r.Header.Name.String())] {
				n := strings.ToLower(v.CNAME.String())
				if !chain[n] {
					chain[n] = true
					changed = true
				}
			}
		}
		if !changed {
			break
		}
	}
	for _, r := range m.Answers {
		v, ok := r.Body.(*dnsmessage.AResource)
		if !ok || r.Header.Class != dnsmessage.ClassINET || !chain[strings.ToLower(r.Header.Name.String())] {
			continue
		}
		ip := netip.AddrFrom4(v.A).String()
		if _, exists := c.names[ip]; !exists && len(c.names) >= 1024 {
			continue
		}
		n := strings.TrimSuffix(host, ".")
		c.names[ip] = addName(c.names[ip], n, 4)
		if e := c.entries[ip]; e != nil {
			e.Names = addName(e.Names, n, 4)
		}
	}
}
