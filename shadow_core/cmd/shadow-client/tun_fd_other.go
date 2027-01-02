//go:build !linux

package main

import (
	"net"
	"os"

	"golang.zx2c4.com/wireguard/tun"
)

// The Android/Linux fd-only constructor is not available on desktop targets.
// Use the platform constructor there so host-side tests and tooling compile;
// Android continues to use the unmonitored fd path above.
func createUnmonitoredTUNFromFD(_ int, file *os.File) (tun.Device, string, error) {
	dev, err := tun.CreateTUNFromFile(file, 0)
	return dev, "", err
}

func checkTunPeer(*net.UnixConn) error { return nil }
