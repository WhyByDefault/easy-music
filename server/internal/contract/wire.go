// 由 scripts/contract/generate.py 生成，请勿手改。
package contract

type BootstrapStatus struct {
	Initialized bool `json:"initialized"`
}

type BootstrapAdminRequest struct {
	SetupToken  string  `json:"setupToken"`
	Username    string  `json:"username"`
	Password    string  `json:"password"`
	DisplayName *string `json:"displayName,omitempty"`
	Transport   *string `json:"transport,omitempty"`
	DeviceName  *string `json:"deviceName,omitempty"`
}

type LoginRequest struct {
	Username   string  `json:"username"`
	Password   string  `json:"password"`
	Transport  *string `json:"transport,omitempty"`
	DeviceName *string `json:"deviceName,omitempty"`
}

type RefreshRequest struct {
	RefreshToken *string `json:"refreshToken,omitempty"`
}

type AuthUser struct {
	ID          string  `json:"id"`
	Username    string  `json:"username"`
	DisplayName string  `json:"displayName"`
	Role        string  `json:"role"`
	Status      string  `json:"status"`
	LastLoginAt *string `json:"lastLoginAt,omitempty"`
}

type SessionMeta struct {
	ID                string  `json:"id"`
	Transport         string  `json:"transport"`
	DeviceName        *string `json:"deviceName,omitempty"`
	AccessExpiresAt   string  `json:"accessExpiresAt"`
	RefreshExpiresAt  string  `json:"refreshExpiresAt"`
	AbsoluteExpiresAt string  `json:"absoluteExpiresAt"`
}

type AuthSessionResponse struct {
	User         AuthUser    `json:"user"`
	Session      SessionMeta `json:"session"`
	AccessToken  *string     `json:"accessToken,omitempty"`
	RefreshToken *string     `json:"refreshToken,omitempty"`
	CsrfToken    *string     `json:"csrfToken,omitempty"`
}

type CurrentAuthResponse struct {
	User    AuthUser    `json:"user"`
	Session SessionMeta `json:"session"`
}

type AdminStatus struct {
	Initialized  bool `json:"initialized"`
	ActiveUsers  int  `json:"activeUsers"`
	ActiveAdmins int  `json:"activeAdmins"`
}

type HealthStatus struct {
	Ready bool `json:"ready"`
}

type ServiceInfo struct {
	APIVersion string `json:"apiVersion"`
	Version    string `json:"version"`
	Audio      bool   `json:"audio"`
	Transcode  *bool  `json:"transcode,omitempty"`
	Relay      *bool  `json:"relay,omitempty"`
}

type FieldError struct {
	Field  string `json:"field"`
	Code   string `json:"code"`
	Detail string `json:"detail"`
}

type Problem struct {
	Status    int          `json:"status"`
	Code      string       `json:"code"`
	Detail    string       `json:"detail"`
	RequestID string       `json:"requestId"`
	Errors    []FieldError `json:"errors,omitempty"`
}

type HealthProblem struct {
	Ready     bool         `json:"ready"`
	Status    int          `json:"status"`
	Code      string       `json:"code"`
	Detail    string       `json:"detail"`
	RequestID string       `json:"requestId"`
	Errors    []FieldError `json:"errors,omitempty"`
}

type CreateMemberRequest struct {
	Username    string  `json:"username"`
	Password    string  `json:"password"`
	DisplayName *string `json:"displayName,omitempty"`
	Role        string  `json:"role"`
}

type MemberStatusRequest struct {
	Status string `json:"status"`
}

type ResetPasswordRequest struct {
	Password string `json:"password"`
}

type ChangePasswordRequest struct {
	CurrentPassword string `json:"currentPassword"`
	NewPassword     string `json:"newPassword"`
}

type AuditSummary struct {
	OccurredAt string `json:"occurredAt"`
	Action     string `json:"action"`
	Outcome    string `json:"outcome"`
	Code       string `json:"code"`
	RequestID  string `json:"requestId"`
}

type MemberPage struct {
	Items      []AuthUser `json:"items"`
	NextCursor *string    `json:"nextCursor,omitempty"`
}

type SessionPage struct {
	Items      []SessionMeta `json:"items"`
	NextCursor *string       `json:"nextCursor,omitempty"`
}

type AuditPage struct {
	Items      []AuditSummary `json:"items"`
	NextCursor *string        `json:"nextCursor,omitempty"`
}
