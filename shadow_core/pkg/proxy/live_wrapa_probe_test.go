//go:build liveprobe

package proxy

import (
	"context"
	"fmt"
	"net"
	"net/url"
	"os"
	"strings"
	"testing"
	"time"
)

// TestLiveWrapADirectProbe is an opt-in diagnostic for a real qwdtt profile.
// It bypasses VK TURN and talks to the profile peer directly, proving the
// WRAP-A -> DTLS -> GETCONF contract without exposing credentials in logs.
func TestLiveWrapADirectProbe(t *testing.T) {
	profilePath := os.Getenv("SHADOWLINK_QWDTT_FILE")
	if profilePath == "" {
		t.Skip("set SHADOWLINK_QWDTT_FILE to a qwdtt profile")
	}
	rawBytes, err := os.ReadFile(profilePath)
	if err != nil {
		t.Fatal("read profile:", err)
	}
	raw := strings.TrimSpace(string(rawBytes))
	u, err := url.Parse(strings.Replace(raw, "qwdtt:config", "qwdtt://config", 1))
	if err != nil {
		t.Fatal("parse profile:", err)
	}
	peerText := u.Query().Get("peer")
	password, err := trailingRawProfileValue(raw, "pass")
	if err != nil {
		password, err = trailingRawProfileValue(raw, "password")
	}
	if peerText == "" || err != nil || password == "" {
		t.Fatal("profile has no peer or password")
	}
	peer, err := net.ResolveUDPAddr("udp4", peerText)
	if err != nil {
		t.Fatal("resolve peer:", err)
	}
	udp, err := net.ListenPacket("udp4", "0.0.0.0:0")
	if err != nil {
		t.Fatal("open UDP:", err)
	}
	defer udp.Close()
	key, err := deriveWrapAKey(password)
	if err != nil {
		t.Fatal("derive WRAP key:", err)
	}
	wrapped, err := newWrapAPacketConn(udp, peer, key)
	if err != nil {
		t.Fatal("create WRAP transport:", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	conn, err := dialDTLSWrapA(ctx, wrapped, peer)
	if err != nil {
		t.Fatal("direct WRAP-A/DTLS:", err)
	}
	defer conn.Close()
	provision, err := doGetconf(conn, "shadowlink-live-probe", password)
	if err != nil {
		t.Fatal("GETCONF:", err)
	}
	if provision.Address == "" || provision.PrivateKeyHex == "" || provision.PeerPublicKeyHex == "" {
		t.Fatal("GETCONF returned an incomplete provision")
	}
	t.Logf("direct WRAP-A/DTLS/GETCONF OK: address=%s mtu=%d", provision.Address, provision.MTU)
}

func trailingRawProfileValue(raw, key string) (string, error) {
	marker := "&" + key + "="
	index := strings.LastIndex(raw, marker)
	if index < 0 {
		marker = "?" + key + "="
		index = strings.LastIndex(raw, marker)
	}
	if index < 0 {
		return "", fmt.Errorf("missing %s", key)
	}
	value := raw[index+len(marker):]
	// The compatibility format writes the credential last and leaves literal
	// ampersands unescaped. Preserve '+' while decoding percent escapes.
	return url.QueryUnescape(strings.ReplaceAll(value, "+", "%2B"))
}
