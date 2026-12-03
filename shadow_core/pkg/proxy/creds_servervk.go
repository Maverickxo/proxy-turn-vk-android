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
}

var serverVK atomic.Pointer[ServerVKConfig]
var serverVKHTTPClient = &http.Client{Timeout: 35 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

// SetServerVK is configured at tunnel startup. Broker errors never fall back
// to personal cookies or anonymous VK.
func SetServerVK(c *ServerVKConfig) error {
	serverVK.Store(nil)
	if c == nil {
		return nil
	}
	u, err := url.Parse(c.URL)
	if err != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || u.Path != "/v1/vk" || c.Password == "" || len(c.Hashes) == 0 || len(c.Hashes) > 4 {
		return errors.New("invalid server VK configuration")
	}
	if _, err = uuid.Parse(c.DeviceID); err != nil {
		return errors.New("invalid server VK device")
	}
	copy := *c
	copy.Hashes = append([]string(nil), c.Hashes...)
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
	body, _ := json.Marshal(map[string]string{"password": c.Password, "deviceID": c.DeviceID, "operation": "turn", "requestID": uuid.NewString(), "hash": hash})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.URL, bytes.NewReader(body))
	if err != nil {
		return nil, errors.New("server VK request invalid")
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := serverVKHTTPClient.Do(req)
	if err != nil {
		return nil, errors.New("server VK unavailable")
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
		return nil, errors.New("server VK invalid response")
	}
	if result.Code == "server_vk_session_expired" {
		return nil, fmtServerVKExpired()
	}
	if !result.OK || resp.StatusCode != 200 || result.TURN == nil {
		return nil, errors.New("server VK access unavailable")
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

func fmtServerVKExpired() error {
	return errors.Join(errors.New("Сессия VK сервера устарела. Администратору нужно войти в VK заново."), ErrCookieRejected)
}
