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

func TestBundledServerReleaseAcceptsPreviousVersionsAndTargets029(t *testing.T) {
	for _, needle := range []string{
		"VERSION = '0.1.29-shadowlink'",
		"'0.1.24-shadowlink':",
		"'0.1.25-shadowlink': '7e9c83abc8bae7558fd4388364a34cfafd0069d8c2b83e5d38c46b3413bdad3a',",
		"'0.1.26-shadowlink': 'f48bd2142d8321520852e7b7939907c1739006e3d68ada899778607e8d767e9b',",
		"'0.1.27-shadowlink': '47bf6a2ace6daac849aeb7400c44e10c75b1fcfda9bf205c5fddbb7b53197522',",
		"'0.1.28-shadowlink': '65c2cb14882012d9694a2e3e17fe05476340200b6c377cfe9eb72dd45e024538',",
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
	if got := hash(serverBundle); got != "cb07dcb60724faae453305700913b058a67a8f62ad135a9d264232643920bbc0" {
		t.Fatalf("bundled gzip SHA256 = %s", got)
	}
	if got := hash(serverSource); got != "21b1f1da5ee063033597e43eb8f4e5b556f2510d9aef606bbc4b4e013217cab2" {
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
	if got := hash(binary); got != "94fddc5da561a3cc8581c90ffa902e32f8d9a90abc5ccc92ccdb29fe81fd8911" {
		t.Fatalf("bundled binary SHA256 = %s", got)
	}
}
