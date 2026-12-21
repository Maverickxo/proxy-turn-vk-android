package proxy

import "testing"

func TestAndroidWorkspaceLinkRouting(t *testing.T) {
	cases := []struct {
		link string
		kind callLinkKind
		code string
	}{
		{"https://calls.myteam.mail.ru/join/AbCdEf-0123_xyzXYZ", callLinkWorkspace, "AbCdEf-0123_xyzXYZ"},
		{"calls.myteam.mail.ru/join/AbCdEf-0123_xyzXYZ?x=1", callLinkWorkspace, "AbCdEf-0123_xyzXYZ"},
		{"workspace:AbCdEf-0123_xyzXYZ", callLinkWorkspace, "AbCdEf-0123_xyzXYZ"},
		{"https://vk.com/call/join/legacy-id", callLinkVK, "legacy-id"},
	}
	for _, tc := range cases {
		kind, code := parseCallLink(tc.link)
		if kind != tc.kind || code != tc.code {
			t.Fatalf("parseCallLink(%q) = (%v,%q), want (%v,%q)", tc.link, kind, code, tc.kind, tc.code)
		}
	}
}

func TestAndroidWorkspaceLinkNeverFallsBackToVK(t *testing.T) {
	if kind, _ := parseCallLink("https://calls.myteam.mail.ru/join/abc_DEF-123"); kind != callLinkWorkspace {
		t.Fatalf("WorkSpace link classified as %v", kind)
	}
	if kind, _ := parseCallLink("https://calls.myteam.mail.ru/not-a-join"); kind != callLinkWorkspace {
		t.Fatalf("WorkSpace host with invalid path must remain isolated, got %v", kind)
	}
}
