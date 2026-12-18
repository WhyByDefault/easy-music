package auth_test

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/auth/queries"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

type httpTestEnv struct {
	dir     string
	store   *platform.Store
	svc     *auth.Service
	handler http.Handler
	clock   *fakeClock
	logBuf  *bytes.Buffer
}

func newHTTPTestEnv(t *testing.T, bootstrapToken, cookieSecure string) *httpTestEnv {
	t.Helper()
	dir := t.TempDir()
	clock := newFakeClock(time.Date(2026, 12, 18, 12, 0, 0, 0, time.UTC))
	var logBuf bytes.Buffer
	logger, err := platform.NewLogger(&logBuf, "debug")
	if err != nil {
		t.Fatalf("创建日志器失败: %v", err)
	}
	store := openTestStore(t, dir)
	svc, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:          store,
		DataDir:        dir,
		BootstrapToken: bootstrapToken,
		Logger:         logger,
		Now:            clock.Now,
		Argon2Params:   fastTestArgon2(),
	})
	if err != nil {
		t.Fatalf("初始化 auth.Service 失败: %v", err)
	}
	authHTTP := auth.NewHTTPHandlers(auth.HTTPOptions{
		Service:      svc,
		CookieSecure: cookieSecure,
		Now:          clock.Now,
	})
	handler := platform.NewHTTPHandler(platform.HTTPOptions{
		DataDir: dir,
		DBDir:   dir,
		Store:   store,
		Logger:  logger,
		Register: func(mux *http.ServeMux) {
			authHTTP.Register(mux)
		},
	})
	return &httpTestEnv{
		dir:     dir,
		store:   store,
		svc:     svc,
		handler: handler,
		clock:   clock,
		logBuf:  &logBuf,
	}
}

func doJSONReq(t *testing.T, h http.Handler, method, path string, body any, headers map[string]string, cookies []*http.Cookie) *httptest.ResponseRecorder {
	t.Helper()
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			t.Fatalf("序列化请求体失败: %v", err)
		}
		reader = bytes.NewReader(raw)
	}
	req := httptest.NewRequest(method, "http://127.0.0.1:8080"+path, reader)
	req.RemoteAddr = "127.0.0.1:45678"
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	for _, c := range cookies {
		req.AddCookie(c)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func cookieByName(cookies []*http.Cookie, name string) *http.Cookie {
	for _, c := range cookies {
		if c.Name == name {
			return c
		}
	}
	return nil
}

func TestHTTPCookieBootstrapCSRFRotationLogoutAndRedaction(t *testing.T) {
	const setupToken = "http-bootstrap-secret-token-2026-abcdef"
	const password = "WebAdminPassword!2026"
	env := newHTTPTestEnv(t, setupToken, "auto")

	// 1. 初始状态为未初始化，检查安全头
	rec := doJSONReq(t, env.handler, http.MethodGet, "/v1/bootstrap/status", nil, nil, nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("期望 200，实际 %d: %s", rec.Code, rec.Body.String())
	}
	if rec.Header().Get("Cache-Control") != "no-store" ||
		rec.Header().Get("X-Content-Type-Options") != "nosniff" ||
		rec.Header().Get("X-Frame-Options") != "DENY" ||
		rec.Header().Get("Referrer-Policy") != "no-referrer" ||
		rec.Header().Get("X-Request-Id") == "" {
		t.Fatalf("缺少基础安全响应头: %+v", rec.Header())
	}
	var st contract.BootstrapStatus
	if err := json.Unmarshal(rec.Body.Bytes(), &st); err != nil || st.Initialized {
		t.Fatalf("未初始化状态异常: %+v err=%v", st, err)
	}

	// 2. 跨站 Origin 与非 JSON Content-Type 提交初始化必须拒绝
	crossRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   password,
		"transport":  "cookie",
	}, map[string]string{"Origin": "https://evil.example"}, nil)
	if crossRec.Code != http.StatusForbidden {
		t.Fatalf("跨站 Origin 初始化应返回 403，实际 %d", crossRec.Code)
	}

	formReq := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:8080/v1/bootstrap/admin", strings.NewReader("setupToken=x"))
	formReq.RemoteAddr = "127.0.0.1:45678"
	formReq.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	formRec := httptest.NewRecorder()
	env.handler.ServeHTTP(formRec, formReq)
	if formRec.Code != http.StatusBadRequest {
		t.Fatalf("非 JSON Content-Type 应返回 400，实际 %d", formRec.Code)
	}

	// 3. 合法 Cookie 通道初始化成功：下发 HttpOnly Cookie，正文不返回 access/refresh 明文
	initRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   password,
		"transport":  "cookie",
		"deviceName": "AdminBrowser",
	}, map[string]string{"Origin": "http://127.0.0.1:8080"}, nil)
	if initRec.Code != http.StatusCreated {
		t.Fatalf("合法初始化应返回 201，实际 %d: %s", initRec.Code, initRec.Body.String())
	}
	var initBody contract.AuthSessionResponse
	if err := json.Unmarshal(initRec.Body.Bytes(), &initBody); err != nil {
		t.Fatalf("解析初始化响应失败: %v", err)
	}
	if initBody.AccessToken != nil || initBody.RefreshToken != nil {
		t.Fatalf("Cookie 通道响应正文绝不能回显 accessToken 或 refreshToken")
	}
	if initBody.CsrfToken == nil || *initBody.CsrfToken == "" {
		t.Fatalf("Cookie 通道应返回 csrfToken")
	}

	cookies := initRec.Result().Cookies()
	sessCookie := cookieByName(cookies, "em_session")
	refreshCookie := cookieByName(cookies, "em_refresh")
	csrfCookie := cookieByName(cookies, "em_csrf")
	if sessCookie == nil || !sessCookie.HttpOnly || sessCookie.SameSite != http.SameSiteLaxMode || sessCookie.Path != "/v1" {
		t.Fatalf("em_session Cookie 属性不符: %+v", sessCookie)
	}
	if refreshCookie == nil || !refreshCookie.HttpOnly || refreshCookie.SameSite != http.SameSiteStrictMode || refreshCookie.Path != "/v1/auth" {
		t.Fatalf("em_refresh Cookie 属性不符: %+v", refreshCookie)
	}
	if csrfCookie == nil || csrfCookie.HttpOnly || csrfCookie.Value != *initBody.CsrfToken {
		t.Fatalf("em_csrf Cookie 属性不符: %+v", csrfCookie)
	}

	// 4. 凭 Cookie 访问 /v1/auth/me 与 /v1/admin/status
	meRec := doJSONReq(t, env.handler, http.MethodGet, "/v1/auth/me", nil, nil, cookies)
	if meRec.Code != http.StatusOK {
		t.Fatalf("Cookie 访问 /v1/auth/me 失败: %d %s", meRec.Code, meRec.Body.String())
	}
	adminRec := doJSONReq(t, env.handler, http.MethodGet, "/v1/admin/status", nil, nil, cookies)
	if adminRec.Code != http.StatusOK {
		t.Fatalf("管理员访问 /v1/admin/status 失败: %d %s", adminRec.Code, adminRec.Body.String())
	}

	// 5. Cookie 写操作缺少 CSRF 头或跨站 Sec-Fetch-Site 必须被拒
	noCSRFRefresh := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
		"Origin": "http://127.0.0.1:8080",
	}, cookies)
	if noCSRFRefresh.Code != http.StatusForbidden {
		t.Fatalf("缺少 X-CSRF-Token 续期应返回 403，实际 %d", noCSRFRefresh.Code)
	}
	crossLogout := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/logout", nil, map[string]string{
		"Sec-Fetch-Site": "cross-site",
		"X-CSRF-Token":   *initBody.CsrfToken,
	}, cookies)
	if crossLogout.Code != http.StatusForbidden {
		t.Fatalf("cross-site 退出应返回 403，实际 %d", crossLogout.Code)
	}

	// 6. 合法同源 + CSRF 续期成功并轮换 Cookie，然后退出返回 204 并清空 Cookie
	env.clock.Advance(31 * time.Minute)
	expiredRec := doJSONReq(t, env.handler, http.MethodGet, "/v1/auth/me", nil, nil, cookies)
	if expiredRec.Code != http.StatusUnauthorized {
		t.Fatalf("过期 Cookie 访问应返回 401，实际 %d", expiredRec.Code)
	}
	refRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
		"Origin":         "http://127.0.0.1:8080",
		"Sec-Fetch-Site": "same-origin",
		"X-CSRF-Token":   *initBody.CsrfToken,
	}, cookies)
	if refRec.Code != http.StatusOK {
		t.Fatalf("Cookie 续期失败: %d %s", refRec.Code, refRec.Body.String())
	}
	var refBody contract.AuthSessionResponse
	if err := json.Unmarshal(refRec.Body.Bytes(), &refBody); err != nil || refBody.CsrfToken == nil {
		t.Fatalf("解析续期响应失败: %v", err)
	}
	rotatedCookies := refRec.Result().Cookies()

	logoutRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/logout", nil, map[string]string{
		"Origin":         "http://127.0.0.1:8080",
		"Sec-Fetch-Site": "same-origin",
		"X-CSRF-Token":   *refBody.CsrfToken,
	}, rotatedCookies)
	if logoutRec.Code != http.StatusNoContent || logoutRec.Body.Len() != 0 {
		t.Fatalf("退出应返回 204 无正文，实际 %d len=%d", logoutRec.Code, logoutRec.Body.Len())
	}
	if cleared := cookieByName(logoutRec.Result().Cookies(), "em_session"); cleared == nil || cleared.MaxAge >= 0 {
		t.Fatalf("退出后应清除 em_session Cookie: %+v", cleared)
	}
	// 退出后旧 Cookie 访问与续期均被拒绝
	afterMe := doJSONReq(t, env.handler, http.MethodGet, "/v1/auth/me", nil, nil, rotatedCookies)
	if afterMe.Code != http.StatusUnauthorized {
		t.Fatalf("退出后访问应返回 401，实际 %d", afterMe.Code)
	}
	afterRef := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
		"Origin":       "http://127.0.0.1:8080",
		"X-CSRF-Token": *refBody.CsrfToken,
	}, rotatedCookies)
	if afterRef.Code != http.StatusUnauthorized {
		t.Fatalf("退出后续期应返回 401，实际 %d", afterRef.Code)
	}

	// 7. 核验日志零明文泄露
	logs := env.logBuf.String()
	for _, secret := range []string{setupToken, password, sessCookie.Value, refreshCookie.Value, *initBody.CsrfToken, *refBody.CsrfToken} {
		if strings.Contains(logs, secret) {
			t.Fatalf("诊断日志泄露敏感凭据")
		}
	}
}

func TestHTTPDefaultDenyRolesNoLegacyOrRegistrationAndRateLimits(t *testing.T) {
	const setupToken = "http-role-and-ratelimit-token-2026-xyz"
	const adminPass = "AdminPass!2026"
	const memberPass = "MemberPass!2026"
	env := newHTTPTestEnv(t, setupToken, "auto")

	// 1. 未登录时，受保护与未知管理路由一律默认拒绝 401；忽略 X-P0-Member 与 URL query token
	for _, p := range []string{
		"/v1/auth/me",
		"/v1/admin/status",
		"/v1/admin/users",
		"/v1/admin/does-not-exist?token=query-secret-999",
	} {
		rec := doJSONReq(t, env.handler, http.MethodGet, p, nil, map[string]string{
			"X-P0-Member": "demo",
		}, nil)
		if rec.Code != http.StatusUnauthorized {
			t.Fatalf("未登录访问 %s 应默认拒绝 401，实际 %d", p, rec.Code)
		}
	}

	// 2. 不存在任何注册或邀请通道
	for _, p := range []string{"/v1/register", "/v1/auth/register", "/v1/invite", "/v1/auth/invite"} {
		rec := doJSONReq(t, env.handler, http.MethodPost, p, map[string]any{}, nil, nil)
		if rec.Code != http.StatusNotFound {
			t.Fatalf("禁止存在注册/邀请通道 %s，实际状态 %d", p, rec.Code)
		}
	}

	// 3. 初始化接口防爆破限流（同 IP 连续 5 次错令牌后第 6 次 429 + Retry-After，且伪造 X-Forwarded-For 不可绕过）
	for i := 0; i < 5; i++ {
		rec := doJSONReq(t, env.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
			"setupToken": "wrong-token-attempt-0123456789abcdef",
			"username":   "owner",
			"password":   adminPass,
			"transport":  "bearer",
		}, map[string]string{"X-Forwarded-For": "203.0.113." + string(rune('1'+i))}, nil)
		if rec.Code != http.StatusForbidden {
			t.Fatalf("第 %d 次错误初始化应返回 403，实际 %d", i+1, rec.Code)
		}
	}
	rateRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   adminPass,
		"transport":  "bearer",
	}, map[string]string{"X-Forwarded-For": "198.51.100.99"}, nil)
	if rateRec.Code != http.StatusTooManyRequests || rateRec.Header().Get("Retry-After") == "" {
		t.Fatalf("超过初始化限流应返回 429 及 Retry-After，实际 %d hdr=%v", rateRec.Code, rateRec.Header())
	}

	// 推进冷却窗口后正常初始化管理员（Bearer 模式）
	env.clock.Advance(16 * time.Minute)
	initRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   adminPass,
		"transport":  "bearer",
	}, nil, nil)
	if initRec.Code != http.StatusCreated {
		t.Fatalf("冷却后合法初始化失败: %d %s", initRec.Code, initRec.Body.String())
	}
	var adminSess contract.AuthSessionResponse
	if err := json.Unmarshal(initRec.Body.Bytes(), &adminSess); err != nil || adminSess.AccessToken == nil {
		t.Fatalf("解析 Bearer 初始化响应失败: %v", err)
	}

	// URL query 传有效 Bearer 令牌也绝不被接受
	queryRec := doJSONReq(t, env.handler, http.MethodGet, "/v1/auth/me?access_token="+*adminSess.AccessToken, nil, nil, nil)
	if queryRec.Code != http.StatusUnauthorized {
		t.Fatalf("URL query 传递令牌应返回 401，实际 %d", queryRec.Code)
	}

	// 4. 在数据库插入一个普通 member 账号验证成员访问 /v1/admin/* 一律返回 403
	memberHash, err := env.svc.HashPassword(context.Background(), memberPass)
	if err != nil {
		t.Fatalf("生成测试成员密码哈希失败: %v", err)
	}
	nowStr := env.clock.Now().Format(time.RFC3339Nano)
	if err := env.store.WriteTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).CreateUser(ctx, queries.CreateUserParams{
			ID:           "member-user-1",
			Username:     "alice",
			DisplayName:  "Alice",
			Role:         auth.RoleMember,
			Status:       auth.StatusActive,
			PasswordHash: memberHash,
			AuthVersion:  1,
			CreatedAt:    nowStr,
			UpdatedAt:    nowStr,
		})
	}); err != nil {
		t.Fatalf("写入测试成员失败: %v", err)
	}

	memberLogin := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
		"username":  "alice",
		"password":  memberPass,
		"transport": "bearer",
	}, nil, nil)
	if memberLogin.Code != http.StatusOK {
		t.Fatalf("普通成员登录失败: %d %s", memberLogin.Code, memberLogin.Body.String())
	}
	var memberSess contract.AuthSessionResponse
	_ = json.Unmarshal(memberLogin.Body.Bytes(), &memberSess)
	memberAuth := map[string]string{"Authorization": "Bearer " + *memberSess.AccessToken}

	if r := doJSONReq(t, env.handler, http.MethodGet, "/v1/auth/me", nil, memberAuth, nil); r.Code != http.StatusOK {
		t.Fatalf("普通成员读取本人 /v1/auth/me 应 200，实际 %d", r.Code)
	}
	for _, adminPath := range []string{"/v1/admin/status", "/v1/admin/unknown-subpath"} {
		r := doJSONReq(t, env.handler, http.MethodGet, adminPath, nil, memberAuth, nil)
		if r.Code != http.StatusForbidden {
			t.Fatalf("普通成员访问管理路径 %s 应返回 403，实际 %d", adminPath, r.Code)
		}
	}

	// 管理员访问未知管理子路径返回 404（区分授权与路由不存在）
	adminAuth := map[string]string{"Authorization": "Bearer " + *adminSess.AccessToken}
	if r := doJSONReq(t, env.handler, http.MethodGet, "/v1/admin/unknown-subpath", nil, adminAuth, nil); r.Code != http.StatusNotFound {
		t.Fatalf("管理员访问不存在管理路径应返回 404，实际 %d", r.Code)
	}

	// 5. 登录失败限速（同一 IP+用户名连续 5 次失败后第 6 次 429）
	for i := 0; i < 5; i++ {
		r := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
			"username":  "owner",
			"password":  "WrongPassword!999",
			"transport": "bearer",
		}, nil, nil)
		if r.Code != http.StatusUnauthorized {
			t.Fatalf("第 %d 次错误登录应返回 401，实际 %d", i+1, r.Code)
		}
	}
	loginRate := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
		"username":  "owner",
		"password":  adminPass,
		"transport": "bearer",
	}, nil, nil)
	if loginRate.Code != http.StatusTooManyRequests || loginRate.Header().Get("Retry-After") == "" {
		t.Fatalf("登录限流应返回 429 及 Retry-After，实际 %d", loginRate.Code)
	}

	// 核验日志不含 query token 与任何明文秘密
	logs := env.logBuf.String()
	for _, secret := range []string{"query-secret-999", setupToken, adminPass, memberPass, *adminSess.AccessToken, *memberSess.AccessToken} {
		if strings.Contains(logs, secret) {
			t.Fatalf("诊断日志泄露敏感内容")
		}
	}
}
