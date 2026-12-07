package proxy

import (
	"context"
	"crypto/x509"
	"errors"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	utls "github.com/bogdanfinn/utls"
)

// Exercise actual TLS + HTTP/2 serialization, not only the Request struct.
// This uses a loopback server and a synthetic credential, never VK.
func TestVKAPITokenHTTP2WireRequest(t *testing.T) {
	seen := make(chan string, 1)
	server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.ProtoMajor != 2 || r.Method != "POST" || r.URL.Path != "/method/calls.getSettings" || r.Host == "" {
			t.Error("missing HTTP/2 request metadata", r.Proto, r.Method, r.URL.Path)
		}
		if err := r.ParseForm(); err != nil || r.PostForm.Get("env") != "production" || r.Header.Get("Authorization") != "Bearer synthetic-api" {
			t.Error("missing request form or authorization")
		}
		seen <- r.URL.Path
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"response":{"public_key":"synthetic"}}`)
	}))
	server.EnableHTTP2 = true
	server.Config.ErrorLog = log.New(io.Discard, "", 0)
	server.StartTLS()
	defer server.Close()
	client := newVKAPITokenClient()
	transport := client.Transport
	if transport == nil {
		transport = fhttp.DefaultTransport.(*fhttp.Transport).Clone()
	}
	// Each production client owns this transport. Do not Clone again here:
	// fhttp.Clone itself loses PseudoHeaderOrder.
	tlsTransport := transport.(*fhttp.Transport)
	pool := x509.NewCertPool()
	pool.AddCert(server.Certificate())
	tlsTransport.TLSClientConfig = &utls.Config{RootCAs: pool}
	tlsTransport.Proxy = nil
	client.Transport = tlsTransport
	client.Timeout = 3 * time.Second
	defer tlsTransport.CloseIdleConnections()
	req, err := fhttp.NewRequest("POST", server.URL+"/method/calls.getSettings", strings.NewReader("v=5.280&env=production"))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Authorization", "Bearer synthetic-api")
	resp, err := client.Do(req)
	if err != nil {
		t.Fatal("HTTP/2 request failed before reaching handler:", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatal("unexpected response", resp.StatusCode)
	}
	select {
	case <-seen:
	default:
		t.Fatal("request metadata did not reach server")
	}
}

func TestVKAPITokenSelectionIsolation(t *testing.T) {
	t.Cleanup(func() { SetVKCookieAuth(false, "", nil) })
	SetVKCookieAuth(true, "synthetic-cookie", []string{"old-room"})
	cookieMu.Lock()
	cookieCache["old-room"] = &cookieCachedCred{creds: &TURNCreds{Username: "old", Address: "old-relay"}}
	cookieMu.Unlock()
	SetVKAPIAuth("synthetic-api", time.Now().Add(time.Hour).Unix(), []string{"new-room"})
	if vkCookieHeader() != "" || vkAPIState.Load() == nil || !cookieAuthEnabled.Load() || len(cookieCache) != 0 {
		t.Fatal("credential types or previous account cache mixed")
	}
	if len(cookieLinks()) != 1 || cookieLinks()[0] != "new-room" {
		t.Fatal("wrong room projection")
	}
	SetVKAPIAuth("synthetic-expired", 1, []string{"new-room"})
	_, err := cookieCredForSlot(context.Background(), 0, nil, nil, nil)
	if !errors.Is(err, ErrCookieRejected) {
		t.Fatal("expired API token must stop before any network/fallback")
	}
	SetVKCookieAuth(true, "replacement-cookie", []string{"old-room"})
	if vkAPIState.Load() != nil || vkCookieHeader() != "replacement-cookie" {
		t.Fatal("API credential survives cookie switch")
	}
	SetVKAPIAuth("synthetic-api", 0, []string{"new-room"})
	SetVKCookieAuth(false, "", nil)
	if vkAPIState.Load() != nil || cookieAuthEnabled.Load() {
		t.Fatal("API credential survives disabling account auth")
	}
}

func qrReply(body string) *fhttp.Response {
	return &fhttp.Response{StatusCode: 200, Header: make(fhttp.Header), Body: io.NopCloser(strings.NewReader(body))}
}

func TestVKAPITokenAuthenticatedChain(t *testing.T) {
	for _, cookieMode := range []bool{false, true} {
		t.Run(map[bool]string{true: "legacy-cookie", false: "qr-token"}[cookieMode], func(t *testing.T) {
			calls := []string{}
			do := func(r *fhttp.Request) (*fhttp.Response, error) {
				if err := r.ParseForm(); err != nil {
					t.Fatal(err)
				}
				if r.Method != "POST" || r.URL.Scheme != "https" {
					t.Fatal("invalid request")
				}
				if !cookieMode && r.Header.Get("Cookie") != "" {
					t.Fatal("QR token leaked into cookies")
				}
				if r.URL.Host == "login.vk.ru" {
					if !cookieMode {
						t.Fatal("token path must skip web_token")
					}
					calls = append(calls, "web_token")
					return qrReply(`{"data":{"access_token":"synthetic-api"}}`), nil
				}
				if r.URL.Host == "api.vk.ru" {
					if !cookieMode {
						// Match VKQRTransport.verifyCalls, which succeeded on the
						// device: native bearer request, production env, no web origin.
						if r.PostForm.Get("v") != "5.280" || r.PostForm.Get("env") != "production" ||
							r.Header.Get("Origin") != "" || r.Header.Get("Referer") != "" {
							return &fhttp.Response{StatusCode: 400, Body: io.NopCloser(strings.NewReader(`{"error":"native request mismatch"}`))}, nil
						}
					} else if r.Header.Get("Origin") != "https://vk.ru" || r.Header.Get("Cookie") != "remixsid=synthetic" {
						t.Fatal("legacy web request changed")
					}
					if r.Header.Get("Authorization") != "Bearer synthetic-api" {
						t.Fatal("missing Bearer auth")
					}
					calls = append(calls, r.URL.Path)
					switch r.URL.Path {
					case "/method/calls.getSettings":
						return qrReply(`{"response":{"public_key":"synthetic-key"}}`), nil
					case "/method/messages.getCallToken":
						return qrReply(`{"response":{"token":"synthetic-calls","api_base_url":"https://calls.okcdn.ru"}}`), nil
					default:
						t.Fatal("unexpected API method")
					}
				}
				if r.URL.Host != "calls.okcdn.ru" || r.Header.Get("Authorization") != "" {
					t.Fatal("API token crossed host boundary")
				}
				calls = append(calls, r.Form.Get("method"))
				switch r.Form.Get("method") {
				case "auth.anonymLogin":
					if !strings.Contains(r.Form.Get("session_data"), `"auth_token":"synthetic-calls"`) {
						t.Fatal("not authenticated Calls login")
					}
					return qrReply(`{"session_key":"synthetic-session"}`), nil
				case "vchat.joinConversationByLink":
					if r.Form.Get("session_key") != "synthetic-session" || r.Form.Get("joinLink") != "fixture-room" || r.Form.Get("anonymToken") != "" {
						t.Fatal("wrong room auth")
					}
					return qrReply(`{"turn_server":{"username":"fixture-user","credential":"fixture-pass","urls":["turn:relay.example:3478"]}}`), nil
				default:
					t.Fatal("unexpected Calls method")
				}
				return nil, errors.New("unexpected request")
			}
			cookie, token := "", "synthetic-api"
			if cookieMode {
				cookie, token = "remixsid=synthetic", ""
			}
			creds, err := getVKAuthenticatedCreds(context.Background(), "fixture-room", cookie, token, do)
			if err != nil || creds == nil || creds.Username != "fixture-user" {
				t.Fatal("fixture chain failed", err)
			}
			want := 4
			if cookieMode {
				want++
			}
			if len(calls) != want {
				t.Fatal("unexpected extra requests", len(calls))
			}
		})
	}
}

func TestVKAPITokenFailureDoesNotFallBack(t *testing.T) {
	for _, code := range []string{"5", "15", "14", "6"} {
		requests := 0
		_, err := getVKAuthenticatedCreds(context.Background(), "room", "", "synthetic-api", func(*fhttp.Request) (*fhttp.Response, error) {
			requests++
			return qrReply(`{"error":{"error_code":` + code + `,"error_msg":"synthetic-api"}}`), nil
		})
		if err == nil || requests != 1 || strings.Contains(err.Error(), "synthetic-api") {
			t.Fatal("fallback or credential disclosure")
		}
		if code == "5" && !errors.Is(err, ErrCookieRejected) {
			t.Fatal("revoked token not classified")
		}
	}
}

func TestVKAPITokenHTTPFailureIsNotRoomDeletion(t *testing.T) {
	requests := 0
	_, err := getVKAuthenticatedCreds(context.Background(), "existing-room", "", "synthetic-api", func(*fhttp.Request) (*fhttp.Response, error) {
		requests++
		return &fhttp.Response{StatusCode: 400, Body: io.NopCloser(strings.NewReader(`{"error":"synthetic-api"}`))}, nil
	})
	if err == nil || requests != 1 || !strings.Contains(err.Error(), "calls.getSettings: VK API HTTP status 400") || strings.Contains(err.Error(), "synthetic-api") {
		t.Fatal("HTTP failure must stop once without leaking provider body")
	}
	if errors.Is(err, ErrCookieRejected) || strings.Contains(err.Error(), "Call not found") {
		t.Fatal("request failure must not imply account revocation or a missing room")
	}
}

func TestVKAPITokenHTTPDiagnosticsRedacted(t *testing.T) {
	for _, tc := range []struct {
		body, want string
		revoked    bool
	}{
		{`{"error":{"error_code":100,"error_msg":"synthetic-secret","request_params":[{"key":"access_token","value":"synthetic-secret"}]}}`, "VK error 100", false},
		{`{"error":{"error_code":5,"error_msg":"synthetic-secret"}}`, "VK error 5", true},
		{`{"error":"synthetic-secret"}`, "JSON without VK error code", false},
		{`<html>synthetic-secret</html>`, "non-JSON response", false},
	} {
		err := vkTokenHTTPError(400, []byte(tc.body))
		if !strings.Contains(err.Error(), tc.want) || strings.Contains(err.Error(), "synthetic-secret") || errors.Is(err, ErrCookieRejected) != tc.revoked {
			t.Fatal("unsafe or incorrect HTTP error classification", err)
		}
	}
}

func TestVKAPITokenRejectsUnsafeEndpoint(t *testing.T) {
	for _, endpoint := range []string{"http://calls.okcdn.ru", "https://okcdn.ru.evil.invalid", "https://evil.invalid", "https://name@calls.okcdn.ru", "https://calls.okcdn.ru?token=secret"} {
		requests := 0
		_, err := getVKAuthenticatedCreds(context.Background(), "room", "", "synthetic-api", func(r *fhttp.Request) (*fhttp.Response, error) {
			requests++
			if requests == 1 {
				return qrReply(`{"response":{"public_key":"key"}}`), nil
			}
			if requests > 2 {
				t.Fatal("credential sent to untrusted endpoint")
			}
			return qrReply(`{"response":{"token":"synthetic-calls","api_base_url":"` + endpoint + `"}}`), nil
		})
		if err == nil || requests != 2 {
			t.Fatal("unsafe endpoint accepted")
		}
	}
}

func TestVKAPITokenInvalidCredentialNeverRequests(t *testing.T) {
	for _, input := range [][2]string{{"cookie", "token"}, {"", "x\ny"}, {"", ""}} {
		_, err := getVKAuthenticatedCreds(context.Background(), "room", input[0], input[1], func(*fhttp.Request) (*fhttp.Response, error) { t.Fatal("network for invalid input"); return nil, nil })
		if err == nil {
			t.Fatal("invalid credential accepted")
		}
	}
}
