// Package httpapi 统一实验接口的追踪头、错误响应和诊断。
package httpapi

import (
	"crypto/rand"
	"encoding/json"
	"net/http"
	"os"
)

func Begin(w http.ResponseWriter) string {
	id := rand.Text()
	w.Header().Set("X-Request-Id", id)
	w.Header().Set("Cache-Control", "no-store")
	return id
}

// WriteErrorHeader 只记录服务端生成的标识、状态和固定业务码。
// 健康检查与服务说明仍由调用方按各自契约编码正文。
func WriteErrorHeader(w http.ResponseWriter, status int, code string) {
	json.NewEncoder(os.Stderr).Encode(map[string]any{
		"requestId": w.Header().Get("X-Request-Id"), "status": status, "code": code,
	})
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
}

func Failure(w http.ResponseWriter, status int, code, detail string) {
	WriteErrorHeader(w, status, code)
	json.NewEncoder(w).Encode(map[string]any{
		"requestId": w.Header().Get("X-Request-Id"), "status": status, "code": code, "detail": detail,
	})
}
