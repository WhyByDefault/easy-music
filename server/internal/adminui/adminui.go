// Package adminui 提供内嵌到正式 Go 服务二进制中的同源管理后台静态资源与 SPA 入口。
package adminui

import (
	"embed"
	"encoding/json"
	"io/fs"
	"mime"
	"net/http"
	"path"
	"strings"

	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

// ContentSecurityPolicy 严格限制管理后台仅加载同源脚本、样式、字体与接口，禁止外链与内联脚本。
const ContentSecurityPolicy = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'"

//go:embed all:dist
var embeddedDist embed.FS

// Register 将管理后台挂载到正式 ServeMux 的 /admin 与 /admin/ 路径下。
func Register(mux *http.ServeMux) {
	handler := Handler()
	mux.Handle("/admin", handler)
	mux.Handle("/admin/", handler)
}

// Handler 返回内嵌管理后台的 HTTP 处理器，可独立单测。
func Handler() http.Handler {
	sub, err := fs.Sub(embeddedDist, "dist")
	if err != nil {
		panic("adminui: 缺少内嵌 dist 目录: " + err.Error())
	}
	return &spaHandler{files: sub}
}

type spaHandler struct {
	files fs.FS
}

func (h *spaHandler) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	setSecurityHeaders(w)

	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		w.Header().Set("Allow", "GET, HEAD")
		writeProblem(w, r, http.StatusMethodNotAllowed, "method_not_allowed", "请求方法不支持")
		return
	}

	if r.URL.Path == "/admin" {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Location", "/admin/")
		w.WriteHeader(http.StatusTemporaryRedirect)
		return
	}

	if !strings.HasPrefix(r.URL.Path, "/admin/") {
		writeProblem(w, r, http.StatusNotFound, "not_found", "资源不存在")
		return
	}

	rawRel := strings.TrimPrefix(r.URL.Path, "/admin/")
	if hasTraversalSegment(rawRel) {
		writeProblem(w, r, http.StatusNotFound, "not_found", "资源不存在")
		return
	}

	cleanRel := strings.TrimPrefix(path.Clean("/"+rawRel), "/")
	if cleanRel == "" || cleanRel == "." || cleanRel == "index.html" {
		h.serveIndexHTML(w, r)
		return
	}

	// /admin/assets/* 仅精确匹配打包产物，永不回退到 index.html。
	if cleanRel == "assets" || strings.HasPrefix(cleanRel, "assets/") {
		h.serveExactAsset(w, r, cleanRel, "public, max-age=31536000, immutable")
		return
	}

	// 若命中 dist 内真实静态文件（如 favicon.svg），直接按对应类型返回。
	if data, ok := h.readFile(cleanRel); ok {
		w.Header().Set("Content-Type", contentTypeFor(cleanRel))
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusOK)
		if r.Method != http.MethodHead {
			_, _ = w.Write(data)
		}
		return
	}

	// 带文件后缀但未命中的路径返回 404，避免损坏的静态资源误拿到 HTML。
	if strings.Contains(path.Base(cleanRel), ".") {
		writeProblem(w, r, http.StatusNotFound, "not_found", "资源不存在")
		return
	}

	// 其余 /admin/* 前端路由统一回退到 SPA 入口 index.html。
	h.serveIndexHTML(w, r)
}

func (h *spaHandler) serveIndexHTML(w http.ResponseWriter, r *http.Request) {
	data, ok := h.readFile("index.html")
	if !ok {
		writeProblem(w, r, http.StatusNotFound, "not_found", "管理后台入口缺失")
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(data)
	}
}

func (h *spaHandler) serveExactAsset(w http.ResponseWriter, r *http.Request, rel, cacheControl string) {
	data, ok := h.readFile(rel)
	if !ok {
		writeProblem(w, r, http.StatusNotFound, "not_found", "静态资源不存在")
		return
	}
	w.Header().Set("Content-Type", contentTypeFor(rel))
	w.Header().Set("Cache-Control", cacheControl)
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(data)
	}
}

func (h *spaHandler) readFile(rel string) ([]byte, bool) {
	info, err := fs.Stat(h.files, rel)
	if err != nil || info.IsDir() {
		return nil, false
	}
	data, err := fs.ReadFile(h.files, rel)
	if err != nil {
		return nil, false
	}
	return data, true
}

func hasTraversalSegment(rawRel string) bool {
	if strings.Contains(rawRel, "\\") {
		return true
	}
	for _, seg := range strings.Split(rawRel, "/") {
		if seg == ".." {
			return true
		}
	}
	return false
}

func contentTypeFor(rel string) string {
	switch strings.ToLower(path.Ext(rel)) {
	case ".html":
		return "text/html; charset=utf-8"
	case ".js", ".mjs":
		return "text/javascript; charset=utf-8"
	case ".css":
		return "text/css; charset=utf-8"
	case ".svg":
		return "image/svg+xml"
	case ".json":
		return "application/json; charset=utf-8"
	case ".ico":
		return "image/x-icon"
	case ".png":
		return "image/png"
	case ".woff2":
		return "font/woff2"
	default:
		if mt := mime.TypeByExtension(path.Ext(rel)); mt != "" {
			return mt
		}
		return "application/octet-stream"
	}
}

func setSecurityHeaders(w http.ResponseWriter) {
	w.Header().Set("Content-Security-Policy", ContentSecurityPolicy)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("X-Frame-Options", "DENY")
	w.Header().Set("Referrer-Policy", "no-referrer")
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
