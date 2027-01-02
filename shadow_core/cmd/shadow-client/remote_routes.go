package main

import (
	"encoding/binary"
	"encoding/json"
	"io"
	"net/netip"
	"sort"
	"time"
)

// The replaceable part of the RU list never enters Android's immutable
// excludeRoute table. A removed subnet must stop matching on the same TUN.
type ipSpan struct{ start, end uint32 }
type routeTable []ipSpan

func ipv4Number(ip netip.Addr) uint32 {
	b := ip.As4()
	return binary.BigEndian.Uint32(b[:])
}

func (t *routeTable) contains(ip netip.Addr) bool {
	if t == nil || !ip.Is4() {
		return false
	}
	v := ipv4Number(ip)
	i := sort.Search(len(*t), func(i int) bool { return (*t)[i].end >= v })
	return i < len(*t) && (*t)[i].start <= v
}

var localRanges = []netip.Prefix{
	netip.MustParsePrefix("10.0.0.0/8"), netip.MustParsePrefix("127.0.0.0/8"),
	netip.MustParsePrefix("169.254.0.0/16"), netip.MustParsePrefix("172.16.0.0/12"),
	netip.MustParsePrefix("192.168.0.0/16"),
}

func (r *routeTun) replaceRemote(routes []netip.Prefix) bool {
	if len(routes) > 4096 {
		return false
	}
	table := make(routeTable, 0, len(routes))
	for _, p := range routes {
		if !p.Addr().Is4() || p.Bits() <= 0 || p != p.Masked() || !r.permitted(p.Addr()) {
			return false
		}
		for _, addr := range r.cfg.Protected {
			if p.Contains(addr) {
				return false
			}
		}
		for _, blocked := range localRanges {
			if p.Overlaps(blocked) {
				return false
			}
		}
		for _, blocked := range unsafeRanges {
			if p.Overlaps(blocked) {
				return false
			}
		}
		start := ipv4Number(p.Addr())
		table = append(table, ipSpan{start, start | (^uint32(0) >> p.Bits())})
	}
	sort.Slice(table, func(i, j int) bool { return table[i].start < table[j].start })
	merged := table[:0]
	for _, span := range table {
		if n := len(merged); n > 0 && span.start <= merged[n-1].end {
			merged[n-1].end = max(merged[n-1].end, span.end)
		} else {
			merged = append(merged, span)
		}
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed {
		return false
	}
	if len(merged) > 0 && r.direct == nil {
		stack, err := newDirectStack(r.Device, r.cfg.MTU)
		if err != nil {
			return false
		}
		r.direct = stack
	}
	r.remote.Store(&merged)
	return true
}

// One UID-checked socket per TUN handoff. Frames are ordered, with only one
// outstanding request. EOF, timeout or a bad frame keeps the last good table.
func (r *routeTun) serveUpdates() {
	c := r.updates
	defer c.Close()
	count := int32(len(r.cfg.Routes))
	for {
		c.SetWriteDeadline(time.Now().Add(4 * time.Second))
		if binary.Write(c, binary.BigEndian, count) != nil {
			return
		}
		var n uint32
		if binary.Read(c, binary.BigEndian, &n) != nil || n < 2 || n > 128*1024 {
			return
		}
		data := make([]byte, n)
		c.SetReadDeadline(time.Now().Add(5 * time.Second))
		if _, err := io.ReadFull(c, data); err != nil {
			return
		}
		c.SetReadDeadline(time.Time{})
		var routes []netip.Prefix
		count = -1
		if json.Unmarshal(data, &routes) == nil && routes != nil && r.replaceRemote(routes) {
			count = int32(len(routes))
		}
	}
}
