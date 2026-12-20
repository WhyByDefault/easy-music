package auth

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"math"
	"mime"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	cookieNameSession = "em_session"
	cookieNameRefresh = "em_refresh"
	cookieNameCSRF    = "em_csrf"
	headerNameCSRF    = "X-CSRF-Token"

	maxJSONBodyBytes = 64 << 10
)

type authContextKey struct{}

type sessionCookieSpec struct {
	name     string
	path     string
	httpOnly bool
	sameSite http.SameSite
}

var sessionCookieSpecs = []sessionCookieSpec{
	{name: cookieNameSession, path: "/v1", httpOnly: true, sameSite: http.SameSiteLaxMode},
	{name: cookieNameRefresh, path: "/v1/auth", httpOnly: true, sameSite: http.SameSiteStrictMode},
	{name: cookieNameCSRF, path: "/", httpOnly: false, sameSite: http.SameSiteLaxMode},
}

// HTTPOptions 提供认证 HTTP 处理器的依赖与 Cookie/限流策略。
type HTTPOptions struct {
	Service      *Service
	CookieSecure string // auto | always | never
	Now          func() time.Time
}

// HTTPHandlers 提供认证与管理域权限路由、限流及跨站防护中间件。
type HTTPHandlers struct {
	svc                   *Service
	cookieSecure          string
	now                   func() time.Time
	bootstrapLimiter      *slidingWindowLimiter
	loginIPLimiter        *slidingWindowLimiter
	loginPairLimiter      *cooldownLimiter
	loginUserLimiter      *slidingWindowLimiter
	refreshIPLimiter      *slidingWindowLimiter
	passwordChangeLimiter *slidingWindowLimiter
}

// NewHTTPHandlers 创建正式认证 HTTP 处理器集合。
func NewHTTPHandlers(opts HTTPOptions) *HTTPHandlers {
	policy := strings.ToLower(strings.TrimSpace(opts.CookieSecure))
	if policy == "" {
		policy = "auto"
	}
	nowFn := opts.Now
	if nowFn == nil {
		nowFn = func() time.Time { return time.Now().UTC() }
	}
	const window15m = 15 * time.Minute
	return &HTTPHandlers{
		svc:                   opts.Service,
		cookieSecure:          policy,
		now:                   nowFn,
		bootstrapLimiter:      newSlidingWindowLimiter(5, window15m, defaultRateLimiterMaxKeys, nowFn),
		loginIPLimiter:        newSlidingWindowLimiter(20, window15m, defaultRateLimiterMaxKeys, nowFn),
		loginPairLimiter:      newCooldownLimiter(5, window15m, defaultRateLimiterMaxKeys, nowFn),
		loginUserLimiter:      newSlidingWindowLimiter(15, window15m, defaultRateLimiterMaxKeys, nowFn),
		refreshIPLimiter:      newSlidingWindowLimiter(60, window15m, defaultRateLimiterMaxKeys, nowFn),
		passwordChangeLimiter: newSlidingWindowLimiter(5, window15m, defaultRateLimiterMaxKeys, nowFn),
	}
}

// Register 将认证公开与受保护端点以及管理域默认拒绝兜底挂载到正式 ServeMux。
func (h *HTTPHandlers) Register(mux *http.ServeMux) {
	mux.HandleFunc("GET /v1/bootstrap/status", h.handleBootstrapStatus)
	mux.HandleFunc("POST /v1/bootstrap/admin", h.handleBootstrapAdmin)
	mux.HandleFunc("POST /v1/auth/login", h.handleLogin)
	mux.HandleFunc("POST /v1/auth/refresh", h.handleRefresh)
	mux.HandleFunc("POST /v1/auth/logout", h.RequireAuth(true, h.handleLogout))
	mux.HandleFunc("GET /v1/auth/me", h.RequireAuth(false, h.handleMe))
	h.registerMembers(mux)
	mux.HandleFunc("POST /v1/auth/password", h.RequireAuth(true, h.handleChangePassword))

	// /v1/admin/status 统一走管理守卫，已认证管理员发非 GET/HEAD 时返回标准 405 + Allow。
	mux.HandleFunc("/v1/admin/status", func(w http.ResponseWriter, r *http.Request) {
		writeOp := isWriteMethod(r.Method)
		h.RequireAdmin(writeOp, func(w http.ResponseWriter, r *http.Request) {
			if r.Method == http.MethodGet || r.Method == http.MethodHead {
				h.handleAdminStatus(w, r)
				return
			}
			w.Header().Set("Allow", "GET, HEAD")
			writeProblem(w, r, http.StatusMethodNotAllowed, "method_not_allowed", "请求方法不支持", nil)
		})(w, r)
	})

	// 管理域默认拒绝兜底（含无尾斜杠 /v1/admin 防止 ServeMux 301/307 绕过鉴权）：
	// 未登录返回 401、普通成员返回 403，非只读方法强制跨站与 CSRF 校验，仅已认证管理员返回 404。
	adminNotFound := func(w http.ResponseWriter, r *http.Request) {
		writeOp := isWriteMethod(r.Method)
		h.RequireAdmin(writeOp, func(w http.ResponseWriter, r *http.Request) {
			writeProblem(w, r, http.StatusNotFound, "not_found", "接口不存在", nil)
		})(w, r)
	}
	mux.HandleFunc("/v1/admin", adminNotFound)
	mux.HandleFunc("/v1/admin/", adminNotFound)
}

// AuthenticatedFromContext 返回经 RequireAuth/RequireAdmin 验证后的会话与主体信息。
func AuthenticatedFromContext(ctx context.Context) (*AuthenticatedSession, bool) {
	v, ok := ctx.Value(authContextKey{}).(*AuthenticatedSession)
	return v, ok && v != nil
}

// RequireAuth 包装受保护处理器：强制核验 Bearer 或 Cookie 有效会话；
// writeOp 为真时对 Cookie 通道强制执行同源 Origin/Referer、Sec-Fetch-Site、JSON Content-Type 与会话绑定 CSRF 校验。
func (h *HTTPHandlers) RequireAuth(writeOp bool, next http.HandlerFunc) http.HandlerFunc {
	return h.requireAuth(writeOp, true, next)
}

// RequireMemberUpload 校验认证、同源和 CSRF。正文的二进制格式由具体入口校验。
func (h *HTTPHandlers) RequireMemberUpload(next http.HandlerFunc) http.HandlerFunc {
	return h.requireAuth(true, false, next)
}

// RevalidateRequest 重新核验当前请求的会话与账号状态，用于等待转码等长操作交付前的权限复核。
func (h *HTTPHandlers) RevalidateRequest(w http.ResponseWriter, r *http.Request) bool {
	tok, transport, err := extractAccessToken(r)
	if err != nil {
		h.writeAuthError(w, r, err)
		return false
	}
	if _, err := h.svc.AuthenticateAccess(r.Context(), tok, transport); err != nil {
		h.writeAuthError(w, r, err)
		return false
	}
	return true
}

func (h *HTTPHandlers) requireAuth(writeOp, jsonBody bool, next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		tok, transport, err := extractAccessToken(r)
		if err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		if writeOp {
			if err := h.verifySameOriginHeaders(r, transport == TransportCookie); err != nil {
				h.writeAuthError(w, r, err)
				return
			}
			if jsonBody && transport == TransportCookie {
				if err := requireJSONContentType(r); err != nil {
					h.writeAuthError(w, r, err)
					return
				}
			}
		}
		authed, err := h.svc.AuthenticateAccess(r.Context(), tok, transport)
		if err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		if writeOp && transport == TransportCookie {
			if err := h.svc.VerifyCSRF(authed, r.Header.Get(headerNameCSRF)); err != nil {
				h.writeAuthError(w, r, err)
				return
			}
		}
		ctx := context.WithValue(r.Context(), authContextKey{}, authed)
		next(w, r.WithContext(ctx))
	}
}

// RequireAdmin 包装管理员专用处理器：未认证返回 401，普通成员返回 403。
func (h *HTTPHandlers) RequireAdmin(writeOp bool, next http.HandlerFunc) http.HandlerFunc {
	return h.requireAdmin(writeOp, true, next)
}

// RequireAdminUpload 保留同源和 CSRF 校验。上传入口负责校验 multipart 类型及正文。
func (h *HTTPHandlers) RequireAdminUpload(next http.HandlerFunc) http.HandlerFunc {
	return h.requireAdmin(true, false, next)
}

func (h *HTTPHandlers) requireAdmin(writeOp, jsonBody bool, next http.HandlerFunc) http.HandlerFunc {
	return h.requireAuth(writeOp, jsonBody, func(w http.ResponseWriter, r *http.Request) {
		authed, ok := AuthenticatedFromContext(r.Context())
		if !ok {
			writeProblem(w, r, http.StatusUnauthorized, CodeUnauthorized, "需要登录认证", nil)
			return
		}
		if authed.User.Role != RoleAdmin {
			writeProblem(w, r, http.StatusForbidden, CodeForbidden, "需要管理员权限", nil)
			return
		}
		next(w, r)
	})
}

func (h *HTTPHandlers) handleBootstrapStatus(w http.ResponseWriter, r *http.Request) {
	initialized, err := h.svc.BootstrapStatus(r.Context())
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	writeJSON(w, r, http.StatusOK, contract.BootstrapStatus{Initialized: initialized})
}

func (h *HTTPHandlers) handleBootstrapAdmin(w http.ResponseWriter, r *http.Request) {
	if err := h.verifySameOriginHeaders(r, false); err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	if err := requireJSONContentType(r); err != nil {
		h.writeAuthError(w, r, err)
		return
	}

	clientIP := extractClientIP(r)
	if allowed, retryAfter := h.bootstrapLimiter.Allow(clientIP); !allowed {
		h.writeRateLimited(w, r, retryAfter)
		return
	}

	var req contract.BootstrapAdminRequest
	if err := decodeStrictJSON(w, r, &req); err != nil {
		h.writeAuthError(w, r, err)
		return
	}

	issued, err := h.svc.BootstrapAdmin(r.Context(), BootstrapInput{
		SetupToken:     req.SetupToken,
		Username:       req.Username,
		Password:       req.Password,
		DisplayName:    derefString(req.DisplayName),
		DisplayNameSet: req.DisplayName != nil,
		Transport:      derefString(req.Transport),
		DeviceName:     derefString(req.DeviceName),
		DeviceNameSet:  req.DeviceName != nil,
		RequestID:      requestIDOf(w),
	})
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}

	h.writeIssuedSession(w, r, http.StatusCreated, issued)
}

func (h *HTTPHandlers) handleLogin(w http.ResponseWriter, r *http.Request) {
	if err := h.verifySameOriginHeaders(r, false); err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	if err := requireJSONContentType(r); err != nil {
		h.writeAuthError(w, r, err)
		return
	}

	clientIP := extractClientIP(r)
	if allowed, retryAfter := h.loginIPLimiter.Allow(clientIP); !allowed {
		h.writeRateLimited(w, r, retryAfter)
		return
	}

	var req contract.LoginRequest
	if err := decodeStrictJSON(w, r, &req); err != nil {
		h.writeAuthError(w, r, err)
		return
	}

	normUser := normalizeUsername(req.Username)
	pairKey := loginPairKey{ip: clientIP, username: normUser}
	if normUser != "" {
		if allowed, retryAfter := h.loginPairLimiter.Check(pairKey); !allowed {
			h.writeRateLimited(w, r, retryAfter)
			return
		}
		if allowed, retryAfter := h.loginUserLimiter.Check(normUser); !allowed {
			h.writeRateLimited(w, r, retryAfter)
			return
		}
	}

	issued, err := h.svc.Login(r.Context(), LoginInput{
		Username:      req.Username,
		Password:      req.Password,
		Transport:     derefString(req.Transport),
		DeviceName:    derefString(req.DeviceName),
		DeviceNameSet: req.DeviceName != nil,
		RequestID:     requestIDOf(w),
	})
	if err != nil {
		var ae *Error
		if normUser != "" && errors.As(err, &ae) && ae.Code == CodeInvalidCredentials {
			h.loginPairLimiter.RecordFailure(pairKey)
			h.loginUserLimiter.RecordFailure(normUser)
		}
		h.writeAuthError(w, r, err)
		return
	}

	if normUser != "" {
		h.loginPairLimiter.Reset(pairKey)
	}
	h.writeIssuedSession(w, r, http.StatusOK, issued)
}

func (h *HTTPHandlers) handleRefresh(w http.ResponseWriter, r *http.Request) {
	clientIP := extractClientIP(r)
	if allowed, retryAfter := h.refreshIPLimiter.Allow(clientIP); !allowed {
		h.writeRateLimited(w, r, retryAfter)
		return
	}

	var req contract.RefreshRequest
	hasBody := r.ContentLength > 0 || (r.ContentLength == -1 && r.Header.Get("Content-Type") != "")
	if hasBody {
		if err := requireJSONContentType(r); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		if err := decodeStrictJSON(w, r, &req); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
	}

	var (
		rawRefresh string
		transport  string
		csrfToken  string
	)
	if req.RefreshToken != nil {
		if err := h.verifySameOriginHeaders(r, false); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		rawRefresh = strings.TrimSpace(*req.RefreshToken)
		transport = TransportBearer
	} else if c, err := r.Cookie(cookieNameRefresh); err == nil && strings.TrimSpace(c.Value) != "" {
		if err := h.verifySameOriginHeaders(r, true); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		if err := requireJSONContentType(r); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		rawRefresh = strings.TrimSpace(c.Value)
		transport = TransportCookie
		csrfToken = strings.TrimSpace(r.Header.Get(headerNameCSRF))
		if csrfToken == "" {
			writeProblem(w, r, http.StatusForbidden, CodeCSRFRejected, "缺少跨站防护令牌", nil)
			return
		}
	} else {
		if err := h.verifySameOriginHeaders(r, false); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		writeProblem(w, r, http.StatusUnauthorized, CodeUnauthorized, "缺少续期凭据", nil)
		return
	}

	issued, err := h.svc.Refresh(r.Context(), RefreshInput{
		RefreshToken: rawRefresh,
		Transport:    transport,
		CSRFToken:    csrfToken,
		RequestID:    requestIDOf(w),
	})
	if err != nil {
		var ae *Error
		if transport == TransportCookie && errors.As(err, &ae) && ae.HTTPStatus == http.StatusUnauthorized {
			h.clearSessionCookies(w, r)
		}
		h.writeAuthError(w, r, err)
		return
	}

	h.writeIssuedSession(w, r, http.StatusOK, issued)
}

func (h *HTTPHandlers) handleLogout(w http.ResponseWriter, r *http.Request) {
	authed, ok := AuthenticatedFromContext(r.Context())
	if !ok {
		writeProblem(w, r, http.StatusUnauthorized, CodeUnauthorized, "需要登录认证", nil)
		return
	}
	if err := h.svc.Logout(r.Context(), authed.Session.ID, authed.User.ID, requestIDOf(w)); err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	if authed.Session.Transport == TransportCookie {
		h.clearSessionCookies(w, r)
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandlers) handleMe(w http.ResponseWriter, r *http.Request) {
	authed, ok := AuthenticatedFromContext(r.Context())
	if !ok {
		writeProblem(w, r, http.StatusUnauthorized, CodeUnauthorized, "需要登录认证", nil)
		return
	}
	writeJSON(w, r, http.StatusOK, contract.CurrentAuthResponse{
		User:    toContractUser(authed.User),
		Session: toContractSession(authed.Session),
	})
}

func (h *HTTPHandlers) handleAdminStatus(w http.ResponseWriter, r *http.Request) {
	summary, err := h.svc.AdminStatus(r.Context())
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	writeJSON(w, r, http.StatusOK, contract.AdminStatus{
		Initialized:  summary.Initialized,
		ActiveUsers:  summary.ActiveUsers,
		ActiveAdmins: summary.ActiveAdmins,
	})
}

func (h *HTTPHandlers) writeIssuedSession(w http.ResponseWriter, r *http.Request, status int, issued *IssuedSession) {
	resp := contract.AuthSessionResponse{
		User:    toContractUser(issued.User),
		Session: toContractSession(issued.Session),
	}
	if issued.Session.Transport == TransportCookie {
		h.setSessionCookies(w, r, issued)
		csrf := issued.CSRFToken
		resp.CsrfToken = &csrf
	} else {
		access := issued.AccessToken
		refresh := issued.RefreshToken
		resp.AccessToken = &access
		resp.RefreshToken = &refresh
	}
	writeJSON(w, r, status, resp)
}

func (h *HTTPHandlers) shouldSetSecureCookie(r *http.Request) bool {
	switch h.cookieSecure {
	case "always":
		return true
	case "never":
		return false
	default:
		return r.TLS != nil
	}
}

func (h *HTTPHandlers) expectedScheme(r *http.Request) string {
	if r.TLS != nil || h.cookieSecure == "always" {
		return "https"
	}
	return "http"
}

func (h *HTTPHandlers) setSessionCookies(w http.ResponseWriter, r *http.Request, issued *IssuedSession) {
	secure := h.shouldSetSecureCookie(r)
	now := h.now().UTC()
	accessMaxAge := ceilPositiveSeconds(issued.Session.AccessExpiresAt.Sub(now))
	refreshMaxAge := ceilPositiveSeconds(issued.Session.RefreshExpiresAt.Sub(now))

	values := map[string]struct {
		value  string
		maxAge int
	}{
		cookieNameSession: {value: issued.AccessToken, maxAge: accessMaxAge},
		cookieNameRefresh: {value: issued.RefreshToken, maxAge: refreshMaxAge},
		cookieNameCSRF:    {value: issued.CSRFToken, maxAge: refreshMaxAge},
	}

	for _, spec := range sessionCookieSpecs {
		item := values[spec.name]
		http.SetCookie(w, &http.Cookie{
			Name:     spec.name,
			Value:    item.value,
			Path:     spec.path,
			HttpOnly: spec.httpOnly,
			Secure:   secure,
			SameSite: spec.sameSite,
			MaxAge:   item.maxAge,
		})
	}
}

func (h *HTTPHandlers) clearSessionCookies(w http.ResponseWriter, r *http.Request) {
	secure := h.shouldSetSecureCookie(r)
	expired := time.Unix(0, 0).UTC()
	for _, spec := range sessionCookieSpecs {
		http.SetCookie(w, &http.Cookie{
			Name:     spec.name,
			Value:    "",
			Path:     spec.path,
			HttpOnly: spec.httpOnly,
			Secure:   secure,
			SameSite: spec.sameSite,
			MaxAge:   -1,
			Expires:  expired,
		})
	}
}

func (h *HTTPHandlers) writeRateLimited(w http.ResponseWriter, r *http.Request, retryAfter time.Duration) {
	w.Header().Set("Retry-After", strconv.Itoa(ceilPositiveSeconds(retryAfter)))
	writeProblem(w, r, http.StatusTooManyRequests, CodeRateLimited, "请求过于频繁，请稍后重试", nil)
}

func (h *HTTPHandlers) writeAuthError(w http.ResponseWriter, r *http.Request, err error) {
	var ae *Error
	if errors.As(err, &ae) && ae != nil {
		var fieldErrs []contract.FieldError
		if len(ae.Fields) > 0 {
			fieldErrs = make([]contract.FieldError, 0, len(ae.Fields))
			for _, f := range ae.Fields {
				fieldErrs = append(fieldErrs, contract.FieldError{
					Field:  f.Field,
					Code:   f.Code,
					Detail: f.Detail,
				})
			}
		}
		writeProblem(w, r, ae.HTTPStatus, ae.Code, ae.Detail, fieldErrs)
		return
	}
	writeProblem(w, r, http.StatusServiceUnavailable, CodeServiceUnavailable, "服务暂不可用，请稍后重试", nil)
}

func (h *HTTPHandlers) verifySameOriginHeaders(r *http.Request, requireOriginOrReferer bool) error {
	if sfs := strings.ToLower(strings.TrimSpace(r.Header.Get("Sec-Fetch-Site"))); sfs != "" {
		if sfs != "same-origin" && sfs != "none" {
			return &Error{
				HTTPStatus: http.StatusForbidden,
				Code:       CodeCSRFRejected,
				Detail:     "已拒绝跨站请求",
			}
		}
	}
	wantScheme := h.expectedScheme(r)
	if origin := strings.TrimSpace(r.Header.Get("Origin")); origin != "" {
		if !isSameOrigin(origin, wantScheme, r.Host, true) {
			return &Error{
				HTTPStatus: http.StatusForbidden,
				Code:       CodeCSRFRejected,
				Detail:     "请求来源与当前服务不同源，已拒绝",
			}
		}
		return nil
	}
	if referer := strings.TrimSpace(r.Header.Get("Referer")); referer != "" {
		if !isSameOrigin(referer, wantScheme, r.Host, false) {
			return &Error{
				HTTPStatus: http.StatusForbidden,
				Code:       CodeCSRFRejected,
				Detail:     "请求引荐来源与当前服务不同源，已拒绝",
			}
		}
		return nil
	}
	if requireOriginOrReferer {
		return &Error{
			HTTPStatus: http.StatusForbidden,
			Code:       CodeCSRFRejected,
			Detail:     "Cookie 写请求缺少同源 Origin 或 Referer 头",
		}
	}
	return nil
}

func isSameOrigin(rawURL, expectedScheme, reqHost string, strictOrigin bool) bool {
	if strings.EqualFold(rawURL, "null") {
		return false
	}
	u, err := url.Parse(rawURL)
	if err != nil || u.Host == "" || u.User != nil {
		return false
	}
	if strictOrigin && (u.Path != "" || u.RawQuery != "" || u.Fragment != "") {
		return false
	}
	if !strings.EqualFold(u.Scheme, expectedScheme) {
		return false
	}
	return strings.EqualFold(u.Host, strings.TrimSpace(reqHost))
}

func isWriteMethod(method string) bool {
	return method != http.MethodGet && method != http.MethodHead && method != http.MethodOptions
}

func extractAccessToken(r *http.Request) (token, transport string, err error) {
	// 严格禁止从 URL query 参数或 X-P0-Member 头提取身份凭据。
	if authz := strings.TrimSpace(r.Header.Get("Authorization")); authz != "" {
		scheme, value, ok := strings.Cut(authz, " ")
		if !ok || !strings.EqualFold(scheme, "Bearer") || strings.TrimSpace(value) == "" {
			return "", "", unauthorizedError("Authorization 请求头格式无效")
		}
		return strings.TrimSpace(value), TransportBearer, nil
	}
	if c, err := r.Cookie(cookieNameSession); err == nil && strings.TrimSpace(c.Value) != "" {
		return strings.TrimSpace(c.Value), TransportCookie, nil
	}
	return "", "", unauthorizedError("缺少认证凭据")
}

func requireJSONContentType(r *http.Request) error {
	ct := strings.TrimSpace(r.Header.Get("Content-Type"))
	if ct == "" {
		return &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "请求头 Content-Type 必须为 application/json",
		}
	}
	mediaType, _, err := mime.ParseMediaType(ct)
	if err != nil || !strings.EqualFold(mediaType, "application/json") {
		return &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "请求头 Content-Type 必须为 application/json",
		}
	}
	return nil
}

func decodeStrictJSON(w http.ResponseWriter, r *http.Request, dst any) error {
	limited := http.MaxBytesReader(w, r.Body, maxJSONBodyBytes)
	dec := json.NewDecoder(limited)
	dec.DisallowUnknownFields()
	if err := dec.Decode(dst); err != nil {
		return &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "请求正文不是合法的 JSON 结构",
		}
	}
	var trailing any
	if err := dec.Decode(&trailing); !errors.Is(err, io.EOF) {
		return &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "请求正文包含多余内容",
		}
	}
	return nil
}

func extractClientIP(r *http.Request) string {
	// 默认严格使用 TCP 对端地址，绝不盲信 X-Forwarded-For / X-Real-IP 防止绕过限流。
	host, _, err := net.SplitHostPort(strings.TrimSpace(r.RemoteAddr))
	if err == nil && host != "" {
		return host
	}
	return strings.TrimSpace(r.RemoteAddr)
}

func ceilPositiveSeconds(d time.Duration) int {
	if d <= 0 {
		return 1
	}
	secs := int(math.Ceil(d.Seconds()))
	if secs < 1 {
		return 1
	}
	return secs
}

func toContractUser(u User) contract.AuthUser {
	out := contract.AuthUser{
		ID:          u.ID,
		Username:    u.Username,
		DisplayName: u.DisplayName,
		Role:        u.Role,
		Status:      u.Status,
	}
	if u.LastLoginAt != nil {
		formatted := u.LastLoginAt.UTC().Format(time.RFC3339Nano)
		out.LastLoginAt = &formatted
	}
	return out
}

func toContractSession(s Session) contract.SessionMeta {
	out := contract.SessionMeta{
		ID:                s.ID,
		Transport:         s.Transport,
		AccessExpiresAt:   s.AccessExpiresAt.UTC().Format(time.RFC3339Nano),
		RefreshExpiresAt:  s.RefreshExpiresAt.UTC().Format(time.RFC3339Nano),
		AbsoluteExpiresAt: s.AbsoluteExpiresAt.UTC().Format(time.RFC3339Nano),
	}
	if s.DeviceName != "" {
		dn := s.DeviceName
		out.DeviceName = &dn
	}
	return out
}

func derefString(p *string) string {
	if p == nil {
		return ""
	}
	return *p
}

func requestIDOf(w http.ResponseWriter) string {
	return w.Header().Get("X-Request-Id")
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

func writeProblem(w http.ResponseWriter, r *http.Request, status int, code, detail string, fields []contract.FieldError) {
	platform.SetDiagnosticErrorCode(w, code)
	prob := contract.Problem{
		Status:    status,
		Code:      code,
		Detail:    detail,
		RequestID: requestIDOf(w),
		Errors:    fields,
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	if r.Method == http.MethodHead {
		return
	}
	_ = json.NewEncoder(w).Encode(prob)
}
