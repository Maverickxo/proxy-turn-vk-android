package main

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"sync"
	"sync/atomic"
	"time"

	"github.com/cacggghp/vk-turn-proxy/pkg/dnsbypass"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/tun"
)

// Android keeps one interface throughout the session. A second protocol
// variant adds a domain policy. Mode 3 keeps the same UID-checked socket
// for ordered replacement of the optional RU subnet list.
func receiveTun(path string) (tun.Device, error) {
	ln, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		return nil, err
	}
	defer ln.Close()
	c, err := ln.AcceptUnix()
	if err != nil {
		return nil, err
	}
	handedOff := false
	defer func() {
		if !handedOff {
			c.Close()
		}
	}()
	if err := checkTunPeer(c); err != nil {
		return nil, err
	}
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	mode, dev, err := receiveDevice(c)
	if err != nil {
		return nil, err
	}
	if dev == nil {
		return nil, errors.New("missing initial TUN")
	}
	if mode == 1 {
		return dev, nil
	}
	cfg, err := readRoutePolicy(c, mode)
	if err != nil {
		dev.Close()
		return nil, err
	}
	r := wrapRoutes(dev, cfg)
	if mode == 3 {
		if cfg.Routes == nil || !r.replaceRemote(cfg.Routes) {
			r.Close()
			return nil, errors.New("invalid initial route snapshot")
		}
		c.SetReadDeadline(time.Time{})
		r.updates = c
		handedOff = true
	}
	return r, nil
}

func readRoutePolicy(c io.Reader, mode byte) (routePolicy, error) {
	var size uint32
	var err error
	if mode == 3 {
		err = binary.Read(c, binary.BigEndian, &size)
	} else {
		var n uint16
		err = binary.Read(c, binary.BigEndian, &n)
		size = uint32(n)
	}
	if err != nil || size == 0 || size > 256*1024 {
		return routePolicy{}, errors.New("invalid routing options")
	}
	data := make([]byte, size)
	if _, err = io.ReadFull(c, data); err != nil {
		return routePolicy{}, err
	}
	var cfg routePolicy
	if json.Unmarshal(data, &cfg) != nil || cfg.MTU < 576 || cfg.MTU > 65535 || len(cfg.Suffixes) == 0 {
		return routePolicy{}, errors.New("invalid domain routing policy")
	}
	return cfg, nil
}

// The received descriptor is owned only by the native TUN. Kotlin keeps its
// own descriptor and can hand it to another process on a transport restart.
func receiveDevice(c *net.UnixConn) (byte, tun.Device, error) {
	var b [1]byte
	oob := make([]byte, unix.CmsgSpace(4))
	n, m, flags, _, err := c.ReadMsgUnix(b[:], oob)
	if err != nil {
		return 0, nil, err
	}
	msgs, err := unix.ParseSocketControlMessage(oob[:m])
	if err != nil || len(msgs) != 1 {
		return 0, nil, errors.New("missing TUN descriptor")
	}
	fds, err := unix.ParseUnixRights(&msgs[0])
	if err != nil || len(fds) != 1 || flags&unix.MSG_CTRUNC != 0 || n != 1 || (b[0] != 1 && b[0] != 2 && b[0] != 3) {
		for _, fd := range fds {
			unix.Close(fd)
		}
		return 0, nil, errors.New("invalid TUN descriptor")
	}
	file := os.NewFile(uintptr(fds[0]), "android-tun")
	defer file.Close()
	dup, err := unix.Dup(fds[0])
	if err != nil {
		return 0, nil, err
	}
	dev, _, err := createUnmonitoredTUNFromFD(dup, file)
	if err != nil {
		return 0, nil, err
	}
	return b[0], dev, nil
}

type routePolicy struct {
	MTU       int
	Suffixes  []string
	Protected []netip.Addr
	Routes    []netip.Prefix
}

// Never replace the Android TUN in response to DNS: re-establish can briefly
// remove the default VPN route for unrelated sockets on some Android builds.
type routeTun struct {
	tun.Device
	cfg      routePolicy
	observer *dnsbypass.Observer
	updates  net.Conn
	remote   atomic.Pointer[routeTable]
	learned  atomic.Pointer[map[netip.Addr]bool]
	mu       sync.Mutex
	direct   *directStack
	closed   bool
	// Written only by the single WireGuard TUN reader.
	flows map[[12]byte]time.Time
}

func wrapRoutes(dev tun.Device, cfg routePolicy) *routeTun {
	r := &routeTun{Device: dev, cfg: cfg, flows: make(map[[12]byte]time.Time)}
	r.observer = dnsbypass.NewWithOverflowPolicy(cfg.Suffixes, true, r.apply)
	return r
}

var unsafeRanges = []netip.Prefix{
	netip.MustParsePrefix("0.0.0.0/8"), netip.MustParsePrefix("100.64.0.0/10"),
	netip.MustParsePrefix("192.0.0.0/24"), netip.MustParsePrefix("198.18.0.0/15"), netip.MustParsePrefix("224.0.0.0/3"),
}

func (r *routeTun) permitted(ip netip.Addr) bool {
	if !ip.Is4() || !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsLoopback() {
		return false
	}
	for _, addr := range r.cfg.Protected {
		if addr == ip {
			return false
		}
	}
	for _, prefix := range unsafeRanges {
		if prefix.Contains(ip) {
			return false
		}
	}
	return true
}
func (r *routeTun) apply(routes []string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed || len(routes) > dnsbypass.MaxAddresses {
		return false
	}
	next := make(map[netip.Addr]bool, len(routes))
	for _, route := range routes {
		prefix, err := netip.ParsePrefix(route)
		if err == nil && prefix.Bits() == 32 && r.permitted(prefix.Addr()) {
			next[prefix.Addr()] = true
		}
	}
	if len(next) > 0 && r.direct == nil {
		var err error
		r.direct, err = newDirectStack(r.Device, r.cfg.MTU)
		if err != nil {
			return false
		}
	}
	r.learned.Store(&next)
	fmt.Printf("SHADOW_DIRECT|%d\n", len(next))
	return true
}

// New TCP connections use the learned path. An in-flight TLS connection
// must stay on the path used by its SYN even when its own SNI adds a rule.
func (r *routeTun) forward(p []byte) bool {
	ips := r.learned.Load()
	if len(p) < 28 || p[0]>>4 != 4 {
		return false
	}
	dst := netip.AddrFrom4([4]byte(p[16:20]))
	match := (ips != nil && (*ips)[dst]) || r.remote.Load().contains(dst)
	if !match && (p[9] != 6 || len(r.flows) == 0) {
		return false
	}
	h := int(p[0]&15) * 4
	if h < 20 || len(p) < h+8 || binary.BigEndian.Uint16(p[2:4]) != uint16(len(p)) || binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 {
		return false
	}
	if binary.BigEndian.Uint16(p[h+2:]) == 53 {
		return false
	}
	switch p[9] {
	case 6:
		if len(p) < h+20 {
			return false
		}
		var key [12]byte
		copy(key[:], p[12:20])
		copy(key[8:], p[h:h+4])
		syn := p[h+13]&0x12 == 2
		if syn && !match {
			delete(r.flows, key)
			return false
		}
		if !syn && r.flows[key].IsZero() {
			return false
		}
		now := time.Now()
		if syn && len(r.flows) >= 2048 {
			for k, last := range r.flows {
				if now.Sub(last) > 2*time.Minute {
					delete(r.flows, k)
				}
			}
			if len(r.flows) >= 2048 {
				return false
			}
		}
		r.flows[key] = now
		if p[h+13]&4 != 0 {
			delete(r.flows, key)
		}
	case 17:
	default:
		return false
	}
	r.direct.inject(p)
	return true
}

func (r *routeTun) Read(bufs [][]byte, sizes []int, off int) (int, error) {
	for {
		n, err := r.Device.Read(bufs, sizes, off)
		kept := 0
		for i := 0; i < n; i++ {
			p := bufs[i][off : off+sizes[i]]
			r.observer.Query(p)
			r.observer.TLS(p)
			if r.forward(p) {
				continue
			}
			if kept != i {
				copy(bufs[kept][off:], p)
				sizes[kept] = len(p)
			}
			kept++
		}
		if kept > 0 || err != nil {
			return kept, err
		}
	}
}
func (r *routeTun) Write(bufs [][]byte, off int) (int, error) {
	for _, b := range bufs {
		r.observer.Answer(b[off:])
	}
	return r.Device.Write(bufs, off)
}
func (r *routeTun) Close() error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed {
		return nil
	}
	r.closed = true
	if r.updates != nil {
		r.updates.Close()
	}
	err := r.Device.Close()
	if r.direct != nil {
		r.direct.close()
	}
	return err
}
