package proxy

import (
	"errors"
	"strings"
	"testing"
)

func TestCookieAPIErrorClassifiesRejectedSession(t *testing.T) {
	for _, code := range []float64{5, 18, 1117} {
		err := cookieAPIError(map[string]interface{}{
			"error": map[string]interface{}{
				"error_code": code,
				"error_msg":  "session unavailable",
			},
		})
		if !errors.Is(err, ErrCookieRejected) {
			t.Fatalf("code %.0f: expected ErrCookieRejected, got %v", code, err)
		}
	}
}

func TestCookieAPIErrorKeepsOtherFailuresNonFatal(t *testing.T) {
	err := cookieAPIError(map[string]interface{}{
		"error": map[string]interface{}{
			"error_code": float64(10),
			"error_msg":  "internal server error",
		},
	})
	if err == nil || errors.Is(err, ErrCookieRejected) {
		t.Fatalf("expected ordinary VK API error, got %v", err)
	}
	if !strings.Contains(err.Error(), "error_code=10") {
		t.Fatalf("missing safe error code: %v", err)
	}
}

func TestCookieAPIErrorReturnsNilWithoutError(t *testing.T) {
	if err := cookieAPIError(map[string]interface{}{"response": map[string]interface{}{}}); err != nil {
		t.Fatalf("expected nil, got %v", err)
	}
}
