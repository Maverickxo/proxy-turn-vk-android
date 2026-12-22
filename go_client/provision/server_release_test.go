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

func TestServerUpdateProtocolHasPinnedLegacyReceiptAndRecoveryPhases(t *testing.T) {
	for _, needle := range []string{
		"'0.1.24-shadowlink': '7f2512ab7a5a4a37e2cd4e4e1daa67f23500f16733820ddd4aa644c3659b7df5'",
		"if previous['sha256'] == SHA256:",
		"if old.get('phase') in ('prepared', 'replaced'):",
		"api.write_json(record, {**journal, 'phase': 'replaced'})",
		"api.write_json(record, {**journal, 'phase': 'complete'})",
		"api.write_json(api.STATE / 'update-journal.json', {**journal, 'phase': 'rolled_back'})",
		"api.write_json(api.STATE / 'upgrade-result.json', {'updated': True, 'rolled_back': False",
	} {
		if !strings.Contains(releaseSource, needle) {
			t.Fatalf("server update protocol is missing %q", needle)
		}
	}
}
