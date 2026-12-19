package adminops

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/streaming/transcode"
)

func allowAdmin(_ bool, next http.HandlerFunc) http.HandlerFunc {
	return next
}

func denyMember(_ bool, _ http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		writeProblem(w, r, http.StatusForbidden, "forbidden", "需要管理员权限")
	}
}

func TestOverviewAndDiagnosticsResponsesAndSanitization(t *testing.T) {
	fixed := time.Date(2026, 12, 19, 1, 2, 3, 0, time.UTC)
	mux := http.NewServeMux()
	h := NewHandlers(Options{
		Now: func() time.Time { return fixed },
		CatalogStats: func(context.Context) (catalogscan.OverviewStats, error) {
			return catalogscan.OverviewStats{
				TotalTracks:       10,
				ActiveTracks:      7,
				DelistedTracks:    1,
				UnavailableTracks: 1,
				MissingTracks:     1,
				SourceCount:       2,
				DegradedSources: []catalogscan.DegradedSource{
					{ID: "SRC01", Status: "degraded", LatestScanID: "SCAN01"},
				},
			}, nil
		},
		TranscodeStatus: func() transcode.Status {
			return transcode.Status{
				Enabled:            true,
				ConfiguredMaxJobs:  2,
				EffectiveMaxJobs:   2,
				ActiveJobs:         1,
				WaitingRequests:    0,
				MaxWaitingQueue:    8,
				CacheMaxBytes:      1024,
				CacheUsedBytes:     256,
				CacheEntryCount:    3,
				CleanupScope:       "transcode_cache",
				SupportedQualities: []string{"original", "aac_128"},
				ProfileVersion:     "v1",
			}
		},
		ConfigFields: func() []platform.ConfigField {
			return []platform.ConfigField{
				platform.NewConfigField("transcode.enabled", true, platform.SourceEnv, true, false),
				platform.NewConfigField("bootstrap_token", "super-secret-token", platform.SourceEnv, true, true),
				platform.NewConfigField("data_dir", "/Users/private/music-data", platform.SourceFile, true, false),
			}
		},
		RecentErrors: func(int) []platform.DiagnosticError {
			return []platform.DiagnosticError{
				{
					At:        fixed.Format(time.RFC3339Nano),
					RequestID: "req-123",
					Route:     "GET /v1/audio/{id}",
					Status:    503,
					Code:      "audio_unavailable",
					LatencyMs: 12.5,
				},
			}
		},
	})
	h.Register(mux, allowAdmin)

	// 1. Overview
	req := httptest.NewRequest(http.MethodGet, "/v1/admin/overview", nil)
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("overview status=%d body=%s", rec.Code, rec.Body.String())
	}
	var ov contract.AdminOverview
	if err := json.Unmarshal(rec.Body.Bytes(), &ov); err != nil {
		t.Fatalf("unmarshal overview: %v", err)
	}
	if ov.TotalTracks != 10 || ov.ActiveTracks != 7 || ov.DelistedTracks != 1 || ov.SourceCount != 2 {
		t.Fatalf("unexpected overview counts: %+v", ov)
	}
	if len(ov.DegradedSources) != 1 || ov.DegradedSources[0].ID != "SRC01" {
		t.Fatalf("unexpected degradedSources: %+v", ov.DegradedSources)
	}
	if ov.SampledAt != "2026-12-19T01:02:03Z" {
		t.Fatalf("unexpected sampledAt: %q", ov.SampledAt)
	}

	// 2. Diagnostics must redact sensitive values and hide host paths
	req2 := httptest.NewRequest(http.MethodGet, "/v1/admin/diagnostics", nil)
	rec2 := httptest.NewRecorder()
	mux.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("diagnostics status=%d body=%s", rec2.Code, rec2.Body.String())
	}
	body := rec2.Body.String()
	if strings.Contains(body, "super-secret-token") {
		t.Fatalf("secret leaked in diagnostics response: %s", body)
	}
	if strings.Contains(body, "/Users/private/music-data") {
		t.Fatalf("host path leaked in diagnostics response: %s", body)
	}
	var diag contract.AdminDiagnostics
	if err := json.Unmarshal(rec2.Body.Bytes(), &diag); err != nil {
		t.Fatalf("unmarshal diagnostics: %v", err)
	}
	if len(diag.Config) != 3 || diag.Config[1].Value != platform.RedactedValue || diag.Config[2].Value != "[CONFIGURED]" {
		t.Fatalf("unexpected config entries: %+v", diag.Config)
	}
	if len(diag.RecentErrors) != 1 || diag.RecentErrors[0].RequestID != "req-123" || diag.RecentErrors[0].Code != "audio_unavailable" {
		t.Fatalf("unexpected recentErrors: %+v", diag.RecentErrors)
	}
}

func TestOverviewAndDiagnosticsDenyNonAdmin(t *testing.T) {
	mux := http.NewServeMux()
	NewHandlers(Options{}).Register(mux, denyMember)
	for _, path := range []string{"/v1/admin/overview", "/v1/admin/diagnostics"} {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
		if rec.Code != http.StatusForbidden {
			t.Fatalf("%s expected 403 for non-admin, got %d", path, rec.Code)
		}
	}
}
