package platform

import (
	"crypto/rand"
	"encoding/json"
	"net/http"
	"time"
)

// ServiceInfo 对应 api/openapi/v1.json 的公开服务说明契约。
type ServiceInfo struct {
	APIVersion string `json:"apiVersion"`
	Version    string `json:"version"`
	Audio      bool   `json:"audio"`
	Transcode  *bool  `json:"transcode,omitempty"`
	Relay      *bool  `json:"relay,omitempty"`
}

// Problem 对应 api/openapi/v1.json 的统一脱敏错误响应。
type Problem struct {
	Status    int    `json:"status"`
	Code      string `json:"code"`
	Detail    string `json:"detail"`
	RequestID string `json:"requestId"`
}

// HealthResponse 为 /v1/health 就绪时的最小响应。
type HealthResponse struct {
	Ready bool `json:"ready"`
}

// HealthProblem 为 /v1/health 503 响应，保留 ready=false 与标准 Problem 字段。
type HealthProblem struct {
	Problem
	Ready bool `json:"ready"`
}

// Capabilities 描述当前实例真实可用的公开能力开关。
type Capabilities struct {
	Version   string
	Audio     bool
	Transcode bool
	Relay     bool
}

// HTTPOptions 提供正式 HTTP 入口的依赖。
type HTTPOptions struct {
	DataDir      string
	DBDir        string
	Store        *Store
	Logger       *Logger
	Capabilities Capabilities
	Register     func(mux *http.ServeMux)
}

// NewHTTPHandler 构建带有服务端追踪号、禁止缓存、结构化脱敏日志与统一 404/405 响应的正式 HTTP 处理器。
func NewHTTPHandler(opts HTTPOptions) http.Handler {
	mux := http.NewServeMux()
	if opts.Register != nil {
		opts.Register(mux)
	}

	version := opts.Capabilities.Version
	if version == "" {
		version = "0.1.0-dev"
	}
	transcode := opts.Capabilities.Transcode
	relay := opts.Capabilities.Relay
	infoPayload := ServiceInfo{
		APIVersion: "v1",
		Version:    version,
		Audio:      opts.Capabilities.Audio,
		Transcode:  &transcode,
		Relay:      &relay,
	}

	mux.HandleFunc("GET /v1/health", readinessHandler(opts.DataDir, opts.DBDir, opts.Store, HealthResponse{Ready: true}, true))
	mux.HandleFunc("GET /v1/info", readinessHandler(opts.DataDir, opts.DBDir, opts.Store, infoPayload, false))

	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		requestID := rand.Text()
		w.Header().Set("X-Request-Id", requestID)
		w.Header().Set("Cache-Control", "no-store")

		rec := &diagnosticWriter{
			ResponseWriter: w,
			method:         r.Method,
			requestID:      requestID,
		}

		handler, pattern := mux.Handler(r)
		if pattern == "" {
			handler.ServeHTTP(&unmatchedWriter{diagnosticWriter: rec}, r)
			opts.Logger.HTTPRequest(requestID, "unmatched", rec.statusCode(), rec.errorCode, time.Since(start))
			return
		}

		mux.ServeHTTP(rec, r)
		opts.Logger.HTTPRequest(requestID, pattern, rec.statusCode(), rec.errorCode, time.Since(start))
	})
}

func readinessHandler(dataDir, dbDir string, store *Store, payload any, health bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		requestID := w.Header().Get("X-Request-Id")
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")

		if !isDirWritable(dataDir) {
			writeNotReady(w, r.Method, requestID, "数据目录不可写", health)
			return
		}
		if dbDir != "" && dbDir != dataDir && !isDirWritable(dbDir) {
			writeNotReady(w, r.Method, requestID, "存储目录不可写", health)
			return
		}
		if store != nil {
			if err := store.Ping(r.Context()); err != nil {
				writeNotReady(w, r.Method, requestID, "存储暂不可用", health)
				return
			}
		}

		w.WriteHeader(http.StatusOK)
		if r.Method != http.MethodHead {
			_ = json.NewEncoder(w).Encode(payload)
		}
	}
}

func writeNotReady(w http.ResponseWriter, method, requestID, detail string, health bool) {
	if dw, ok := w.(*diagnosticWriter); ok {
		dw.errorCode = "not_ready"
	}
	prob := Problem{
		Status:    http.StatusServiceUnavailable,
		Code:      "not_ready",
		Detail:    detail,
		RequestID: requestID,
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusServiceUnavailable)
	if method == http.MethodHead {
		return
	}
	if health {
		_ = json.NewEncoder(w).Encode(HealthProblem{Problem: prob, Ready: false})
		return
	}
	_ = json.NewEncoder(w).Encode(prob)
}

type diagnosticWriter struct {
	http.ResponseWriter
	method      string
	requestID   string
	status      int
	errorCode   string
	wroteHeader bool
}

func (w *diagnosticWriter) Unwrap() http.ResponseWriter {
	return w.ResponseWriter
}

func (w *diagnosticWriter) WriteHeader(status int) {
	if w.wroteHeader {
		return
	}
	w.status = status
	w.wroteHeader = true
	w.ResponseWriter.WriteHeader(status)
}

func (w *diagnosticWriter) Write(p []byte) (int, error) {
	if !w.wroteHeader {
		w.WriteHeader(http.StatusOK)
	}
	if w.method == http.MethodHead {
		return len(p), nil
	}
	return w.ResponseWriter.Write(p)
}

func (w *diagnosticWriter) statusCode() int {
	if w.status == 0 {
		return http.StatusOK
	}
	return w.status
}

// unmatchedWriter 接管 ServeMux 的 404/405 纯文本响应，保留 Allow 头并输出统一 Problem JSON。
type unmatchedWriter struct {
	*diagnosticWriter
	intercepted bool
}

func (w *unmatchedWriter) WriteHeader(status int) {
	switch status {
	case http.StatusNotFound:
		w.intercepted = true
		w.writeProblem(status, "not_found", "接口不存在")
	case http.StatusMethodNotAllowed:
		w.intercepted = true
		w.writeProblem(status, "method_not_allowed", "请求方法不支持")
	default:
		w.diagnosticWriter.WriteHeader(status)
	}
}

func (w *unmatchedWriter) Write(p []byte) (int, error) {
	if w.intercepted {
		return len(p), nil
	}
	return w.diagnosticWriter.Write(p)
}

func (w *unmatchedWriter) writeProblem(status int, code, detail string) {
	w.errorCode = code
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.diagnosticWriter.WriteHeader(status)
	if w.method == http.MethodHead {
		return
	}
	_ = json.NewEncoder(w.ResponseWriter).Encode(Problem{
		Status:    status,
		Code:      code,
		Detail:    detail,
		RequestID: w.requestID,
	})
}
