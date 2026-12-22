//go:build linux

package main

import (
	"os"

	"golang.zx2c4.com/wireguard/tun"
)

func createUnmonitoredTUNFromFD(fd int, _ *os.File) (tun.Device, string, error) {
	return tun.CreateUnmonitoredTUNFromFD(fd)
}
