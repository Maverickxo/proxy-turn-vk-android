// Package dnsbypass implements experimental DNS-learned IPv4 exclusions.
// It learns from ordinary UDP DNS and falls back to a visible TLS ClientHello
// when iOS reuses a cached answer. DoH, ECH, QUIC and IPv6 are deliberately
// not guessed. Learned IPs last one session.
package dnsbypass

import (
	"bytes"
	"encoding/binary"
	"net/netip"
	"sort"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

const MaxAddresses = 256

type question struct {
	name    string
	typ     dnsmessage.Type
	expires time.Time
}

type Observer struct {
	mu            sync.Mutex
	suffixes      []string
	pending       map[string]question
	addresses     map[string]bool
	hellos        map[string]*tlsProbe
	allowOverflow bool
	// Apply must acknowledge the installed routes BEFORE the DNS answer is
	// released. False drops that answer (the resolver can retry), never claims
	// an exclusion that was not installed. Calls are serialized and bounded
	// by the platform adapter. The list is cumulative until disconnect.
	apply func([]string) bool
}

func New(suffixes []string, apply func([]string) bool) *Observer {
	return NewWithOverflowPolicy(suffixes, false, apply)
}

func NewWithOverflowPolicy(suffixes []string, allowOverflow bool, apply func([]string) bool) *Observer {
	return &Observer{suffixes: suffixes, pending: map[string]question{}, addresses: map[string]bool{}, hellos: map[string]*tlsProbe{}, allowOverflow: allowOverflow, apply: apply}
}

func Matches(host, suffix string) bool {
	host = strings.TrimSuffix(strings.ToLower(host), ".")
	suffix = strings.TrimSuffix(strings.ToLower(suffix), ".")
	if strings.HasPrefix(suffix, "domain:") {
		suffix = strings.TrimPrefix(suffix, "domain:")
		return suffix != "" && (host == suffix || strings.HasSuffix(host, "."+suffix))
	}
	return suffix != "" && strings.HasSuffix(host, "."+suffix)
}

// Only complete IPv4 UDP datagrams. Fragmented/other traffic is untouched.
func packet(p []byte, response bool) (string, []byte, bool) {
	if len(p) < 28 || p[0]>>4 != 4 || p[9] != 17 {
		return "", nil, false
	}
	h := int(p[0]&15) * 4
	total := int(binary.BigEndian.Uint16(p[2:4]))
	if h < 20 || total > len(p) || total < h+8 || binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 {
		return "", nil, false
	}
	u := p[h:total]
	n := int(binary.BigEndian.Uint16(u[4:6]))
	if n < 20 || n > len(u) {
		return "", nil, false
	}
	if response {
		if binary.BigEndian.Uint16(u[:2]) != 53 {
			return "", nil, false
		}
		return string(p[16:20]) + string(p[12:16]) + string(u[2:4]) + string(u[8:10]), u[8:n], true
	}
	if binary.BigEndian.Uint16(u[2:4]) != 53 {
		return "", nil, false
	}
	return string(p[12:16]) + string(p[16:20]) + string(u[:2]) + string(u[8:10]), u[8:n], true
}

func (o *Observer) Query(p []byte) {
	key, wire, ok := packet(p, false)
	if !ok {
		return
	}
	var m dnsmessage.Message
	if m.Unpack(wire) != nil || m.Response || m.OpCode != 0 || len(m.Questions) != 1 {
		return
	}
	q := m.Questions[0]
	if q.Class != dnsmessage.ClassINET || q.Type != dnsmessage.TypeA {
		return
	}
	name := strings.ToLower(q.Name.String())
	matched := false
	for _, s := range o.suffixes {
		if Matches(name, s) {
			matched = true
			break
		}
	}
	if !matched {
		return
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	now := time.Now()
	for k, v := range o.pending {
		if now.After(v.expires) {
			delete(o.pending, k)
		}
	}
	if len(o.pending) >= 256 {
		return
	}
	o.pending[key] = question{name, q.Type, now.Add(30 * time.Second)}
}

// TLS is the fallback for iOS DNS-cache hits. By the time a ClientHello is
// visible its TCP handshake used the tunnel; installing the exclusion changes
// the route, that connection is retried by the client, and the retry goes
// directly. ECH/QUIC stay inside the VPN rather than being guessed.
func (o *Observer) TLS(p []byte) bool {
	if len(p) < 40 || p[0]>>4 != 4 || p[9] != 6 || binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 {
		return true
	}
	h := int(p[0]&15) * 4
	size := int(binary.BigEndian.Uint16(p[2:4]))
	if h < 20 || size < h+20 || size > len(p) {
		return true
	}
	t := p[h:size]
	n := int(t[12]>>4) * 4
	if n < 20 || n > len(t) {
		return true
	}
	key := string(p[12:20]) + string(t[:4])
	now := time.Now()
	o.mu.Lock()
	defer o.mu.Unlock()
	for k, v := range o.hellos {
		if !now.Before(v.expires) {
			delete(o.hellos, k)
		}
	}
	if t[13]&0x07 != 0 {
		delete(o.hellos, key)
		return true
	}
	data := t[n:]
	if len(data) == 0 {
		return true
	}
	seq := binary.BigEndian.Uint32(t[4:8])
	v := o.hellos[key]
	if v == nil {
		if data[0] != 22 || len(o.hellos) >= maxHelloProbes {
			return true
		}
		v = &tlsProbe{seq: seq, expires: now.Add(5 * time.Second)}
		o.hellos[key] = v
	}
	offset := int(int32(seq - v.seq))
	if offset < 0 || offset > len(v.data) || offset+len(data) > maxHelloBytes {
		delete(o.hellos, key)
		return true
	}
	overlap := min(len(data), len(v.data)-offset)
	if !bytes.Equal(v.data[offset:offset+overlap], data[:overlap]) {
		delete(o.hellos, key)
		return true
	}
	v.data = append(v.data, data[overlap:]...)
	host, done := tlsServerName(v.data)
	if !done {
		return true
	}
	delete(o.hellos, key)
	if host == "" {
		return true
	}
	matched := false
	for _, suffix := range o.suffixes {
		if Matches(host, suffix) {
			matched = true
			break
		}
	}
	if !matched {
		return true
	}
	ip := netip.AddrFrom4([4]byte{p[16], p[17], p[18], p[19]})
	if !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
		return true
	}
	route := ip.String() + "/32"
	if o.addresses[route] {
		return true
	}
	if len(o.addresses) >= MaxAddresses {
		return o.allowOverflow
	}
	next := make(map[string]bool, len(o.addresses)+1)
	for existing := range o.addresses {
		next[existing] = true
	}
	next[route] = true
	list := make([]string, 0, len(next))
	for value := range next {
		list = append(list, value)
	}
	sort.Strings(list)
	if o.apply == nil || !o.apply(list) {
		return false
	}
	o.addresses = next
	return true
}

// Answer returns false only when an observed matching answer needed routes
// which could not be installed. Unrelated/malformed traffic is not modified.
func (o *Observer) Answer(p []byte) bool {
	key, wire, ok := packet(p, true)
	if !ok {
		return true
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	q, found := o.pending[key]
	if !found || time.Now().After(q.expires) {
		return true
	}
	var m dnsmessage.Message
	if m.Unpack(wire) != nil || !m.Response || m.OpCode != 0 || m.Truncated || m.RCode != 0 || len(m.Questions) != 1 {
		return true
	}
	mq := m.Questions[0]
	if strings.ToLower(mq.Name.String()) != q.name || mq.Type != q.typ || mq.Class != dnsmessage.ClassINET {
		return true
	}
	// Follow only the answer's CNAME chain. Unrelated additional records must
	// not be able to install arbitrary bypass routes.
	names := map[string]bool{q.name: true}
	for i := 0; i < 16; i++ {
		changed := false
		for _, a := range m.Answers {
			if c, ok := a.Body.(*dnsmessage.CNAMEResource); ok && a.Header.Class == dnsmessage.ClassINET && names[strings.ToLower(a.Header.Name.String())] {
				n := strings.ToLower(c.CNAME.String())
				if !names[n] {
					names[n] = true
					changed = true
				}
			}
		}
		if !changed {
			break
		}
	}
	next := make(map[string]bool, len(o.addresses))
	for ip := range o.addresses {
		next[ip] = true
	}
	for _, a := range m.Answers {
		v, ok := a.Body.(*dnsmessage.AResource)
		if !ok || a.Header.Class != dnsmessage.ClassINET || !names[strings.ToLower(a.Header.Name.String())] {
			continue
		}
		ip := netip.AddrFrom4(v.A)
		// DNS rebinding must not expand the physical LAN/loopback exclusions.
		if !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
			continue
		}
		next[ip.String()+"/32"] = true
	}
	if len(next) > MaxAddresses {
		if o.allowOverflow {
			delete(o.pending, key)
			return true
		}
		return false
	}
	if len(next) > len(o.addresses) {
		list := make([]string, 0, len(next))
		for ip := range next {
			list = append(list, ip)
		}
		sort.Strings(list)
		if o.apply == nil || !o.apply(list) {
			return false
		}
		o.addresses = next
	}
	delete(o.pending, key)
	return true
}
