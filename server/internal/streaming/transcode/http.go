package transcode

import (
	"encoding/json"
	"io"
	"net/http"

	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

// RegisterAdmin 挂载转码状态查询与派生缓存清理的管理员端点。
func (s *Service) RegisterAdmin(mux *http.ServeMux, requireAdmin func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("GET /v1/admin/transcode", requireAdmin(false, s.handleAdminStatus))
	mux.HandleFunc("DELETE /v1/admin/transcode/cache", requireAdmin(true, s.handleClearCache))
}

func (s *Service) handleAdminStatus(w http.ResponseWriter, r *http.Request) {
	if r.URL.RawQuery != "" {
		writeProblem(w, r, http.StatusBadRequest, "invalid_request", "请检查请求参数")
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	if r.Method == http.MethodHead {
		return
	}
	st := s.Status()
	_ = json.NewEncoder(w).Encode(contract.AdminTranscodeStatus{
		Enabled:            st.Enabled,
		ConfiguredMaxJobs:  st.ConfiguredMaxJobs,
		EffectiveMaxJobs:   st.EffectiveMaxJobs,
		ActiveJobs:         st.ActiveJobs,
		WaitingRequests:    st.WaitingRequests,
		MaxWaitingQueue:    st.MaxWaitingQueue,
		CacheMaxBytes:      st.CacheMaxBytes,
		CacheUsedBytes:     st.CacheUsedBytes,
		CacheEntryCount:    st.CacheEntryCount,
		CleanupScope:       st.CleanupScope,
		SupportedQualities: st.SupportedQualities,
		ProfileVersion:     st.ProfileVersion,
	})
}

func (s *Service) handleClearCache(w http.ResponseWriter, r *http.Request) {
	if r.URL.RawQuery != "" || !emptyBody(r) {
		writeProblem(w, r, http.StatusBadRequest, "invalid_request", "清理缓存请求不接受查询参数或正文")
		return
	}
	if err := s.ClearCache(); err != nil {
		writeProblem(w, r, http.StatusServiceUnavailable, "transcode_cache_unavailable", "转码缓存暂不可清理")
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusNoContent)
}

func emptyBody(r *http.Request) bool {
	if r.Body == nil {
		return true
	}
	if r.ContentLength > 0 {
		return false
	}
	n, err := io.Copy(io.Discard, io.LimitReader(r.Body, 1))
	return n == 0 && err == nil
}

func writeProblem(w http.ResponseWriter, r *http.Request, status int, code, detail string) {
	platform.SetDiagnosticErrorCode(w, code)
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	if r.Method == http.MethodHead {
		return
	}
	_ = json.NewEncoder(w).Encode(contract.Problem{
		Status:    status,
		Code:      code,
		Detail:    detail,
		RequestID: w.Header().Get("X-Request-Id"),
	})
}
