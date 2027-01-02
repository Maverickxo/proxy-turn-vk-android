package main

import (
	"bytes"
	"errors"
	"strings"
	"testing"
	"time"
)

func TestWorkspaceCheckVerdict(t *testing.T) {
	if v := workspaceVerdict(time.Millisecond, nil); v["sev"] != "ok" {
		t.Fatal(v)
	}
	if v := workspaceVerdict(0, nil); v["sev"] != "error" {
		t.Fatal("no handshake")
	}
	if v := workspaceVerdict(time.Millisecond, errors.New("fixture")); v["sev"] != "error" {
		t.Fatal("failure reported as success")
	}
	var out bytes.Buffer
	runWorkspaceCheck(strings.NewReader(`{"peer":"127.0.0.1:bad","link":"https://calls.myteam.mail.ru/join/fixture","password":"fixture"}`), &out)
	if !strings.Contains(out.String(), `"sev":"error"`) || strings.Contains(out.String(), "fixture") || strings.Count(out.String(), "DIAG|") != 3 {
		t.Fatal("expected a safe, complete error verdict")
	}
}

func TestAccountCheckFailsClosed(t *testing.T) {
	for _, input := range []string{
		`{"links":["fixture_room"]}`,
		`{"links":["fixture_room"],"cookie":"fixture","token":"fixture"}`,
		`{"links":["fixture_room"],"token":"fixture","expiry":1}`,
		`{"links":["https://calls.myteam.mail.ru/join/fixture"],"cookie":"fixture","peer":"localhost:56000","password":"fixture"}`,
		`{"links":["fixture_room"],"token":"fixture","peer":"127.0.0.1:bad","password":"fixture"}`,
		`{"links":["fixture_room"],"cookie":"fixture","peer":"127.0.0.1:bad","password":"fixture"}`,
	} {
		var out bytes.Buffer
		runAccountCheck(strings.NewReader(input), &out)
		if !strings.Contains(out.String(), `"sev":"error"`) || strings.Contains(out.String(), "fixture") || strings.Count(out.String(), "DIAG|") != 3 {
			t.Fatal("unsafe or missing verdict")
		}
	}
}
