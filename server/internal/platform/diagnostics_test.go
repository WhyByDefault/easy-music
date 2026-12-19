package platform

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestLoggerRecentErrorsRingAndSanitization(t *testing.T) {
	logger, err := NewLogger(io.Discard, "info")
	if err != nil {
		t.Fatalf("NewLogger failed: %v", err)
	}

	// 2xx 不应进入最近错误列表
	logger.HTTPRequest("req-ok", "GET /v1/health", 200, "", 3*time.Millisecond)
	if got := logger.RecentErrors(10); len(got) != 0 {
		t.Fatalf("expected 0 errors after 200, got %d", len(got))
	}

	// 4xx/5xx 应记录模板路由、状态码、业务码与追踪号，按倒序返回
	logger.HTTPRequest("req-401", "GET /v1/admin/overview", 401, "unauthorized", 2*time.Millisecond)
	logger.HTTPRequest("req-503", "GET /v1/audio/{id}", 503, "audio_unavailable", 15*time.Millisecond)

	got := logger.RecentErrors(10)
	if len(got) != 2 {
		t.Fatalf("expected 2 errors, got %d", len(got))
	}
	if got[0].RequestID != "req-503" || got[0].Status != 503 || got[0].Code != "audio_unavailable" || got[0].Route != "GET /v1/audio/{id}" {
		t.Fatalf("unexpected newest error: %+v", got[0])
	}
	if got[1].RequestID != "req-401" || got[1].Status != 401 || got[1].Code != "unauthorized" {
		t.Fatalf("unexpected older error: %+v", got[1])
	}
	if _, err := time.Parse(time.RFC3339Nano, got[0].At); err != nil {
		t.Fatalf("expected RFC3339Nano UTC timestamp, got %q: %v", got[0].At, err)
	}
	if !strings.HasSuffix(got[0].At, "Z") {
		t.Fatalf("expected UTC timestamp ending with Z, got %q", got[0].At)
	}

	// 超过容量上限应淘汰最早条目
	for i := 0; i < 60; i++ {
		logger.HTTPRequest("req-fill", "GET /v1/admin/test", 500, "internal_error", time.Millisecond)
	}
	if all := logger.RecentErrors(100); len(all) != defaultDiagnosticRingCap {
		t.Fatalf("expected ring cap %d, got %d", defaultDiagnosticRingCap, len(all))
	}
	if limited := logger.RecentErrors(5); len(limited) != 5 {
		t.Fatalf("expected limited length 5, got %d", len(limited))
	}
}

func TestHTTPHandlerFeedsRecentErrorsWithoutRawQueryOrPath(t *testing.T) {
	logger, err := NewLogger(io.Discard, "info")
	if err != nil {
		t.Fatalf("NewLogger failed: %v", err)
	}
	h := NewHTTPHandler(HTTPOptions{
		DataDir: t.TempDir(),
		Logger:  logger,
	})
	req := httptest.NewRequest(http.MethodGet, "/v1/secret/token?password=should-not-leak", nil)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)

	if rec.Code != http.StatusNotFound {
		t.Fatalf("expected 404, got %d", rec.Code)
	}
	errs := logger.RecentErrors(10)
	if len(errs) != 1 {
		t.Fatalf("expected 1 error, got %d", len(errs))
	}
	if errs[0].Route != "unmatched" || errs[0].Code != "not_found" {
		t.Fatalf("unexpected diagnostic error: %+v", errs[0])
	}
	if strings.Contains(errs[0].Route, "secret") || strings.Contains(errs[0].Route, "should-not-leak") {
		t.Fatalf("raw path or query leaked into diagnostic ring: %+v", errs[0])
	}
	if errs[0].RequestID == "" || errs[0].RequestID != rec.Header().Get("X-Request-Id") {
		t.Fatalf("requestId mismatch: ring=%q header=%q", errs[0].RequestID, rec.Header().Get("X-Request-Id"))
	}
}
