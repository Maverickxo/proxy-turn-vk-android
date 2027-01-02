package proxy

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync/atomic"
	"time"

	"github.com/google/uuid"
)

type ServerVKConfig struct {
	URL      string   `json:"url"`
	Password string   `json:"password"`
	DeviceID string   `json:"deviceID"`
	Hashes   []string `json:"hashes"`
	// CachedTurns are encrypted/device-local last-known-good TURN credentials
	// supplied by Android. They are used only for transient broker failures;
	// explicit access/policy errors always fail closed.
	CachedTurns map[string]ServerVKCachedTURN `json:"cachedTurns,omitempty"`
}

type ServerVKCachedTURN struct {
	Username  string   `json:"username"`
	Password  string   `json:"password"`
	Addresses []string `json:"addresses"`
}

var serverVK atomic.Pointer[ServerVKConfig]
var serverVKHTTPClient = &http.Client{Timeout: 35 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

const serverVKMaxRooms = 10

var serverVKHashPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{8,512}$`)

// SetServerVK is configured at tunnel startup. Broker errors never fall back
// to personal cookies or anonymous VK.
func SetServerVK(c *ServerVKConfig) error {
	serverVK.Store(nil)
	if c == nil {
		return nil
	}
	u, err := url.Parse(c.URL)
	if err != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || u.Path != "/v1/vk" || c.Password == "" || len(c.Hashes) == 0 || len(c.Hashes) > serverVKMaxRooms {
		return errors.New("invalid server VK configuration")
	}
	seen := make(map[string]struct{}, len(c.Hashes))
	for _, hash := range c.Hashes {
		if !serverVKHashPattern.MatchString(hash) {
			return errors.New("invalid server VK hash")
		}
		if _, ok := seen[hash]; ok {
			return errors.New("duplicate server VK hash")
		}
		seen[hash] = struct{}{}
	}
	if _, err = uuid.Parse(c.DeviceID); err != nil {
		return errors.New("invalid server VK device")
	}
	copy := *c
	copy.Hashes = append([]string(nil), c.Hashes...)
	if c.CachedTurns != nil {
		copy.CachedTurns = make(map[string]ServerVKCachedTURN, len(c.CachedTurns))
		for hash, turn := range c.CachedTurns {
			turn.Addresses = append([]string(nil), turn.Addresses...)
			copy.CachedTurns[hash] = turn
		}
	}
	SetVKCookieAuth(true, "server-vk-no-cookie", copy.Hashes)
	serverVK.Store(&copy)
	return nil
}

func serverVKCacheMode() string {
	c := serverVK.Load()
	if c == nil {
		return ""
	}
	sum := sha256.Sum256([]byte(c.URL + "\x00" + c.Password + "\x00" + c.DeviceID + "\x00" + strings.Join(c.Hashes, ",")))
	return "server-vk:" + hex.EncodeToString(sum[:])
}

func serverVKCreds(ctx context.Context, c *ServerVKConfig, hash string) (*TURNCreds, error) {
	// Leave time for TURN allocation and handshake inside the app's VK step.
	// Only shorten the live request if this exact room has a usable fallback.
	parent := ctx
	if cached, _ := cachedServerVKCreds(c, hash, nil); cached != nil {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
	}
	body, _ := json.Marshal(map[string]string{"password": c.Password, "deviceID": c.DeviceID, "operation": "turn", "requestID": uuid.NewString(), "hash": hash})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.URL, bytes.NewReader(body))
	if err != nil {
		return nil, errors.New("server VK request invalid")
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := serverVKHTTPClient.Do(req)
	if err != nil {
		if parent.Err() != nil {
			return nil, parent.Err()
		}
		return cachedServerVKCreds(c, hash, errors.New("server VK unavailable"))
	}
	defer resp.Body.Close()
	var result struct {
		OK   bool   `json:"ok"`
		Code string `json:"code"`
		TURN *struct {
			Username  string   `json:"username"`
			Password  string   `json:"password"`
			Addresses []string `json:"addresses"`
		} `json:"turn"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 65536)).Decode(&result) != nil {
		failure := errors.New("server VK invalid response")
		if parent.Err() != nil {
			return nil, parent.Err()
		}
		if resp.StatusCode >= 500 || (resp.StatusCode == 200 && ctx.Err() == context.DeadlineExceeded) {
			return cachedServerVKCreds(c, hash, failure)
		}
		return nil, failure
	}
	if result.Code == "server_vk_session_expired" {
		return nil, fmtServerVKExpired()
	}
	if !result.OK || resp.StatusCode != 200 || result.TURN == nil {
		failure := errors.New("server VK access unavailable")
		temporary := result.Code == "unavailable" || result.Code == "server_timeout" || result.Code == "provider_unavailable"
		if parent.Err() == nil && (resp.StatusCode >= 500 && result.Code == "" || temporary && (resp.StatusCode == 200 || resp.StatusCode >= 500)) {
			return cachedServerVKCreds(c, hash, failure)
		}
		return nil, failure
	}
	t := result.TURN
	if t.Username == "" || t.Password == "" || len(t.Addresses) == 0 || len(t.Addresses) > 64 {
		return nil, errors.New("server VK invalid TURN")
	}
	for _, addr := range t.Addresses {
		if _, _, err = net.SplitHostPort(addr); err != nil {
			return nil, errors.New("server VK invalid relay")
		}
	}
	return &TURNCreds{Username: t.Username, Password: t.Password, Address: t.Addresses[0], Addresses: t.Addresses}, nil
}

func cachedServerVKCreds(c *ServerVKConfig, hash string, failure error) (*TURNCreds, error) {
	// A cache can never mask an explicit broker denial. This helper is called
	// only for transport/5xx failures above; keep the check local to make future
	// call sites safe as well.
	if c == nil || c.CachedTurns == nil {
		return nil, failure
	}
	value, ok := c.CachedTurns[hash]
	if !ok || value.Username == "" || value.Password == "" || len(value.Addresses) == 0 || len(value.Addresses) > 64 {
		return nil, failure
	}
	if expiry, valid := parseCredExpiry(value.Username); !valid || time.Until(expiry) < credExpiryBuffer {
		return nil, failure
	}
	for _, addr := range value.Addresses {
		if _, _, err := net.SplitHostPort(addr); err != nil {
			return nil, failure
		}
	}
	return &TURNCreds{Username: value.Username, Password: value.Password, Address: value.Addresses[0], Addresses: append([]string(nil), value.Addresses...)}, nil
}

func fmtServerVKExpired() error {
	return errors.Join(errors.New("Сессия VK сервера устарела. Администратору нужно войти в VK заново."), ErrCookieRejected)
}
