package proxy

import (
	"context"
	"crypto/tls"
	"net"
	"testing"
	"time"

	"github.com/pion/dtls/v3"
	"github.com/pion/dtls/v3/pkg/crypto/selfsign"
)

func TestWorkspaceCheckRejectsOtherSources(t *testing.T) {
	for _, link := range []string{"", "https://vk.com/call/join/test", "https://calls.myteam.mail.ru/join/"} {
		if _, err := CheckWorkspace(context.Background(), "127.0.0.1:56000", link, "fixture", nil, true); err == nil {
			t.Fatal("accepted invalid link")
		}
	}
}

func TestWorkspaceHandshakeThroughLocalTURN(t *testing.T) {
	peer, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer peer.Close()
	s, allocations := newRelayJoinStand(t, Config{UseWrapA: true, WrapAPassword: "fixture"}, peer.LocalAddr().(*net.UDPAddr))
	cert, err := selfsign.GenerateSelfSigned()
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	done := make(chan error, 1)
	go func() {
		// Learn the allocated relay address, then accept the retried ClientHello.
		_, remote, err := peer.ReadFromUDP(make([]byte, 2048))
		if err != nil {
			done <- err
			return
		}
		pc, err := newWrapAPacketConn(peer, remote, s.p.wrapAKey)
		if err != nil {
			done <- err
			return
		}
		conn, err := dtls.Server(pc, remote, &dtls.Config{
			Certificates: []tls.Certificate{cert}, ExtendedMasterSecret: dtls.RequireExtendedMasterSecret,
		})
		if err != nil {
			done <- err
			return
		}
		defer conn.Close()
		if err := conn.HandshakeContext(ctx); err != nil {
			done <- err
			return
		}
		_ = conn.SetReadDeadline(time.Now().Add(time.Second))
		n, _ := conn.Read(make([]byte, 2048))
		if n > 0 {
			t.Error("check sent application data after handshake")
		}
		done <- nil
	}()
	elapsed, err := s.p.checkWorkspaceHandshake(ctx)
	if elapsed <= 0 || err != nil {
		t.Fatalf("no handshake: %v, %v", elapsed, err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if allocations() != 0 || s.p.dealloc.confirmed.Load() != 1 {
		t.Fatal("relay did not confirm diagnostic teardown")
	}
	// Released seats stay counted for a short cooldown after deallocation.
	waitUntil(t, "diagnostic lease release", 3*time.Second, func() bool { return s.leases() == 0 })
}

func TestWorkspaceSilentPeerFails(t *testing.T) {
	s, _ := newRelayJoinStand(t, Config{UseWrapA: true, WrapAPassword: "fixture"}, silentPeer(t))
	ctx, cancel := context.WithTimeout(context.Background(), 700*time.Millisecond)
	defer cancel()
	if elapsed, err := s.p.checkWorkspaceHandshake(ctx); err == nil || elapsed != 0 {
		t.Fatal("silent peer reported as available")
	}
}
