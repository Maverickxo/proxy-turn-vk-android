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
