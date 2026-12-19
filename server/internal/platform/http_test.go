package platform

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/contract"
)

func TestHTTPHealthInfoReadinessAndNoExperimentalRoutes(t *testing.T) {
	ctx := context.Background()
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	if err := os.MkdirAll(dataDir, 0o755); err != nil {
		t.Fatal(err)
	}
	store, err := OpenStore(ctx, StoreOptions{Path: filepath.Join(dataDir, "easymusic.db")})
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close(ctx)

	var logBuf bytes.Buffer
	logger, err := NewLogger(&logBuf, "info")
	if err != nil {
		t.Fatal(err)
	}

	handler := NewHTTPHandler(HTTPOptions{
		DataDir: dataDir,
		Store:   store,
		Logger:  logger,
		Capabilities: Capabilities{
			Version:    "0.1.0-test",
			Audio:      false,
			Transcode:  false,
			Relay:      false,
			InstanceID: "em_0123456789abcdef0123456789abcdef",
		},
	})

	doReq := func(method, target string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(method, target, nil)
		req.Header.Set("Authorization", "Bearer private-token-xyz")
		req.Header.Set("Cookie", "session=private-cookie-xyz")
		req.Header.Set("X-Request-Id", "client-forged-id")
		req.Header.Set("X-P0-Member", "demo")
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec
	}

	// 1. 正常就绪 200
	rec := doReq(http.MethodGet, "/v1/health")
	if rec.Code != http.StatusOK {
		t.Fatalf("health status = %d, want 200", rec.Code)
	}
	if rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("Cache-Control = %q, want no-store", rec.Header().Get("Cache-Control"))
	}
	trace := rec.Header().Get("X-Request-Id")
	if trace == "" || trace == "client-forged-id" {
		t.Fatalf("invalid X-Request-Id = %q", trace)
	}
	var health contract.HealthStatus
	if err := json.Unmarshal(rec.Body.Bytes(), &health); err != nil || !health.Ready {
		t.Fatalf("health body = %s (err=%v)", rec.Body.String(), err)
	}

	rec = doReq(http.MethodGet, "/v1/info")
	if rec.Code != http.StatusOK {
		t.Fatalf("info status = %d, want 200", rec.Code)
	}
	var info contract.ServiceInfo
	if err := json.Unmarshal(rec.Body.Bytes(), &info); err != nil {
		t.Fatalf("decode info: %v", err)
	}
	if info.APIVersion != "v1" || info.Version != "0.1.0-test" || info.Audio || info.Transcode == nil || *info.Transcode || info.Relay == nil || *info.Relay || info.InstanceID == nil || *info.InstanceID != "em_0123456789abcdef0123456789abcdef" {
		t.Fatalf("unexpected info: %+v", info)
	}

	// HEAD 无正文
	headRec := doReq(http.MethodHead, "/v1/info")
	if headRec.Code != http.StatusOK || headRec.Body.Len() != 0 {
		t.Fatalf("HEAD info = status %d len %d", headRec.Code, headRec.Body.Len())
	}

	// 2. 数据目录失联 -> 503 -> 恢复 -> 200
	offline := filepath.Join(root, "offline")
	if err := os.Rename(dataDir, offline); err != nil {
		t.Fatal(err)
	}
	for _, path := range []string{"/v1/health", "/v1/info"} {
		r503 := doReq(http.MethodGet, path)
		if r503.Code != http.StatusServiceUnavailable {
			t.Fatalf("%s offline status = %d, want 503", path, r503.Code)
		}
		if r503.Header().Get("Cache-Control") != "no-store" {
			t.Fatalf("%s offline missing no-store", path)
		}
		var prob contract.Problem
		if err := json.Unmarshal(r503.Body.Bytes(), &prob); err != nil {
			t.Fatalf("decode 503 problem: %v", err)
		}
		if prob.Status != 503 || prob.Code != "not_ready" || prob.RequestID != r503.Header().Get("X-Request-Id") || prob.Detail == "" {
			t.Fatalf("unexpected 503 problem: %+v", prob)
		}
		if path == "/v1/health" {
			var hp contract.HealthProblem
			if err := json.Unmarshal(r503.Body.Bytes(), &hp); err != nil || hp.Ready {
				t.Fatalf("unexpected health 503 body: %s (err=%v)", r503.Body.String(), err)
			}
		}
		if strings.Contains(r503.Body.String(), root) {
			t.Fatalf("503 leaked path: %s", r503.Body.String())
		}
	}

	if err := os.Rename(offline, dataDir); err != nil {
		t.Fatal(err)
	}
	if doReq(http.MethodGet, "/v1/health").Code != http.StatusOK || doReq(http.MethodGet, "/v1/info").Code != http.StatusOK {
		t.Fatal("expected 200 recovery after restoring dataDir")
	}

	// 3. 无实验路由（404）与错误方法（405 + Allow）
	for _, p := range []string{"/", "/v1/tracks", "/v1/events", "/v1/storage", "/v1/snapshot", "/v1/audio/1", "/v1/legacy/preview", "/v1/imports/preview", "/v1/audio-cache", "/v1/private-secret?token=private-query-xyz"} {
		r404 := doReq(http.MethodGet, p)
		if r404.Code != http.StatusNotFound {
			t.Fatalf("GET %s status = %d, want 404", p, r404.Code)
		}
		var prob contract.Problem
		if err := json.Unmarshal(r404.Body.Bytes(), &prob); err != nil || prob.Code != "not_found" || prob.RequestID != r404.Header().Get("X-Request-Id") {
			t.Fatalf("GET %s unexpected 404 body: %s", p, r404.Body.String())
		}
	}

	r405 := doReq(http.MethodPost, "/v1/info")
	if r405.Code != http.StatusMethodNotAllowed || r405.Header().Get("Allow") != "GET, HEAD" {
		t.Fatalf("POST /v1/info = status %d Allow=%q", r405.Code, r405.Header().Get("Allow"))
	}
	head405 := doReq(http.MethodDelete, "/v1/health")
	if head405.Code != http.StatusMethodNotAllowed {
		t.Fatalf("DELETE /v1/health = %d, want 405", head405.Code)
	}

	// 4. 结构化诊断日志严格脱敏，不包含虚构路径、凭据、查询参数或伪造追踪号
	logs := logBuf.String()
	for _, forbidden := range []string{root, "private-token-xyz", "private-cookie-xyz", "client-forged-id", "private-secret", "private-query-xyz"} {
		if strings.Contains(logs, forbidden) {
			t.Fatalf("structured logs leaked %q:\n%s", forbidden, logs)
		}
	}
	for _, line := range strings.Split(strings.TrimSpace(logs), "\n") {
		var row map[string]any
		if err := json.Unmarshal([]byte(line), &row); err != nil {
			t.Fatalf("log line is not valid JSON: %s (%v)", line, err)
		}
	}
}

func TestHTTPReadinessTracksSeparateDBDirAndTaskSummary(t *testing.T) {
	ctx := context.Background()
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	dbDir := filepath.Join(root, "db")
	for _, d := range []string{dataDir, dbDir} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	store, err := OpenStore(ctx, StoreOptions{Path: filepath.Join(dbDir, "easymusic.db")})
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close(ctx)

	var logBuf bytes.Buffer
	logger, err := NewLogger(&logBuf, "info")
	if err != nil {
		t.Fatal(err)
	}
	logger.TaskSummary("backup", "failed", "snapshot_failed", 0, 12)

	handler := NewHTTPHandler(HTTPOptions{
		DataDir: dataDir,
		DBDir:   dbDir,
		Store:   store,
		Logger:  logger,
	})

	call := func(path string) int {
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
		return rec.Code
	}
	if call("/v1/health") != http.StatusOK || call("/v1/info") != http.StatusOK {
		t.Fatal("expected 200 when both dataDir and dbDir are writable")
	}

	offlineDB := filepath.Join(root, "db-offline")
	if err := os.Rename(dbDir, offlineDB); err != nil {
		t.Fatal(err)
	}
	if call("/v1/health") != http.StatusServiceUnavailable || call("/v1/info") != http.StatusServiceUnavailable {
		t.Fatal("expected 503 when separate dbDir goes offline")
	}
	if err := os.Rename(offlineDB, dbDir); err != nil {
		t.Fatal(err)
	}
	if call("/v1/health") != http.StatusOK || call("/v1/info") != http.StatusOK {
		t.Fatal("expected 200 recovery after restoring separate dbDir")
	}

	if strings.Contains(logBuf.String(), root) {
		t.Fatalf("logs leaked root path: %s", logBuf.String())
	}
}
