//go:build !linux

package main

import (
	"context"
	"errors"
	"net"
	"os"
)

// RAW TUN is a Linux kernel feature. Keep the server package buildable on
// development hosts while failing explicitly if a caller tries to enable it.
type rawRouter struct{}

func newRawRouter() (*rawRouter, error) {
	return nil, errors.New("RAW TUN mode requires Linux")
}

func createBasicTUNFile(name string, nonblock bool) (*os.File, error) {
	_ = name
	_ = nonblock
	return nil, errors.New("TUN ioctl requires Linux")
}

func handleConnRaw(ctx context.Context, clientConn net.Conn, router *rawRouter) {
	_ = ctx
	_ = router
	_ = clientConn.Close()
}
