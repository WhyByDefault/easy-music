package main

import (
	"net/http"

	"github.com/yongchangsong/easy-music/server/internal/httpapi"
)

// 仅接管未匹配请求的默认错误，保留 ServeMux 推导的 Allow。
// 已注册路由由 ServeHTTP 填充 Pattern 和路径参数，音频直接使用原始写入器。
func routes(mux *http.ServeMux) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if handler, pattern := mux.Handler(r); pattern == "" {
			httpapi.Begin(w)
			handler.ServeHTTP(&routeResponse{ResponseWriter: w}, r)
			return
		}
		mux.ServeHTTP(w, r)
	})
}

type routeResponse struct {
	http.ResponseWriter
	rejected bool
}

func (w *routeResponse) WriteHeader(status int) {
	switch status {
	case http.StatusNotFound:
		w.rejected = true
		httpapi.Failure(w.ResponseWriter, status, "not_found", "接口不存在")
	case http.StatusMethodNotAllowed:
		w.rejected = true
		httpapi.Failure(w.ResponseWriter, status, "method_not_allowed", "请求方法不支持")
	default:
		w.ResponseWriter.WriteHeader(status)
	}
}

func (w *routeResponse) Write(p []byte) (int, error) {
	if w.rejected {
		return len(p), nil
	}
	return w.ResponseWriter.Write(p)
}
