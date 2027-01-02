package main

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"sync"
	"testing"
	"time"

	"golang.zx2c4.com/wireguard/tun/netstack"
)

func testRouteTun(t *testing.T) *routeTun {
	t.Helper()
	dev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.0.0.1")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	r := wrapRoutes(dev, routePolicy{MTU: 1280, Protected: []netip.Addr{netip.MustParseAddr("1.1.1.1")}})
	t.Cleanup(func() { r.Close() })
	return r
}

func TestRouteFramesAndLiveReplacement(t *testing.T) {
	r := testRouteTun(t)
	server, client := net.Pipe()
	defer client.Close()
	client.SetDeadline(time.Now().Add(5 * time.Second))
	r.updates = server
	go r.serveUpdates()
	ack := func(want int32) {
		t.Helper()
		var result int32
		if err := binary.Read(client, binary.BigEndian, &result); err != nil || result != want {
			t.Fatalf("expected %d, got %d: %v", want, result, err)
		}
	}
	send := func(text string, want int32) {
		t.Helper()
		if err := binary.Write(client, binary.BigEndian, uint32(len(text))); err != nil {
			t.Fatal(err)
		}
		if _, err := client.Write([]byte(text)); err != nil {
			t.Fatal(err)
		}
		ack(want)
	}
	has := func(ip string) bool { return r.remote.Load().contains(netip.MustParseAddr(ip)) }
	ack(0)
	send(`["203.0.113.8/32","203.0.113.0/25","203.0.113.0/24","198.51.100.0/27"]`, 4)
	if !has("203.0.113.255") || !has("198.51.100.31") || has("198.51.100.32") || has("203.0.114.0") {
		t.Fatal("range boundary")
	}
	for _, bad := range []string{"1.1.0.0/16", "10.0.0.0/8", "8.0.0.0/5", "0.0.0.0/0", "127.0.0.1/32", "::/0", "203.0.113.4/24", "invalid"} {
		send(fmt.Sprintf(`["203.0.112.0/24",%q]`, bad), -1)
		if !has("203.0.113.8") || has("203.0.112.1") {
			t.Fatal("invalid update was partially applied")
		}
	}
	send("null", -1)
	if !r.apply([]string{"203.0.113.4/32"}) {
		t.Fatal("learned rule rejected")
	}
	send(`["198.51.100.32/27"]`, 1)
	if has("203.0.113.8") || !has("198.51.100.32") || !(*r.learned.Load())[netip.MustParseAddr("203.0.113.4")] {
		t.Fatal("wrong rule replaced")
	}
	send("[]", 0)
	if has("198.51.100.32") {
		t.Fatal("withdrawal failed")
	}
}

func TestRoutePolicyFullSnapshotAndLegacy(t *testing.T) {
	cfg := routePolicy{MTU: 1280, Suffixes: []string{"domain:ru"}}
	for _, mode := range []byte{2, 3} {
		if mode == 3 {
			for i := 0; i < 4096; i++ {
				cfg.Routes = append(cfg.Routes, netip.MustParsePrefix(fmt.Sprintf("203.%d.%d.128/25", 128+i/256, i%256)))
			}
		}
		raw, err := json.Marshal(cfg)
		if err != nil {
			t.Fatal(err)
		}
		var b bytes.Buffer
		if mode == 2 {
			binary.Write(&b, binary.BigEndian, uint16(len(raw)))
		} else {
			if len(raw) <= 65535 {
				t.Fatal("not testing a large frame")
			}
			binary.Write(&b, binary.BigEndian, uint32(len(raw)))
		}
		b.Write(raw)
		got, err := readRoutePolicy(&b, mode)
		if err != nil || len(got.Routes) != len(cfg.Routes) {
			t.Fatalf("mode %d: %v", mode, err)
		}
		if mode == 3 {
			r := testRouteTun(t)
			if !r.replaceRemote(got.Routes) || r.replaceRemote(append(got.Routes, got.Routes[0])) {
				t.Fatal("snapshot limit")
			}
		}
	}
	for _, data := range [][]byte{{0, 0, 0, 0}, {0, 0, 1, 1, 1}, {255, 255, 255, 255}} {
		if _, err := readRoutePolicy(bytes.NewReader(data), 3); err == nil {
			t.Fatal("bad frame")
		}
	}
}

func TestRouteTableReadersDuringUpdate(t *testing.T) {
	r := testRouteTun(t)
	a := netip.MustParsePrefix("203.0.113.0/24")
	b := netip.MustParsePrefix("198.51.100.0/24")
	if !r.replaceRemote([]netip.Prefix{a}) {
		t.Fatal("initial")
	}
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; i < 1000; i++ {
			r.replaceRemote([]netip.Prefix{b})
			r.replaceRemote([]netip.Prefix{a})
		}
	}()
	for i := 0; i < 5000; i++ {
		table := r.remote.Load()
		if table.contains(a.Addr()) == table.contains(b.Addr()) {
			t.Fatal("torn snapshot")
		}
	}
	wg.Wait()
}
