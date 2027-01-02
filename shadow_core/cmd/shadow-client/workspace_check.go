package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"time"

	"github.com/cacggghp/vk-turn-proxy/pkg/proxy"
)

func runWorkspaceCheck(in io.Reader, out io.Writer) {
	run := time.Now().UnixMilli()
	emit := func(event map[string]any) {
		event["run"] = run
		payload, _ := json.Marshal(event)
		fmt.Fprintf(out, "DIAG|%s\n", payload)
	}
	emit(map[string]any{"ev": "start", "trigger": "manual", "mode": "workspace"})
	defer emit(map[string]any{"ev": "end"})
	var req struct{ Peer, Link, Password, Turn, Transport string }
	if json.NewDecoder(io.LimitReader(in, 65536)).Decode(&req) != nil {
		emit(map[string]any{"ev": "verdict", "sev": "error", "code": "config", "title": "Проверьте параметры WorkSpace"})
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	elapsed, err := proxy.CheckWorkspace(ctx, req.Peer, req.Link, req.Password, splitNonEmpty(req.Turn), req.Transport != "tcp")
	emit(workspaceVerdict(elapsed, err))
}

// Keep native errors, call URLs and credentials out of the diagnostic stream.
func workspaceVerdict(elapsed time.Duration, err error) map[string]any {
	if err == nil && elapsed > 0 {
		ms := max(1, elapsed.Milliseconds())
		return map[string]any{
			"ev": "verdict", "sev": "ok", "code": "workspace_connected",
			"title": fmt.Sprintf("Сервер доступен через WorkSpace · %d мс", ms),
			"text":  "Получен доступ к TURN и выполнено рукопожатие с сервером.",
			"facts": map[string]string{"handshake_ms": fmt.Sprint(ms)},
		}
	}
	title := "Нет ответа через WorkSpace"
	detail := "Проверьте ссылку WorkSpace, адрес сервера и пароль подключения."
	var dns *net.DNSError
	switch {
	case errors.As(err, &dns):
		title, detail = "Не удалось определить адрес", "Проверьте сеть и адрес сервера."
	case errors.Is(err, proxy.ErrWorkspaceCaptcha):
		title, detail = "WorkSpace запросил проверку", "Повторите попытку позже."
	case errors.Is(err, context.DeadlineExceeded):
		title, detail = "Время проверки истекло", "Проверьте сеть и повторите попытку."
	}
	return map[string]any{"ev": "verdict", "sev": "error", "code": "workspace_failed", "title": title, "text": detail}
}

// Dedicated diagnostic process: all private fields arrive through the pipe.
// Emit only fixed messages and elapsed time, never the underlying error text.
func runAccountCheck(in io.Reader, out io.Writer) {
	run := time.Now().UnixMilli()
	emit := func(event map[string]any) {
		event["run"] = run
		payload, _ := json.Marshal(event)
		fmt.Fprintf(out, "DIAG|%s\n", payload)
	}
	emit(map[string]any{"ev": "start", "trigger": "manual", "mode": "vk"})
	defer emit(map[string]any{"ev": "end"})
	var req struct {
		Peer, Password, Turn, Transport, Token, Cookie string
		Expiry                                         int64
		Links                                          []string
	}
	fail := func(title string) {
		emit(map[string]any{"ev": "verdict", "sev": "error", "code": "vk_failed", "title": title})
	}
	if json.NewDecoder(io.LimitReader(in, 65536)).Decode(&req) != nil || (req.Token == "") == (req.Cookie == "") || len(req.Links) == 0 {
		fail("Проверьте параметры входа VK")
		return
	}
	if req.Token != "" {
		if req.Expiry != 0 && req.Expiry <= time.Now().Unix() {
			fail("Сессия VK завершена. Войдите в VK повторно")
			return
		}
		proxy.SetVKAPIAuth(req.Token, req.Expiry, req.Links)
	} else {
		proxy.SetVKCookieAuth(true, req.Cookie, req.Links)
	}
	defer proxy.SetVKCookieAuth(false, "", nil)
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	elapsed, err := proxy.CheckAccount(ctx, req.Peer, req.Links, req.Password, splitNonEmpty(req.Turn), req.Transport != "tcp")
	if err != nil || elapsed <= 0 {
		var dns *net.DNSError
		switch {
		case errors.Is(err, proxy.ErrCookieRejected) || proxy.CookieAuthFatalError() != "":
			fail("Сессия VK завершена. Войдите в VK повторно")
		case errors.As(err, &dns):
			fail("Не удалось определить адрес. Проверьте DNS и сеть")
		default:
			fail("Нет ответа через VK. Проверьте комнаты и доступность сервера")
		}
		return
	}
	ms := max(1, elapsed.Milliseconds())
	emit(map[string]any{"ev": "verdict", "sev": "ok", "code": "vk_connected", "title": fmt.Sprintf("Сервер доступен через VK · %d мс", ms), "facts": map[string]string{"handshake_ms": fmt.Sprint(ms), "rtt_ms": fmt.Sprint(ms)}})
}
