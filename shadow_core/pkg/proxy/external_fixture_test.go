package proxy

import (
	"os"
	"testing"
)

// The Android checkout does not vendor the sibling WireGuardBridge module.
// Source-contract tests still run when a full workspace provides it, but must
// skip explicitly when only shadow_core is checked out so the result does not
// masquerade as a product regression.
func requireWireGuardBridge(t *testing.T) {
	t.Helper()
	if _, err := os.Stat("../../WireGuardBridge"); os.IsNotExist(err) {
		t.Skip("external WireGuardBridge fixture is not present in this checkout")
	}
}
