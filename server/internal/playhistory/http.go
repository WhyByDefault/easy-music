package playhistory

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	maxRequestBodyBytes = 64 << 10
	writeTimeout        = 10 * time.Second
	readTimeout         = 5 * time.Second
)

// Register 将正式播放事件写入与本人回读端点挂载到正式 ServeMux。
func (s *Service) Register(mux *http.ServeMux, requireAuth func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("POST /v1/history/events", requireAuth(true, s.handleSubmitEvents))
	mux.HandleFunc("GET /v1/history/events", requireAuth(false, s.handleListEvents))
}

func (s *Service) handleSubmitEvents(w http.ResponseWriter, r *http.Request) {
	actor, ok := auth.AuthenticatedFromContext(r.Context())
	if !ok {
		writeProblem(w, r, http.StatusUnauthorized, auth.CodeUnauthorized, "需要登录认证", nil)
		return
	}
	if r.URL.RawQuery != "" {
		writeProblem(w, r, http.StatusBadRequest, CodeValidationError, "写入播放事件不接受查询参数", nil)
		return
	}
	if err := requireJSONContentType(r); err != nil {
		writeServiceError(w, r, err)
		return
	}

	var req contract.PlayEventBatchRequest
	if err := decodeStrictJSON(w, r, &req); err != nil {
		writeServiceError(w, r, err)
		return
	}

	inputs := make([]EventInput, len(req.Events))
	for i, item := range req.Events {
		inputs[i] = EventInput{
			EventID:  item.EventID,
			TrackID:  item.TrackID,
			PlayedAt: item.PlayedAt,
		}
	}

	ctx, cancel := context.WithTimeout(r.Context(), writeTimeout)
	defer cancel()

	// 成员身份一律取自当前已认证会话，绝不从客户端请求体或查询参数读取。
	res, err := s.RecordBatch(ctx, actor.User.ID, inputs)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}

	writeJSON(w, r, http.StatusOK, contract.PlayEventBatchResult{
		Accepted:     res.Accepted,
		Deduplicated: res.Deduplicated,
	})
}

func (s *Service) handleListEvents(w http.ResponseWriter, r *http.Request) {
	actor, ok := auth.AuthenticatedFromContext(r.Context())
	if !ok {
		writeProblem(w, r, http.StatusUnauthorized, auth.CodeUnauthorized, "需要登录认证", nil)
		return
	}
	limit, cursor, err := parseListQuery(r)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}

	ctx, cancel := context.WithTimeout(r.Context(), readTimeout)
	defer cancel()

	page, err := s.ListEvents(ctx, actor.User.ID, limit, cursor)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}

	out := contract.PlayEventPage{
		Items: make([]contract.PlayEventRecord, len(page.Items)),
		Total: page.Total,
	}
	if page.NextCursor != "" {
		nc := page.NextCursor
		out.NextCursor = &nc
	}
	for i, item := range page.Items {
		out.Items[i] = contract.PlayEventRecord{
			EventID:    item.EventID,
			TrackID:    item.TrackID,
			PlayedAt:   item.PlayedAt.UTC().Format(time.RFC3339Nano),
			ReceivedAt: item.ReceivedAt.UTC().Format(time.RFC3339Nano),
		}
	}
	writeJSON(w, r, http.StatusOK, out)
}

func parseListQuery(r *http.Request) (int, string, error) {
	if len(r.URL.RawQuery) > 1024 {
		return 0, "", &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "查询参数过长",
		}
	}
	values, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		return 0, "", &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "查询参数格式不合法",
		}
	}
	for key, vals := range values {
		if (key != "limit" && key != "cursor") || len(vals) != 1 || vals[0] == "" {
			return 0, "", &Error{
				HTTPStatus: http.StatusBadRequest,
				Code:       CodeValidationError,
				Detail:     "包含不支持、重复或为空的查询参数",
				Fields: []FieldViolation{{
					Field:  key,
					Code:   "invalid_query",
					Detail: "仅支持单值非空 limit 与 cursor 参数",
				}},
			}
		}
	}

	limit := defaultPageSize
	if rawLimit := values.Get("limit"); rawLimit != "" {
		n, err := strconv.Atoi(rawLimit)
		if err != nil || n < 1 || n > maxPageSize || strconv.Itoa(n) != rawLimit {
			return 0, "", &Error{
				HTTPStatus: http.StatusBadRequest,
				Code:       CodeValidationError,
				Detail:     "分页参数不合法",
				Fields: []FieldViolation{{
					Field:  "limit",
					Code:   "out_of_range",
					Detail: "limit 须为 1 到 100 之间的整数",
				}},
			}
		}
		limit = n
	}
	return limit, values.Get("cursor"), nil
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
	limited := http.MaxBytesReader(w, r.Body, maxRequestBodyBytes)
	dec := json.NewDecoder(limited)
	dec.DisallowUnknownFields()
	if err := dec.Decode(dst); err != nil {
		return &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "请求正文不是合法的 JSON 结构或包含未知字段",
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

func writeServiceError(w http.ResponseWriter, r *http.Request, err error) {
	var he *Error
	if errors.As(err, &he) && he != nil {
		var fields []contract.FieldError
		if len(he.Fields) > 0 {
			fields = make([]contract.FieldError, len(he.Fields))
			for i, f := range he.Fields {
				fields[i] = contract.FieldError{
					Field:  f.Field,
					Code:   f.Code,
					Detail: f.Detail,
				}
			}
		}
		writeProblem(w, r, he.HTTPStatus, he.Code, he.Detail, fields)
		return
	}
	writeProblem(w, r, http.StatusServiceUnavailable, CodeHistoryStorage, "播放事件存储暂不可用，请稍后重试", nil)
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
		RequestID: w.Header().Get("X-Request-Id"),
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
