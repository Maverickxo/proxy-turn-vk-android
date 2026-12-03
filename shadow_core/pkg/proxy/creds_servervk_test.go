package proxy

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"
	"testing"
)

type brokerRoundTrip func(*http.Request) (*http.Response, error)

func (f brokerRoundTrip) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func brokerConfig() *ServerVKConfig {
	return &ServerVKConfig{URL: "https://example.test:8443/v1/vk", Password: "synthetic-secret", DeviceID: "11111111-1111-4111-8111-111111111111", Hashes: []string{"test_hash_123"}}
}
func TestServerVKIsolationAndCache(t *testing.T) {
	t.Cleanup(func() { SetVKCookieAuth(false, "", nil) })
	c := brokerConfig()
	if err := SetServerVK(c); err != nil {
		t.Fatal(err)
	}
	mode := credCacheModeNow()
	if !authenticatedCredMode(mode) || mode == credCacheModeCookie || strings.Contains(mode, c.Password) {
		t.Fatal("cache not isolated")
	}
	c.DeviceID = "22222222-2222-4222-8222-222222222222"
	if err := SetServerVK(c); err != nil {
		t.Fatal(err)
	}
	if mode == credCacheModeNow() {
		t.Fatal("devices share cache identity")
	}
	SetVKCookieAuth(true, "private-cookie", []string{"personal_hash"})
	if serverVK.Load() != nil || credCacheModeNow() != credCacheModeCookie {
		t.Fatal("personal mode retained server session")
	}
	SetVKCookieAuth(false, "", nil)
	if credCacheModeNow() != credCacheModeAnon {
		t.Fatal("anonymous mode regression")
	}
}
func TestServerVKHTTPAndNoAnonymousFallback(t *testing.T) {
	old := serverVKHTTPClient
	t.Cleanup(func() { serverVKHTTPClient = old; SetVKCookieAuth(false, "", nil) })
	requests := 0
	code := ""
	serverVKHTTPClient = &http.Client{Transport: brokerRoundTrip(func(r *http.Request) (*http.Response, error) {
		requests++
		var q map[string]string
		if json.NewDecoder(r.Body).Decode(&q) != nil || q["operation"] != "turn" || q["hash"] != "test_hash_123" || q["password"] != "synthetic-secret" {
			t.Fatal("incorrect broker payload")
		}
		if r.Header.Get("Cookie") != "" {
			t.Fatal("cookie sent to broker")
		}
		body := `{"ok":true,"turn":{"username":"test","password":"secret","addresses":["relay.example:3478"]}}`
		if code != "" {
			body = `{"ok":false,"code":"` + code + `"}`
		}
		return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(body)), Header: make(http.Header)}, nil
	})}
	if err := SetServerVK(brokerConfig()); err != nil {
		t.Fatal(err)
	}
	creds, err := cookieCredForSlot(context.Background(), 0, nil, nil, nil)
	if err != nil || creds.Address != "relay.example:3478" || requests != 1 {
		t.Fatal(creds, err, requests)
	}
	_, err = cookieCredForSlot(context.Background(), 0, nil, nil, nil)
	if err != nil || requests != 1 {
		t.Fatal("cached call was reminted", err, requests)
	}
	code = "server_vk_session_expired"
	if err = SetServerVK(brokerConfig()); err != nil {
		t.Fatal(err)
	}
	_, err = cookieCredForSlot(context.Background(), 0, nil, nil, nil)
	if !errors.Is(err, ErrCookieRejected) || requests != 2 {
		t.Fatal("did not surface server session expiry", err, requests)
	}
}
func TestServerVKRejectsUnsafeConfiguration(t *testing.T) {
	t.Cleanup(func() { SetVKCookieAuth(false, "", nil) })
	for _, endpoint := range []string{"http://example.test/v1/vk", "https://user@example.test/v1/vk", "https://example.test/v1/vk?secret=x", "https://example.test/panel/"} {
		c := brokerConfig()
		c.URL = endpoint
		if SetServerVK(c) == nil {
			t.Fatal("unsafe endpoint accepted")
		}
	}
}
