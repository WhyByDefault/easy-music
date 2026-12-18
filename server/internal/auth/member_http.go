package auth

import (
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/contract"
)

var (
	identityIDPattern = regexp.MustCompile("^[A-Za-z0-9_-]{22}$")
	auditIDPattern    = regexp.MustCompile("^[1-9][0-9]{0,18}$")
)

func (h *HTTPHandlers) registerMembers(mux *http.ServeMux) {
	mux.HandleFunc("GET /v1/admin/members", h.RequireAdmin(false, h.handleListMembers))
	mux.HandleFunc("POST /v1/admin/members", h.RequireAdmin(true, h.handleCreateMember))
	mux.HandleFunc("PATCH /v1/admin/members/{memberId}/status", h.RequireAdmin(true, h.handleMemberStatus))
	mux.HandleFunc("POST /v1/admin/members/{memberId}/password", h.RequireAdmin(true, h.handleResetMemberPassword))
	mux.HandleFunc("GET /v1/admin/members/{memberId}/sessions", h.RequireAdmin(false, h.handleListDevices(true)))
	mux.HandleFunc("DELETE /v1/admin/members/{memberId}/sessions/{sessionId}", h.RequireAdmin(true, h.handleRevokeDevice(true)))
	mux.HandleFunc("GET /v1/admin/audit", h.RequireAdmin(false, h.handleListAudit))
	mux.HandleFunc("GET /v1/auth/sessions", h.RequireAuth(false, h.handleListDevices(false)))
	mux.HandleFunc("DELETE /v1/auth/sessions/{sessionId}", h.RequireAuth(true, h.handleRevokeDevice(false)))
}

func (h *HTTPHandlers) handleCreateMember(w http.ResponseWriter, r *http.Request) {
	var req contract.CreateMemberRequest
	if !h.readAccountBody(w, r, &req) {
		return
	}
	actor, _ := AuthenticatedFromContext(r.Context())
	user, err := h.svc.createMember(r.Context(), actor, req.Username, req.Password, req.DisplayName, req.Role, requestIDOf(w))
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	writeJSON(w, r, http.StatusCreated, toContractUser(user))
}

func (h *HTTPHandlers) handleMemberStatus(w http.ResponseWriter, r *http.Request) {
	id, ok := h.readIdentityID(w, r, "memberId")
	if !ok {
		return
	}
	var req contract.MemberStatusRequest
	if !h.readAccountBody(w, r, &req) {
		return
	}
	actor, _ := AuthenticatedFromContext(r.Context())
	if err := h.svc.setMemberStatus(r.Context(), actor, id, req.Status, requestIDOf(w)); err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	if actor.User.ID == id && req.Status == StatusDisabled && actor.Session.Transport == TransportCookie {
		h.clearSessionCookies(w, r)
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandlers) handleResetMemberPassword(w http.ResponseWriter, r *http.Request) {
	id, ok := h.readIdentityID(w, r, "memberId")
	if !ok {
		return
	}
	var req contract.ResetPasswordRequest
	if !h.readAccountBody(w, r, &req) {
		return
	}
	actor, _ := AuthenticatedFromContext(r.Context())
	if err := h.svc.resetMemberPassword(r.Context(), actor, id, req.Password, requestIDOf(w)); err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	if actor.User.ID == id && actor.Session.Transport == TransportCookie {
		h.clearSessionCookies(w, r)
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandlers) handleListMembers(w http.ResponseWriter, r *http.Request) {
	limit, cursor, err := readPage(r)
	if err != nil || (cursor != "" && !identityIDPattern.MatchString(cursor)) {
		h.writeAuthError(w, r, invalidPage())
		return
	}
	rows, err := h.svc.listMembers(r.Context(), cursor, limit)
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	page := contract.MemberPage{Items: make([]contract.AuthUser, 0, len(rows))}
	if int64(len(rows)) > limit {
		page.NextCursor = &rows[limit-1].ID
		rows = rows[:limit]
	}
	for _, row := range rows {
		member := contract.AuthUser{
			ID: row.ID, Username: row.Username, DisplayName: row.DisplayName, Role: row.Role, Status: row.Status,
		}
		if lastLogin, err := time.Parse(time.RFC3339Nano, row.LastLoginAt.String); row.LastLoginAt.Valid && err == nil {
			value := lastLogin.UTC().Format(time.RFC3339Nano)
			member.LastLoginAt = &value
		}
		page.Items = append(page.Items, member)
	}
	writeJSON(w, r, http.StatusOK, page)
}

func (h *HTTPHandlers) handleListDevices(admin bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		actor, _ := AuthenticatedFromContext(r.Context())
		userID := actor.User.ID
		if admin {
			var ok bool
			userID, ok = h.readIdentityID(w, r, "memberId")
			if !ok {
				return
			}
		}
		limit, cursor, err := readPage(r)
		if err != nil || (cursor != "" && !identityIDPattern.MatchString(cursor)) {
			h.writeAuthError(w, r, invalidPage())
			return
		}
		rows, err := h.svc.listDevices(r.Context(), userID, cursor, limit)
		if err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		page := contract.SessionPage{Items: make([]contract.SessionMeta, 0, len(rows))}
		if int64(len(rows)) > limit {
			page.NextCursor = &rows[limit-1].ID
			rows = rows[:limit]
		}
		for _, row := range rows {
			access, accessErr := time.Parse(time.RFC3339Nano, row.AccessExpiresAt)
			refresh, refreshErr := time.Parse(time.RFC3339Nano, row.RefreshExpiresAt)
			absolute, absoluteErr := time.Parse(time.RFC3339Nano, row.AbsoluteExpiresAt)
			if accessErr != nil || refreshErr != nil || absoluteErr != nil {
				writeProblem(w, r, http.StatusServiceUnavailable, CodeServiceUnavailable, "设备会话状态异常", nil)
				return
			}
			page.Items = append(page.Items, toContractSession(Session{
				ID: row.ID, Transport: row.Transport, DeviceName: row.DeviceName,
				AccessExpiresAt: access, RefreshExpiresAt: refresh, AbsoluteExpiresAt: absolute,
			}))
		}
		writeJSON(w, r, http.StatusOK, page)
	}
}

func (h *HTTPHandlers) handleRevokeDevice(admin bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		actor, _ := AuthenticatedFromContext(r.Context())
		userID := actor.User.ID
		if admin {
			var ok bool
			userID, ok = h.readIdentityID(w, r, "memberId")
			if !ok {
				return
			}
		}
		sessionID, ok := h.readIdentityID(w, r, "sessionId")
		if !ok {
			return
		}
		if err := h.svc.revokeDevice(r.Context(), actor, userID, sessionID, admin, requestIDOf(w)); err != nil {
			h.writeAuthError(w, r, err)
			return
		}
		if sessionID == actor.Session.ID && actor.Session.Transport == TransportCookie {
			h.clearSessionCookies(w, r)
		}
		w.WriteHeader(http.StatusNoContent)
	}
}

func (h *HTTPHandlers) handleListAudit(w http.ResponseWriter, r *http.Request) {
	limit, cursor, err := readPage(r)
	if err != nil || (cursor != "" && !auditIDPattern.MatchString(cursor)) {
		h.writeAuthError(w, r, invalidPage())
		return
	}
	var before int64
	if cursor != "" {
		before, err = strconv.ParseInt(cursor, 10, 64)
		if err != nil {
			h.writeAuthError(w, r, invalidPage())
			return
		}
	}
	rows, err := h.svc.listGovernanceAudit(r.Context(), before, limit)
	if err != nil {
		h.writeAuthError(w, r, err)
		return
	}
	page := contract.AuditPage{Items: make([]contract.AuditSummary, 0, len(rows))}
	if int64(len(rows)) > limit {
		next := strconv.FormatInt(rows[limit-1].ID, 10)
		page.NextCursor = &next
		rows = rows[:limit]
	}
	for _, row := range rows {
		page.Items = append(page.Items, contract.AuditSummary{
			OccurredAt: row.OccurredAt, Action: row.Action, Outcome: row.Outcome, Code: row.Code, RequestID: row.RequestID,
		})
	}
	writeJSON(w, r, http.StatusOK, page)
}

func readPage(r *http.Request) (int64, string, error) {
	values, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil || len(values["limit"]) > 1 || len(values["cursor"]) > 1 {
		return 0, "", invalidPage()
	}
	limit := int64(20)
	if values.Has("limit") {
		limit, err = strconv.ParseInt(values.Get("limit"), 10, 64)
		if err != nil || limit < 1 || limit > 100 {
			return 0, "", invalidPage()
		}
	}
	cursor := values.Get("cursor")
	if values.Has("cursor") && cursor == "" {
		return 0, "", invalidPage()
	}
	return limit, cursor, nil
}

func invalidPage() *Error {
	return &Error{HTTPStatus: http.StatusBadRequest, Code: CodeValidationError, Detail: "分页参数不合法"}
}

func (h *HTTPHandlers) readIdentityID(w http.ResponseWriter, r *http.Request, field string) (string, bool) {
	id := r.PathValue(field)
	if !identityIDPattern.MatchString(id) {
		h.writeAuthError(w, r, invalidFields(FieldViolation{Field: field, Code: "invalid_format", Detail: "标识格式不合法"}))
		return "", false
	}
	return id, true
}

func (h *HTTPHandlers) readAccountBody(w http.ResponseWriter, r *http.Request, dst any) bool {
	err := requireJSONContentType(r)
	if err == nil {
		err = decodeStrictJSON(w, r, dst)
	}
	if err != nil {
		h.writeAuthError(w, r, err)
		return false
	}
	return true
}
