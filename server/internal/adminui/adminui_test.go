package adminui

import (
	"encoding/json"
	"io/fs"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/contract"
)

func assertSecurityHeaders(t *testing.T, headers http.Header) {
	t.Helper()
	if got := headers.Get("Content-Security-Policy"); got != ContentSecurityPolicy {
		t.Fatalf("CSP 不匹配: got %q", got)
	}
	if got := headers.Get("X-Content-Type-Options"); got != "nosniff" {
		t.Fatalf("X-Content-Type-Options 期望 nosniff, got %q", got)
	}
	if got := headers.Get("X-Frame-Options"); got != "DENY" {
		t.Fatalf("X-Frame-Options 期望 DENY, got %q", got)
	}
	if got := headers.Get("Referrer-Policy"); got != "no-referrer" {
		t.Fatalf("Referrer-Policy 期望 no-referrer, got %q", got)
	}
}

func TestAdminRedirectAndSPAFallback(t *testing.T) {
	mux := http.NewServeMux()
	Register(mux)

	// /admin 重定向到 /admin/
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/admin", nil))
	if rec.Code != http.StatusTemporaryRedirect && rec.Code != http.StatusPermanentRedirect {
		t.Fatalf("/admin 期望 307/308 重定向，实际 %d", rec.Code)
	}
	if got := rec.Header().Get("Location"); got != "/admin/" {
		t.Fatalf("/admin Location 期望 /admin/，实际 %q", got)
	}
	assertSecurityHeaders(t, rec.Header())
	if got := rec.Header().Get("Cache-Control"); got != "no-store" {
		t.Fatalf("/admin Cache-Control 期望 no-store，实际 %q", got)
	}

	// SPA 入口与子路由均返回 HTML + no-store
	for _, route := range []string{"/admin/", "/admin/setup", "/admin/login", "/admin/users", "/admin/audit", "/admin/account"} {
		t.Run(route, func(t *testing.T) {
			r := httptest.NewRecorder()
			mux.ServeHTTP(r, httptest.NewRequest(http.MethodGet, route, nil))
			if r.Code != http.StatusOK {
				t.Fatalf("%s 状态码期望 200，实际 %d", route, r.Code)
			}
			assertSecurityHeaders(t, r.Header())
			if got := r.Header().Get("Cache-Control"); got != "no-store" {
				t.Fatalf("%s Cache-Control 期望 no-store，实际 %q", route, got)
			}
			if !strings.HasPrefix(r.Header().Get("Content-Type"), "text/html") {
				t.Fatalf("%s Content-Type 期望 text/html，实际 %q", route, r.Header().Get("Content-Type"))
			}
			if !strings.Contains(r.Body.String(), `<div id="root"></div>`) {
				t.Fatalf("%s 未返回 SPA 入口 HTML", route)
			}

			// HEAD 无正文
			head := httptest.NewRecorder()
			mux.ServeHTTP(head, httptest.NewRequest(http.MethodHead, route, nil))
			if head.Code != http.StatusOK || head.Body.Len() != 0 {
				t.Fatalf("HEAD %s 期望 200 且空正文，实际 code=%d len=%d", route, head.Code, head.Body.Len())
			}
		})
	}
}

func TestAdminAssetsAndErrorResponses(t *testing.T) {
	mux := http.NewServeMux()
	Register(mux)

	// 读取 index.html 中引用的静态资源并核对 200 响应
	indexRec := httptest.NewRecorder()
	mux.ServeHTTP(indexRec, httptest.NewRequest(http.MethodGet, "/admin/", nil))
	html := indexRec.Body.String()

	assetPattern := regexp.MustCompile(`(?:src|href)="(/admin/assets/[^"]+)"`)
	matches := assetPattern.FindAllStringSubmatch(html, -1)
	if len(matches) < 2 {
		t.Fatalf("index.html 应至少引用 JS 与 CSS 两个 /admin/assets/ 资源，实际命中 %d", len(matches))
	}
	for _, m := range matches {
		assetPath := m[1]
		r := httptest.NewRecorder()
		mux.ServeHTTP(r, httptest.NewRequest(http.MethodGet, assetPath, nil))
		if r.Code != http.StatusOK || r.Body.Len() == 0 {
			t.Fatalf("静态资源 %s 加载失败: status=%d len=%d", assetPath, r.Code, r.Body.Len())
		}
		assertSecurityHeaders(t, r.Header())
		if !strings.Contains(r.Header().Get("Cache-Control"), "immutable") {
			t.Fatalf("哈希资源 %s 期望 immutable 缓存头，实际 %q", assetPath, r.Header().Get("Cache-Control"))
		}
	}

	// 不存在的 /admin/assets/* 返回 404 Problem JSON，绝不回退 HTML
	for _, missing := range []string{"/admin/assets/does-not-exist.js", "/admin/missing.css"} {
		r := httptest.NewRecorder()
		mux.ServeHTTP(r, httptest.NewRequest(http.MethodGet, missing, nil))
		if r.Code != http.StatusNotFound {
			t.Fatalf("%s 期望 404，实际 %d", missing, r.Code)
		}
		assertSecurityHeaders(t, r.Header())
		var prob contract.Problem
		if err := json.Unmarshal(r.Body.Bytes(), &prob); err != nil {
			t.Fatalf("%s 期望 Problem JSON，解析失败: %v", missing, err)
		}
		if prob.Status != http.StatusNotFound || prob.Code != "not_found" {
			t.Fatalf("%s Problem 不匹配: %+v", missing, prob)
		}
	}

	// 绕过 ServeMux 清洗直达处理器时，路径穿越段必须返回 404
	traversalRec := httptest.NewRecorder()
	Handler().ServeHTTP(traversalRec, httptest.NewRequest(http.MethodGet, "/admin/assets/../index.html", nil))
	if traversalRec.Code != http.StatusNotFound {
		t.Fatalf("路径穿越期望 404，实际 %d", traversalRec.Code)
	}

	// 非 GET/HEAD 返回 405 + Allow: GET, HEAD
	for _, method := range []string{http.MethodPost, http.MethodPut, http.MethodPatch, http.MethodDelete} {
		for _, target := range []string{"/admin", "/admin/", "/admin/users", "/admin/assets/x.js"} {
			r := httptest.NewRecorder()
			mux.ServeHTTP(r, httptest.NewRequest(method, target, nil))
			if r.Code != http.StatusMethodNotAllowed {
				t.Fatalf("%s %s 期望 405，实际 %d", method, target, r.Code)
			}
			if got := r.Header().Get("Allow"); got != "GET, HEAD" {
				t.Fatalf("%s %s Allow 头期望 GET, HEAD，实际 %q", method, target, got)
			}
			assertSecurityHeaders(t, r.Header())
			var prob contract.Problem
			if err := json.Unmarshal(r.Body.Bytes(), &prob); err != nil {
				t.Fatalf("%s %s 期望 Problem JSON: %v", method, target, err)
			}
			if prob.Status != http.StatusMethodNotAllowed || prob.Code != "method_not_allowed" {
				t.Fatalf("%s %s Problem 不匹配: %+v", method, target, prob)
			}
		}
	}
}

func TestEmbeddedBundleIsOfflineAndFreeOfP0AndSecrets(t *testing.T) {
	sub, err := fs.Sub(embeddedDist, "dist")
	if err != nil {
		t.Fatalf("fs.Sub 失败: %v", err)
	}

	// 检查 index.html 无内联脚本或内联样式标签，无外部 URL
	indexBytes, err := fs.ReadFile(sub, "index.html")
	if err != nil {
		t.Fatalf("缺少 dist/index.html: %v", err)
	}
	indexText := string(indexBytes)
	if regexp.MustCompile(`(?i)<style[\s>]`).MatchString(indexText) {
		t.Fatalf("index.html 不允许包含内联 <style> 标签")
	}
	scriptTagRe := regexp.MustCompile(`(?is)<script([^>]*)>(.*?)</script>`)
	scriptTags := scriptTagRe.FindAllStringSubmatch(indexText, -1)
	if len(scriptTags) == 0 {
		t.Fatalf("index.html 缺少模块脚本入口")
	}
	for _, tag := range scriptTags {
		attrs, body := tag[1], strings.TrimSpace(tag[2])
		if body != "" {
			t.Fatalf("index.html 不允许包含内联 <script> 代码: %q", body)
		}
		if !strings.Contains(attrs, `src="/admin/assets/`) {
			t.Fatalf("index.html 脚本必须引用同源 /admin/assets/ 产物: %q", attrs)
		}
	}

	forbiddenExternal := []*regexp.Regexp{
		regexp.MustCompile(`(?i)https?://fonts\.googleapis\.com`),
		regexp.MustCompile(`(?i)https?://fonts\.gstatic\.com`),
		regexp.MustCompile(`(?i)https?://cdn\.`),
		regexp.MustCompile(`(?i)https?://unpkg\.com`),
		regexp.MustCompile(`(?i)https?://esm\.sh`),
		regexp.MustCompile(`(?i)<(?:script|link)[^>]+https?://`),
		regexp.MustCompile(`(?i)url\(\s*['"]?https?://`),
	}
	forbiddenLegacy := []string{
		"X-P0-Member",
		"/v1/legacy",
		"/v1/imports/preview",
		"preview.html",
		"/v1/register",
		"/v1/invite",
	}

	fileCount := 0
	err = fs.WalkDir(sub, ".", func(p string, d fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if d.IsDir() {
			return nil
		}
		fileCount++
		raw, err := fs.ReadFile(sub, p)
		if err != nil {
			return err
		}
		text := string(raw)
		for _, re := range forbiddenExternal {
			if re.MatchString(text) {
				t.Errorf("内嵌构建产物 %s 含外部远程资源引用 %q", p, re.String())
			}
		}
		for _, bad := range forbiddenLegacy {
			if strings.Contains(text, bad) {
				t.Errorf("内嵌构建产物 %s 包含禁止的 P0/非正式入口标识 %q", p, bad)
			}
		}
		return nil
	})
	if err != nil {
		t.Fatalf("遍历内嵌 dist 失败: %v", err)
	}
	if fileCount < 3 {
		t.Fatalf("内嵌构建产物文件数过少: %d", fileCount)
	}
}
