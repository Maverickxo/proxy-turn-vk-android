package main

import "testing"

func TestBrokerMatchesPeer(t *testing.T) {
	for _, tc := range []struct {
		raw, peer string
		ok        bool
	}{
		{"https://vpn.example:8443/v1/vk", "VPN.example:56003", true},
		{"https://[2001:db8::1]:8443/v1/vk", "[2001:db8::1]:56000", true},
		{"https://vpn.example:8443/v1/vk", "new.example:56000", false},
		{"https://vpn.example:443/v1/vk", "vpn.example:56000", false},
		{"https://vpn.example:8443/v1/vk", "", false},
	} {
		if brokerMatchesPeer(tc.raw, tc.peer) != tc.ok {
			t.Errorf("unexpected broker match for %q and %q", tc.raw, tc.peer)
		}
	}
}
