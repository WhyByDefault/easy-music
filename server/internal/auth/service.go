package auth

import (
	"context"
	"crypto/subtle"
	"database/sql"
	"errors"
	"net/http"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/auth/queries"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	RoleAdmin  = "admin"
	RoleMember = "member"

	StatusActive   = "active"
	StatusDisabled = "disabled"

	TransportCookie = "cookie"
	TransportBearer = "bearer"

	// 经审定的默认会话期限配置。
	DefaultAccessTTL   = 30 * time.Minute
	DefaultRefreshTTL  = 30 * 24 * time.Hour
	DefaultAbsoluteTTL = 90 * 24 * time.Hour
	DefaultMaxSessions = 20

	// 稳定业务错误码。
	CodeValidationError       = "validation_error"
	CodeInvalidBootstrapToken = "invalid_bootstrap_token"
	CodeAlreadyInitialized    = "already_initialized"
	CodeInvalidCredentials    = "invalid_credentials"
	CodeUnauthorized          = "unauthorized"
	CodeSessionExpired        = "session_expired"
	CodeSessionRevoked        = "session_revoked"
	CodeForbidden             = "forbidden"
	CodeCSRFRejected          = "csrf_rejected"
	CodeRateLimited           = "rate_limited"
	CodeServiceUnavailable    = "service_unavailable"
)

var usernamePattern = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{2,31}$`)

// FieldViolation 表示单个请求字段的校验错误。
type FieldViolation struct {
	Field  string
	Code   string
	Detail string
}

// Error 表示脱敏后的认证领域错误，不泄露内部 SQL、路径或明文凭据。
type Error struct {
	HTTPStatus int
	Code       string
	Detail     string
	Fields     []FieldViolation
	RetryAfter time.Duration
}

func (e *Error) Error() string {
	return e.Detail
}

// ServiceOptions 提供身份认证服务的显式依赖与可测试时钟/策略参数。
type ServiceOptions struct {
	Store              *platform.Store
	DataDir            string
	BootstrapToken     string
	BootstrapTokenFile string
	Logger             *platform.Logger
	Now                func() time.Time
	Argon2Params       Argon2Params
	MaxConcurrentHash  int
	AccessTTL          time.Duration
	RefreshTTL         time.Duration
	AbsoluteTTL        time.Duration
	MaxActiveSessions  int
}

// User 表示认证投影中的账号信息（不含密码摘要）。
type User struct {
	ID          string
	Username    string
	DisplayName string
	Role        string
	Status      string
	AuthVersion int64
	LastLoginAt *time.Time
}

// Session 表示不含原始凭据的会话元数据。
type Session struct {
	ID                string
	UserID            string
	Transport         string
	DeviceName        string
	AccessExpiresAt   time.Time
	RefreshExpiresAt  time.Time
	AbsoluteExpiresAt time.Time
}

// IssuedSession 表示初始化、登录或续期后签发的完整会话结果。
type IssuedSession struct {
	User         User
	Session      Session
	AccessToken  string
	RefreshToken string
	CSRFToken    string
}

// BootstrapInput 为首次建立唯一管理员的输入参数。
type BootstrapInput struct {
	SetupToken  string
	Username    string
	Password    string
	DisplayName string
	Transport   string
	DeviceName  string
	RequestID   string
}

// LoginInput 为账号密码登录输入参数。
type LoginInput struct {
	Username   string
	Password   string
	Transport  string
	DeviceName string
	RequestID  string
}

// RefreshInput 为会话轮换续期输入参数。
type RefreshInput struct {
	RefreshToken string
	Transport    string
	CSRFToken    string
	RequestID    string
}

// AuthenticatedSession 表示已通过有效访问令牌校验的会话与主体身份。
type AuthenticatedSession struct {
	User          User
	Session       Session
	csrfTokenHash string
}

// AdminSummary 表示管理域最小汇总状态（仅计数与初始化状态，无任何私人明细）。
type AdminSummary struct {
	Initialized  bool
	ActiveUsers  int
	ActiveAdmins int
}

// Service 承载首次初始化、密码校验、有状态会话与权限检查的核心业务不变量。
type Service struct {
	store          *platform.Store
	hasher         *passwordHasher
	bootstrap      *bootstrapTokenState
	logger         *platform.Logger
	now            func() time.Time
	accessTTL      time.Duration
	refreshTTL     time.Duration
	absoluteTTL    time.Duration
	maxActiveSessi int
}

// NewService 初始化身份认证服务并准备一次性初始化凭据状态。
func NewService(ctx context.Context, opts ServiceOptions) (*Service, error) {
	if opts.Store == nil {
		return nil, &platform.ConfigError{Code: "store_unavailable", Message: "缺少存储实例"}
	}
	nowFn := opts.Now
	if nowFn == nil {
		nowFn = func() time.Time { return time.Now().UTC() }
	}
	accessTTL := opts.AccessTTL
	if accessTTL <= 0 {
		accessTTL = DefaultAccessTTL
	}
	refreshTTL := opts.RefreshTTL
	if refreshTTL <= 0 {
		refreshTTL = DefaultRefreshTTL
	}
	absoluteTTL := opts.AbsoluteTTL
	if absoluteTTL <= 0 {
		absoluteTTL = DefaultAbsoluteTTL
	}
	maxSessions := opts.MaxActiveSessions
	if maxSessions <= 0 {
		maxSessions = DefaultMaxSessions
	}

	hasher, err := newPasswordHasher(opts.Argon2Params, opts.MaxConcurrentHash)
	if err != nil {
		return nil, &platform.RuntimeError{Code: "auth_init_failed", Message: "初始化密码派生器失败"}
	}

	svc := &Service{
		store:          opts.Store,
		hasher:         hasher,
		logger:         opts.Logger,
		now:            nowFn,
		accessTTL:      accessTTL,
		refreshTTL:     refreshTTL,
		absoluteTTL:    absoluteTTL,
		maxActiveSessi: maxSessions,
	}

	initialized, err := svc.BootstrapStatus(ctx)
	if err != nil {
		return nil, err
	}
	bs, err := newBootstrapTokenState(initialized, opts.DataDir, opts.BootstrapToken, opts.BootstrapTokenFile)
	if err != nil {
		return nil, err
	}
	svc.bootstrap = bs
	return svc, nil
}

// HashPassword 使用服务配置的 Argon2id 参数派生标准 PHC 格式密码摘要。
func (s *Service) HashPassword(ctx context.Context, password string) (string, error) {
	return s.hasher.Hash(ctx, password)
}

// BootstrapTokenSource 返回当前初始化令牌来源（脱敏枚举，不含令牌值）。
func (s *Service) BootstrapTokenSource() BootstrapTokenSource {
	if s.bootstrap == nil {
		return BootstrapSourceNone
	}
	return s.bootstrap.Source()
}

// BootstrapStatus 查询服务器是否已完成首次管理员初始化。
func (s *Service) BootstrapStatus(ctx context.Context) (bool, error) {
	var initialized bool
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		state, err := queries.New(tx).GetSystemState(ctx)
		if errors.Is(err, sql.ErrNoRows) {
			initialized = false
			return nil
		}
		if err != nil {
			return err
		}
		initialized = state.Initialized == 1
		return nil
	})
	if err != nil {
		return false, mapStoreError(err)
	}
	return initialized, nil
}

// BootstrapAdmin 凭一次性部署令牌在单事务内原子建立唯一初始管理员并签发首个会话。
func (s *Service) BootstrapAdmin(ctx context.Context, in BootstrapInput) (*IssuedSession, error) {
	username, displayName, transport, deviceName, fields := validateBootstrapInput(in)
	if len(fields) > 0 {
		return nil, &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "初始化参数不合法",
			Fields:     fields,
		}
	}

	// 快速路径：若已完成初始化，直接返回 409 而不是误报凭据错误。
	already, err := s.BootstrapStatus(ctx)
	if err != nil {
		return nil, err
	}
	if already {
		return nil, &Error{
			HTTPStatus: http.StatusConflict,
			Code:       CodeAlreadyInitialized,
			Detail:     "服务器已完成初始化，不可重复建立初始管理员",
		}
	}

	if !s.bootstrap.Verify(in.SetupToken) {
		_ = s.recordAudit(ctx, "", "bootstrap.admin", "system", "1", "denied", CodeInvalidBootstrapToken, in.RequestID)
		return nil, &Error{
			HTTPStatus: http.StatusForbidden,
			Code:       CodeInvalidBootstrapToken,
			Detail:     "初始化令牌无效或不可用",
		}
	}

	// 密码派生放在写事务外，防止长时间阻塞单写者队列。
	passwordHash, err := s.hasher.Hash(ctx, in.Password)
	if err != nil {
		return nil, &Error{
			HTTPStatus: http.StatusServiceUnavailable,
			Code:       CodeServiceUnavailable,
			Detail:     "密码处理暂不可用，请稍后重试",
		}
	}

	userID, err := generateOpaqueToken(16)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成用户标识"}
	}
	sessionID, accessToken, refreshToken, csrfToken, err := generateSessionSecrets(transport)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成会话凭据"}
	}

	now := s.now().UTC()
	nowStr := now.Format(time.RFC3339Nano)
	accessExp := now.Add(s.accessTTL)
	refreshExp := now.Add(s.refreshTTL)
	absExp := now.Add(s.absoluteTTL)

	var alreadyInit bool
	txErr := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		_, stateErr := q.GetSystemState(ctx)
		if stateErr == nil {
			alreadyInit = true
			return nil
		}
		if !errors.Is(stateErr, sql.ErrNoRows) {
			return stateErr
		}

		// 单行主键约束 + 事务串行，确保并发合法初始化仅一个成功。
		if err := q.InsertSystemState(ctx, queries.InsertSystemStateParams{
			InitializedAt:      nowStr,
			InitialAdminUserID: userID,
		}); err != nil {
			return err
		}
		if err := q.CreateUser(ctx, queries.CreateUserParams{
			ID:           userID,
			Username:     username,
			DisplayName:  displayName,
			Role:         RoleAdmin,
			Status:       StatusActive,
			PasswordHash: passwordHash,
			AuthVersion:  1,
			LastLoginAt:  sql.NullString{String: nowStr, Valid: true},
			CreatedAt:    nowStr,
			UpdatedAt:    nowStr,
		}); err != nil {
			return err
		}
		if err := q.CreateSession(ctx, queries.CreateSessionParams{
			ID:                sessionID,
			UserID:            userID,
			Transport:         transport,
			DeviceName:        deviceName,
			AccessTokenHash:   hashTokenHex(accessToken),
			RefreshTokenHash:  hashTokenHex(refreshToken),
			CsrfTokenHash:     hashOptionalToken(csrfToken),
			AuthVersion:       1,
			AccessExpiresAt:   accessExp.Format(time.RFC3339Nano),
			RefreshExpiresAt:  refreshExp.Format(time.RFC3339Nano),
			AbsoluteExpiresAt: absExp.Format(time.RFC3339Nano),
			LastUsedAt:        nowStr,
			CreatedAt:         nowStr,
		}); err != nil {
			return err
		}
		return q.InsertAuditLog(ctx, queries.InsertAuditLogParams{
			OccurredAt:  nowStr,
			ActorUserID: sql.NullString{String: userID, Valid: true},
			Action:      "bootstrap.admin",
			TargetType:  "user",
			TargetID:    userID,
			Outcome:     "success",
			Code:        "ok",
			RequestID:   in.RequestID,
		})
	})
	if txErr != nil {
		return nil, mapStoreError(txErr)
	}
	if alreadyInit {
		s.bootstrap.Consume()
		return nil, &Error{
			HTTPStatus: http.StatusConflict,
			Code:       CodeAlreadyInitialized,
			Detail:     "服务器已完成初始化，不可重复建立初始管理员",
		}
	}

	// 初始化已持久提交，立即擦除内存令牌并删除自动生成的 bootstrap.token。
	s.bootstrap.Consume()

	loginAt := now
	return &IssuedSession{
		User: User{
			ID:          userID,
			Username:    username,
			DisplayName: displayName,
			Role:        RoleAdmin,
			Status:      StatusActive,
			AuthVersion: 1,
			LastLoginAt: &loginAt,
		},
		Session: Session{
			ID:                sessionID,
			UserID:            userID,
			Transport:         transport,
			DeviceName:        deviceName,
			AccessExpiresAt:   accessExp,
			RefreshExpiresAt:  refreshExp,
			AbsoluteExpiresAt: absExp,
		},
		AccessToken:  accessToken,
		RefreshToken: refreshToken,
		CSRFToken:    csrfToken,
	}, nil
}

// Login 验证用户名与密码并签发新的设备会话。
// 对不存在用户、禁用账号和密码错误统一返回 invalid_credentials，避免账号枚举。
func (s *Service) Login(ctx context.Context, in LoginInput) (*IssuedSession, error) {
	username, transport, deviceName, fields := validateLoginInput(in)
	if len(fields) > 0 {
		return nil, &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "登录参数不合法",
			Fields:     fields,
		}
	}

	var (
		userRow queries.User
		found   bool
	)
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		row, qErr := queries.New(tx).GetUserByUsername(ctx, username)
		if errors.Is(qErr, sql.ErrNoRows) {
			found = false
			return nil
		}
		if qErr != nil {
			return qErr
		}
		userRow = row
		found = true
		return nil
	})
	if err != nil {
		return nil, mapStoreError(err)
	}

	if !found {
		s.hasher.VerifyDummy(ctx, in.Password)
		_ = s.recordAudit(ctx, "", "auth.login", "user", "", "failure", CodeInvalidCredentials, in.RequestID)
		return nil, invalidCredentialsError()
	}

	ok, verifyErr := s.hasher.Verify(ctx, in.Password, userRow.PasswordHash)
	if verifyErr != nil || !ok || userRow.Status != StatusActive {
		_ = s.recordAudit(ctx, userRow.ID, "auth.login", "user", userRow.ID, "failure", CodeInvalidCredentials, in.RequestID)
		return nil, invalidCredentialsError()
	}

	sessionID, accessToken, refreshToken, csrfToken, err := generateSessionSecrets(transport)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成会话凭据"}
	}

	now := s.now().UTC()
	nowStr := now.Format(time.RFC3339Nano)
	accessExp := now.Add(s.accessTTL)
	refreshExp := now.Add(s.refreshTTL)
	absExp := now.Add(s.absoluteTTL)

	var currentAuthVersion int64
	var userInactive bool
	txErr := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		// 写事务内复核账号状态与 auth_version，防止密码校验与落库期间账号被禁用或改密。
		latest, qErr := q.GetUserByID(ctx, userRow.ID)
		if qErr != nil || latest.Status != StatusActive {
			userInactive = true
			return nil
		}
		currentAuthVersion = latest.AuthVersion

		activeCount, qErr := q.CountActiveSessionsByUser(ctx, queries.CountActiveSessionsByUserParams{
			UserID:            latest.ID,
			RefreshExpiresAt:  nowStr,
			AbsoluteExpiresAt: nowStr,
		})
		if qErr != nil {
			return qErr
		}
		for activeCount >= int64(s.maxActiveSessi) {
			if err := q.RevokeOldestActiveSessionForUser(ctx, queries.RevokeOldestActiveSessionForUserParams{
				RevokedAt:         sql.NullString{String: nowStr, Valid: true},
				UserID:            latest.ID,
				RefreshExpiresAt:  nowStr,
				AbsoluteExpiresAt: nowStr,
			}); err != nil {
				return err
			}
			activeCount--
		}

		if err := q.CreateSession(ctx, queries.CreateSessionParams{
			ID:                sessionID,
			UserID:            latest.ID,
			Transport:         transport,
			DeviceName:        deviceName,
			AccessTokenHash:   hashTokenHex(accessToken),
			RefreshTokenHash:  hashTokenHex(refreshToken),
			CsrfTokenHash:     hashOptionalToken(csrfToken),
			AuthVersion:       currentAuthVersion,
			AccessExpiresAt:   accessExp.Format(time.RFC3339Nano),
			RefreshExpiresAt:  refreshExp.Format(time.RFC3339Nano),
			AbsoluteExpiresAt: absExp.Format(time.RFC3339Nano),
			LastUsedAt:        nowStr,
			CreatedAt:         nowStr,
		}); err != nil {
			return err
		}
		if err := q.UpdateUserLastLogin(ctx, queries.UpdateUserLastLoginParams{
			LastLoginAt: sql.NullString{String: nowStr, Valid: true},
			UpdatedAt:   nowStr,
			ID:          latest.ID,
		}); err != nil {
			return err
		}
		return q.InsertAuditLog(ctx, queries.InsertAuditLogParams{
			OccurredAt:  nowStr,
			ActorUserID: sql.NullString{String: latest.ID, Valid: true},
			Action:      "auth.login",
			TargetType:  "session",
			TargetID:    sessionID,
			Outcome:     "success",
			Code:        "ok",
			RequestID:   in.RequestID,
		})
	})
	if txErr != nil {
		return nil, mapStoreError(txErr)
	}
	if userInactive {
		return nil, invalidCredentialsError()
	}

	loginAt := now
	return &IssuedSession{
		User: User{
			ID:          userRow.ID,
			Username:    userRow.Username,
			DisplayName: userRow.DisplayName,
			Role:        userRow.Role,
			Status:      StatusActive,
			AuthVersion: currentAuthVersion,
			LastLoginAt: &loginAt,
		},
		Session: Session{
			ID:                sessionID,
			UserID:            userRow.ID,
			Transport:         transport,
			DeviceName:        deviceName,
			AccessExpiresAt:   accessExp,
			RefreshExpiresAt:  refreshExp,
			AbsoluteExpiresAt: absExp,
		},
		AccessToken:  accessToken,
		RefreshToken: refreshToken,
		CSRFToken:    csrfToken,
	}, nil
}

// AuthenticateAccess 核验访问令牌的有效性、通道一致性、账号状态及有效期。
func (s *Service) AuthenticateAccess(ctx context.Context, rawAccessToken, expectedTransport string) (*AuthenticatedSession, error) {
	tok := strings.TrimSpace(rawAccessToken)
	if tok == "" {
		return nil, unauthorizedError("缺少认证凭据")
	}
	tokHash := hashTokenHex(tok)

	var (
		row   queries.GetSessionByAccessTokenHashRow
		found bool
	)
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		r, qErr := queries.New(tx).GetSessionByAccessTokenHash(ctx, tokHash)
		if errors.Is(qErr, sql.ErrNoRows) {
			found = false
			return nil
		}
		if qErr != nil {
			return qErr
		}
		row = r
		found = true
		return nil
	})
	if err != nil {
		return nil, mapStoreError(err)
	}
	if !found {
		return nil, unauthorizedError("认证凭据无效")
	}
	if expectedTransport != "" && row.Transport != expectedTransport {
		return nil, unauthorizedError("认证凭据通道不匹配")
	}
	if row.RevokedAt.Valid || row.Status != StatusActive || row.AuthVersion != row.UserAuthVersion {
		return nil, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       CodeSessionRevoked,
			Detail:     "会话已失效，请重新登录",
		}
	}

	now := s.now().UTC()
	accessExp, err := time.Parse(time.RFC3339Nano, row.AccessExpiresAt)
	if err != nil {
		return nil, unauthorizedError("会话状态异常")
	}
	refreshExp, err := time.Parse(time.RFC3339Nano, row.RefreshExpiresAt)
	if err != nil {
		return nil, unauthorizedError("会话状态异常")
	}
	absExp, err := time.Parse(time.RFC3339Nano, row.AbsoluteExpiresAt)
	if err != nil {
		return nil, unauthorizedError("会话状态异常")
	}
	if !now.Before(accessExp) || !now.Before(absExp) {
		return nil, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       CodeSessionExpired,
			Detail:     "访问会话已过期，请续期或重新登录",
		}
	}

	var lastLogin *time.Time
	if row.LastLoginAt.Valid && row.LastLoginAt.String != "" {
		if parsed, parseErr := time.Parse(time.RFC3339Nano, row.LastLoginAt.String); parseErr == nil {
			lastLogin = &parsed
		}
	}

	return &AuthenticatedSession{
		User: User{
			ID:          row.UserID,
			Username:    row.Username,
			DisplayName: row.DisplayName,
			Role:        row.Role,
			Status:      row.Status,
			AuthVersion: row.UserAuthVersion,
			LastLoginAt: lastLogin,
		},
		Session: Session{
			ID:                row.ID,
			UserID:            row.UserID,
			Transport:         row.Transport,
			DeviceName:        row.DeviceName,
			AccessExpiresAt:   accessExp,
			RefreshExpiresAt:  refreshExp,
			AbsoluteExpiresAt: absExp,
		},
		csrfTokenHash: row.CsrfTokenHash,
	}, nil
}

// VerifyCSRF 以常量时间核验 Cookie 通道写请求携带的会话绑定 CSRF 令牌。
func (s *Service) VerifyCSRF(session *AuthenticatedSession, rawCSRFToken string) error {
	if session == nil || session.Session.Transport != TransportCookie {
		return nil
	}
	tok := strings.TrimSpace(rawCSRFToken)
	if tok == "" || session.csrfTokenHash == "" {
		return &Error{
			HTTPStatus: http.StatusForbidden,
			Code:       CodeCSRFRejected,
			Detail:     "缺少或无效的跨站防护令牌",
		}
	}
	gotHash := hashTokenHex(tok)
	if subtle.ConstantTimeCompare([]byte(gotHash), []byte(session.csrfTokenHash)) != 1 {
		return &Error{
			HTTPStatus: http.StatusForbidden,
			Code:       CodeCSRFRejected,
			Detail:     "跨站防护令牌校验失败",
		}
	}
	return nil
}

// Refresh 执行一次性续期令牌轮换；检测到旧续期令牌重放时立即吊销整条设备会话链。
func (s *Service) Refresh(ctx context.Context, in RefreshInput) (*IssuedSession, error) {
	rawRefresh := strings.TrimSpace(in.RefreshToken)
	if rawRefresh == "" {
		return nil, unauthorizedError("缺少续期凭据")
	}
	oldRefreshHash := hashTokenHex(rawRefresh)

	newAccessToken, err := generateOpaqueToken(32)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成新访问令牌"}
	}
	newRefreshToken, err := generateOpaqueToken(32)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成新续期令牌"}
	}
	newCSRFToken, err := generateOpaqueToken(32)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成跨站防护令牌"}
	}

	now := s.now().UTC()
	nowStr := now.Format(time.RFC3339Nano)

	var (
		issued   *IssuedSession
		bizError *Error
	)

	txErr := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		_ = q.DeleteExpiredRotatedTokens(ctx, nowStr)

		row, qErr := q.GetSessionByRefreshTokenHash(ctx, oldRefreshHash)
		if errors.Is(qErr, sql.ErrNoRows) {
			// 检查是否为已轮换旧令牌的重放攻击；若是则立即吊销整条设备会话链。
			rotatedRow, rotErr := q.GetRotatedTokenSession(ctx, oldRefreshHash)
			if rotErr == nil {
				_, _ = q.RevokeSessionByID(ctx, queries.RevokeSessionByIDParams{
					RevokedAt:     sql.NullString{String: nowStr, Valid: true},
					RevokedReason: "refresh_reuse_detected",
					ID:            rotatedRow.SessionID,
				})
				_ = q.InsertAuditLog(ctx, queries.InsertAuditLogParams{
					OccurredAt: nowStr,
					Action:     "auth.refresh_reuse",
					TargetType: "session",
					TargetID:   rotatedRow.SessionID,
					Outcome:    "denied",
					Code:       CodeSessionRevoked,
					RequestID:  in.RequestID,
				})
				bizError = &Error{
					HTTPStatus: http.StatusUnauthorized,
					Code:       CodeSessionRevoked,
					Detail:     "检测到已失效续期凭据重放，当前设备会话已吊销",
				}
				return nil
			}
			if !errors.Is(rotErr, sql.ErrNoRows) {
				return rotErr
			}
			bizError = unauthorizedError("续期凭据无效")
			return nil
		}
		if qErr != nil {
			return qErr
		}

		if in.Transport != "" && row.Transport != in.Transport {
			bizError = unauthorizedError("续期凭据通道不匹配")
			return nil
		}
		if row.RevokedAt.Valid || row.Status != StatusActive || row.AuthVersion != row.UserAuthVersion {
			bizError = &Error{
				HTTPStatus: http.StatusUnauthorized,
				Code:       CodeSessionRevoked,
				Detail:     "会话已失效，请重新登录",
			}
			return nil
		}
		if row.Transport == TransportCookie && row.CsrfTokenHash != "" {
			gotHash := hashOptionalToken(strings.TrimSpace(in.CSRFToken))
			if gotHash == "" || subtle.ConstantTimeCompare([]byte(gotHash), []byte(row.CsrfTokenHash)) != 1 {
				bizError = &Error{
					HTTPStatus: http.StatusForbidden,
					Code:       CodeCSRFRejected,
					Detail:     "跨站防护令牌校验失败",
				}
				return nil
			}
		}

		refreshExp, parseErr := time.Parse(time.RFC3339Nano, row.RefreshExpiresAt)
		if parseErr != nil {
			bizError = unauthorizedError("会话状态异常")
			return nil
		}
		absExp, parseErr := time.Parse(time.RFC3339Nano, row.AbsoluteExpiresAt)
		if parseErr != nil {
			bizError = unauthorizedError("会话状态异常")
			return nil
		}
		if !now.Before(refreshExp) || !now.Before(absExp) {
			bizError = &Error{
				HTTPStatus: http.StatusUnauthorized,
				Code:       CodeSessionExpired,
				Detail:     "会话已过期，请重新登录",
			}
			return nil
		}

		nextAccessExp := now.Add(s.accessTTL)
		if nextAccessExp.After(absExp) {
			nextAccessExp = absExp
		}
		nextRefreshExp := now.Add(s.refreshTTL)
		if nextRefreshExp.After(absExp) {
			nextRefreshExp = absExp
		}

		csrfOut := ""
		csrfHash := ""
		if row.Transport == TransportCookie {
			csrfOut = newCSRFToken
			csrfHash = hashTokenHex(newCSRFToken)
		}

		// 将旧续期令牌登记为已轮换，用于后续重放检测（保留至绝对上限）。
		if err := q.InsertRotatedToken(ctx, queries.InsertRotatedTokenParams{
			RefreshTokenHash: oldRefreshHash,
			SessionID:        row.ID,
			RotatedAt:        nowStr,
			ExpiresAt:        row.AbsoluteExpiresAt,
		}); err != nil {
			return err
		}

		affected, err := q.RotateSessionTokens(ctx, queries.RotateSessionTokensParams{
			AccessTokenHash:    hashTokenHex(newAccessToken),
			RefreshTokenHash:   hashTokenHex(newRefreshToken),
			CsrfTokenHash:      csrfHash,
			AccessExpiresAt:    nextAccessExp.Format(time.RFC3339Nano),
			RefreshExpiresAt:   nextRefreshExp.Format(time.RFC3339Nano),
			LastUsedAt:         nowStr,
			ID:                 row.ID,
			RefreshTokenHash_2: oldRefreshHash,
		})
		if err != nil {
			return err
		}
		if affected != 1 {
			bizError = &Error{
				HTTPStatus: http.StatusUnauthorized,
				Code:       CodeSessionRevoked,
				Detail:     "会话已被轮换或撤销，请重新登录",
			}
			return nil
		}

		var lastLogin *time.Time
		if row.LastLoginAt.Valid && row.LastLoginAt.String != "" {
			if parsed, pErr := time.Parse(time.RFC3339Nano, row.LastLoginAt.String); pErr == nil {
				lastLogin = &parsed
			}
		}

		issued = &IssuedSession{
			User: User{
				ID:          row.UserID,
				Username:    row.Username,
				DisplayName: row.DisplayName,
				Role:        row.Role,
				Status:      row.Status,
				AuthVersion: row.UserAuthVersion,
				LastLoginAt: lastLogin,
			},
			Session: Session{
				ID:                row.ID,
				UserID:            row.UserID,
				Transport:         row.Transport,
				DeviceName:        row.DeviceName,
				AccessExpiresAt:   nextAccessExp,
				RefreshExpiresAt:  nextRefreshExp,
				AbsoluteExpiresAt: absExp,
			},
			AccessToken:  newAccessToken,
			RefreshToken: newRefreshToken,
			CSRFToken:    csrfOut,
		}
		return nil
	})
	if txErr != nil {
		return nil, mapStoreError(txErr)
	}
	if bizError != nil {
		return nil, bizError
	}
	return issued, nil
}

// Logout 立即吊销当前设备会话，使其访问与续期凭据永久失效。
func (s *Service) Logout(ctx context.Context, sessionID, actorUserID, requestID string) error {
	nowStr := s.now().UTC().Format(time.RFC3339Nano)
	err := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if _, err := q.RevokeSessionByID(ctx, queries.RevokeSessionByIDParams{
			RevokedAt:     sql.NullString{String: nowStr, Valid: true},
			RevokedReason: "logout",
			ID:            sessionID,
		}); err != nil {
			return err
		}
		return q.InsertAuditLog(ctx, queries.InsertAuditLogParams{
			OccurredAt:  nowStr,
			ActorUserID: sql.NullString{String: actorUserID, Valid: actorUserID != ""},
			Action:      "auth.logout",
			TargetType:  "session",
			TargetID:    sessionID,
			Outcome:     "success",
			Code:        "ok",
			RequestID:   requestID,
		})
	})
	return mapStoreError(err)
}

// AdminStatus 返回不含个人明细的最小管理汇总信息。
func (s *Service) AdminStatus(ctx context.Context) (*AdminSummary, error) {
	var out AdminSummary
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		state, stateErr := q.GetSystemState(ctx)
		if stateErr == nil {
			out.Initialized = state.Initialized == 1
		} else if !errors.Is(stateErr, sql.ErrNoRows) {
			return stateErr
		}
		counts, err := q.CountActiveUsersAndAdmins(ctx)
		if err != nil {
			return err
		}
		out.ActiveUsers = int(counts.ActiveUsers)
		out.ActiveAdmins = int(counts.ActiveAdmins)
		return nil
	})
	if err != nil {
		return nil, mapStoreError(err)
	}
	return &out, nil
}

func validateLoginInput(in LoginInput) (username, transport, deviceName string, fields []FieldViolation) {
	username = normalizeUsername(in.Username)
	if username == "" || len(username) > 64 {
		fields = append(fields, FieldViolation{Field: "username", Code: "required", Detail: "请输入有效的用户名"})
	}
	if in.Password == "" || len(in.Password) > 128 {
		fields = append(fields, FieldViolation{Field: "password", Code: "required", Detail: "请输入有效的密码"})
	}
	transport, ok := normalizeTransport(in.Transport)
	if !ok {
		fields = append(fields, FieldViolation{Field: "transport", Code: "invalid_enum", Detail: "会话传输方式仅支持 cookie 或 bearer"})
	}
	deviceName = strings.TrimSpace(in.DeviceName)
	if utf8.RuneCountInString(deviceName) > 64 {
		fields = append(fields, FieldViolation{Field: "deviceName", Code: "too_long", Detail: "设备名称不能超过 64 个字符"})
	}
	return username, transport, deviceName, fields
}

func invalidCredentialsError() *Error {
	return &Error{
		HTTPStatus: http.StatusUnauthorized,
		Code:       CodeInvalidCredentials,
		Detail:     "用户名或密码不正确",
	}
}

func unauthorizedError(detail string) *Error {
	return &Error{
		HTTPStatus: http.StatusUnauthorized,
		Code:       CodeUnauthorized,
		Detail:     detail,
	}
}

func validateBootstrapInput(in BootstrapInput) (username, displayName, transport, deviceName string, fields []FieldViolation) {
	if strings.TrimSpace(in.SetupToken) == "" {
		fields = append(fields, FieldViolation{Field: "setupToken", Code: "required", Detail: "初始化令牌不能为空"})
	}
	username = normalizeUsername(in.Username)
	if !usernamePattern.MatchString(username) {
		fields = append(fields, FieldViolation{
			Field:  "username",
			Code:   "invalid_format",
			Detail: "用户名须为 3–32 位小写字母、数字及 ._-，且以字母或数字开头",
		})
	}
	if errDetail := validatePasswordStrength(in.Password); errDetail != "" {
		fields = append(fields, FieldViolation{Field: "password", Code: "invalid_password", Detail: errDetail})
	}
	displayName = strings.TrimSpace(in.DisplayName)
	if displayName == "" {
		displayName = username
	} else if utf8.RuneCountInString(displayName) > 64 {
		fields = append(fields, FieldViolation{Field: "displayName", Code: "too_long", Detail: "显示名称不能超过 64 个字符"})
	}
	transport, ok := normalizeTransport(in.Transport)
	if !ok {
		fields = append(fields, FieldViolation{Field: "transport", Code: "invalid_enum", Detail: "会话传输方式仅支持 cookie 或 bearer"})
	}
	deviceName = strings.TrimSpace(in.DeviceName)
	if utf8.RuneCountInString(deviceName) > 64 {
		fields = append(fields, FieldViolation{Field: "deviceName", Code: "too_long", Detail: "设备名称不能超过 64 个字符"})
	}
	return username, displayName, transport, deviceName, fields
}

func normalizeUsername(raw string) string {
	return strings.ToLower(strings.TrimSpace(raw))
}

func normalizeTransport(raw string) (string, bool) {
	t := strings.ToLower(strings.TrimSpace(raw))
	if t == "" {
		return TransportCookie, true
	}
	if t == TransportCookie || t == TransportBearer {
		return t, true
	}
	return "", false
}

func validatePasswordStrength(pw string) string {
	if len(pw) < 10 {
		return "密码长度至少为 10 个字节"
	}
	if len(pw) > 128 {
		return "密码长度不能超过 128 个字节"
	}
	if strings.TrimSpace(pw) == "" {
		return "密码不能全为空白字符"
	}
	return ""
}

func generateSessionSecrets(transport string) (sessionID, accessToken, refreshToken, csrfToken string, err error) {
	sessionID, err = generateOpaqueToken(16)
	if err != nil {
		return "", "", "", "", err
	}
	accessToken, err = generateOpaqueToken(32)
	if err != nil {
		return "", "", "", "", err
	}
	refreshToken, err = generateOpaqueToken(32)
	if err != nil {
		return "", "", "", "", err
	}
	if transport == TransportCookie {
		csrfToken, err = generateOpaqueToken(32)
		if err != nil {
			return "", "", "", "", err
		}
	}
	return sessionID, accessToken, refreshToken, csrfToken, nil
}

func hashOptionalToken(raw string) string {
	if raw == "" {
		return ""
	}
	return hashTokenHex(raw)
}

func (s *Service) recordAudit(ctx context.Context, actorID, action, targetType, targetID, outcome, code, requestID string) error {
	nowStr := s.now().UTC().Format(time.RFC3339Nano)
	return s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).InsertAuditLog(ctx, queries.InsertAuditLogParams{
			OccurredAt:  nowStr,
			ActorUserID: sql.NullString{String: actorID, Valid: actorID != ""},
			Action:      action,
			TargetType:  targetType,
			TargetID:    targetID,
			Outcome:     outcome,
			Code:        code,
			RequestID:   requestID,
		})
	})
}

func mapStoreError(err error) error {
	if err == nil {
		return nil
	}
	var ae *Error
	if errors.As(err, &ae) {
		return ae
	}
	return &Error{
		HTTPStatus: http.StatusServiceUnavailable,
		Code:       CodeServiceUnavailable,
		Detail:     "认证存储暂不可用，请稍后重试",
	}
}
