// SPDX-License-Identifier: GPL-3.0-only

package proxy

// qWDTT RAW data path:
//
//   utun IPv4 packet -> shared sendCh -> one authenticated RAW worker
//   -> WDTT-WRAP-v1 RTP AEAD -> VK TURN -> qWDTT raw server
//
// There is deliberately no WireGuard and no DTLS in this path. The AEAD
// envelope is the encryption/authentication layer used by current qWDTT.

import (
	"context"
	cryptorand "crypto/rand"
	"fmt"
	"log"
	"net"
	"strings"
	"sync"
	"time"

	"github.com/cbeuw/connutil"
)

const (
	// Match qWDTT Android. The server expires a RAW worker after 25 seconds,
	// so 10 seconds leaves enough tolerance for iOS timer coalescing while the
	// Network Extension is under power pressure.
	rawKeepaliveInterval = 10 * time.Second
	rawReadTimeout       = 30 * time.Minute
)

// makeRawKeepalive mirrors qWDTT Android session.go byte for byte: 25–44
// bytes, 0xff marker, the first 16 bytes of the device ID (zero padded), then
// 0xff filler. The server currently keys only on byte zero, but keeping the
// established wire shape avoids creating a distinct, easily classified iOS
// pattern and makes future server validation safe.
func makeRawKeepalive(deviceID string, sizePick byte) []byte {
	size := 25 + int(sizePick%20)
	pkt := make([]byte, size)
	pkt[0] = 0xff
	var did [16]byte
	copy(did[:], []byte(deviceID))
	copy(pkt[1:17], did[:])
	for i := 17; i < len(pkt); i++ {
		pkt[i] = 0xff
	}
	return pkt
}

// rawPacketStream gives the packet-oriented WRAP-A codec the net.Conn-shaped
// control surface used by GETCONF_RAW/AUTH. Each Write is one datagram.
type rawPacketStream struct {
	pc   net.PacketConn
	peer net.Addr
}

func (c *rawPacketStream) Read(p []byte) (int, error) {
	n, _, err := c.pc.ReadFrom(p)
	return n, err
}
func (c *rawPacketStream) Write(p []byte) (int, error) { return c.pc.WriteTo(p, c.peer) }
func (c *rawPacketStream) SetReadDeadline(t time.Time) error {
	return c.pc.SetReadDeadline(t)
}
func (c *rawPacketStream) SetWriteDeadline(t time.Time) error {
	return c.pc.SetWriteDeadline(t)
}

func (p *Proxy) storeRawProvision(prov *RawProvision) {
	p.rawProvOnce.Do(func() {
		p.rawProv.Store(prov)
		if p.rawProvCh != nil {
			close(p.rawProvCh)
		}
		log.Printf("proxy: RAW provisioned: addr=%s dns=%s mtu=%d", prov.Address, prov.DNS, prov.MTU)
	})
}

// WaitRawProvision is consumed by the bridge before iOS creates its utun.
func (p *Proxy) WaitRawProvision(timeout time.Duration) (*RawProvision, error) {
	if p.rawProvCh == nil {
		return nil, fmt.Errorf("RAW mode not enabled")
	}
	select {
	case <-p.rawProvCh:
		return p.rawProv.Load(), nil
	case <-time.After(timeout):
		return nil, fmt.Errorf("RAW provision timeout after %s", timeout)
	case <-p.ctx.Done():
		return nil, p.ctx.Err()
	}
}

func (p *Proxy) runRawSession(sessCtx context.Context, linkID string, readyCh chan<- struct{}, signaled *bool, connIdx int) error {
	_ = linkID
	connCtx, connCancel := context.WithCancel(sessCtx)
	defer connCancel()

	conn1, conn2 := connutil.AsyncPacketPipe()
	defer conn1.Close()
	defer conn2.Close()
	context.AfterFunc(connCtx, func() { _ = conn1.Close() })

	turnAddr, creds, credSlot, _, err := p.resolveTURNAddr(sessCtx, connIdx, false)
	if err != nil {
		return err
	}
	currentSlot, currentCreds, currentAddr := credSlot, creds, turnAddr
	var leg relayLeg
	leg.gave.watch(connCancel, connIdx, p.config.UseUDP)
	defer func() { p.releaseLease(currentSlot, currentCreds, currentAddr, &leg.gave) }()

	turnDone, started := p.goRunTURN(connCtx, &leg, turnAddr, creds, conn2, connIdx, credSlot, connCancel)
	if !started {
		return connCtx.Err()
	}
	defer p.joinRelayLeg(&leg, connCancel, connIdx)

	wrapped, err := newWrapAPacketConn(conn1, p.peer, p.wrapAKey)
	if err != nil {
		return fmt.Errorf("RAW obfs init: %w", err)
	}
	stream := &rawPacketStream{pc: wrapped, peer: p.peer}

	// Only worker zero creates/claims the raw device. Every other worker
	// waits until that succeeds, then AUTH is guaranteed not to race a device
	// that does not exist yet on the server.
	if connIdx == 0 {
		prov, getErr := doRawGetconf(stream, p.config.DeviceID, p.config.WrapAPassword)
		if getErr != nil {
			return getErr
		}
		p.storeRawProvision(prov)
		// RAWCONF itself proves a working return path. Seed the global health
		// clock so the TX-without-RX watchdog can detect a later silent failure;
		// without this, an entirely silent tunnel leaves lastRecvTime at zero.
		p.lastRecvTime.Store(time.Now().Unix())
	} else {
		if _, waitErr := p.WaitRawProvision(60 * time.Second); waitErr != nil {
			return waitErr
		}
		if authErr := sendRawAuth(stream, p.config.DeviceID, p.config.WrapAPassword); authErr != nil {
			return authErr
		}
	}

	p.activeConns.Add(1)
	p.totalConns.Add(1)
	defer p.activeConns.Add(-1)
	if readyCh != nil && !*signaled {
		select {
		case readyCh <- struct{}{}:
		default:
		}
	}
	*signaled = true
	p.signalBootstrapDone(nil)
	p.noteSessionUp(connIdx)
	log.Printf("proxy: [conn %d, cred %d] qWDTT RAW session established", connIdx, credSlot)

	var wg sync.WaitGroup
	wg.Add(3)

	// Each worker needs its own keepalive: the server tracks lastSeen per RAW
	// session and reaps it after 25 seconds. qWDTT does not pong these frames.
	go func() {
		defer wg.Done()
		ticker := time.NewTicker(rawKeepaliveInterval)
		defer ticker.Stop()
		for {
			select {
			case <-connCtx.Done():
				return
			case <-ticker.C:
				var pick [1]byte
				_, _ = cryptorand.Read(pick[:])
				ka := makeRawKeepalive(p.config.DeviceID, pick[0])
				_ = stream.SetWriteDeadline(time.Now().Add(10 * time.Second))
				if _, werr := stream.Write(ka); werr != nil {
					connCancel()
					return
				}
				_ = stream.SetWriteDeadline(time.Time{})
			}
		}
	}()

	go func() {
		defer wg.Done()
		defer connCancel()
		writeOne := func(pkt []byte, now time.Time) error {
			_ = stream.SetWriteDeadline(now.Add(30 * time.Second))
			_, werr := stream.Write(pkt)
			return werr
		}
		for {
			ticket := p.paceReserve(connIdx)
			select {
			case <-connCtx.Done():
				p.paceSettle(ticket, 0)
				return
			case item := <-p.sendCh:
				p.paceSettle(ticket, len(item.buf))
				if err := p.writePacket(item, -1, writeOne); err != nil {
					return
				}
			}
		}
	}()

	go func() {
		defer wg.Done()
		defer connCancel()
		buf := make([]byte, 2048)
		for {
			deadlineSetAt := time.Now()
			_ = stream.SetReadDeadline(deadlineSetAt.Add(rawReadTimeout))
			n, rerr := stream.Read(buf)
			if rerr != nil {
				if connCtx.Err() != nil {
					return
				}
				if strings.Contains(rerr.Error(), "timeout") || strings.Contains(rerr.Error(), "deadline exceeded") {
					if time.Since(deadlineSetAt) > 90*time.Second {
						p.lastRecvTime.Store(time.Now().Unix())
					}
					// Android treats a read timeout as idle, not as a dead worker.
					// qWDTT RAW keepalives are deliberately one-way; the TURN leg,
					// write errors and the global TX-without-RX watchdog provide the
					// actual failure signals.
					continue
				}
				return
			}
			if n == 0 || buf[0] == 0xff {
				continue
			}
			// RAW carries IPv4 only. A malformed/control packet must never be
			// injected into utun after provisioning.
			if n < 20 || buf[0]>>4 != 4 {
				continue
			}
			p.lastRecvTime.Store(time.Now().Unix())
			pkt := recvPktPoolGet(n)
			copy(pkt, buf[:n])
			if !p.enqueueRecv(connCtx, pkt) {
				recvPktPoolPut(pkt)
				return
			}
		}
	}()

	// A dead TURN leg owns the session. Passing connCancel to goRunTURN makes
	// this select mostly documentary, but it also covers a test relay that
	// returns without invoking the callback.
	go func() {
		select {
		case <-turnDone:
			connCancel()
		case <-connCtx.Done():
		}
	}()

	wg.Wait()
	if connIdx == 0 && p.ctx.Err() != nil {
		_ = stream.SetWriteDeadline(time.Now().Add(200 * time.Millisecond))
		_, _ = stream.Write([]byte("DISCONNECT_RAW:" + p.config.DeviceID))
	}
	return nil
}
