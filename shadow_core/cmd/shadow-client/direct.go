package main

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/netip"
	"time"

	"golang.zx2c4.com/wireguard/tun"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

// Only learned IPv4 destinations enter this stack. The existing transport UID
// is outside Android's VPN. No listening ports, proxy settings or DNS lookups.
type directStack struct {
	ctx    context.Context
	cancel context.CancelFunc
	stack  *stack.Stack
	link   *channel.Endpoint
	slots  chan struct{}
	dial   func(context.Context, string, string) (net.Conn, error)
}

func newDirectStack(dev tun.Device, mtu int) (*directStack, error) {
	ctx, cancel := context.WithCancel(context.Background())
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	link := channel.New(256, uint32(mtu), "")
	d := &directStack{ctx: ctx, cancel: cancel, stack: s, link: link, slots: make(chan struct{}, 256),
		dial: (&net.Dialer{Timeout: 8 * time.Second}).DialContext}
	for _, err := range []tcpip.Error{s.CreateNIC(1, link), s.SetPromiscuousMode(1, true), s.SetSpoofing(1, true)} {
		if err != nil {
			d.close()
			return nil, fmt.Errorf("direct interface: %s", err)
		}
	}
	s.AddRoute(tcpip.Route{Destination: header.IPv4EmptySubnet, NIC: 1})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcp.NewForwarder(s, 0, 128, d.tcp).HandlePacket)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udp.NewForwarder(s, d.udp).HandlePacket)
	go func() {
		for {
			pkt := link.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			pkt.DecRef()
			// Linux TUN may require space for the virtio header.
			b := make([]byte, 16+v.Size())
			copy(b[16:], v.AsSlice())
			v.Release()
			if _, err := dev.Write([][]byte{b}, 16); err != nil && ctx.Err() != nil {
				return
			}
		}
	}()
	return d, nil
}

func (d *directStack) close() { d.cancel(); d.stack.Close(); d.link.Close() }
func (d *directStack) inject(data []byte) {
	pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(append([]byte(nil), data...))})
	defer pkt.DecRef()
	d.link.InjectInbound(ipv4.ProtocolNumber, pkt)
}
func (d *directStack) tcp(req *tcp.ForwarderRequest) {
	id := req.ID()
	var q waiter.Queue
	ep, err := req.CreateEndpoint(&q)
	req.Complete(err != nil)
	if err == nil {
		d.relay(gonet.NewTCPConn(&q, ep), id, "tcp")
	}
}
func (d *directStack) udp(req *udp.ForwarderRequest) {
	var q waiter.Queue
	ep, err := req.CreateEndpoint(&q)
	if err == nil {
		d.relay(gonet.NewUDPConn(&q, ep), req.ID(), "udp")
	}
}
func (d *directStack) relay(local net.Conn, id stack.TransportEndpointID, network string) {
	select {
	case d.slots <- struct{}{}:
	default:
		local.Close()
		return
	}
	go func() {
		defer func() { <-d.slots }()
		defer local.Close()
		dst := netip.AddrPortFrom(netip.AddrFrom4(id.LocalAddress.As4()), id.LocalPort)
		remote, err := d.dial(d.ctx, network, dst.String())
		if err != nil {
			return
		}
		defer remote.Close()
		stop := context.AfterFunc(d.ctx, func() { local.Close(); remote.Close() })
		defer stop()
		idle := 2 * time.Minute
		if network == "udp" {
			idle = 45 * time.Second
		}
		pump := func(dst, src net.Conn) {
			buf := make([]byte, 32768)
			for {
				src.SetReadDeadline(time.Now().Add(idle))
				n, err := src.Read(buf)
				if n > 0 {
					dst.SetWriteDeadline(time.Now().Add(20 * time.Second))
					if _, werr := dst.Write(buf[:n]); werr != nil {
						break
					}
					dst.SetReadDeadline(time.Now().Add(idle))
				}
				if err != nil {
					if err == io.EOF && network == "tcp" {
						if w, ok := dst.(interface{ CloseWrite() error }); ok {
							w.CloseWrite()
							return
						}
					}
					break
				}
			}
			local.Close()
			remote.Close()
		}
		done := make(chan struct{})
		go func() { pump(remote, local); close(done) }()
		pump(local, remote)
		<-done
	}()
}
