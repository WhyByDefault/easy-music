package catalog

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// 固定占满导入槽和已到期的请求，避免依赖真实上游或等待十秒。
func TestImportQueueDeadline(t *testing.T) {
	i := imports{slot: make(chan struct{}, 1)}
	i.slot <- struct{}{}
	ctx, cancel := context.WithDeadline(t.Context(), time.Now().Add(-time.Second))
	defer cancel()
	req := httptest.NewRequestWithContext(ctx, "POST", "/v1/imports/add", strings.NewReader(`{"title":"A","key":"A"}`))
	req.Header.Set("X-P0-Member", "demo")
	out := httptest.NewRecorder()
	endpoint(i.addItem).ServeHTTP(out, req)
	var result struct{ Code, RequestID string }
	if err := json.Unmarshal(out.Body.Bytes(), &result); err != nil {
		t.Fatal(err)
	}
	if out.Code != 503 || result.Code != "import_busy" || result.RequestID == "" || result.RequestID != out.Header().Get("X-Request-Id") {
		t.Fatalf("排队超时响应错误 %d %s", out.Code, out.Body.String())
	}
}
