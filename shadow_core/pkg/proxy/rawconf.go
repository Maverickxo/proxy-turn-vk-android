// SPDX-License-Identifier: GPL-3.0-only

package proxy

// qWDTT RAW control protocol. This is deliberately kept separate from the
// older WRAP-A GETCONF protocol: RAW has no WireGuard device and the server
// returns only the IP configuration that must be applied to the utun.

import (
	"errors"
	"fmt"
	"net"
	"strconv"
	"strings"
	"time"
)

// RawProvision is the network configuration returned by qWDTT's
// GETCONF_RAW command.
type RawProvision struct {
	Address string `json:"address"`
	DNS     string `json:"dns"`
	MTU     int    `json:"mtu"`
}

// rawControlConn is the small net.Conn surface used by the control exchange.
// Keeping it as an interface makes the wire parser testable without sockets.
type rawControlConn interface {
	Read([]byte) (int, error)
	Write([]byte) (int, error)
	SetReadDeadline(time.Time) error
	SetWriteDeadline(time.Time) error
}

func rawDeniedReason(reason string) error {
	switch strings.TrimSpace(reason) {
	case "wrong_password":
		return errors.New("RAW: неверный пароль подключения")
	case "expired":
		return errors.New("RAW: срок действия пароля истёк")
	case "device_mismatch":
		return errors.New("RAW: пароль привязан к другому устройству")
	default:
		return fmt.Errorf("RAW: доступ запрещён (%s)", strings.TrimSpace(reason))
	}
}

// parseRawProvision parses exactly RAWCONF:<ip>|<dns csv>|<mtu>. The server
// assigns one host address, not a client-side connected subnet. Android's
// RawTunVpnService therefore calls Builder.addAddress(ip, 32); iOS must use
// the same /32 or it invents an on-link /24 that the server never provisioned.
// Add the prefix here once at the trust boundary because iOS network settings
// require CIDR notation.
func parseRawProvision(response string) (*RawProvision, error) {
	response = strings.TrimSpace(response)
	switch {
	case response == "NOCONF":
		return nil, errors.New("RAW: сервер не выдал конфигурацию")
	case strings.HasPrefix(response, "DENIED:"):
		return nil, rawDeniedReason(strings.TrimPrefix(response, "DENIED:"))
	case !strings.HasPrefix(response, "RAWCONF:"):
		return nil, fmt.Errorf("RAW: неожиданный ответ %q", response)
	}

	parts := strings.Split(strings.TrimPrefix(response, "RAWCONF:"), "|")
	if len(parts) != 3 {
		return nil, fmt.Errorf("RAW: неверный формат RAWCONF %q", response)
	}
	ip := strings.TrimSpace(parts[0])
	parsed := net.ParseIP(ip)
	if parsed == nil || parsed.To4() == nil {
		return nil, fmt.Errorf("RAW: сервер выдал неверный IPv4-адрес %q", ip)
	}
	mtu, err := strconv.Atoi(strings.TrimSpace(parts[2]))
	if err != nil || mtu < 576 || mtu > 1500 {
		return nil, fmt.Errorf("RAW: сервер выдал неверный MTU %q", parts[2])
	}
	dns := strings.TrimSpace(parts[1])
	if dns == "" {
		dns = "1.1.1.1"
	}
	return &RawProvision{Address: ip + "/32", DNS: dns, MTU: mtu}, nil
}

// doRawGetconf must be the first application message on the provisioning
// worker. The qWDTT server binds the password to the stable device ID and
// answers with RAWCONF before accepting IP packets.
func doRawGetconf(conn rawControlConn, deviceID, password string) (*RawProvision, error) {
	if strings.TrimSpace(deviceID) == "" {
		return nil, errors.New("RAW: пустой device ID")
	}
	if password == "" {
		return nil, errors.New("RAW: пустой пароль")
	}
	req := "GETCONF_RAW:" + deviceID + "|" + password
	_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	if _, err := conn.Write([]byte(req)); err != nil {
		_ = conn.SetWriteDeadline(time.Time{})
		return nil, fmt.Errorf("RAW GETCONF: отправка: %w", err)
	}
	_ = conn.SetWriteDeadline(time.Time{})

	buf := make([]byte, 4096)
	_ = conn.SetReadDeadline(time.Now().Add(45 * time.Second))
	n, err := conn.Read(buf)
	_ = conn.SetReadDeadline(time.Time{})
	if err != nil {
		return nil, fmt.Errorf("RAW GETCONF: ответ: %w", err)
	}
	return parseRawProvision(string(buf[:n]))
}

// sendRawAuth is the mandatory first message on every non-provisioning
// worker. No response is expected; once it is sent the worker may carry IP.
func sendRawAuth(conn rawControlConn, deviceID, password string) error {
	if strings.TrimSpace(deviceID) == "" || password == "" {
		return errors.New("RAW AUTH: пустой device ID или пароль")
	}
	_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	_, err := conn.Write([]byte("AUTH:" + deviceID + "|" + password))
	_ = conn.SetWriteDeadline(time.Time{})
	if err != nil {
		return fmt.Errorf("RAW AUTH: отправка: %w", err)
	}
	return nil
}
