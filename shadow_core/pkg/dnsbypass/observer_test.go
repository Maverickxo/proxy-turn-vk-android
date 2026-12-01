package dnsbypass

import (
	"encoding/binary"
	"fmt"
	"golang.org/x/net/dns/dnsmessage"
	"strings"
	"testing"
	"time"
)

func TestExpiredQueryAndAddressLimit(t *testing.T) {
	calls := 0
	o := New([]string{"ozon.ru"}, func([]string) bool { calls++; return true })
	q := dnsPacket(t, "api.ozon.ru", false)
	o.Query(q)
	for k, v := range o.pending {
		v.expires = time.Now().Add(-time.Second)
		o.pending[k] = v
	}
	r := dnsPacket(t, "api.ozon.ru", true, a("api.ozon.ru", [4]byte{203, 0, 113, 1}))
	if !o.Answer(r) || calls != 0 {
		t.Fatal("expired query learned")
	}
	for i := 0; i < MaxAddresses; i++ {
		o.addresses[fmt.Sprintf("8.8.%d.1/32", i)] = true
	}
	o.Query(q)
	if o.Answer(r) || calls != 0 {
		t.Fatal("address cap not enforced before route application")
	}
}

func TestFragmentsAreNotParsed(t *testing.T) {
	o := New([]string{"ozon.ru"}, func([]string) bool { t.Fatal("fragment installed"); return false })
	q := dnsPacket(t, "api.ozon.ru", false)
	q[6] = 0x20
	o.Query(q)
	r := dnsPacket(t, "api.ozon.ru", true, a("api.ozon.ru", [4]byte{203, 0, 113, 1}))
	if !o.Answer(r) {
		t.Fatal("unobserved fragment should not intercept response")
	}
}

func name(s string) dnsmessage.Name { return dnsmessage.MustNewName(s + ".") }
func dnsPacket(t *testing.T, host string, response bool, answers ...dnsmessage.Resource) []byte {
	t.Helper()
	m := dnsmessage.Message{Header: dnsmessage.Header{ID: 17, Response: response}, Questions: []dnsmessage.Question{{Name: name(host), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}, Answers: answers}
	wire, err := m.Pack()
	if err != nil {
		t.Fatal(err)
	}
	p := make([]byte, 28+len(wire))
	p[0] = 0x45
	p[9] = 17
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	copy(p[12:16], []byte{10, 66, 66, 2})
	copy(p[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(p[20:22], 43210)
	binary.BigEndian.PutUint16(p[22:24], 53)
	if response {
		copy(p[12:16], []byte{1, 1, 1, 1})
		copy(p[16:20], []byte{10, 66, 66, 2})
		binary.BigEndian.PutUint16(p[20:22], 53)
		binary.BigEndian.PutUint16(p[22:24], 43210)
	}
	binary.BigEndian.PutUint16(p[24:26], uint16(len(wire)+8))
	copy(p[28:], wire)
	return p
}
func a(host string, ip [4]byte) dnsmessage.Resource {
	return dnsmessage.Resource{Header: dnsmessage.ResourceHeader{Name: name(host), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 60}, Body: &dnsmessage.AResource{A: ip}}
}

func TestSuffixBoundary(t *testing.T) {
	for host, want := range map[string]bool{"api.ozon.ru": true, "A.B.OZON.RU.": true, "ozon.ru": false, "evilozon.ru": false, "ozon.ru.evil.org": false} {
		if Matches(host, "ozon.ru") != want {
			t.Fatal(host)
		}
	}
}
func TestDomainRuleApexAndBoundary(t *testing.T) {
	for host, want := range map[string]bool{
		"2ip.ru": true, "RU.": true, "ru.evil.org": false, "evilru": false,
		"ozon.com": true, "api.ozon.com": true, "evilozon.com": false,
	} {
		rule := "domain:ru"
		if strings.Contains(host, "ozon") {
			rule = "domain:ozon.com"
		}
		if Matches(host, rule) != want {
			t.Fatalf("%s against %s", host, rule)
		}
	}
	if Matches("example.com", "domain:") {
		t.Fatal("empty domain rule")
	}
}

func TestDomainRuleInstallsMatchingIPv4Only(t *testing.T) {
	var installed []string
	o := New([]string{"domain:ru"}, func(routes []string) bool {
		installed = append([]string(nil), routes...)
		return true
	})
	o.Query(dnsPacket(t, "example.com", false))
	if !o.Answer(dnsPacket(t, "example.com", true, a("example.com", [4]byte{203, 0, 113, 9}))) || len(installed) != 0 {
		t.Fatal("foreign domain escaped VPN")
	}
	o.Query(dnsPacket(t, "2ip.ru", false))
	if !o.Answer(dnsPacket(t, "2ip.ru", true, a("2ip.ru", [4]byte{203, 0, 113, 10}))) {
		t.Fatal("matching DNS answer was not released")
	}
	if len(installed) != 1 || installed[0] != "203.0.113.10/32" {
		t.Fatalf("domain did not become an IPv4 exclusion: %v", installed)
	}
}

func TestTLSFallbackInstallsCachedDomainIP(t *testing.T) {
	var installed []string
	o := New([]string{"domain:ru"}, func(routes []string) bool {
		installed = append([]string(nil), routes...)
		return true
	})
	w := helloFixture(t)
	p := tlsPacket(100, w)
	// The shared TLS fixture names api.ozon.ru and targets 185.73.192.1.
	if !o.TLS(p) || len(installed) != 1 || installed[0] != "185.73.192.1/32" {
		t.Fatalf("cached DNS TLS fallback did not install route: %v", installed)
	}
	o2 := New([]string{"domain:su"}, func([]string) bool { t.Fatal("unrelated TLS escaped"); return true })
	if !o2.TLS(p) {
		t.Fatal("unrelated TLS was blocked")
	}
}

func TestOverflowCanStayInsideVPN(t *testing.T) {
	calls := 0
	o := NewWithOverflowPolicy([]string{"domain:ru"}, true, func([]string) bool { calls++; return true })
	for i := 0; i < MaxAddresses; i++ {
		o.addresses[fmt.Sprintf("8.8.%d.1/32", i)] = true
	}
	q := dnsPacket(t, "2ip.ru", false)
	r := dnsPacket(t, "2ip.ru", true, a("2ip.ru", [4]byte{203, 0, 113, 1}))
	o.Query(q)
	if !o.Answer(r) || calls != 0 || len(o.addresses) != MaxAddresses {
		t.Fatal("overflow answer should continue through VPN without changing routes")
	}
}

func TestApplyBeforeAnswerAndRetry(t *testing.T) {
	calls := 0
	allow := false
	o := New([]string{"ozon.ru"}, func(routes []string) bool {
		calls++
		if len(routes) != 1 || routes[0] != "203.0.113.1/32" {
			t.Fatal(routes)
		}
		return allow
	})
	q := dnsPacket(t, "api.ozon.ru", false)
	r := dnsPacket(t, "api.ozon.ru", true, a("api.ozon.ru", [4]byte{203, 0, 113, 1}))
	if !o.Answer(r) || calls != 0 {
		t.Fatal("unsolicited answer learned")
	}
	o.Query(q)
	if o.Answer(r) || calls != 1 {
		t.Fatal("unacknowledged answer released")
	}
	allow = true
	if !o.Answer(r) || calls != 2 {
		t.Fatal("retry not installed")
	}
	o.Query(q)
	if !o.Answer(r) || calls != 2 {
		t.Fatal("duplicate apply")
	}
}
func TestCNAMEOnlyRelevantRecords(t *testing.T) {
	var installed []string
	o := New([]string{"ozon.ru"}, func(r []string) bool { installed = r; return true })
	o.Query(dnsPacket(t, "api.ozon.ru", false))
	cname := dnsmessage.Resource{Header: dnsmessage.ResourceHeader{Name: name("api.ozon.ru"), Type: dnsmessage.TypeCNAME, Class: dnsmessage.ClassINET}, Body: &dnsmessage.CNAMEResource{CNAME: name("cdn.example.net")}}
	r := dnsPacket(t, "api.ozon.ru", true, cname, a("cdn.example.net", [4]byte{203, 0, 113, 2}), a("unrelated.ru", [4]byte{8, 8, 8, 8}), a("api.ozon.ru", [4]byte{127, 0, 0, 1}), a("api.ozon.ru", [4]byte{192, 168, 1, 1}))
	if !o.Answer(r) || len(installed) != 1 || installed[0] != "203.0.113.2/32" {
		t.Fatal(installed)
	}
}
func TestWrongQuestionAndEndpoint(t *testing.T) {
	calls := 0
	o := New([]string{"ozon.ru"}, func([]string) bool { calls++; return true })
	o.Query(dnsPacket(t, "api.ozon.ru", false))
	o.Answer(dnsPacket(t, "other.ozon.ru", true, a("other.ozon.ru", [4]byte{8, 8, 8, 8})))
	r := dnsPacket(t, "api.ozon.ru", true, a("api.ozon.ru", [4]byte{8, 8, 8, 8}))
	r[12] = 9
	o.Answer(r)
	if calls != 0 {
		t.Fatal("unmatched response learned")
	}
}
func TestMalformedPacketsAndUnrelatedTraffic(t *testing.T) {
	o := New([]string{"ozon.ru"}, func([]string) bool { t.Fatal("unexpected apply"); return false })
	for n := 0; n < 80; n++ {
		p := make([]byte, n)
		o.Query(p)
		if !o.Answer(p) {
			t.Fatal(n)
		}
	}
	o.Query(dnsPacket(t, "example.com", false))
	o.Answer(dnsPacket(t, "example.com", true, a("example.com", [4]byte{8, 8, 8, 8})))
}
