package provision

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"io"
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

func TestEmbeddedServerBundleMatchesItsPinnedChecksums(t *testing.T) {
	hash := func(data []byte) string {
		sum := sha256.Sum256(data)
		return hex.EncodeToString(sum[:])
	}
	if got := hash(serverBundle); got != "7498a23248c7fb2ca6b925f3329f02f458bd377032ea901a024c9b3c699d19df" {
		t.Fatalf("bundled gzip SHA256 = %s", got)
	}
	if got := hash(serverSource); got != "faf0097a20e1ad680e72ecac68b2d6ea23ebbc2a12da60b048250a4464bf4e62" {
		t.Fatalf("bundled source SHA256 = %s", got)
	}
	reader, err := gzip.NewReader(bytes.NewReader(serverBundle))
	if err != nil {
		t.Fatal(err)
	}
	binary, err := io.ReadAll(reader)
	if err != nil {
		t.Fatal(err)
	}
	if err := reader.Close(); err != nil {
		t.Fatal(err)
	}
	if got := hash(binary); got != "7e9c83abc8bae7558fd4388364a34cfafd0069d8c2b83e5d38c46b3413bdad3a" {
		t.Fatalf("bundled binary SHA256 = %s", got)
	}
}
