package main

import (
	"context"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"

	"github.com/cacggghp/vk-turn-proxy/pkg/dnsbypass"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

func TestRussianSuffixBoundaries(t *testing.T) {
	for host, want := range map[string]bool{"foo.ru": true, "bar.foo.ru.": true, "ru.example.org": false, "guru": false, "example.com": false} {
		if dnsbypass.Matches(host, "domain:ru") != want {
			t.Error(host)
		}
	}
}

func TestRoutePolicyProtectsOtherDestinations(t *testing.T) {
	r := wrapRoutes(nil, routePolicy{Protected: []netip.Addr{netip.MustParseAddr("8.8.8.8")}})
	for _, ip := range []string{"127.0.0.1", "10.0.1.1", "169.254.169.254", "8.8.8.8", "198.18.1.3", "100.64.1.1", "224.2.3.4", "::1"} {
		if r.permitted(netip.MustParseAddr(ip)) {
			t.Error(ip)
		}
	}
	if !r.permitted(netip.MustParseAddr("203.0.113.8")) {
		t.Fatal("public route unexpectedly rejected")
	}
	r.apply([]string{"10.0.0.1/32", "8.8.8.8/32", "8.8.8.0/24"})
	if len(*r.learned.Load()) != 0 || r.direct != nil {
		t.Fatal("unsafe addresses accepted")
	}
}

func TestStableTunSplit(t *testing.T) {
	testTunSplit(t, "learned")
}

func TestRemoteTunSplit(t *testing.T) {
	testTunSplit(t, "github")
}

func testTunSplit(t *testing.T, source string) {
	for _, network := range []string{"tcp", "udp"} {
		t.Run(network, func(t *testing.T) {
			dev, n, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.0.0.1")}, nil, 1280)
			if err != nil {
				t.Fatal(err)
			}
			r := wrapRoutes(dev, routePolicy{MTU: 1280})
			defer r.Close()
			if source == "github" {
				if !r.replaceRemote([]netip.Prefix{netip.MustParsePrefix("203.0.113.8/32")}) {
					t.Fatal("github install")
				}
			} else if !r.apply([]string{"203.0.113.8/32"}) {
				t.Fatal("install")
			}
			r.direct.dial = func(_ context.Context, proto, addr string) (net.Conn, error) {
				if proto != network || addr != "203.0.113.8:443" {
					t.Errorf("unexpected destination %s %s", proto, addr)
					return nil, io.EOF
				}
				a, b := net.Pipe()
				go func() { defer b.Close(); io.Copy(b, b) }()
				return a, nil
			}
			// No external network. The netstack TUN acts as an app, returning every
			// non-excluded packet to the ordinary WireGuard reader for inspection.
			received := make(chan netip.Addr, 10)
			go func() {
				b := make([]byte, 65535)
				sz := []int{0}
				for {
					count, err := r.Read([][]byte{b}, sz, 16)
					if err != nil {
						return
					}
					if count == 1 {
						received <- netip.AddrFrom4([4]byte(b[32:36]))
					}
				}
			}()
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			var conn net.Conn
			dest := netip.MustParseAddrPort("203.0.113.8:443")
			if network == "tcp" {
				conn, err = n.DialContextTCPAddrPort(ctx, dest)
			} else {
				conn, err = n.DialUDPAddrPort(netip.AddrPort{}, dest)
			}
			if err != nil {
				t.Fatal(err)
			}
			defer conn.Close()
			conn.SetDeadline(time.Now().Add(3 * time.Second))
			if _, err = conn.Write([]byte("direct")); err != nil {
				t.Fatal(err)
			}
			buf := make([]byte, 6)
			if _, err = io.ReadFull(conn, buf); err != nil || string(buf) != "direct" {
				t.Fatalf("reply %q, err %v", buf, err)
			}
			targets := []string{"203.0.113.9:443", "203.0.113.8:53"}
			if source == "github" {
				if !r.replaceRemote([]netip.Prefix{netip.MustParsePrefix("203.0.113.64/26")}) {
					t.Fatal("withdrawal")
				}
				targets = append(targets, "203.0.113.8:444")
				if network == "tcp" {
					if _, err = conn.Write([]byte("second")); err != nil {
						t.Fatal(err)
					}
					if _, err = io.ReadFull(conn, buf); err != nil || string(buf) != "second" {
						t.Fatal("existing TCP flow interrupted")
					}
				}
			}
			for _, target := range targets {
				addr := netip.MustParseAddrPort(target)
				other, err := n.DialUDPAddrPort(netip.AddrPort{}, addr)
				if err != nil {
					t.Fatal(err)
				}
				_, err = other.Write([]byte("vpn"))
				other.Close()
				if err != nil {
					t.Fatal(err)
				}
				select {
				case got := <-received:
					if got != addr.Addr() {
						t.Fatalf("unexpected VPN destination %v", got)
					}
				case <-ctx.Done():
					t.Fatal("missing VPN packet")
				}
			}
		})
	}
}
