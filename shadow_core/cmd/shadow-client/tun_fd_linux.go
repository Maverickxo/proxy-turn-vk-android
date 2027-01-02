//go:build linux

package main

import (
	"errors"
	"golang.org/x/sys/unix"
	"net"
	"os"

	"golang.zx2c4.com/wireguard/tun"
)

func createUnmonitoredTUNFromFD(fd int, _ *os.File) (tun.Device, string, error) {
	return tun.CreateUnmonitoredTUNFromFD(fd)
}

// Abstract sockets have no filesystem ACL. Only the VpnService running under
// this application UID may supply the TUN descriptor and routing policy.
func checkTunPeer(c *net.UnixConn) error {
	raw, err := c.SyscallConn()
	if err != nil {
		return err
	}
	var cred *unix.Ucred
	var peerErr error
	if err = raw.Control(func(fd uintptr) { cred, peerErr = unix.GetsockoptUcred(int(fd), unix.SOL_SOCKET, unix.SO_PEERCRED) }); err != nil {
		return err
	}
	if peerErr != nil {
		return peerErr
	}
	if cred == nil || int(cred.Uid) != os.Getuid() {
		return errors.New("unexpected TUN peer")
	}
	return nil
}
