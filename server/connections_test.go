package main

import (
	"net"
	"testing"
	"time"
)

func resetCredentialConnectionsForTest() {
	credentialConnections.Lock()
	credentialConnections.items = make(map[string]map[net.Conn]string)
	credentialConnections.Unlock()
}

func TestDisconnectCredentialDeviceConnectionsClosesActiveSession(t *testing.T) {
	resetCredentialConnectionsForTest()
	defer resetCredentialConnectionsForTest()

	serverConn, clientConn := net.Pipe()
	defer clientConn.Close()

	cleanup := trackCredentialConnection("trx-password", "trx-device", serverConn)
	disconnectCredentialDeviceConnections("trx-password", "trx-device")

	if err := clientConn.SetReadDeadline(time.Now().Add(time.Second)); err != nil {
		t.Fatalf("set read deadline: %v", err)
	}
	var b [1]byte
	if _, err := clientConn.Read(b[:]); err == nil {
		t.Fatal("revoked session remained readable after disconnect")
	}
	// The normal connection teardown calls this after Close; it must stay safe
	// when revocation already removed the connection from the tracking map.
	cleanup()
}

func TestDisconnectCredentialDeviceConnectionsKeepsOtherDevice(t *testing.T) {
	resetCredentialConnectionsForTest()
	defer resetCredentialConnectionsForTest()

	serverA, clientA := net.Pipe()
	serverB, clientB := net.Pipe()
	defer clientA.Close()
	defer clientB.Close()

	cleanupA := trackCredentialConnection("shared-password", "trx-device", serverA)
	cleanupB := trackCredentialConnection("shared-password", "other-device", serverB)
	defer cleanupA()
	defer cleanupB()

	disconnectCredentialDeviceConnections("shared-password", "trx-device")

	if err := clientA.SetReadDeadline(time.Now().Add(time.Second)); err != nil {
		t.Fatalf("set revoked read deadline: %v", err)
	}
	var b [1]byte
	if _, err := clientA.Read(b[:]); err == nil {
		t.Fatal("revoked device session remained open")
	}

	if err := clientB.SetReadDeadline(time.Now().Add(25 * time.Millisecond)); err != nil {
		t.Fatalf("set other-device read deadline: %v", err)
	}
	if _, err := clientB.Read(b[:]); err == nil {
		t.Fatal("unexpected data on unaffected session")
	} else if netErr, ok := err.(net.Error); !ok || !netErr.Timeout() {
		t.Fatalf("unaffected session was closed: %v", err)
	}
}
