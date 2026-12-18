package auth

import (
	"context"
	"database/sql"
	"net/http"
	"time"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/auth/queries"
	"github.com/yongchangsong/easy-music/server/internal/contract"
)

func (s *Service) changeOwnPassword(ctx context.Context, actor *AuthenticatedSession, current, next, requestID string) (*IssuedSession, error) {
	runes := utf8.RuneCountInString(current)
	if runes < 1 || runes > maxPasswordRunes || len(current) > maxPasswordBytes {
		return nil, invalidFields(FieldViolation{Field: "currentPassword", Code: "invalid_length", Detail: "请输入有效的当前密码"})
	}
	if err := passwordFieldError("newPassword", next); err != nil {
		return nil, err
	}
	var account queries.User
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		account, err = queries.New(tx).GetUserByID(ctx, actor.User.ID)
		return err
	})
	if err != nil {
		return nil, mapStoreError(err)
	}
	matches, err := s.hasher.Verify(ctx, current, account.PasswordHash)
	if err != nil {
		return nil, mapStoreError(err)
	}
	if !matches {
		return nil, &Error{HTTPStatus: http.StatusUnauthorized, Code: CodeInvalidCredentials, Detail: "当前密码不正确"}
	}
	hash, err := s.hasher.Hash(ctx, next)
	if err != nil {
		return nil, mapStoreError(err)
	}
	secrets, err := generateSessionSecrets(actor.Session.Transport)
	if err != nil {
		return nil, mapStoreError(err)
	}

	entry := auditEntry{action: "auth.change_password", targetType: "user", targetID: actor.User.ID, requestID: requestID}
	session := actor.Session
	session.ID = secrets.sessionID
	user := actor.User
	err = s.writeAccountAction(ctx, actor, entry, false, func(q *queries.Queries, now time.Time) error {
		// 当前设备换发独立会话。旧续期令牌的重放仍归属已撤销的旧链，无法影响新凭据。
		user.AuthVersion++
		session.AccessExpiresAt = minTime(now.Add(s.accessTTL), session.AbsoluteExpiresAt)
		session.RefreshExpiresAt = minTime(now.Add(s.refreshTTL), session.AbsoluteExpiresAt)
		stamp := formatDBTime(now)
		if err := q.UpdateMemberPassword(ctx, queries.UpdateMemberPasswordParams{
			ID: user.ID, PasswordHash: hash, UpdatedAt: stamp,
		}); err != nil {
			return err
		}
		if err := revokeAllMemberSessions(ctx, q, user.ID, "password_changed", now); err != nil {
			return err
		}
		return q.CreateSession(ctx, queries.CreateSessionParams{
			ID: session.ID, UserID: user.ID, Transport: session.Transport, DeviceName: session.DeviceName,
			AccessTokenHash: hashTokenHex(secrets.accessToken), RefreshTokenHash: hashTokenHex(secrets.refreshToken),
			CsrfTokenHash: hashOptionalToken(secrets.csrfToken), AuthVersion: user.AuthVersion,
			AccessExpiresAt: formatDBTime(session.AccessExpiresAt), RefreshExpiresAt: formatDBTime(session.RefreshExpiresAt),
			AbsoluteExpiresAt: formatDBTime(session.AbsoluteExpiresAt), LastUsedAt: stamp, CreatedAt: stamp,
		})
	})
	if err != nil {
		return nil, err
	}
	return &IssuedSession{
		User: user, Session: session, AccessToken: secrets.accessToken,
		RefreshToken: secrets.refreshToken, CSRFToken: secrets.csrfToken,
	}, nil
}

func minTime(value, deadline time.Time) time.Time {
	if value.After(deadline) {
		return deadline
	}
	return value
}

func (h *HTTPHandlers) handleChangePassword(w http.ResponseWriter, r *http.Request) {
	var req contract.ChangePasswordRequest
	if !h.readAccountBody(w, r, &req) {
		return
	}
	actor, _ := AuthenticatedFromContext(r.Context())
	if allowed, retry := h.passwordChangeLimiter.Allow(actor.User.ID); !allowed {
		h.writeRateLimited(w, r, retry)
		return
	}
	issued, err := h.svc.changeOwnPassword(r.Context(), actor, req.CurrentPassword, req.NewPassword, requestIDOf(w))
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	h.writeIssuedSession(w, r, http.StatusOK, issued)
}
