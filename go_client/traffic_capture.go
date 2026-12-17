package main

import (
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	trafficCaptureDuration  = 2 * time.Minute
	trafficCaptureRetention = 10 * time.Minute
	trafficCaptureMax       = 256
)

var globalTrafficCapture = NewTrafficCapture()

type trafficAddress struct {
	IP        string   `json:"ip"`
	Names     []string `json:"names"`
	Protocols []string `json:"protocols"`
	Ports     []int    `json:"ports"`
	Sent      uint64   `json:"sent"`
	Received  uint64   `json:"received"`
}

type trafficSnapshot struct {
	Session   string           `json:"session"`
	Running   bool             `json:"running"`
	StartedAt int64            `json:"started_at"`
	Until     int64            `json:"until"`
	ExpiresAt int64            `json:"expires_at"`
	Truncated bool             `json:"truncated"`
	Entries   []trafficAddress `json:"entries"`
}

type trafficEntry struct {
	ip        string
	names     map[string]struct{}
	protocols map[string]struct{}
	ports     map[int]struct{}
	sent      uint64
	received  uint64
}

// TrafficCapture only sees IP headers and the first unencrypted protocol
// bytes. It never stores packet payloads. DNS answers and TLS ClientHello SNI
// are used only to label the corresponding remote IP address.
type TrafficCapture struct {
	// Serialize emissions without holding the packet lock during JSON or pipe I/O.
	publishMu sync.Mutex
	mu        sync.Mutex
	session   string
	running   atomic.Bool
	timer     *time.Timer
	dirty     bool
	startedAt time.Time
	until     time.Time
	expiresAt time.Time
	truncated bool
	entries   map[string]*trafficEntry
	dnsNames  map[string]map[string]struct{}
}

func NewTrafficCapture() *TrafficCapture {
	return &TrafficCapture{entries: map[string]*trafficEntry{}, dnsNames: map[string]map[string]struct{}{}}
}

func (t *TrafficCapture) Command(action string) {
	t.publishMu.Lock()
	defer t.publishMu.Unlock()
	t.mu.Lock()
	now := time.Now()
	switch action {
	case "start":
		t.session = randomCaptureID()
		t.running.Store(true)
		t.startedAt = now
		t.until = now.Add(trafficCaptureDuration)
		t.expiresAt = t.until.Add(trafficCaptureRetention)
		t.truncated = false
		t.entries = map[string]*trafficEntry{}
		t.dnsNames = map[string]map[string]struct{}{}
	case "stop":
		t.running.Store(false)
		if t.expiresAt.Before(now.Add(trafficCaptureRetention)) {
			t.expiresAt = now.Add(trafficCaptureRetention)
		}
	case "clear":
		t.running.Store(false)
		t.startedAt = time.Time{}
		t.until = time.Time{}
		t.expiresAt = time.Time{}
		t.truncated = false
		t.entries = map[string]*trafficEntry{}
		t.dnsNames = map[string]map[string]struct{}{}
	case "status":
	}
	snapshot := t.prepareSnapshotLocked(now)
	t.mu.Unlock()
	emitTrafficSnapshot(snapshot)
}

func (t *TrafficCapture) Observe(packet []byte, uplink bool) {
	if !t.running.Load() {
		return
	}
	meta, ok := parseTrafficPacket(packet, uplink)
	if !ok {
		return
	}
	t.mu.Lock()
	now := time.Now()
	if !t.running.Load() || !now.Before(t.until) {
		t.mu.Unlock()
		return
	}
	if !t.dirty {
		t.dirty = true
		t.scheduleLocked(now)
	}

	if meta.dns != nil {
		for ip, names := range meta.dns {
			set := t.dnsNames[ip]
			if set == nil {
				set = map[string]struct{}{}
				t.dnsNames[ip] = set
			}
			for _, name := range names {
				if name != "" {
					set[strings.ToLower(name)] = struct{}{}
				}
			}
			if e := t.entries[ip]; e != nil {
				for name := range set {
					e.names[name] = struct{}{}
				}
			}
		}
	}

	if meta.remoteIP == "" {
		t.mu.Unlock()
		return
	}
	e := t.entries[meta.remoteIP]
	if e == nil {
		if len(t.entries) >= trafficCaptureMax {
			t.truncated = true
			t.mu.Unlock()
			return
		}
		e = &trafficEntry{
			ip: meta.remoteIP, names: map[string]struct{}{},
			protocols: map[string]struct{}{}, ports: map[int]struct{}{},
		}
		t.entries[meta.remoteIP] = e
		for name := range t.dnsNames[meta.remoteIP] {
			e.names[name] = struct{}{}
		}
	}
	if meta.name != "" {
		e.names[strings.ToLower(meta.name)] = struct{}{}
	}
	e.protocols[meta.protocol] = struct{}{}
	if meta.port > 0 {
		e.ports[meta.port] = struct{}{}
	}
	if uplink {
		e.sent += uint64(len(packet))
	} else {
		e.received += uint64(len(packet))
	}
	t.mu.Unlock()
}

// One timer per session. With no changes only the stop and retention deadlines fire.
func (t *TrafficCapture) scheduleLocked(now time.Time) {
	if t.timer != nil {
		t.timer.Stop()
		t.timer = nil
	}
	deadline := t.expiresAt
	if t.running.Load() {
		deadline = t.until
		if next := now.Add(2 * time.Second); t.dirty && next.Before(deadline) {
			deadline = next
		}
	}
	if deadline.IsZero() {
		return
	}
	var timer *time.Timer
	timer = time.AfterFunc(time.Until(deadline), func() {
		t.publishMu.Lock()
		defer t.publishMu.Unlock()
		t.mu.Lock()
		if t.timer != timer {
			t.mu.Unlock()
			return
		}
		snapshot := t.prepareSnapshotLocked(time.Now())
		t.mu.Unlock()
		emitTrafficSnapshot(snapshot)
	})
	t.timer = timer
}

func (t *TrafficCapture) prepareSnapshotLocked(now time.Time) trafficSnapshot {
	if !now.Before(t.until) {
		t.running.Store(false)
	}
	if !t.expiresAt.IsZero() && !now.Before(t.expiresAt) {
		t.entries = map[string]*trafficEntry{}
		t.dnsNames = map[string]map[string]struct{}{}
		t.expiresAt = time.Time{}
		t.truncated = false
	}
	t.dirty = false
	t.scheduleLocked(now)
	return t.snapshotLocked(now)
}

func (t *TrafficCapture) snapshotLocked(now time.Time) trafficSnapshot {
	entries := make([]trafficAddress, 0, len(t.entries))
	for _, e := range t.entries {
		names := stringSet(e.names)
		protocols := stringSet(e.protocols)
		ports := make([]int, 0, len(e.ports))
		for p := range e.ports {
			ports = append(ports, p)
		}
		sort.Ints(ports)
		entries = append(entries, trafficAddress{
			IP: e.ip, Names: names, Protocols: protocols, Ports: ports,
			Sent: e.sent, Received: e.received,
		})
	}
	sort.Slice(entries, func(i, j int) bool {
		return entries[i].Sent+entries[i].Received > entries[j].Sent+entries[j].Received
	})
	return trafficSnapshot{
		Session: t.session, Running: t.running.Load(),
		StartedAt: unixSeconds(t.startedAt), Until: unixSeconds(t.until),
		ExpiresAt: unixSeconds(t.expiresAt), Truncated: t.truncated, Entries: entries,
	}
}

func emitTrafficSnapshot(snapshot trafficSnapshot) {
	if encoded, err := json.Marshal(snapshot); err == nil {
		fmt.Printf("TRAFFIC_CAPTURE|%s\n", encoded)
	}
}

func randomCaptureID() string {
	b := make([]byte, 8)
	if _, err := rand.Read(b); err != nil {
		return fmt.Sprintf("%x", time.Now().UnixNano())
	}
	return hex.EncodeToString(b)
}

func unixSeconds(v time.Time) int64 {
	if v.IsZero() {
		return 0
	}
	return v.Unix()
}

func stringSet(set map[string]struct{}) []string {
	values := make([]string, 0, len(set))
	for value := range set {
		values = append(values, value)
	}
	sort.Strings(values)
	return values
}

type packetTrafficMeta struct {
	remoteIP string
	protocol string
	port     int
	name     string
	dns      map[string][]string
}

func parseTrafficPacket(packet []byte, uplink bool) (packetTrafficMeta, bool) {
	var out packetTrafficMeta
	if len(packet) < 20 || packet[0]>>4 != 4 {
		return out, false
	}
	ihl := int(packet[0]&0x0f) * 4
	if ihl < 20 || len(packet) < ihl {
		return out, false
	}
	src, dst := net.IP(packet[12:16]).String(), net.IP(packet[16:20]).String()
	if uplink {
		out.remoteIP = dst
	} else {
		out.remoteIP = src
	}
	protocol := packet[9]
	if protocol != 6 && protocol != 17 {
		out.protocol = fmt.Sprintf("IP-%d", protocol)
		return out, true
	}
	if len(packet) < ihl+4 {
		return out, false
	}
	srcPort := int(binary.BigEndian.Uint16(packet[ihl : ihl+2]))
	dstPort := int(binary.BigEndian.Uint16(packet[ihl+2 : ihl+4]))
	if uplink {
		out.port = dstPort
	} else {
		out.port = srcPort
	}
	if protocol == 17 {
		out.protocol = "UDP"
		if len(packet) >= ihl+8 && (srcPort == 53 || dstPort == 53) {
			out.dns = parseDNSAnswers(packet[ihl+8:])
		}
		return out, true
	}
	out.protocol = "TCP"
	tcpHeader := int(packet[ihl+12]>>4) * 4
	if tcpHeader >= 20 && len(packet) > ihl+tcpHeader && uplink {
		out.name = parseTLSSNI(packet[ihl+tcpHeader:])
	}
	return out, true
}

func parseDNSAnswers(msg []byte) map[string][]string {
	result := map[string][]string{}
	if len(msg) < 12 || msg[2]&0x80 == 0 {
		return result
	}
	questions := int(binary.BigEndian.Uint16(msg[4:6]))
	answers := int(binary.BigEndian.Uint16(msg[6:8]))
	off := 12
	query := ""
	for i := 0; i < questions; i++ {
		name, next, ok := decodeDNSName(msg, off, 0)
		if !ok || next+4 > len(msg) {
			return result
		}
		if query == "" {
			query = name
		}
		off = next + 4
	}
	for i := 0; i < answers && off < len(msg); i++ {
		name, next, ok := decodeDNSName(msg, off, 0)
		if !ok || next+10 > len(msg) {
			break
		}
		typ := binary.BigEndian.Uint16(msg[next : next+2])
		rdlen := int(binary.BigEndian.Uint16(msg[next+8 : next+10]))
		rdata := next + 10
		if rdata+rdlen > len(msg) {
			break
		}
		if typ == 1 && rdlen == 4 {
			ip := net.IP(msg[rdata : rdata+4]).String()
			label := query
			if name != "" {
				label = name
			}
			if label != "" {
				result[ip] = append(result[ip], label)
			}
		}
		off = rdata + rdlen
	}
	return result
}

func decodeDNSName(msg []byte, offset, depth int) (string, int, bool) {
	if depth > 8 || offset >= len(msg) {
		return "", offset, false
	}
	labels := []string{}
	next := offset
	jumped := false
	for offset < len(msg) {
		length := int(msg[offset])
		if length == 0 {
			offset++
			if !jumped {
				next = offset
			}
			return strings.Join(labels, "."), next, true
		}
		if length&0xc0 == 0xc0 {
			if offset+1 >= len(msg) {
				return "", next, false
			}
			ptr := ((length & 0x3f) << 8) | int(msg[offset+1])
			part, _, ok := decodeDNSName(msg, ptr, depth+1)
			if !ok {
				return "", next, false
			}
			if part != "" {
				labels = append(labels, part)
			}
			if !jumped {
				next = offset + 2
			}
			jumped = true
			return strings.Join(labels, "."), next, true
		}
		if length > 63 || offset+1+length > len(msg) {
			return "", next, false
		}
		labels = append(labels, string(msg[offset+1:offset+1+length]))
		offset += 1 + length
		if !jumped {
			next = offset
		}
	}
	return "", next, false
}

func parseTLSSNI(data []byte) string {
	if len(data) < 9 || data[0] != 0x16 || data[5] != 0x01 {
		return ""
	}
	recordLen := int(binary.BigEndian.Uint16(data[3:5]))
	if recordLen+5 > len(data) {
		return ""
	}
	off := 9
	if off+2+32 > len(data) {
		return ""
	}
	off += 2 + 32
	if off >= len(data) {
		return ""
	}
	sessionLen := int(data[off])
	off++
	off += sessionLen
	if off+2 > len(data) {
		return ""
	}
	cipherLen := int(binary.BigEndian.Uint16(data[off : off+2]))
	off += 2 + cipherLen
	if off >= len(data) {
		return ""
	}
	compressionLen := int(data[off])
	off++
	off += compressionLen
	if off+2 > len(data) {
		return ""
	}
	extLen := int(binary.BigEndian.Uint16(data[off : off+2]))
	off += 2
	end := off + extLen
	if end > len(data) {
		return ""
	}
	for off+4 <= end {
		typ := binary.BigEndian.Uint16(data[off : off+2])
		length := int(binary.BigEndian.Uint16(data[off+2 : off+4]))
		off += 4
		if off+length > end {
			return ""
		}
		if typ == 0 && length >= 5 {
			list := data[off : off+length]
			nameLen := int(binary.BigEndian.Uint16(list[3:5]))
			if list[2] == 0 && 5+nameLen <= len(list) {
				return strings.ToLower(string(list[5 : 5+nameLen]))
			}
		}
		off += length
	}
	return ""
}
