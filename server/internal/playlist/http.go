package playlist

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"image"
	_ "image/jpeg"
	_ "image/png"
	"io"
	"mime"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playlist/queries"
)

const (
	basePath          = "/v1/library/playlists"
	singlePath        = basePath + "/{playlistId}"
	maxCoverBytes     = 4 << 20
	maxCoverDimension = 2048
	maxJSONBytes      = 80 << 10
)

var playlistIDPattern = regexp.MustCompile(`^[A-Z2-7]{26,64}$`)

type action func(http.ResponseWriter, *http.Request, string) (any, error)

// Register 挂载歌单端点。二进制写入口独立使用保留同源和 CSRF 的校验器。
func (s *Service) Register(
	mux *http.ServeMux,
	requireAuth func(bool, http.HandlerFunc) http.HandlerFunc,
	requireBinaryWrite func(http.HandlerFunc) http.HandlerFunc,
) {
	mux.HandleFunc("GET "+basePath, requireAuth(false, serve(s.handleList(false), http.StatusOK)))
	mux.HandleFunc("POST "+basePath, requireAuth(true, serve(s.handleCreate, http.StatusCreated)))
	mux.HandleFunc("GET /v1/library/public-playlists", requireAuth(false, serve(s.handleList(true), http.StatusOK)))
	mux.HandleFunc("GET "+singlePath, requireAuth(false, serve(s.handleRead, http.StatusOK)))
	mux.HandleFunc("PUT "+singlePath, requireAuth(true, serve(s.handleUpdate, http.StatusOK)))
	mux.HandleFunc("DELETE "+singlePath, requireAuth(true, serve(s.handleDelete, http.StatusNoContent)))
	mux.HandleFunc("GET "+singlePath+"/cover", requireAuth(false, serve(s.handleCoverRead, http.StatusOK)))
	mux.HandleFunc("PUT "+singlePath+"/cover", requireBinaryWrite(serve(s.handleCoverWrite, http.StatusOK)))
	mux.HandleFunc("DELETE "+singlePath+"/cover", requireAuth(true, serve(s.handleCoverDelete, http.StatusOK)))
	mux.HandleFunc("PUT "+singlePath+"/subscription", requireAuth(true, serve(s.handleSubscribe, http.StatusNoContent)))
	mux.HandleFunc("DELETE "+singlePath+"/subscription", requireAuth(true, serve(s.handleUnsubscribe, http.StatusNoContent)))
	mux.HandleFunc("POST "+singlePath+"/copy", requireAuth(true, serve(s.handleCopy, http.StatusCreated)))
}

func serve(handler action, status int) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		user, ok := auth.AuthenticatedFromContext(r.Context())
		if !ok {
			problem(w, r, http.StatusUnauthorized, auth.CodeUnauthorized, "需要登录认证")
			return
		}
		if id := r.PathValue("playlistId"); id != "" && !playlistIDPattern.MatchString(id) {
			problem(w, r, http.StatusBadRequest, "validation_error", errInvalid.Error())
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
		defer cancel()
		payload, err := handler(w, r.WithContext(ctx), user.User.ID)
		if err != nil {
			if errors.Is(err, errInvalid) {
				problem(w, r, http.StatusBadRequest, "validation_error", err.Error())
			} else if errors.Is(err, errTracks) {
				problem(w, r, http.StatusConflict, "playlist_track_unavailable", err.Error())
			} else if errors.Is(err, errMissing) {
				problem(w, r, http.StatusNotFound, "playlist_not_found", err.Error())
			} else if errors.Is(err, errVersion) {
				problem(w, r, http.StatusConflict, "playlist_version_conflict", err.Error())
			} else if errors.Is(err, errOwnSubscription) {
				problem(w, r, http.StatusConflict, "playlist_owned", err.Error())
			} else {
				problem(w, r, http.StatusServiceUnavailable, "playlist_storage", "歌单暂不可用，请稍后重试")
			}
			return
		}
		switch body := payload.(type) {
		case queries.ReadPlaylistCoverRow:
			w.Header().Set("Content-Type", body.CoverType)
			w.Header().Set("Content-Length", strconv.Itoa(len(body.CoverContent)))
			w.WriteHeader(status)
			if r.Method != http.MethodHead {
				_, _ = w.Write(body.CoverContent)
			}
		default:
			writeJSON(w, r, status, payload)
		}
	}
}

func (s *Service) handleList(public bool) action {
	return func(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
		query, err := strictQuery(r, "limit", "cursor")
		if err != nil {
			return nil, err
		}
		limit := 20
		if value := query.Get("limit"); value != "" {
			limit, err = strconv.Atoi(value)
			if err != nil || limit < 1 || limit > 100 || strconv.Itoa(limit) != value {
				return nil, errInvalid
			}
		}
		cursor := query.Get("cursor")
		if cursor != "" && !playlistIDPattern.MatchString(cursor) {
			return nil, errInvalid
		}
		return s.list(r.Context(), userID, cursor, limit, public)
	}
}

func (s *Service) handleRead(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	if r.URL.RawQuery != "" {
		return nil, errInvalid
	}
	return s.read(r.Context(), userID, r.PathValue("playlistId"))
}

func (s *Service) handleCreate(w http.ResponseWriter, r *http.Request, userID string) (any, error) {
	var body struct {
		Title       *string `json:"title"`
		Description *string `json:"description"`
	}
	if r.URL.RawQuery != "" || !readJSON(w, r, &body) || body.Title == nil || body.Description == nil {
		return nil, errInvalid
	}
	return s.create(r.Context(), userID, contract.PlaylistCreate{Title: *body.Title, Description: *body.Description})
}

func (s *Service) handleUpdate(w http.ResponseWriter, r *http.Request, userID string) (any, error) {
	var body struct {
		Version     *int64    `json:"version"`
		Title       *string   `json:"title"`
		Description *string   `json:"description"`
		Public      *bool     `json:"public"`
		TrackIDs    *[]string `json:"trackIds"`
	}
	if r.URL.RawQuery != "" || !readJSON(w, r, &body) || body.Version == nil ||
		body.Title == nil || body.Description == nil || body.Public == nil || body.TrackIDs == nil {
		return nil, errInvalid
	}
	return s.update(r.Context(), userID, r.PathValue("playlistId"), contract.PlaylistUpdate{
		Version: *body.Version, Title: *body.Title, Description: *body.Description, Public: *body.Public, TrackIds: *body.TrackIDs,
	})
}

func (s *Service) handleDelete(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	version, err := requestVersion(r)
	if err != nil {
		return nil, err
	}
	return nil, s.delete(r.Context(), userID, r.PathValue("playlistId"), version)
}

func (s *Service) handleCoverRead(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	if r.URL.RawQuery != "" {
		return nil, errInvalid
	}
	return s.cover(r.Context(), userID, r.PathValue("playlistId"))
}

func (s *Service) handleCoverWrite(w http.ResponseWriter, r *http.Request, userID string) (any, error) {
	version, err := requestVersion(r)
	if err != nil {
		return nil, err
	}
	mediaType, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || (mediaType != "image/png" && mediaType != "image/jpeg") {
		return nil, errInvalid
	}
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxCoverBytes))
	if err != nil || http.DetectContentType(data) != mediaType {
		return nil, errInvalid
	}
	cfg, _, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || cfg.Width < 1 || cfg.Height < 1 || cfg.Width > maxCoverDimension || cfg.Height > maxCoverDimension {
		return nil, errInvalid
	}
	if _, _, err := image.Decode(bytes.NewReader(data)); err != nil {
		return nil, errInvalid
	}
	return s.setCover(r.Context(), userID, r.PathValue("playlistId"), version, mediaType, data)
}

func (s *Service) handleCoverDelete(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	version, err := requestVersion(r)
	if err != nil {
		return nil, err
	}
	return s.setCover(r.Context(), userID, r.PathValue("playlistId"), version, "", nil)
}

func (s *Service) handleSubscribe(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	if r.URL.RawQuery != "" {
		return nil, errInvalid
	}
	return nil, s.subscribe(r.Context(), userID, r.PathValue("playlistId"))
}

func (s *Service) handleUnsubscribe(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	if r.URL.RawQuery != "" {
		return nil, errInvalid
	}
	return nil, s.unsubscribe(r.Context(), userID, r.PathValue("playlistId"))
}

func (s *Service) handleCopy(_ http.ResponseWriter, r *http.Request, userID string) (any, error) {
	if r.URL.RawQuery != "" {
		return nil, errInvalid
	}
	return s.copy(r.Context(), userID, r.PathValue("playlistId"))
}

func requestVersion(r *http.Request) (int64, error) {
	query, err := strictQuery(r, "version")
	if err != nil {
		return 0, err
	}
	raw := query.Get("version")
	version, err := strconv.ParseInt(raw, 10, 64)
	if err != nil || version <= 0 || strconv.FormatInt(version, 10) != raw {
		return 0, errInvalid
	}
	return version, nil
}

func strictQuery(r *http.Request, allow ...string) (url.Values, error) {
	if len(r.URL.RawQuery) > 1024 {
		return nil, errInvalid
	}
	query, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		return nil, errInvalid
	}
	for name, values := range query {
		if len(values) != 1 || values[0] == "" {
			return nil, errInvalid
		}
		allowed := false
		for _, accepted := range allow {
			allowed = allowed || name == accepted
		}
		if !allowed {
			return nil, errInvalid
		}
	}
	return query, nil
}

func readJSON(w http.ResponseWriter, r *http.Request, target any) bool {
	if mediaType, _, err := mime.ParseMediaType(r.Header.Get("Content-Type")); err != nil || mediaType != "application/json" {
		return false
	}
	d := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxJSONBytes))
	d.DisallowUnknownFields()
	if err := d.Decode(target); err != nil {
		return false
	}
	var trailing any
	return d.Decode(&trailing) == io.EOF
}

func problem(w http.ResponseWriter, r *http.Request, status int, code, message string) {
	platform.SetDiagnosticErrorCode(w, code)
	writeJSON(w, r, status, contract.Problem{
		Status: status, Code: code, Detail: message, RequestID: w.Header().Get("X-Request-Id"),
	})
}

func writeJSON(w http.ResponseWriter, r *http.Request, status int, payload any) {
	if payload != nil {
		w.Header().Set("Content-Type", "application/json")
	}
	w.WriteHeader(status)
	if payload != nil && r.Method != http.MethodHead {
		_ = json.NewEncoder(w).Encode(payload)
	}
}
