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

	// sqliteTimeFormat 为固定宽度 9 位纳秒 ISO 8601 UTC 字符串，保证 SQLite 文本比较与时间严格单调一致。
	sqliteTimeFormat = "2006-01-02T15:04:05.000000000Z"

	// 经审定的默认会话期限配置。
	DefaultAccessTTL   = 30 * time.Minute
	DefaultRefreshTTL  = 30 * 24 * time.Hour
	DefaultAbsoluteTTL = 90 * 24 * time.Hour
	DefaultMaxSessions = 20

	minSetupOrRefreshTokenRunes = 16
	maxSetupOrRefreshTokenRunes = 256
	minPasswordRunes            = 10
	maxPasswordRunes            = 128
	maxPasswordBytes            = 512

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

var (
	usernamePattern       = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{2,31}$`)
	errSessionRaceRevoked = errors.New("session rotated or revoked concurrently")
)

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
	SetupToken     string
	Username       string
	Password       string
	DisplayName    string
	DisplayNameSet bool
	Transport      string
	DeviceName     string
	DeviceNameSet  bool
	RequestID      string
}

// LoginInput 为账号密码登录输入参数。
type LoginInput struct {
	Username      string
	Password      string
	Transport     string
	DeviceName    string
	DeviceNameSet bool
	RequestID     string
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
	User            User
	Session         Session
	csrfTokenHash   string
	accessTokenHash string
}

// AdminSummary 表示管理域最小汇总状态（仅计数与初始化状态，无任何私人明细）。
type AdminSummary struct {
	Initialized  bool
	ActiveUsers  int
	ActiveAdmins int
}

type auditEntry struct {
	actorID    string
	action     string
	targetType string
	targetID   string
	outcome    string
	code       string
	requestID  string
}

type sessionSecrets struct {
	sessionID    string
	accessToken  string
	refreshToken string
	csrfToken    string
}

type parsedBootstrapInput struct {
	setupToken  string
	username    string
	displayName string
	transport   string
	deviceName  string
}

type parsedLoginInput struct {
	username   string
	transport  string
	deviceName string
}

// Service 承载首次初始化、密码校验、有状态会话与权限检查的核心业务不变量。
type Service struct {
	store             *platform.Store
	hasher            *passwordHasher
	bootstrap         *bootstrapTokenState
	logger            *platform.Logger
	now               func() time.Time
	accessTTL         time.Duration
	refreshTTL        time.Duration
	absoluteTTL       time.Duration
	maxActiveSessions int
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
		store:             opts.Store,
		hasher:            hasher,
		logger:            opts.Logger,
		now:               nowFn,
		accessTTL:         accessTTL,
		refreshTTL:        refreshTTL,
		absoluteTTL:       absoluteTTL,
		maxActiveSessions: maxSessions,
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
	parsed, fields := validateBootstrapInput(in)
	if len(fields) > 0 {
		return nil, &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "初始化参数不合法",
			Fields:     fields,
		}
	}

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

	if !s.bootstrap.Verify(parsed.setupToken) {
		s.recordAuditBestEffort(ctx, auditEntry{
			action:     "bootstrap.admin",
			targetType: "system",
			targetID:   "1",
			outcome:    "denied",
			code:       CodeInvalidBootstrapToken,
			requestID:  in.RequestID,
		})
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
	secrets, err := generateSessionSecrets(parsed.transport)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成会话凭据"}
	}

	now := s.now().UTC()
	nowStr := formatDBTime(now)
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
			Username:     parsed.username,
			DisplayName:  parsed.displayName,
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
			ID:                secrets.sessionID,
			UserID:            userID,
			Transport:         parsed.transport,
			DeviceName:        parsed.deviceName,
			AccessTokenHash:   hashTokenHex(secrets.accessToken),
			RefreshTokenHash:  hashTokenHex(secrets.refreshToken),
			CsrfTokenHash:     hashOptionalToken(secrets.csrfToken),
			AuthVersion:       1,
			AccessExpiresAt:   formatDBTime(accessExp),
			RefreshExpiresAt:  formatDBTime(refreshExp),
			AbsoluteExpiresAt: formatDBTime(absExp),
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

	// 初始化已持久提交，立即擦除内存令牌并删除任何自动生成的 bootstrap.token。
	s.bootstrap.Consume()

	loginAt := now
	return &IssuedSession{
		User: User{
			ID:          userID,
			Username:    parsed.username,
			DisplayName: parsed.displayName,
			Role:        RoleAdmin,
			Status:      StatusActive,
			AuthVersion: 1,
			LastLoginAt: &loginAt,
		},
		Session: Session{
			ID:                secrets.sessionID,
			UserID:            userID,
			Transport:         parsed.transport,
			DeviceName:        parsed.deviceName,
			AccessExpiresAt:   accessExp,
			RefreshExpiresAt:  refreshExp,
			AbsoluteExpiresAt: absExp,
		},
		AccessToken:  secrets.accessToken,
		RefreshToken: secrets.refreshToken,
		CSRFToken:    secrets.csrfToken,
	}, nil
}

// Login 验证用户名与密码并签发新的设备会话。
// 对不存在用户、禁用账号和密码错误统一返回 invalid_credentials，避免账号枚举。
func (s *Service) Login(ctx context.Context, in LoginInput) (*IssuedSession, error) {
	parsed, fields := validateLoginInput(in)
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
		row, qErr := queries.New(tx).GetUserByUsername(ctx, parsed.username)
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
		s.recordAuditBestEffort(ctx, auditEntry{
			action:     "auth.login",
			targetType: "user",
			outcome:    "failure",
			code:       CodeInvalidCredentials,
			requestID:  in.RequestID,
		})
		return nil, invalidCredentialsError()
	}

	ok, verifyErr := s.hasher.Verify(ctx, in.Password, userRow.PasswordHash)
	if verifyErr != nil || !ok || userRow.Status != StatusActive {
		s.recordAuditBestEffort(ctx, auditEntry{
			actorID:    userRow.ID,
			action:     "auth.login",
			targetType: "user",
			targetID:   userRow.ID,
			outcome:    "failure",
			code:       CodeInvalidCredentials,
			requestID:  in.RequestID,
		})
		return nil, invalidCredentialsError()
	}

	secrets, err := generateSessionSecrets(parsed.transport)
	if err != nil {
		return nil, &Error{HTTPStatus: http.StatusServiceUnavailable, Code: CodeServiceUnavailable, Detail: "无法生成会话凭据"}
	}

	now := s.now().UTC()
	nowStr := formatDBTime(now)
	accessExp := now.Add(s.accessTTL)
	refreshExp := now.Add(s.refreshTTL)
	absExp := now.Add(s.absoluteTTL)

	var currentAuthVersion int64
	var userInactive bool
	txErr := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		// 写事务内复核账号状态与 auth_version，防止密码校验与落库期间账号被禁用或改密。
		latest, qErr := q.GetUserByID(ctx, userRow.ID)
		if qErr != nil {
			return qErr
		}
		if latest.Status != StatusActive || latest.AuthVersion != userRow.AuthVersion {
			userInactive = true
			return nil
		}
		currentAuthVersion = latest.AuthVersion

		// 单条批量 SQL 淘汰超出上限的最旧活跃会话，为即将创建的新会话保留名额。
		keepExisting := int64(s.maxActiveSessions - 1)
		if keepExisting < 0 {
			keepExisting = 0
		}
		if err := q.RevokeExcessActiveSessionsForUser(ctx, queries.RevokeExcessActiveSessionsForUserParams{
			RevokedAt:         sql.NullString{String: nowStr, Valid: true},
			UserID:            latest.ID,
			RefreshExpiresAt:  nowStr,
			AbsoluteExpiresAt: nowStr,
			Offset:            keepExisting,
		}); err != nil {
			return err
		}

		if err := q.CreateSession(ctx, queries.CreateSessionParams{
			ID:                secrets.sessionID,
			UserID:            latest.ID,
			Transport:         parsed.transport,
			DeviceName:        parsed.deviceName,
			AccessTokenHash:   hashTokenHex(secrets.accessToken),
			RefreshTokenHash:  hashTokenHex(secrets.refreshToken),
			CsrfTokenHash:     hashOptionalToken(secrets.csrfToken),
			AuthVersion:       currentAuthVersion,
			AccessExpiresAt:   formatDBTime(accessExp),
			RefreshExpiresAt:  formatDBTime(refreshExp),
			AbsoluteExpiresAt: formatDBTime(absExp),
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
			TargetID:    secrets.sessionID,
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
			ID:                secrets.sessionID,
			UserID:            userRow.ID,
			Transport:         parsed.transport,
			DeviceName:        parsed.deviceName,
			AccessExpiresAt:   accessExp,
			RefreshExpiresAt:  refreshExp,
			AbsoluteExpiresAt: absExp,
		},
		AccessToken:  secrets.accessToken,
		RefreshToken: secrets.refreshToken,
		CSRFToken:    secrets.csrfToken,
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

	authed, authErr := buildAuthenticatedSession(sessionRowView{
		id:                row.ID,
		userID:            row.UserID,
		transport:         row.Transport,
		deviceName:        row.DeviceName,
		csrfTokenHash:     row.CsrfTokenHash,
		sessionAuthVer:    row.AuthVersion,
		accessExpiresAt:   row.AccessExpiresAt,
		refreshExpiresAt:  row.RefreshExpiresAt,
		absoluteExpiresAt: row.AbsoluteExpiresAt,
		revokedAt:         row.RevokedAt,
		username:          row.Username,
		displayName:       row.DisplayName,
		role:              row.Role,
		status:            row.Status,
		userAuthVer:       row.UserAuthVersion,
		lastLoginAt:       row.LastLoginAt,
	}, expectedTransport)
	if authErr != nil {
		return nil, authErr
	}

	now := s.now().UTC()
	if !now.Before(authed.Session.AccessExpiresAt) || !now.Before(authed.Session.AbsoluteExpiresAt) {
		return nil, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       CodeSessionExpired,
			Detail:     "访问会话已过期，请续期或重新登录",
		}
	}
	authed.accessTokenHash = tokHash
	return authed, nil
}

// VerifyCSRF 以常量时间核验 Cookie 通道写请求携带的会话绑定 CSRF 令牌。
func (s *Service) VerifyCSRF(session *AuthenticatedSession, rawCSRFToken string) error {
	if session == nil || session.Session.Transport != TransportCookie {
		return nil
	}
	if err := verifyCSRFTokenHash(session.csrfTokenHash, rawCSRFToken); err != nil {
		return err
	}
	return nil
}

// Refresh 执行一次性续期令牌轮换；检测到旧续期令牌重放时立即吊销整条设备会话链。
func (s *Service) Refresh(ctx context.Context, in RefreshInput) (*IssuedSession, error) {
	rawRefresh := strings.TrimSpace(in.RefreshToken)
	if rawRefresh == "" {
		return nil, unauthorizedError("缺少续期凭据")
	}
	if in.Transport == TransportBearer {
		n := utf8.RuneCountInString(rawRefresh)
		if n < minSetupOrRefreshTokenRunes || n > maxSetupOrRefreshTokenRunes {
			return nil, &Error{
				HTTPStatus: http.StatusBadRequest,
				Code:       CodeValidationError,
				Detail:     "续期令牌格式无效",
				Fields: []FieldViolation{{
					Field:  "refreshToken",
					Code:   "invalid_length",
					Detail: "续期令牌长度须在 16–256 个字符之间",
				}},
			}
		}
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
	nowStr := formatDBTime(now)

	var (
		issued   *IssuedSession
		bizError *Error
	)

	txErr := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if err := q.DeleteExpiredRotatedTokens(ctx, nowStr); err != nil {
			return err
		}

		row, qErr := q.GetSessionByRefreshTokenHash(ctx, oldRefreshHash)
		if errors.Is(qErr, sql.ErrNoRows) {
			// 检查是否为已轮换旧令牌的重放攻击；若是则强制吊销整条设备会话链并落审计，任何写失败均回滚。
			rotatedRow, rotErr := q.GetRotatedTokenSession(ctx, oldRefreshHash)
			if rotErr == nil {
				if _, err := q.RevokeSessionByID(ctx, queries.RevokeSessionByIDParams{
					RevokedAt:     sql.NullString{String: nowStr, Valid: true},
					RevokedReason: "refresh_reuse_detected",
					ID:            rotatedRow.SessionID,
				}); err != nil {
					return err
				}
				if err := q.InsertAuditLog(ctx, queries.InsertAuditLogParams{
					OccurredAt: nowStr,
					Action:     "auth.refresh_reuse",
					TargetType: "session",
					TargetID:   rotatedRow.SessionID,
					Outcome:    "denied",
					Code:       CodeSessionRevoked,
					RequestID:  in.RequestID,
				}); err != nil {
					return err
				}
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

		authed, authErr := buildAuthenticatedSession(sessionRowView{
			id:                row.ID,
			userID:            row.UserID,
			transport:         row.Transport,
			deviceName:        row.DeviceName,
			csrfTokenHash:     row.CsrfTokenHash,
			sessionAuthVer:    row.AuthVersion,
			accessExpiresAt:   row.AccessExpiresAt,
			refreshExpiresAt:  row.RefreshExpiresAt,
			absoluteExpiresAt: row.AbsoluteExpiresAt,
			revokedAt:         row.RevokedAt,
			username:          row.Username,
			displayName:       row.DisplayName,
			role:              row.Role,
			status:            row.Status,
			userAuthVer:       row.UserAuthVersion,
			lastLoginAt:       row.LastLoginAt,
		}, in.Transport)
		if authErr != nil {
			bizError = authErr
			return nil
		}
		if row.Transport == TransportCookie {
			if csrfErr := verifyCSRFTokenHash(row.CsrfTokenHash, in.CSRFToken); csrfErr != nil {
				bizError = csrfErr
				return nil
			}
		}

		if !now.Before(authed.Session.RefreshExpiresAt) || !now.Before(authed.Session.AbsoluteExpiresAt) {
			bizError = &Error{
				HTTPStatus: http.StatusUnauthorized,
				Code:       CodeSessionExpired,
				Detail:     "会话已过期，请重新登录",
			}
			return nil
		}

		absExp := authed.Session.AbsoluteExpiresAt
		nextAccessExp := minTime(now.Add(s.accessTTL), absExp)
		nextRefreshExp := minTime(now.Add(s.refreshTTL), absExp)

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
			ExpiresAt:        formatDBTime(absExp),
		}); err != nil {
			return err
		}

		affected, err := q.RotateSessionTokens(ctx, queries.RotateSessionTokensParams{
			AccessTokenHash:          hashTokenHex(newAccessToken),
			RefreshTokenHash:         hashTokenHex(newRefreshToken),
			CsrfTokenHash:            csrfHash,
			AccessExpiresAt:          formatDBTime(nextAccessExp),
			RefreshExpiresAt:         formatDBTime(nextRefreshExp),
			LastUsedAt:               nowStr,
			ID:                       row.ID,
			ExpectedRefreshTokenHash: oldRefreshHash,
		})
		if err != nil {
			return err
		}
		if affected != 1 {
			// 返回哨兵错误以回滚刚写入的 InsertRotatedToken，防止半提交。
			return errSessionRaceRevoked
		}

		issued = &IssuedSession{
			User: authed.User,
			Session: Session{
				ID:                authed.Session.ID,
				UserID:            authed.Session.UserID,
				Transport:         authed.Session.Transport,
				DeviceName:        authed.Session.DeviceName,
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
	if errors.Is(txErr, errSessionRaceRevoked) {
		return nil, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       CodeSessionRevoked,
			Detail:     "会话已被轮换或撤销，请重新登录",
		}
	}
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
	nowStr := formatDBTime(s.now().UTC())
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

type sessionRowView struct {
	id                string
	userID            string
	transport         string
	deviceName        string
	csrfTokenHash     string
	sessionAuthVer    int64
	accessExpiresAt   string
	refreshExpiresAt  string
	absoluteExpiresAt string
	revokedAt         sql.NullString
	username          string
	displayName       string
	role              string
	status            string
	userAuthVer       int64
	lastLoginAt       sql.NullString
}

func buildAuthenticatedSession(row sessionRowView, expectedTransport string) (*AuthenticatedSession, *Error) {
	if expectedTransport != "" && row.transport != expectedTransport {
		return nil, unauthorizedError("认证凭据通道不匹配")
	}
	if row.revokedAt.Valid || row.status != StatusActive || row.sessionAuthVer != row.userAuthVer {
		return nil, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       CodeSessionRevoked,
			Detail:     "会话已失效，请重新登录",
		}
	}

	accessExp, err := time.Parse(time.RFC3339Nano, row.accessExpiresAt)
	if err != nil {
		return nil, unauthorizedError("会话状态异常")
	}
	refreshExp, err := time.Parse(time.RFC3339Nano, row.refreshExpiresAt)
	if err != nil {
		return nil, unauthorizedError("会话状态异常")
	}
	absExp, err := time.Parse(time.RFC3339Nano, row.absoluteExpiresAt)
	if err != nil {
		return nil, unauthorizedError("会话状态异常")
	}

	var lastLogin *time.Time
	if row.lastLoginAt.Valid && row.lastLoginAt.String != "" {
		if parsed, pErr := time.Parse(time.RFC3339Nano, row.lastLoginAt.String); pErr == nil {
			lastLogin = &parsed
		}
	}

	return &AuthenticatedSession{
		User: User{
			ID:          row.userID,
			Username:    row.username,
			DisplayName: row.displayName,
			Role:        row.role,
			Status:      row.status,
			AuthVersion: row.userAuthVer,
			LastLoginAt: lastLogin,
		},
		Session: Session{
			ID:                row.id,
			UserID:            row.userID,
			Transport:         row.transport,
			DeviceName:        row.deviceName,
			AccessExpiresAt:   accessExp,
			RefreshExpiresAt:  refreshExp,
			AbsoluteExpiresAt: absExp,
		},
		csrfTokenHash: row.csrfTokenHash,
	}, nil
}

func verifyCSRFTokenHash(expectedHash, rawCSRFToken string) *Error {
	tok := strings.TrimSpace(rawCSRFToken)
	if tok == "" || expectedHash == "" {
		return &Error{
			HTTPStatus: http.StatusForbidden,
			Code:       CodeCSRFRejected,
			Detail:     "缺少或无效的跨站防护令牌",
		}
	}
	gotHash := hashTokenHex(tok)
	if subtle.ConstantTimeCompare([]byte(gotHash), []byte(expectedHash)) != 1 {
		return &Error{
			HTTPStatus: http.StatusForbidden,
			Code:       CodeCSRFRejected,
			Detail:     "跨站防护令牌校验失败",
		}
	}
	return nil
}

func validateBootstrapInput(in BootstrapInput) (parsedBootstrapInput, []FieldViolation) {
	var (
		out    parsedBootstrapInput
		fields []FieldViolation
	)
	out.setupToken = strings.TrimSpace(in.SetupToken)
	setupLen := utf8.RuneCountInString(out.setupToken)
	if setupLen < minSetupOrRefreshTokenRunes || setupLen > maxSetupOrRefreshTokenRunes {
		fields = append(fields, FieldViolation{
			Field:  "setupToken",
			Code:   "invalid_length",
			Detail: "初始化令牌长度须在 16–256 个字符之间",
		})
	}

	username, displayName, profileFields := validateNewAccount(in.Username, in.Password, in.DisplayName, in.DisplayNameSet)
	out.username = username
	out.displayName = displayName
	fields = append(fields, profileFields...)

	transport, deviceName, commonFields := validateTransportAndDevice(in.Transport, in.DeviceName, in.DeviceNameSet)
	out.transport = transport
	out.deviceName = deviceName
	fields = append(fields, commonFields...)
	return out, fields
}

func validateNewAccount(rawUsername, password, rawDisplayName string, displayNameSet bool) (string, string, []FieldViolation) {
	var fields []FieldViolation
	username := normalizeUsername(rawUsername)
	if !usernamePattern.MatchString(username) {
		fields = append(fields, FieldViolation{
			Field:  "username",
			Code:   "invalid_format",
			Detail: "用户名须为 3–32 位小写字母、数字及 ._-，且以字母或数字开头",
		})
	}
	if errDetail := validatePasswordStrength(password); errDetail != "" {
		fields = append(fields, FieldViolation{Field: "password", Code: "invalid_password", Detail: errDetail})
	}

	displayName := strings.TrimSpace(rawDisplayName)
	if displayNameSet && displayName == "" {
		fields = append(fields, FieldViolation{Field: "displayName", Code: "invalid_length", Detail: "显示名称不能为空"})
	} else if displayName == "" {
		displayName = username
	} else if utf8.RuneCountInString(displayName) > 64 {
		fields = append(fields, FieldViolation{Field: "displayName", Code: "too_long", Detail: "显示名称不能超过 64 个字符"})
	}
	return username, displayName, fields
}

func validateLoginInput(in LoginInput) (parsedLoginInput, []FieldViolation) {
	var (
		out    parsedLoginInput
		fields []FieldViolation
	)
	out.username = normalizeUsername(in.Username)
	if out.username == "" || utf8.RuneCountInString(out.username) > 64 {
		fields = append(fields, FieldViolation{Field: "username", Code: "required", Detail: "请输入有效的用户名"})
	}
	pwRunes := utf8.RuneCountInString(in.Password)
	if pwRunes < 1 || pwRunes > maxPasswordRunes || len(in.Password) > maxPasswordBytes {
		fields = append(fields, FieldViolation{Field: "password", Code: "required", Detail: "请输入有效的密码"})
	}
	transport, deviceName, commonFields := validateTransportAndDevice(in.Transport, in.DeviceName, in.DeviceNameSet)
	out.transport = transport
	out.deviceName = deviceName
	fields = append(fields, commonFields...)
	return out, fields
}

func validateTransportAndDevice(rawTransport, rawDevice string, deviceSet bool) (transport, deviceName string, fields []FieldViolation) {
	var ok bool
	transport, ok = normalizeTransport(rawTransport)
	if !ok {
		fields = append(fields, FieldViolation{Field: "transport", Code: "invalid_enum", Detail: "会话传输方式仅支持 cookie 或 bearer"})
	}
	deviceName = strings.TrimSpace(rawDevice)
	if deviceSet && deviceName == "" {
		fields = append(fields, FieldViolation{Field: "deviceName", Code: "invalid_length", Detail: "设备名称不能为空"})
	} else if utf8.RuneCountInString(deviceName) > 64 {
		fields = append(fields, FieldViolation{Field: "deviceName", Code: "too_long", Detail: "设备名称不能超过 64 个字符"})
	}
	return transport, deviceName, fields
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
	runes := utf8.RuneCountInString(pw)
	if runes < minPasswordRunes {
		return "密码长度至少为 10 个字符"
	}
	if runes > maxPasswordRunes || len(pw) > maxPasswordBytes {
		return "密码长度不能超过 128 个字符"
	}
	if strings.TrimSpace(pw) == "" {
		return "密码不能全为空白字符"
	}
	return ""
}

func generateSessionSecrets(transport string) (sessionSecrets, error) {
	secrets, err := generateSessionTokens(transport)
	if err != nil {
		return secrets, err
	}
	secrets.sessionID, err = generateOpaqueToken(16)
	return secrets, err
}

func generateSessionTokens(transport string) (sessionSecrets, error) {
	var (
		out sessionSecrets
		err error
	)
	if out.accessToken, err = generateOpaqueToken(32); err != nil {
		return out, err
	}
	if out.refreshToken, err = generateOpaqueToken(32); err != nil {
		return out, err
	}
	if transport == TransportCookie {
		if out.csrfToken, err = generateOpaqueToken(32); err != nil {
			return out, err
		}
	}
	return out, nil
}

func hashOptionalToken(raw string) string {
	if raw == "" {
		return ""
	}
	return hashTokenHex(raw)
}

func formatDBTime(t time.Time) string {
	return t.UTC().Format(sqliteTimeFormat)
}

func (s *Service) recordAuditBestEffort(ctx context.Context, entry auditEntry) {
	nowStr := formatDBTime(s.now().UTC())
	err := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).InsertAuditLog(ctx, queries.InsertAuditLogParams{
			OccurredAt:  nowStr,
			ActorUserID: sql.NullString{String: entry.actorID, Valid: entry.actorID != ""},
			Action:      entry.action,
			TargetType:  entry.targetType,
			TargetID:    entry.targetID,
			Outcome:     entry.outcome,
			Code:        entry.code,
			RequestID:   entry.requestID,
		})
	})
	if err != nil && s.logger != nil {
		s.logger.ModuleEvent("auth", "audit_write", "warn", "audit_write_failed")
	}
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
