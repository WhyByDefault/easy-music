// Package adminops 提供管理员专用的受限概览与脱敏诊断 HTTP 端点。
package adminops

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/streaming/transcode"
)

// Options 提供概览与诊断端点的只读数据来源。
type Options struct {
	CatalogStats    func(ctx context.Context) (catalogscan.OverviewStats, error)
	TranscodeStatus func() transcode.Status
	ConfigFields    func() []platform.ConfigField
	RecentErrors    func(limit int) []platform.DiagnosticError
	Now             func() time.Time
}

// Handlers 挂载 GET /v1/admin/overview 与 GET /v1/admin/diagnostics。
type Handlers struct {
	opts Options
}

// NewHandlers 构造概览与诊断处理器。
func NewHandlers(opts Options) *Handlers {
	if opts.Now == nil {
		opts.Now = time.Now
	}
	return &Handlers{opts: opts}
}

// Register 注册管理员受限概览与诊断路由。
func (h *Handlers) Register(mux *http.ServeMux, requireAdmin func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("GET /v1/admin/overview", requireAdmin(false, h.handleOverview))
	mux.HandleFunc("GET /v1/admin/diagnostics", requireAdmin(false, h.handleDiagnostics))
}

func (h *Handlers) handleOverview(w http.ResponseWriter, r *http.Request) {
	if r.URL.RawQuery != "" {
		writeProblem(w, r, http.StatusBadRequest, "invalid_request", "请检查请求参数")
		return
	}
	var (
		stats catalogscan.OverviewStats
		err   error
	)
	if h.opts.CatalogStats != nil {
		stats, err = h.opts.CatalogStats(r.Context())
		if err != nil {
			writeProblem(w, r, http.StatusServiceUnavailable, "catalog_storage", "曲库概览暂不可用")
			return
		}
	}
	var trStatus transcode.Status
	if h.opts.TranscodeStatus != nil {
		trStatus = h.opts.TranscodeStatus()
	}
	out := contract.AdminOverview{
		SampledAt:         h.opts.Now().UTC().Format(time.RFC3339Nano),
		TotalTracks:       stats.TotalTracks,
		ActiveTracks:      stats.ActiveTracks,
		DelistedTracks:    stats.DelistedTracks,
		UnavailableTracks: stats.UnavailableTracks,
		MissingTracks:     stats.MissingTracks,
		SourceCount:       stats.SourceCount,
		DegradedSources:   toContractDegraded(stats.DegradedSources),
		Transcode: contract.AdminTranscodeStatus{
			Enabled:            trStatus.Enabled,
			ConfiguredMaxJobs:  trStatus.ConfiguredMaxJobs,
			EffectiveMaxJobs:   trStatus.EffectiveMaxJobs,
			ActiveJobs:         trStatus.ActiveJobs,
			WaitingRequests:    trStatus.WaitingRequests,
			MaxWaitingQueue:    trStatus.MaxWaitingQueue,
			CacheMaxBytes:      trStatus.CacheMaxBytes,
			CacheUsedBytes:     trStatus.CacheUsedBytes,
			CacheEntryCount:    trStatus.CacheEntryCount,
			CleanupScope:       trStatus.CleanupScope,
			SupportedQualities: nonNilStrings(trStatus.SupportedQualities),
			ProfileVersion:     trStatus.ProfileVersion,
		},
	}
	if out.Transcode.CleanupScope == "" {
		out.Transcode.CleanupScope = "transcode_cache"
	}
	if out.Transcode.ProfileVersion == "" {
		out.Transcode.ProfileVersion = "v1"
	}
	writeJSON(w, r, http.StatusOK, out)
}

func (h *Handlers) handleDiagnostics(w http.ResponseWriter, r *http.Request) {
	if r.URL.RawQuery != "" {
		writeProblem(w, r, http.StatusBadRequest, "invalid_request", "请检查请求参数")
		return
	}
	var degraded []catalogscan.DegradedSource
	if h.opts.CatalogStats != nil {
		stats, err := h.opts.CatalogStats(r.Context())
		if err != nil {
			writeProblem(w, r, http.StatusServiceUnavailable, "catalog_storage", "诊断信息暂不可用")
			return
		}
		degraded = stats.DegradedSources
	}
	var rawFields []platform.ConfigField
	if h.opts.ConfigFields != nil {
		rawFields = h.opts.ConfigFields()
	}
	configEntries := make([]contract.AdminConfigEntry, 0, len(rawFields))
	for _, f := range rawFields {
		val := sanitizeConfigValue(f)
		configEntries = append(configEntries, contract.AdminConfigEntry{
			Key:       f.Key,
			Value:     val,
			Source:    string(f.Source),
			Locked:    f.Locked,
			Sensitive: f.Sensitive,
		})
	}
	var rawErrors []platform.DiagnosticError
	if h.opts.RecentErrors != nil {
		rawErrors = h.opts.RecentErrors(50)
	}
	errorsOut := make([]contract.AdminDiagnosticError, 0, len(rawErrors))
	for _, e := range rawErrors {
		errorsOut = append(errorsOut, contract.AdminDiagnosticError{
			At:        e.At,
			RequestID: e.RequestID,
			Route:     e.Route,
			Status:    e.Status,
			Code:      e.Code,
			LatencyMs: e.LatencyMs,
		})
	}
	writeJSON(w, r, http.StatusOK, contract.AdminDiagnostics{
		SampledAt:       h.opts.Now().UTC().Format(time.RFC3339Nano),
		Config:          configEntries,
		DegradedSources: toContractDegraded(degraded),
		RecentErrors:    errorsOut,
	})
}

func sanitizeConfigValue(f platform.ConfigField) string {
	if f.Sensitive {
		return platform.RedactedValue
	}
	// 仅允许脱敏非路径值直接回显；路径类配置统一隐藏宿主机绝对路径。
	lower := strings.ToLower(f.Key)
	if strings.Contains(lower, "dir") || strings.Contains(lower, "path") || strings.Contains(lower, "root") || strings.Contains(lower, "file") {
		if f.Value == nil || fmt.Sprint(f.Value) == "" || fmt.Sprint(f.Value) == "[]" {
			return "(unset)"
		}
		return "[CONFIGURED]"
	}
	switch v := f.Value.(type) {
	case nil:
		return ""
	case string:
		return v
	case []string:
		return fmt.Sprintf("%d item(s)", len(v))
	default:
		return fmt.Sprint(v)
	}
}

func toContractDegraded(in []catalogscan.DegradedSource) []contract.AdminDegradedSource {
	out := make([]contract.AdminDegradedSource, 0, len(in))
	for _, src := range in {
		if src.Status != "degraded" && src.Status != "suspected_empty" {
			continue
		}
		latest := src.LatestScanID
		if latest == "" {
			latest = "unknown"
		}
		out = append(out, contract.AdminDegradedSource{
			ID:           src.ID,
			Status:       src.Status,
			LatestScanID: latest,
		})
	}
	return out
}

func nonNilStrings(in []string) []string {
	if len(in) == 0 {
		return []string{}
	}
	return in
}

func writeJSON(w http.ResponseWriter, r *http.Request, status int, payload any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	if r.Method == http.MethodHead {
		return
	}
	_ = json.NewEncoder(w).Encode(payload)
}

func writeProblem(w http.ResponseWriter, r *http.Request, status int, code, detail string) {
	platform.SetDiagnosticErrorCode(w, code)
	writeJSON(w, r, status, contract.Problem{
		Status:    status,
		Code:      code,
		Detail:    detail,
		RequestID: w.Header().Get("X-Request-Id"),
	})
}
