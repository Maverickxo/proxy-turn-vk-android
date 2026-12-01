//go:build guestintegration

package proxy

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"strings"
	"sync"
	"testing"
	"time"

	wgconn "golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/tuntest"
)

// Run only in the network-isolated tools/provision/audit container, against
// the actual checksum-pinned WDTT release. No production or VK credentials.
func TestIsolatedGuestLifecycle(t *testing.T) {
	if os.Getenv("SHADOWLINK_DISPOSABLE_AUDIT") != "1" {
		t.Skip("requires isolated guest-audit container")
	}
	if _, err := os.Stat("/.dockerenv"); err != nil {
		t.Fatal("not a container")
	}
	var fixture struct {
		Host  string `json:"host"`
		Owner string `json:"owner_password"`
	}
	data, err := os.ReadFile("/audit/fixture.json")
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(data, &fixture); err != nil {
		t.Fatal(err)
	}
	manage := func(request map[string]any, wantError bool) map[string]any {
		t.Helper()
		input, _ := json.Marshal(request)
		cmd := exec.Command("python3", "/audit/server.py", "--host", fixture.Host, "--guests")
		cmd.Stdin = bytes.NewReader(input)
		output, err := cmd.Output()
		if wantError {
			if err == nil {
				t.Fatal("inactive guest export unexpectedly succeeded")
			}
			return nil
		}
		if err != nil {
			// Do not print stdout: it can contain the synthetic guest password.
			if e, ok := err.(*exec.ExitError); ok {
				t.Fatalf("guest operation failed: %s", e.Stderr)
			}
			t.Fatal(err)
		}
		var result map[string]any
		if err := json.Unmarshal(output, &result); err != nil {
			t.Fatal(err)
		}
		return result
	}
	dial := func(password, device string) (net.Conn, *WrapAProvision, error) {
		peer := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 56000}
		udp, err := net.ListenPacket("udp4", "127.0.0.1:0")
		if err != nil {
			return nil, nil, err
		}
		key, err := deriveWrapAKey(password)
		if err != nil {
			udp.Close()
			return nil, nil, err
		}
		wrapped, err := newWrapAPacketConn(udp, peer, key)
		if err != nil {
			udp.Close()
			return nil, nil, err
		}
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		defer cancel()
		c, err := dialDTLSWrapA(ctx, wrapped, peer)
		if err != nil {
			udp.Close()
			return nil, nil, err
		}
		p, err := doGetconf(c, device, password)
		if err != nil {
			c.Close()
			udp.Close()
			return nil, nil, err
		}
		t.Cleanup(func() { c.Close(); udp.Close() })
		return c, p, nil
	}
	owner, original, err := dial(fixture.Owner, "audit-owner-device")
	if err != nil {
		t.Fatal("owner bootstrap", err)
	}
	// Exercise actual IP traffic over the original DTLS + WireGuard session,
	// not a new connection or a release-dependent DTLS keepalive echo.
	ownerTUN := auditWireGuard(t, owner, original)
	pingTunnel := func(tunnel *tuntest.ChannelTUN, address string) {
		t.Helper()
		packet := tuntest.Ping(netip.MustParseAddr("10.66.66.1"), netip.MustParsePrefix(address).Addr())
		// tuntest's packets are intended for byte-for-byte TUN tests and have
		// non-complemented checksums. Linux's real IP stack validates both.
		for _, part := range []struct {
			data   []byte
			offset int
		}{{packet[:20], 10}, {packet[20:], 2}} {
			part.data[part.offset], part.data[part.offset+1] = 0, 0
			var sum uint32
			for i := 0; i < len(part.data); i += 2 {
				sum += uint32(binary.BigEndian.Uint16(part.data[i : i+2]))
			}
			for sum > 0xffff {
				sum = (sum & 0xffff) + (sum >> 16)
			}
			binary.BigEndian.PutUint16(part.data[part.offset:], ^uint16(sum))
		}
		select {
		case tunnel.Outbound <- packet:
		case <-time.After(3 * time.Second):
			t.Fatal("owner TUN blocked")
		}
		select {
		case reply := <-tunnel.Inbound:
			if len(reply) < 28 || reply[9] != 1 || reply[20] != 0 {
				t.Fatal("expected authenticated ICMP echo reply")
			}
		case <-time.After(15 * time.Second):
			t.Fatal("owner IP tunnel stopped carrying traffic")
		}
	}
	ping := func() { pingTunnel(ownerTUN, original.Address) }
	ping()
	request := map[string]any{"operation": "create", "id": "11111111-1111-4111-8111-111111111111", "label": "Integration guest", "max_devices": 2, "expires_at": 0, "hashes": []string{}, "traffic_limit_bytes": int64(1024 * 1024 * 1024)}
	guest := manage(request, false)
	password := guest["password"].(string)
	if password == fixture.Owner || guest["vkSource"] != "personal" {
		t.Fatal("guest not isolated")
	}
	if manage(request, false)["password"] != password {
		t.Fatal("retry created a second identity")
	}
	ping()
	guestConn, first, err := dial(password, "audit-guest-device-1")
	if err != nil {
		t.Fatal("guest device 1", err)
	}
	guestTUN := auditWireGuard(t, guestConn, first)
	pingTunnel(guestTUN, first.Address)
	_, second, err := dial(password, "audit-guest-device-2")
	if err != nil {
		t.Fatal("guest device 2", err)
	}
	if first.Address == second.Address || first.Address == original.Address {
		t.Fatal("device address collision")
	}
	_, _, err = dial(password, "audit-guest-device-3")
	if err == nil || !strings.Contains(err.Error(), "denied") {
		t.Fatal("third device must be denied", err)
	}
	_, reconnected, err := dial(password, "audit-guest-device-1")
	if err != nil || reconnected.Address != first.Address {
		t.Fatal("existing device must retain identity", err)
	}
	list := manage(map[string]any{"operation": "list"}, false)
	users := list["users"].([]any)
	if len(users) != 1 || users[0].(map[string]any)["devices_bound"] != float64(2) {
		t.Fatal("real panel device count mismatch")
	}
	encoded, _ := json.Marshal(list)
	if bytes.Contains(encoded, []byte(password)) || bytes.Contains(encoded, []byte(fixture.Owner)) {
		t.Fatal("listing leaks credentials")
	}
	setQuota := func(limit int64, resume bool, wantError bool) {
		manage(map[string]any{"operation": "quota", "id": request["id"], "traffic_limit_bytes": limit, "resume_access": resume}, wantError)
	}
	setQuota(2*1024*1024*1024, false, false)
	setQuota(2*1024*1024*1024, false, false) // absolute, retryable update
	ping()
	pingTunnel(guestTUN, first.Address)
	quotaList := manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
	// WDTT's first WG sample establishes the baseline; traffic is persisted
	// only after later stats intervals. Exercise real traffic across samples.
	for deadline := time.Now().Add(22 * time.Second); (quotaList["upload_bytes"].(float64) == 0 || quotaList["download_bytes"].(float64) == 0) && time.Now().Before(deadline); {
		time.Sleep(2 * time.Second)
		pingTunnel(guestTUN, first.Address)
		quotaList = manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
	}
	if quotaList["traffic_limit_bytes"] != float64(2*1024*1024*1024) || quotaList["devices_bound"] != float64(2) {
		t.Fatal("quota update changed bindings or failed to persist")
	}
	if quotaList["upload_bytes"].(float64) <= 0 || quotaList["download_bytes"].(float64) <= 0 {
		t.Fatal("real guest traffic counters missing")
	}
	setQuota(1, false, false)
	if _, _, err := dial(password, "audit-guest-device-1"); err == nil {
		t.Fatal("exhausted traffic quota still permits authentication")
	}
	ping()
	setQuota(0, true, false)
	unlimitedList := manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
	if unlimitedList["traffic_limit_bytes"] != float64(0) || unlimitedList["upload_bytes"].(float64) < quotaList["upload_bytes"].(float64) || unlimitedList["download_bytes"].(float64) < quotaList["download_bytes"].(float64) {
		t.Fatal("removing quota reset counters")
	}
	if _, restored, err := dial(password, "audit-guest-device-1"); err != nil || restored.Address != first.Address {
		t.Fatal("removing quota did not restore existing device access")
	}
	ping()
	settings := map[string]any{"operation": "settings", "id": request["id"], "max_devices": 3,
		"expires_at": time.Now().Add(24 * time.Hour).Unix(), "traffic_limit_bytes": int64(2 * 1024 * 1024 * 1024),
		"download_mbps": 50, "upload_mbps": 10, "resume_access": true}
	manage(settings, false)
	row := manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
	supportsMutations := os.Getenv("SHADOWLINK_EXPECT_GUEST_MUTATIONS") == "1"
	if row["download_mbps"] != float64(50) || row["upload_mbps"] != float64(10) || row["max_devices"] != float64(3) || row["mutations_supported"] != supportsMutations || row["expires_at"] != float64(settings["expires_at"].(int64)) {
		t.Fatal("new settings/capabilities not confirmed")
	}
	if _, _, err := dial(password, "audit-guest-device-3"); err != nil {
		t.Fatal("increased device allowance not applied", err)
	}
	settings["max_devices"] = 1
	manage(settings, true) // must reject, not silently discard bound devices
	settings["max_devices"] = 3
	// Check real Linux shaping, not only stored JSON or a fake speed test.
	classes, err := exec.Command("tc", "class", "show", "dev", "wdtt0").Output()
	if err != nil || !bytes.Contains(classes, []byte("50Mbit")) {
		t.Fatalf("50 Mbit download shaping missing: %s", classes)
	}
	filters, err := exec.Command("tc", "filter", "show", "dev", "wdtt0", "parent", "ffff:").Output()
	if err != nil || !bytes.Contains(filters, []byte("10Mbit")) {
		t.Fatalf("10 Mbit upload shaping missing: %s", filters)
	}
	ping()
	detach := map[string]any{"operation": "detach", "id": request["id"], "device_id": "audit-guest-device-2", "mutation_id": "33333333-3333-4333-8333-333333333333"}
	reset := map[string]any{"operation": "reset", "id": request["id"], "mutation_id": "44444444-4444-4444-8444-444444444444"}
	if supportsMutations {
		manage(detach, false)
		row = manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
		if row["devices_bound"] != float64(2) {
			t.Fatal("single-device detach failed")
		}
		if _, _, err := dial(password, "audit-guest-device-2"); err != nil {
			t.Fatal("device could not rebind", err)
		}
		manage(detach, false)
		row = manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
		if row["devices_bound"] != float64(3) {
			t.Fatal("replayed detach removed rebound device")
		}
		ping()
		manage(reset, false)
		row = manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
		if row["upload_bytes"] != float64(0) || row["download_bytes"] != float64(0) || row["traffic_limit_bytes"] != float64(2*1024*1024*1024) || row["devices_bound"] != float64(3) {
			t.Fatal("reset affected limits/devices or failed")
		}
		manage(reset, false)
	} else {
		before := manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
		manage(detach, true)
		manage(reset, true)
		row = manage(map[string]any{"operation": "list"}, false)["users"].([]any)[0].(map[string]any)
		if row["devices_bound"] != float64(3) || row["upload_bytes"].(float64) < before["upload_bytes"].(float64) || row["download_bytes"].(float64) < before["download_bytes"].(float64) {
			t.Fatal("unsupported mutation changed state")
		}
		t.Log("stock WDTT: unsupported reset/detach fail closed; bindings and counters retained")
	}
	ping()
	manage(map[string]any{"operation": "revoke", "id": request["id"]}, false)
	setQuota(0, true, true) // changing quota must never resurrect revoked access
	manage(map[string]any{"operation": "revoke", "id": request["id"]}, false)
	manage(map[string]any{"operation": "export", "id": request["id"]}, true)
	ping()
	if _, _, err := dial(password, "audit-guest-device-1"); err == nil {
		t.Fatal("revoked guest still authenticates")
	}
	ping()
	expiry := time.Now().Add(5 * time.Second).Unix()
	readyRequest := map[string]any{"operation": "create", "id": "22222222-2222-4222-8222-222222222222", "label": "Expiring guest", "max_devices": 1, "expires_at": expiry, "hashes": []string{"audit-synthetic-channel"}}
	ready := manage(readyRequest, false)
	if ready["vkSource"] != "provided" || len(ready["hashes"].([]any)) != 1 {
		t.Fatal("ready invitation lost explicit channel")
	}
	if _, _, err := dial(ready["password"].(string), "audit-expiring-device"); err != nil {
		t.Fatal("unexpired guest denied", err)
	}
	time.Sleep(time.Until(time.Unix(expiry+1, 0)))
	manage(map[string]any{"operation": "export", "id": readyRequest["id"]}, true)
	if _, _, err := dial(ready["password"].(string), "audit-expiring-device"); err == nil {
		t.Fatal("expired guest still authenticates")
	}
	manage(map[string]any{"operation": "revoke", "id": readyRequest["id"]}, false)
	manage(map[string]any{"operation": "revoke", "id": "33333333-3333-4333-8333-333333333333"}, false)
	ping()
	_, retained, err := dial(fixture.Owner, "audit-owner-device")
	if err != nil || retained.Address != original.Address || retained.PrivateKeyHex != original.PrivateKeyHex {
		t.Fatal("owner identity changed", err)
	}
	t.Log("real WDTT: create with traffic quota; native quota update/retry, counters retained, exhausted quota denies auth, removing quota restores access, revoked guest protected; device quotas, expiration and original owner IP session preserved")
}

func auditWireGuard(t *testing.T, transport net.Conn, provision *WrapAProvision) *tuntest.ChannelTUN {
	t.Helper()
	relay, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	var client *net.UDPAddr
	go func() {
		var packet [65535]byte
		for {
			n, address, err := relay.ReadFromUDP(packet[:])
			if err != nil {
				return
			}
			mu.Lock()
			client = address
			mu.Unlock()
			if _, err := transport.Write(packet[:n]); err != nil {
				return
			}
		}
	}()
	go func() {
		var packet [65535]byte
		for {
			n, err := transport.Read(packet[:])
			if err != nil {
				return
			}
			if n <= 1 {
				continue
			}
			mu.Lock()
			address := client
			mu.Unlock()
			if address != nil {
				if _, err := relay.WriteToUDP(packet[:n], address); err != nil {
					return
				}
			}
		}
	}()
	tun := tuntest.NewChannelTUN()
	wg := device.NewDevice(tun.TUN(), wgconn.NewDefaultBind(), device.NewLogger(device.LogLevelSilent, ""))
	t.Cleanup(func() {
		if t.Failed() {
			state, _ := wg.IpcGet()
			for _, line := range strings.Split(state, "\n") {
				if strings.HasPrefix(line, "last_handshake_time_") || strings.HasPrefix(line, "rx_bytes=") || strings.HasPrefix(line, "tx_bytes=") {
					t.Log(line)
				}
			}
		}
		transport.Close()
		relay.Close()
		wg.Close()
	})
	config := strings.Replace(provision.UAPIConfig(), "endpoint=127.0.0.1:"+wrapAGetconfPort, "endpoint="+relay.LocalAddr().String(), 1)
	if err := wg.IpcSet(config); err != nil {
		t.Fatal(err)
	}
	if err := wg.Up(); err != nil {
		t.Fatal(err)
	}
	return tun
}
