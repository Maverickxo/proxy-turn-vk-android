package provision

import (
	"strings"
	"testing"
)

func TestBundledServerReleaseAccepts024AndTargets025(t *testing.T) {
	for _, needle := range []string{
		"VERSION = '0.1.25-shadowlink'",
		"'0.1.24-shadowlink':",
		"def restore(",
		"user_state_retained",
		"update-journal.json",
		"phase': 'rolled_back'",
		"phase': 'complete'",
		"def retained(before, after):",
		"VPN service did not become healthy",
	} {
		if !strings.Contains(releaseSource, needle) {
			t.Fatalf("bundled server release is missing %q", needle)
		}
	}
}
