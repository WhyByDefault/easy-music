package favorites

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	defaultLimit     = 20
	maxLimit         = 100
	operationTimeout = 5 * time.Second
)

var trackPattern = regexp.MustCompile(`^[0-9a-f]{64}$`)

func (s *Service) Register(mux *http.ServeMux, requireAuth func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("GET /v1/library/favorites", requireAuth(false, s.handleList))
	mux.HandleFunc("PUT /v1/library/favorites/{trackId}", requireAuth(true, s.handleWrite))
	mux.HandleFunc("DELETE /v1/library/favorites/{trackId}", requireAuth(true, s.handleWrite))
}

func (s *Service) handleList(w http.ResponseWriter, r *http.Request) {
	actor, ok := auth.AuthenticatedFromContext(r.Context())
	if !ok {
		problem(w, r, http.StatusUnauthorized, auth.CodeUnauthorized, "需要登录认证")
		return
	}
	limit, cursor, ok := listParams(r.URL.RawQuery)
	if !ok {
		problem(w, r, http.StatusBadRequest, "invalid_query", "只接受单值 limit 和 cursor 分页参数")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), operationTimeout)
	defer cancel()
	page, err := s.list(ctx, actor.User.ID, cursor, limit)
	if err != nil {
		problem(w, r, http.StatusServiceUnavailable, "favorite_storage", "收藏读取暂不可用，请稍后重试")
		return
	}
	writeResponse(w, r, http.StatusOK, page)
}

func (s *Service) handleWrite(w http.ResponseWriter, r *http.Request) {
	actor, ok := auth.AuthenticatedFromContext(r.Context())
	if !ok {
		problem(w, r, http.StatusUnauthorized, auth.CodeUnauthorized, "需要登录认证")
		return
	}
	trackID := r.PathValue("trackId")
	if !trackPattern.MatchString(trackID) || r.URL.RawQuery != "" || r.ContentLength != 0 {
		problem(w, r, http.StatusBadRequest, "invalid_request", "曲目标识无效，或请求包含查询参数或正文")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), operationTimeout)
	defer cancel()
	var err error
	if r.Method == http.MethodPut {
		err = s.add(ctx, actor.User.ID, trackID)
	} else {
		err = s.remove(ctx, actor.User.ID, trackID)
	}
	switch {
	case err == nil:
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, errUnknownTrack):
		problem(w, r, http.StatusNotFound, "unknown_track", "找不到该曲目")
	case errors.Is(err, errTrackUnavailable):
		problem(w, r, http.StatusConflict, "track_unavailable", "该曲目已下架或缺失，无法新增收藏")
	default:
		problem(w, r, http.StatusServiceUnavailable, "favorite_storage", "收藏写入暂不可用，请稍后重试")
	}
}

func listParams(raw string) (limit int, cursor string, ok bool) {
	if len(raw) > 1024 {
		return 0, "", false
	}
	params, err := url.ParseQuery(raw)
	if err != nil {
		return 0, "", false
	}
	for name, values := range params {
		if name != "limit" && name != "cursor" || len(values) != 1 || values[0] == "" {
			return 0, "", false
		}
	}
	limit = defaultLimit
	if value := params.Get("limit"); value != "" {
		var err error
		limit, err = strconv.Atoi(value)
		if err != nil || limit < 1 || limit > maxLimit || strconv.Itoa(limit) != value {
			return 0, "", false
		}
	}
	if value := params.Get("cursor"); value != "" {
		if len(value) != base64.RawURLEncoding.EncodedLen(64) {
			return 0, "", false
		}
		decoded, err := base64.RawURLEncoding.Strict().DecodeString(value)
		if err != nil || !trackPattern.Match(decoded) {
			return 0, "", false
		}
		cursor = string(decoded)
	}
	return limit, cursor, true
}

func problem(w http.ResponseWriter, r *http.Request, status int, code, detail string) {
	platform.SetDiagnosticErrorCode(w, code)
	writeResponse(w, r, status, contract.Problem{
		Status: status, Code: code, Detail: detail, RequestID: w.Header().Get("X-Request-Id"),
	})
}

func writeResponse(w http.ResponseWriter, r *http.Request, status int, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if r.Method != http.MethodHead {
		_ = json.NewEncoder(w).Encode(body)
	}
}
