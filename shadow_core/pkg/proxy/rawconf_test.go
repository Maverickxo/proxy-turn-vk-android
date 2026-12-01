package proxy

import (
	"bytes"
	"errors"
	"testing"
	"time"
)

type rawControlStub struct {
	in     []byte
	writes bytes.Buffer
	err    error
}

func (s *rawControlStub) Read(p []byte) (int, error) {
	if s.err != nil {
		return 0, s.err
	}
	return copy(p, s.in), nil
}
func (s *rawControlStub) Write(p []byte) (int, error)      { return s.writes.Write(p) }
func (s *rawControlStub) SetReadDeadline(time.Time) error  { return nil }
func (s *rawControlStub) SetWriteDeadline(time.Time) error { return nil }

func TestParseRawProvision(t *testing.T) {
	p, err := parseRawProvision("RAWCONF:10.66.77.2|1.1.1.1,8.8.8.8|1300")
	if err != nil {
		t.Fatal(err)
	}
	// Android RawTunVpnService uses Builder.addAddress(ip, 32). Keep this
	// vector exact so a future refactor cannot silently recreate a /24 route.
	if p.Address != "10.66.77.2/32" || p.DNS != "1.1.1.1,8.8.8.8" || p.MTU != 1300 {
		t.Fatalf("unexpected provision: %+v", p)
	}
}

func TestParseRawProvisionRejectsMalformedAndDenied(t *testing.T) {
	for _, response := range []string{
		"NOCONF", "DENIED:wrong_password", "RAWCONF:bad|1.1.1.1|1300",
		"RAWCONF:10.0.0.2|1.1.1.1|9999", "not raw",
	} {
		if _, err := parseRawProvision(response); err == nil {
			t.Fatalf("%q unexpectedly accepted", response)
		}
	}
}

func TestRawControlCommandsAreWireCompatible(t *testing.T) {
	get := &rawControlStub{in: []byte("RAWCONF:10.0.0.3|9.9.9.9|1280")}
	if _, err := doRawGetconf(get, "phone", "secret"); err != nil {
		t.Fatal(err)
	}
	if got := get.writes.String(); got != "GETCONF_RAW:phone|secret" {
		t.Fatalf("GETCONF_RAW = %q", got)
	}
	auth := &rawControlStub{}
	if err := sendRawAuth(auth, "phone", "secret"); err != nil {
		t.Fatal(err)
	}
	if got := auth.writes.String(); got != "AUTH:phone|secret" {
		t.Fatalf("AUTH = %q", got)
	}
	broken := &rawControlStub{err: errors.New("gone")}
	if _, err := doRawGetconf(broken, "phone", "secret"); err == nil {
		t.Fatal("read error hidden")
	}
}

func TestRawModeCannotFallThroughToDirectTransport(t *testing.T) {
	p := &Proxy{config: Config{RawMode: true}}
	if p.directMode() {
		t.Fatal("RAW mode was classified as the legacy direct TURN stream")
	}
}
