package playhistory_test

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory"
)

func setupHTTPTestServer(t *testing.T) (http.Handler, *auth.Service, *platform.Store, string, string) {
	t.Helper()
	ctx := context.Background()
	dataDir := t.TempDir()
	store, err := platform.OpenStore(ctx, platform.StoreOptions{
		Path:       filepath.Join(dataDir, "easymusic.db"),
		Migrations: v7Migrations(),
	})
	if err != nil {
		t.Fatalf("打开测试库失败: %v", err)
	}
	t.Cleanup(func() { _ = store.Close(ctx) })

	authSvc, err := auth.NewService(ctx, auth.ServiceOptions{
		Store:          store,
		DataDir:        dataDir,
		BootstrapToken: "test-setup-token-1234567890",
	})
	if err != nil {
		t.Fatalf("初始化 auth 失败: %v", err)
	}
	authHTTP := auth.NewHTTPHandlers(auth.HTTPOptions{
		Service:      authSvc,
		CookieSecure: "never",
	})
	histSvc := playhistory.NewService(playhistory.ServiceOptions{Store: store})

	handler := platform.NewHTTPHandler(platform.HTTPOptions{
		DataDir: dataDir,
		DBDir:   dataDir,
		Store:   store,
		Register: func(mux *http.ServeMux) {
			authHTTP.Register(mux)
			histSvc.Register(mux, authHTTP.RequireAuth)
		},
	})

	// 初始化管理员并准备一条曲目
	issued, err := authSvc.BootstrapAdmin(ctx, auth.BootstrapInput{
		SetupToken: "test-setup-token-1234567890",
		Username:   "admin",
		Password:   "strong-test-pass-123!",
		Transport:  auth.TransportBearer,
	})
	if err != nil {
		t.Fatalf("初始化管理员失败: %v", err)
	}
	err = store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO catalog_tracks(id) VALUES(?)`, trackA)
		return err
	})
	if err != nil {
		t.Fatalf("写入测试曲目失败: %v", err)
	}

	cookieSession, err := authSvc.Login(ctx, auth.LoginInput{
		Username:  "admin",
		Password:  "strong-test-pass-123!",
		Transport: auth.TransportCookie,
	})
	if err != nil {
		t.Fatalf("Cookie 登录失败: %v", err)
	}
	_ = cookieSession
	return handler, authSvc, store, issued.AccessToken, cookieSession.AccessToken + "|" + cookieSession.CSRFToken
}

func TestHTTPAuthCSRFStrictJSONAndHeaders(t *testing.T) {
	handler, _, _, bearerTok, cookieAndCSRF := setupHTTPTestServer(t)
	var cookieTok, csrfTok string
	for i := 0; i < len(cookieAndCSRF); i++ {
		if cookieAndCSRF[i] == '|' {
			cookieTok = cookieAndCSRF[:i]
			csrfTok = cookieAndCSRF[i+1:]
			break
		}
	}

	// 1. 匿名请求被拒绝（401），忽略 X-P0-Member
	for _, method := range []string{http.MethodPost, http.MethodGet} {
		req := httptest.NewRequest(method, "http://127.0.0.1/v1/history/events", bytes.NewBufferString(`{"events":[]}`))
		req.Header.Set("X-P0-Member", "demo")
		req.Header.Set("Content-Type", "application/json")
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		if rec.Code != http.StatusUnauthorized {
			t.Fatalf("%s 匿名应返回 401，实际 %d", method, rec.Code)
		}
		if rec.Header().Get("Cache-Control") != "no-store" || rec.Header().Get("X-Request-Id") == "" {
			t.Fatalf("缺少标准安全响应头: %+v", rec.Header())
		}
	}

	// 2. Cookie 写请求缺少 CSRF 或跨源被 403 拒绝
	validBody := `{"events":[{"eventId":"http-evt-1","trackId":"` + trackA + `","playedAt":"2026-01-01T00:00:00Z"}]}`
	req := httptest.NewRequest(http.MethodPost, "http://127.0.0.1/v1/history/events", bytes.NewBufferString(validBody))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "http://127.0.0.1")
	req.AddCookie(&http.Cookie{Name: "em_session", Value: cookieTok})
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("Cookie 缺少 CSRF 应返回 403，实际 %d (%s)", rec.Code, rec.Body.String())
	}

	// Cookie 带同源 Origin + CSRF + JSON Content-Type 成功
	req = httptest.NewRequest(http.MethodPost, "http://127.0.0.1/v1/history/events", bytes.NewBufferString(validBody))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", "http://127.0.0.1")
	req.Header.Set("X-CSRF-Token", csrfTok)
	req.AddCookie(&http.Cookie{Name: "em_session", Value: cookieTok})
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("Cookie 合法写请求应返回 200，实际 %d (%s)", rec.Code, rec.Body.String())
	}
	var batchRes contract.PlayEventBatchResult
	if err := json.Unmarshal(rec.Body.Bytes(), &batchRes); err != nil || batchRes.Accepted != 1 || batchRes.Deduplicated != 0 {
		t.Fatalf("响应体不符: %s", rec.Body.String())
	}

	// 3. Bearer 请求禁止传入未知字段（如 member/userId）与非 JSON Content-Type
	badFieldBody := `{"events":[{"eventId":"http-evt-2","trackId":"` + trackA + `","playedAt":"2026-01-01T00:00:00Z","member":"other"}]}`
	req = httptest.NewRequest(http.MethodPost, "http://127.0.0.1/v1/history/events", bytes.NewBufferString(badFieldBody))
	req.Header.Set("Authorization", "Bearer "+bearerTok)
	req.Header.Set("Content-Type", "application/json")
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("携带未知字段应返回 400，实际 %d", rec.Code)
	}

	req = httptest.NewRequest(http.MethodPost, "http://127.0.0.1/v1/history/events", bytes.NewBufferString(validBody))
	req.Header.Set("Authorization", "Bearer "+bearerTok)
	req.Header.Set("Content-Type", "text/plain")
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("非 JSON Content-Type 应返回 400，实际 %d", rec.Code)
	}

	// 4. GET 拒绝未知查询参数（如 ?member=other）
	req = httptest.NewRequest(http.MethodGet, "http://127.0.0.1/v1/history/events?member=other", nil)
	req.Header.Set("Authorization", "Bearer "+bearerTok)
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("GET 携带未知查询参数应返回 400，实际 %d", rec.Code)
	}

	// 5. GET 正常回读
	req = httptest.NewRequest(http.MethodGet, "http://127.0.0.1/v1/history/events?limit=10", nil)
	req.Header.Set("Authorization", "Bearer "+bearerTok)
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("GET 回读应返回 200，实际 %d (%s)", rec.Code, rec.Body.String())
	}
	var page contract.PlayEventPage
	if err := json.Unmarshal(rec.Body.Bytes(), &page); err != nil {
		t.Fatalf("解析 PlayEventPage 失败: %v", err)
	}
	if page.Total != 1 || len(page.Items) != 1 || page.Items[0].EventID != "http-evt-1" {
		t.Fatalf("GET 回读内容不符: %+v", page)
	}
}
