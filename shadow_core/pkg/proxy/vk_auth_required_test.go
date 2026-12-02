package proxy

import "testing"

func vkErrorResponse(code float64, message string) map[string]interface{} {
	return map[string]interface{}{
		"error": map[string]interface{}{
			"error_code": code,
			"error_msg":  message,
		},
	}
}

func TestVKAuthRequiredNeedsCodeAndMessage(t *testing.T) {
	for _, tc := range []struct {
		name    string
		code    float64
		message string
		want    bool
	}{
		{"960 disabled", 960, "Anonymous calls are disabled", true},
		{"9005 auth", 9005, "Call requires auth: anonymous calls are disabled", true},
		{"9005 missing call", 9005, "Call not found", false},
		{"960 unrelated", 960, "Call not found", false},
		{"other code", 951, "Call requires auth", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			got := vkAuthRequiredError(vkErrorResponse(tc.code, tc.message)) != nil
			if got != tc.want {
				t.Fatalf("got %v, want %v", got, tc.want)
			}
		})
	}
}

func Test9005CallNotFoundRemainsCallError(t *testing.T) {
	resp := vkErrorResponse(9005, "Call not found")
	if vkAuthRequiredError(resp) != nil {
		t.Fatal("9005 Call not found must not request VK authorization")
	}
	if got := fatalCallError(resp); got == nil || got.Code != 9005 {
		t.Fatalf("expected call-unavailable 9005, got %#v", got)
	}
}
