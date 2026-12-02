package main

import "testing"

func TestVKAuthRequiredClassification(t *testing.T) {
	cases := []struct {
		code int
		msg  string
		want bool
	}{
		{960, "Anonymous calls are disabled", true},
		{9005, "Call requires auth: anonymous calls are disabled", true},
		{9005, "Call not found", false},
		{951, "Call requires auth", false},
	}
	for _, tc := range cases {
		resp := map[string]interface{}{"error": map[string]interface{}{
			"error_code": float64(tc.code), "error_msg": tc.msg,
		}}
		if got := vkAuthRequiredError(resp) != nil; got != tc.want {
			t.Fatalf("code=%d msg=%q: got %v want %v", tc.code, tc.msg, got, tc.want)
		}
	}
}

func Test9005CallNotFoundIsCallUnavailable(t *testing.T) {
	resp := map[string]interface{}{"error": map[string]interface{}{
		"error_code": float64(9005), "error_msg": "Call not found",
	}}
	if got := fatalCallError(resp); got == nil || got.Code != 9005 {
		t.Fatalf("expected call-unavailable 9005, got %#v", got)
	}
}
