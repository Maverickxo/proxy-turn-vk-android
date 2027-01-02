package proxy

import (
	"context"
	"errors"
	"net"
	"time"
)

// CheckWorkspace runs in a fresh diagnostic process. Use a single session,
// without the tunnel's reconnect loop, device registration or TUN interface.
func CheckWorkspace(ctx context.Context, peer, link, password string, servers []string, udp bool) (time.Duration, error) {
	code, ok := workspaceCodeFromURL(link)
	if !ok || code == "" || link != "https://"+workspaceCallsHost+"/join/"+code || password == "" || peer == "" {
		return 0, errors.New("invalid WorkSpace profile")
	}
	return checkProfile(ctx, peer, []string{link}, password, servers, udp)
}

// Caller is an isolated, credential-bearing checker process. Never allow
// a missing account or a WorkSpace URL to select a different login path.
func CheckAccount(ctx context.Context, peer string, links []string, password string, servers []string, udp bool) (time.Duration, error) {
	if len(links) == 0 || len(links) > serverVKMaxRooms || password == "" || peer == "" || !cookieAuthEnabled.Load() {
		return 0, errors.New("invalid account check")
	}
	for _, link := range links {
		if !serverVKHashPattern.MatchString(link) {
			return 0, errors.New("invalid VK room")
		}
	}
	return checkProfile(ctx, peer, links, password, servers, udp)
}

func checkProfile(ctx context.Context, peer string, links []string, password string, servers []string, udp bool) (time.Duration, error) {
	addr, err := net.ResolveUDPAddr("udp", peer)
	if err != nil {
		return 0, err
	}
	if addr.IP == nil || addr.Port == 0 {
		return 0, errors.New("invalid WorkSpace peer")
	}
	p := NewProxy(Config{
		PeerAddr: peer, VKLink: links[0], VKLinks: links, NumConns: 1, UseWrapA: true,
		WrapAPassword: password, TurnServers: servers, UseUDP: udp,
	})
	defer p.StopWithTimeout(time.Second)
	p.peer = addr
	return p.checkWorkspaceHandshake(ctx)
}

func (p *Proxy) checkWorkspaceHandshake(ctx context.Context) (time.Duration, error) {
	if !p.config.UseWrapA {
		return 0, errors.New("WorkSpace transport unavailable")
	}
	p.handshakeOnly = true
	var signaled bool
	if err := p.runWrapASession(ctx, p.linkID, nil, &signaled, 0); err != nil {
		return 0, err
	}
	return time.Duration(p.dtlsHSns.Load()), nil
}
