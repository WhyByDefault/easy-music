package auth

import (
	"context"
	"database/sql"
	"errors"
	"net/http"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth/queries"
)

const (
	codeUsernameConflict = "username_conflict"
	codeLastActiveAdmin  = "last_active_admin"
)

func (s *Service) createMember(ctx context.Context, actor *AuthenticatedSession, username, password string, displayName *string, role, requestID string) (User, error) {
	name, display, fields := validateNewAccount(username, password, derefString(displayName), displayName != nil)
	if role != RoleAdmin && role != RoleMember {
		fields = append(fields, FieldViolation{Field: "role", Code: "invalid_role", Detail: "请选择管理员或普通用户"})
	}
	if len(fields) != 0 {
		return User{}, invalidFields(fields...)
	}
	hash, err := s.hasher.Hash(ctx, password)
	if err != nil {
		return User{}, mapStoreError(err)
	}
	id, err := generateOpaqueToken(16)
	if err != nil {
		return User{}, mapStoreError(err)
	}
	user := User{ID: id, Username: name, DisplayName: display, Role: role, Status: StatusActive}
	entry := auditEntry{action: "member.create", targetType: "user", targetID: id, requestID: requestID}
	err = s.writeMemberAction(ctx, actor, entry, func(q *queries.Queries, now time.Time) error {
		stamp := formatDBTime(now)
		count, err := q.CreateMember(ctx, queries.CreateMemberParams{
			ID: id, Username: name, DisplayName: display, Role: role,
			PasswordHash: hash, CreatedAt: stamp, UpdatedAt: stamp,
		})
		if err == nil && count == 0 {
			return &Error{HTTPStatus: http.StatusConflict, Code: codeUsernameConflict, Detail: "用户名已存在"}
		}
		return err
	})
	return user, err
}

func (s *Service) setMemberStatus(ctx context.Context, actor *AuthenticatedSession, id, status, requestID string) error {
	action := "member.enable"
	switch status {
	case StatusDisabled:
		action = "member.disable"
	case StatusActive:
	default:
		return invalidFields(FieldViolation{Field: "status", Code: "invalid_status", Detail: "请选择启用或停用"})
	}
	entry := auditEntry{action: action, targetType: "user", targetID: id, requestID: requestID}
	return s.writeMemberAction(ctx, actor, entry, func(q *queries.Queries, now time.Time) error {
		target, err := q.GetUserByID(ctx, id)
		if errors.Is(err, sql.ErrNoRows) {
			return memberResourceNotFound()
		}
		if err != nil || target.Status == status {
			return err
		}
		// 单写事务内判断并落库，并发停用只能在仍有其他启用管理员时成功。
		if target.Role == RoleAdmin && status == StatusDisabled {
			counts, err := q.CountActiveUsersAndAdmins(ctx)
			if err != nil {
				return err
			}
			if counts.ActiveAdmins <= 1 {
				return &Error{HTTPStatus: http.StatusConflict, Code: codeLastActiveAdmin, Detail: "至少保留一位启用的管理员"}
			}
		}
		if err := q.SetMemberStatus(ctx, queries.SetMemberStatusParams{
			UserID: id, NewStatus: status, Now: formatDBTime(now),
		}); err != nil || status == StatusActive {
			return err
		}
		return revokeMemberSessions(ctx, q, id, "", "member_disabled", now)
	})
}

func (s *Service) resetMemberPassword(ctx context.Context, actor *AuthenticatedSession, id, password, requestID string) error {
	if err := passwordFieldError("password", password); err != nil {
		return err
	}
	hash, err := s.hasher.Hash(ctx, password)
	if err != nil {
		return mapStoreError(err)
	}
	entry := auditEntry{action: "member.reset_password", targetType: "user", targetID: id, requestID: requestID}
	return s.writeMemberAction(ctx, actor, entry, func(q *queries.Queries, now time.Time) error {
		exists, err := q.MemberExists(ctx, id)
		if err != nil {
			return err
		}
		if !exists {
			return memberResourceNotFound()
		}
		if err := q.UpdateMemberPassword(ctx, queries.UpdateMemberPasswordParams{
			ID: id, PasswordHash: hash, UpdatedAt: formatDBTime(now),
		}); err != nil {
			return err
		}
		return revokeMemberSessions(ctx, q, id, "", "password_reset", now)
	})
}

func revokeMemberSessions(ctx context.Context, q *queries.Queries, id, keepSessionID, reason string, now time.Time) error {
	return q.RevokeMemberSessions(ctx, queries.RevokeMemberSessionsParams{
		UserID: id, KeepSessionID: keepSessionID, RevokedReason: reason, RevokedAt: sql.NullString{String: formatDBTime(now), Valid: true},
	})
}

func (s *Service) revokeDevice(ctx context.Context, actor *AuthenticatedSession, userID, sessionID string, admin bool, requestID string) error {
	action := "auth.revoke_session"
	if admin {
		action = "member.revoke_session"
	} else {
		userID = actor.User.ID
	}
	entry := auditEntry{action: action, targetType: "session", targetID: sessionID, requestID: requestID}
	return s.writeAccountAction(ctx, actor, entry, admin, func(q *queries.Queries, now time.Time) error {
		owned, err := q.MemberOwnsSession(ctx, queries.MemberOwnsSessionParams{UserID: userID, ID: sessionID})
		if err != nil {
			return err
		}
		if !owned {
			return memberResourceNotFound()
		}
		_, err = q.RevokeSessionByID(ctx, queries.RevokeSessionByIDParams{
			ID: sessionID, RevokedReason: action, RevokedAt: sql.NullString{String: formatDBTime(now), Valid: true},
		})
		return err
	})
}

func (s *Service) writeMemberAction(ctx context.Context, actor *AuthenticatedSession, entry auditEntry, change func(*queries.Queries, time.Time) error) error {
	return s.writeAccountAction(ctx, actor, entry, true, change)
}

func (s *Service) writeAccountAction(ctx context.Context, actor *AuthenticatedSession, entry auditEntry, admin bool, change func(*queries.Queries, time.Time) error) error {
	if admin && actor.User.Role != RoleAdmin {
		return &Error{HTTPStatus: http.StatusForbidden, Code: CodeForbidden, Detail: "需要管理员权限"}
	}
	err := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		now := s.now().UTC()
		// 敏感操作排队或派生密码期间，调用方的访问令牌可能已过期、轮换或被撤销。
		valid, err := q.HasCurrentAccess(ctx, queries.HasCurrentAccessParams{
			SessionID: actor.Session.ID, UserID: actor.User.ID, AccessHash: actor.accessTokenHash,
			ExpectedRole: actor.User.Role, Now: formatDBTime(now),
		})
		if err != nil {
			return err
		}
		if !valid {
			return unauthorizedError("当前会话已失效")
		}
		if err := change(q, now); err != nil {
			return err
		}
		return q.InsertAuditLog(ctx, queries.InsertAuditLogParams{
			OccurredAt:  formatDBTime(now),
			ActorUserID: sql.NullString{String: actor.User.ID, Valid: true},
			Action:      entry.action, TargetType: entry.targetType, TargetID: entry.targetID,
			Outcome: "success", Code: "ok", RequestID: entry.requestID,
		})
	})
	var business *Error
	if errors.As(err, &business) && business.HTTPStatus == http.StatusConflict {
		entry.actorID, entry.outcome, entry.code = actor.User.ID, "denied", business.Code
		s.recordAuditBestEffort(ctx, entry)
	}
	return mapStoreError(err)
}

func invalidFields(fields ...FieldViolation) *Error {
	return &Error{HTTPStatus: http.StatusBadRequest, Code: CodeValidationError, Detail: "请求参数不合法", Fields: fields}
}

func passwordFieldError(field, password string) error {
	if detail := validatePasswordStrength(password); detail != "" {
		return invalidFields(FieldViolation{Field: field, Code: "invalid_password", Detail: detail})
	}
	return nil
}

func memberResourceNotFound() *Error {
	return &Error{HTTPStatus: http.StatusNotFound, Code: "not_found", Detail: "指定资源不存在"}
}

type governanceAudit struct {
	ID         int64
	OccurredAt time.Time
	Action     string
	Outcome    string
	Code       string
	RequestID  string
}

func (s *Service) listMembers(ctx context.Context, cursor string, limit int64) ([]User, error) {
	var members []User
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListMembers(ctx, queries.ListMembersParams{AfterID: cursor, PageSize: limit + 1})
		if err != nil {
			return err
		}
		members = make([]User, 0, len(rows))
		for _, row := range rows {
			member := User{ID: row.ID, Username: row.Username, DisplayName: row.DisplayName, Role: row.Role, Status: row.Status}
			if loginAt, err := time.Parse(time.RFC3339Nano, row.LastLoginAt.String); row.LastLoginAt.Valid && err == nil {
				member.LastLoginAt = &loginAt
			}
			members = append(members, member)
		}
		return nil
	})
	return members, mapStoreError(err)
}

func (s *Service) listDevices(ctx context.Context, userID, cursor string, limit int64) ([]Session, error) {
	var sessions []Session
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		exists, err := q.MemberExists(ctx, userID)
		if err != nil {
			return err
		}
		if !exists {
			return memberResourceNotFound()
		}
		rows, err := q.ListMemberSessions(ctx, queries.ListMemberSessionsParams{
			UserID: userID, AfterID: cursor, PageSize: limit + 1, Now: formatDBTime(s.now()),
		})
		if err != nil {
			return err
		}
		sessions = make([]Session, 0, len(rows))
		for _, row := range rows {
			access, accessErr := time.Parse(time.RFC3339Nano, row.AccessExpiresAt)
			refresh, refreshErr := time.Parse(time.RFC3339Nano, row.RefreshExpiresAt)
			absolute, absoluteErr := time.Parse(time.RFC3339Nano, row.AbsoluteExpiresAt)
			if err := errors.Join(accessErr, refreshErr, absoluteErr); err != nil {
				return err
			}
			sessions = append(sessions, Session{
				ID: row.ID, UserID: userID, Transport: row.Transport, DeviceName: row.DeviceName,
				AccessExpiresAt: access, RefreshExpiresAt: refresh, AbsoluteExpiresAt: absolute,
			})
		}
		return nil
	})
	return sessions, mapStoreError(err)
}

func (s *Service) listGovernanceAudit(ctx context.Context, cursor, limit int64) ([]governanceAudit, error) {
	var audit []governanceAudit
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListGovernanceAudit(ctx, queries.ListGovernanceAuditParams{BeforeID: cursor, PageSize: limit + 1})
		if err != nil {
			return err
		}
		audit = make([]governanceAudit, 0, len(rows))
		for _, row := range rows {
			occurredAt, err := time.Parse(time.RFC3339Nano, row.OccurredAt)
			if err != nil {
				return err
			}
			audit = append(audit, governanceAudit{
				ID: row.ID, OccurredAt: occurredAt, Action: row.Action, Outcome: row.Outcome,
				Code: row.Code, RequestID: row.RequestID,
			})
		}
		return nil
	})
	return audit, mapStoreError(err)
}
