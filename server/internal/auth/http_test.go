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

	// 5. Cookie 写操作缺少 CSRF 头、缺少 Origin/Referer、跨协议 Origin、非 JSON Content-Type 或跨站 Sec-Fetch-Site 均被拒
	noCSRFRefresh := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
		"Origin": "http://127.0.0.1:8080",
	}, cookies)
	if noCSRFRefresh.Code != http.StatusForbidden {
		t.Fatalf("缺少 X-CSRF-Token 续期应返回 403，实际 %d", noCSRFRefresh.Code)
	}
	noOriginLogout := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/logout", nil, map[string]string{
		"Content-Type": "application/json",
		"X-CSRF-Token": *initBody.CsrfToken,
	}, cookies)
	if noOriginLogout.Code != http.StatusForbidden {
		t.Fatalf("Cookie 写请求缺少 Origin/Referer 应返回 403，实际 %d", noOriginLogout.Code)
	}
	crossSchemeLogout := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/logout", nil, map[string]string{
		"Content-Type": "application/json",
		"Origin":       "https://127.0.0.1:8080",
		"X-CSRF-Token": *initBody.CsrfToken,
	}, cookies)
	if crossSchemeLogout.Code != http.StatusForbidden {
		t.Fatalf("跨协议 Origin 退出应返回 403，实际 %d", crossSchemeLogout.Code)
	}
	noCTLogout := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/logout", nil, map[string]string{
		"Origin":       "http://127.0.0.1:8080",
		"X-CSRF-Token": *initBody.CsrfToken,
	}, cookies)
	if noCTLogout.Code != http.StatusBadRequest {
		t.Fatalf("Cookie 写请求缺少 application/json 应返回 400，实际 %d", noCTLogout.Code)
	}
	plainRefresh := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", nil, map[string]string{
		"Origin":       "http://127.0.0.1:8080",
		"Content-Type": "text/plain",
		"X-CSRF-Token": *initBody.CsrfToken,
	}, cookies)
	if plainRefresh.Code != http.StatusBadRequest {
		t.Fatalf("Cookie 续期使用 text/plain 应返回 400，实际 %d", plainRefresh.Code)
	}
	crossLogout := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/logout", nil, map[string]string{
		"Content-Type":   "application/json",
		"Sec-Fetch-Site": "cross-site",
		"Origin":         "http://127.0.0.1:8080",
		"X-CSRF-Token":   *initBody.CsrfToken,
	}, cookies)
	if crossLogout.Code != http.StatusForbidden {
		t.Fatalf("cross-site 退出应返回 403，实际 %d", crossLogout.Code)
	}

	// 6. 合法同源 + JSON Content-Type + CSRF 续期成功并轮换 Cookie，然后退出返回 204 并清空 Cookie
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
		"Content-Type":   "application/json",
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

	// 1. 未登录时，受保护、/v1/admin（无尾斜杠）与未知管理路由一律默认拒绝 401；忽略 X-P0-Member 与 URL query token
	for _, p := range []string{
		"/v1/auth/me",
		"/v1/admin",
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
	for _, adminPath := range []string{"/v1/admin", "/v1/admin/status", "/v1/admin/unknown-subpath"} {
		r := doJSONReq(t, env.handler, http.MethodGet, adminPath, nil, memberAuth, nil)
		if r.Code != http.StatusForbidden {
			t.Fatalf("普通成员访问管理路径 %s 应返回 403，实际 %d", adminPath, r.Code)
		}
	}

	// 管理员访问未知管理子路径返回 404；向 GET-only 的 /v1/admin/status 发 POST 返回 405 + Allow
	adminAuth := map[string]string{"Authorization": "Bearer " + *adminSess.AccessToken}
	if r := doJSONReq(t, env.handler, http.MethodGet, "/v1/admin/unknown-subpath", nil, adminAuth, nil); r.Code != http.StatusNotFound {
		t.Fatalf("管理员访问不存在管理路径应返回 404，实际 %d", r.Code)
	}
	if r := doJSONReq(t, env.handler, http.MethodPost, "/v1/admin/status", map[string]any{}, adminAuth, nil); r.Code != http.StatusMethodNotAllowed || r.Header().Get("Allow") != "GET, HEAD" {
		t.Fatalf("管理员向 /v1/admin/status 发 POST 应返回 405 及 Allow，实际 %d Allow=%q", r.Code, r.Header().Get("Allow"))
	}

	// 5. 登录失败严格冷却语义：第 1 次失败在 t=0m，第 2-5 次在 t=14m，第 16m 仍冷却 429，直到 t=29m01s 才解封
	if r := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
		"username":  "owner",
		"password":  "WrongPassword!000",
		"transport": "bearer",
	}, nil, nil); r.Code != http.StatusUnauthorized {
		t.Fatalf("第 1 次错误登录应返回 401，实际 %d", r.Code)
	}
	env.clock.Advance(14 * time.Minute)
	for i := 1; i < 5; i++ {
		r := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
			"username":  "owner",
			"password":  "WrongPassword!999",
			"transport": "bearer",
		}, nil, nil)
		if r.Code != http.StatusUnauthorized {
			t.Fatalf("第 %d 次错误登录应返回 401，实际 %d", i+1, r.Code)
		}
	}
	env.clock.Advance(2 * time.Minute)
	loginRate := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
		"username":  "owner",
		"password":  adminPass,
		"transport": "bearer",
	}, nil, nil)
	if loginRate.Code != http.StatusTooManyRequests || loginRate.Header().Get("Retry-After") == "" {
		t.Fatalf("第 5 次失败后 2 分钟仍应处于 15 分钟冷却期 429，实际 %d", loginRate.Code)
	}
	env.clock.Advance(14 * time.Minute)
	if r := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/login", map[string]any{
		"username":  "owner",
		"password":  adminPass,
		"transport": "bearer",
	}, nil, nil); r.Code != http.StatusOK {
		t.Fatalf("冷却满 15 分钟后正确登录应成功，实际 %d", r.Code)
	}

	// 核验日志不含 query token 与任何明文秘密
	logs := env.logBuf.String()
	for _, secret := range []string{"query-secret-999", setupToken, adminPass, memberPass, *adminSess.AccessToken, *memberSess.AccessToken} {
		if strings.Contains(logs, secret) {
			t.Fatalf("诊断日志泄露敏感内容")
		}
	}
}

func TestHTTPCookieSecurePoliciesMaxAgeClampAndAllRateLimitDimensions(t *testing.T) {
	const setupToken = "cookie-secure-and-limit-token-2026-abcd"
	const adminPass = "SecureAdminPass!2026"

	// 1. cookieSecure=always 下所有会话 Cookie 必带 Secure=true，且要求 https 同源
	envAlways := newHTTPTestEnv(t, setupToken, "always")
	badOrigin := doJSONReq(t, envAlways.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   adminPass,
		"transport":  "cookie",
	}, map[string]string{"Origin": "http://127.0.0.1:8080"}, nil)
	if badOrigin.Code != http.StatusForbidden {
		t.Fatalf("cookieSecure=always 下 http Origin 应返回 403，实际 %d", badOrigin.Code)
	}
	okHTTPS := doJSONReq(t, envAlways.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   adminPass,
		"transport":  "cookie",
	}, map[string]string{"Origin": "https://127.0.0.1:8080"}, nil)
	if okHTTPS.Code != http.StatusCreated {
		t.Fatalf("cookieSecure=always 合法初始化失败: %d %s", okHTTPS.Code, okHTTPS.Body.String())
	}
	for _, c := range okHTTPS.Result().Cookies() {
		if !c.Secure {
			t.Fatalf("cookieSecure=always 下 Cookie %s 必须带 Secure=true", c.Name)
		}
	}
	var sessBody contract.AuthSessionResponse
	_ = json.Unmarshal(okHTTPS.Body.Bytes(), &sessBody)

	// 推进至距离 90 天绝对上限仅剩 400ms 时续期：MaxAge 应截断为 1 秒而非回退 30m/30d
	curCookies := okHTTPS.Result().Cookies()
	curCSRF := *sessBody.CsrfToken
	for i := 0; i < 3; i++ {
		envAlways.clock.Advance(25 * 24 * time.Hour)
		r := doJSONReq(t, envAlways.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
			"Origin":       "https://127.0.0.1:8080",
			"X-CSRF-Token": curCSRF,
		}, curCookies)
		if r.Code != http.StatusOK {
			t.Fatalf("滚动续期失败: %d %s", r.Code, r.Body.String())
		}
		var b contract.AuthSessionResponse
		_ = json.Unmarshal(r.Body.Bytes(), &b)
		curCookies = r.Result().Cookies()
		curCSRF = *b.CsrfToken
	}
	envAlways.clock.Advance(15*24*time.Hour - 400*time.Millisecond)
	nearEnd := doJSONReq(t, envAlways.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
		"Origin":       "https://127.0.0.1:8080",
		"X-CSRF-Token": curCSRF,
	}, curCookies)
	if nearEnd.Code != http.StatusOK {
		t.Fatalf("绝对上限前 400ms 续期应成功，实际 %d", nearEnd.Code)
	}
	for _, c := range nearEnd.Result().Cookies() {
		if c.MaxAge != 1 {
			t.Fatalf("临近绝对上限时 Cookie %s MaxAge 应为 1 秒，实际 %d", c.Name, c.MaxAge)
		}
	}

	// 2. cookieSecure=never 下 Cookie Secure=false；验证 IP 登录限流（20/15m）、跨 IP 单账号限流（15/15m）与续期 IP 限流（60/15m）
	envNever := newHTTPTestEnv(t, setupToken, "never")
	initNever := doJSONReq(t, envNever.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   adminPass,
		"transport":  "cookie",
	}, map[string]string{"Origin": "http://127.0.0.1:8080"}, nil)
	if initNever.Code != http.StatusCreated {
		t.Fatalf("cookieSecure=never 初始化失败: %d", initNever.Code)
	}
	for _, c := range initNever.Result().Cookies() {
		if c.Secure {
			t.Fatalf("cookieSecure=never 下 Cookie %s 不应带 Secure", c.Name)
		}
	}

	// 跨 IP 单账号失败 15 次后第 16 次应触发 429
	for i := 0; i < 15; i++ {
		rawBody, _ := json.Marshal(map[string]any{"username": "owner", "password": "BadPassword!999", "transport": "bearer"})
		req := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:8080/v1/auth/login", bytes.NewReader(rawBody))
		req.RemoteAddr = "10.0.0." + string(rune('1'+i)) + ":12345"
		req.Header.Set("Content-Type", "application/json")
		rec := httptest.NewRecorder()
		envNever.handler.ServeHTTP(rec, req)
		if rec.Code != http.StatusUnauthorized {
			t.Fatalf("跨 IP 第 %d 次错误登录应 401，实际 %d", i+1, rec.Code)
		}
	}
	rawBody, _ := json.Marshal(map[string]any{"username": "owner", "password": adminPass, "transport": "bearer"})
	req16 := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:8080/v1/auth/login", bytes.NewReader(rawBody))
	req16.RemoteAddr = "10.0.1.99:12345"
	req16.Header.Set("Content-Type", "application/json")
	rec16 := httptest.NewRecorder()
	envNever.handler.ServeHTTP(rec16, req16)
	if rec16.Code != http.StatusTooManyRequests {
		t.Fatalf("跨 IP 单账号第 16 次应触发 429，实际 %d", rec16.Code)
	}

	// 单 IP 登录总额 20 次后第 21 次触发 429（用不同用户名避开账号维度）
	for i := 0; i < 20; i++ {
		r := doJSONReq(t, envNever.handler, http.MethodPost, "/v1/auth/login", map[string]any{
			"username":  "nonexistent_" + string(rune('a'+i)),
			"password":  "SomePassword!999",
			"transport": "bearer",
		}, nil, nil)
		if r.Code != http.StatusUnauthorized {
			t.Fatalf("单 IP 第 %d 次登录应 401，实际 %d", i+1, r.Code)
		}
	}
	ipRate := doJSONReq(t, envNever.handler, http.MethodPost, "/v1/auth/login", map[string]any{
		"username":  "nonexistent_z",
		"password":  "SomePassword!999",
		"transport": "bearer",
	}, nil, nil)
	if ipRate.Code != http.StatusTooManyRequests {
		t.Fatalf("单 IP 第 21 次登录应触发 429，实际 %d", ipRate.Code)
	}

	// 单 IP 续期 60 次后第 61 次触发 429
	for i := 0; i < 60; i++ {
		r := doJSONReq(t, envNever.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{
			"refreshToken": "invalid-refresh-token-0123456789abcdef",
		}, nil, nil)
		if r.Code != http.StatusUnauthorized {
			t.Fatalf("第 %d 次无效续期应 401，实际 %d", i+1, r.Code)
		}
	}
	refRate := doJSONReq(t, envNever.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{
		"refreshToken": "invalid-refresh-token-0123456789abcdef",
	}, nil, nil)
	if refRate.Code != http.StatusTooManyRequests {
		t.Fatalf("第 61 次续期应触发 429，实际 %d", refRate.Code)
	}
}

func TestDeviceListKeepsRenewableDevicesAndOmitsExpiredSessions(t *testing.T) {
	const setupToken = "test-device-expiration-bootstrap"
	const password = "DeviceExpiryTestPassword!"
	env := newHTTPTestEnv(t, setupToken, "auto")

	session := func(path string, body map[string]string, want int) contract.AuthSessionResponse {
		t.Helper()
		rec := doJSONReq(t, env.handler, http.MethodPost, path, body, nil, nil)
		if rec.Code != want {
			t.Fatalf("%s 返回 %d，期望 %d", path, rec.Code, want)
		}
		var result contract.AuthSessionResponse
		if err := json.Unmarshal(rec.Body.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
		return result
	}
	deviceList := func(actor contract.AuthSessionResponse) []contract.SessionMeta {
		t.Helper()
		rec := doJSONReq(t, env.handler, http.MethodGet, "/v1/auth/sessions", nil,
			map[string]string{"Authorization": "Bearer " + *actor.AccessToken}, nil)
		var page contract.SessionPage
		if rec.Code != http.StatusOK {
			t.Fatalf("查看设备返回 %d，期望 200", rec.Code)
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &page); err != nil {
			t.Fatal(err)
		}
		return page.Items
	}
	login := func() contract.AuthSessionResponse {
		t.Helper()
		return session("/v1/auth/login", map[string]string{
			"username": "owner", "password": password, "transport": "bearer", "deviceName": "平板",
		}, http.StatusOK)
	}
	phone := session("/v1/bootstrap/admin", map[string]string{
		"setupToken": setupToken, "username": "owner", "password": password,
		"transport": "bearer", "deviceName": "手机",
	}, http.StatusCreated)

	env.clock.Advance(31 * time.Minute)
	tablet := login()
	if got := deviceList(tablet); len(got) != 2 {
		t.Fatalf("访问令牌过期后仍可续期，应列出两台设备，实际 %d", len(got))
	}

	env.clock.Advance(auth.DefaultRefreshTTL - 31*time.Minute)
	rec := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh",
		map[string]string{"refreshToken": *phone.RefreshToken}, nil, nil)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("续期窗口到期后返回 %d，期望 401", rec.Code)
	}
	tablet = session("/v1/auth/refresh", map[string]string{"refreshToken": *tablet.RefreshToken}, http.StatusOK)
	if got := deviceList(tablet); len(got) != 1 || got[0].ID != tablet.Session.ID {
		t.Fatal("设备列表应只保留仍可续期的平板")
	}
}

func TestHTTPSameOriginRejectsUserinfoAndOriginPathQueryFragment(t *testing.T) {
	const setupToken = "same-origin-hardening-token-2026-xyz"
	const password = "SameOriginPass!2026"
	env := newHTTPTestEnv(t, setupToken, "never")

	initRec := doJSONReq(t, env.handler, http.MethodPost, "/v1/bootstrap/admin", map[string]any{
		"setupToken": setupToken,
		"username":   "owner",
		"password":   password,
		"transport":  "cookie",
	}, map[string]string{"Origin": "http://127.0.0.1:8080"}, nil)
	if initRec.Code != http.StatusCreated {
		t.Fatalf("初始化失败: %d %s", initRec.Code, initRec.Body.String())
	}
	var initBody contract.AuthSessionResponse
	if err := json.Unmarshal(initRec.Body.Bytes(), &initBody); err != nil || initBody.CsrfToken == nil {
		t.Fatalf("解析初始化响应失败: %v", err)
	}
	cookies := initRec.Result().Cookies()

	badHeaders := []struct {
		name  string
		key   string
		value string
	}{
		{"Origin 含 userinfo", "Origin", "http://user:pass@127.0.0.1:8080"},
		{"Origin 含路径", "Origin", "http://127.0.0.1:8080/admin"},
		{"Origin 含查询串", "Origin", "http://127.0.0.1:8080?x=1"},
		{"Origin 含片段", "Origin", "http://127.0.0.1:8080#frag"},
		{"Referer 含 userinfo", "Referer", "http://user@127.0.0.1:8080/admin"},
	}
	for _, tc := range badHeaders {
		rec := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
			tc.key:         tc.value,
			"X-CSRF-Token": *initBody.CsrfToken,
		}, cookies)
		if rec.Code != http.StatusForbidden {
			t.Fatalf("%s (%s=%q) 应返回 403，实际 %d (%s)", tc.name, tc.key, tc.value, rec.Code, rec.Body.String())
		}
	}

	// 同源 Referer 携带正常路径与查询串仍应放行
	okRef := doJSONReq(t, env.handler, http.MethodPost, "/v1/auth/refresh", map[string]any{}, map[string]string{
		"Referer":      "http://127.0.0.1:8080/admin/users?page=1",
		"X-CSRF-Token": *initBody.CsrfToken,
	}, cookies)
	if okRef.Code != http.StatusOK {
		t.Fatalf("合法同源 Referer 应返回 200，实际 %d (%s)", okRef.Code, okRef.Body.String())
	}
}
