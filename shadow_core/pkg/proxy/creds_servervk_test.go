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

func TestServerVKAcceptsTenRoomsAndRejectsAnEleventh(t *testing.T) {
	t.Cleanup(func() { SetVKCookieAuth(false, "", nil) })
	c := brokerConfig()
	c.Hashes = make([]string, serverVKMaxRooms)
	for i := range c.Hashes {
		c.Hashes[i] = "room_hash_" + string(rune('a'+i))
	}
	if err := SetServerVK(c); err != nil {
		t.Fatalf("ten-room server configuration rejected: %v", err)
	}
	c.Hashes = append(c.Hashes, "room_hash_extra")
	if err := SetServerVK(c); err == nil {
		t.Fatal("eleven-room server configuration accepted")
	}
}

func TestServerVKTransientFailureUsesOnlyVerifiedCache(t *testing.T) {
	old := serverVKHTTPClient
	t.Cleanup(func() { serverVKHTTPClient = old })
	serverVKHTTPClient = &http.Client{Transport: brokerRoundTrip(func(*http.Request) (*http.Response, error) {
		return nil, errors.New("offline")
	})}
	c := brokerConfig()
	c.CachedTurns = map[string]ServerVKCachedTURN{
		"test_hash_123": {Username: "4102444800:key", Password: "secret", Addresses: []string{"relay.example:3478"}},
	}
	creds, err := serverVKCreds(context.Background(), c, "test_hash_123")
	if err != nil || creds == nil || creds.Username != "4102444800:key" {
		t.Fatalf("cached TURN was not used for a transient outage: %#v %v", creds, err)
	}
}

func TestServerVKExplicitDenialNeverUsesCache(t *testing.T) {
	old := serverVKHTTPClient
	t.Cleanup(func() { serverVKHTTPClient = old })
	serverVKHTTPClient = &http.Client{Transport: brokerRoundTrip(func(*http.Request) (*http.Response, error) {
		return &http.Response{StatusCode: http.StatusForbidden, Body: io.NopCloser(strings.NewReader(`{"ok":false,"code":"access_disabled"}`)), Header: make(http.Header)}, nil
	})}
	c := brokerConfig()
	c.CachedTurns = map[string]ServerVKCachedTURN{
		"test_hash_123": {Username: "4102444800:key", Password: "secret", Addresses: []string{"relay.example:3478"}},
	}
	if _, err := serverVKCreds(context.Background(), c, "test_hash_123"); err == nil {
		t.Fatal("explicit broker denial unexpectedly used cached TURN")
	}
}

func TestServerVKFailurePolicyWithCache(t *testing.T) {
	old := serverVKHTTPClient
	t.Cleanup(func() { serverVKHTTPClient = old })
	c := brokerConfig()
	h := c.Hashes[0]
	c.CachedTurns = map[string]ServerVKCachedTURN{h: {Username: "4102444800:fixture", Password: "fixture", Addresses: []string{"relay.invalid:3478"}}}
	for _, test := range []struct {
		status int
		code   string
		accept bool
	}{
		{503, "access_disabled", false}, {500, "device_bound", false}, {503, "access_expired", false},
		{503, "traffic_limit", false}, {503, "unauthorized", false}, {403, "unavailable", false},
		{503, "server_timeout", true}, {503, "server_vk_session_expired", false},
	} {
		serverVKHTTPClient = &http.Client{Transport: brokerRoundTrip(func(r *http.Request) (*http.Response, error) {
			if _, ok := r.Context().Deadline(); !ok {
				t.Fatal("missing cached deadline")
			}
			return &http.Response{StatusCode: test.status, Body: io.NopCloser(strings.NewReader(`{"ok":false,"code":"` + test.code + `"}`)), Header: make(http.Header)}, nil
		})}
		got, err := serverVKCreds(context.Background(), c, h)
		if (got != nil) != test.accept || (err == nil) != test.accept {
			t.Errorf("wrong fallback for %s", test.code)
		}
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	serverVKHTTPClient = &http.Client{Transport: brokerRoundTrip(func(r *http.Request) (*http.Response, error) { return nil, context.Canceled })}
	if got, err := serverVKCreds(ctx, c, h); got != nil || !errors.Is(err, context.Canceled) {
		t.Fatal("cancelled attempt used cache")
	}
}
