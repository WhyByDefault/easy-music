package catalog

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/catalog/queries"
	"github.com/yongchangsong/easy-music/server/internal/history"
	"github.com/yongchangsong/easy-music/server/internal/importer"
)

type Options struct {
	DataDir, LegacyDir, FFmpeg string
	Relay                      importer.Relay
}

type api struct {
	db      *sql.DB
	dataDir string
	ffmpeg  string
	writer  chan struct{}
	wait    *atomic.Int64
}

type problem struct {
	status       int
	code, detail string
}

func (p problem) Error() string { return p.code }

var (
	invalid     = problem{400, "invalid", "请检查参数"}
	conflict    = problem{409, "conflict", "记录已存在"}
	missing     = problem{404, "missing", "记录不存在"}
	unavailable = problem{503, "storage", "存储暂不可用"}
)

type endpoint func(*http.Request) (any, error)

func (fn endpoint) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	id := rand.Text()
	w.Header().Set("X-Request-Id", id)
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "application/json")
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	var result any
	var err error
	member := r.Header.Get("X-P0-Member")
	peerAllowed := false
	switch r.Pattern {
	case "POST /v1/imports/add", "POST /v1/imports/search", "POST /v1/imports/preview", "GET /v1/imports/playlist",
		"GET /v1/search", "GET /v1/events", "POST /v1/events", "GET /v1/tracks":
		peerAllowed = true
	}
	if member != "demo" && !(member == "peer" && peerAllowed) {
		err = problem{401, "unauthorized", "需要实验成员身份"}
	} else {
		r.Body = http.MaxBytesReader(w, r.Body, 2<<20)
		result, err = fn(r.WithContext(ctx))
	}
	if err != nil {
		var p problem
		if !errors.As(err, &p) {
			p = unavailable
		}
		w.WriteHeader(p.status)
		result = map[string]any{"status": p.status, "code": p.code, "detail": p.detail, "requestId": id}
	}
	json.NewEncoder(w).Encode(result)
}

func Register(mux *http.ServeMux, db *sql.DB, o Options) {
	a := api{db: db, dataDir: o.DataDir, ffmpeg: o.FFmpeg, writer: make(chan struct{}, 1), wait: new(atomic.Int64)}
	a.registerImports(mux, o.Relay)
	if o.LegacyDir != "" {
		a.registerLegacy(mux, o.LegacyDir)
	}
	mux.Handle("GET /v1/search", endpoint(a.search))
	mux.Handle("PUT /v1/search/documents", endpoint(a.index))
	mux.Handle("GET /v1/events", endpoint(a.events))
	mux.Handle("POST /v1/events", endpoint(a.events))
	mux.Handle("GET /v1/tracks", endpoint(a.list))
	mux.Handle("POST /v1/tracks", endpoint(a.add))
	mux.Handle("PUT /v1/tracks/{id}", endpoint(a.change))
	mux.Handle("DELETE /v1/tracks/{id}", endpoint(a.change))
	mux.Handle("GET /v1/storage", endpoint(a.storage))
	mux.Handle("POST /v1/snapshot", endpoint(a.save))
}

func decode(r *http.Request, out any) bool {
	d := json.NewDecoder(r.Body)
	d.DisallowUnknownFields()
	return d.Decode(out) == nil && d.Decode(new(any)) == io.EOF
}
func validTitle(title string) bool {
	return strings.TrimSpace(title) != "" && utf8.RuneCountInString(title) <= 200 && !strings.ContainsRune(title, 0)
}

func (a api) add(r *http.Request) (any, error) {
	var rows []queries.Track
	if !decode(r, &rows) || len(rows) < 1 || len(rows) > 1000 {
		return nil, invalid
	}
	return a.write(r.Context(), func() (any, error) { return a.insertTracks(r.Context(), rows) })
}

func (a api) change(r *http.Request) (any, error) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil || id < 1 {
		return nil, invalid
	}
	var body struct{ Title string }
	if r.Method == "PUT" && (!decode(r, &body) || !validTitle(body.Title)) {
		return nil, invalid
	}
	return a.write(r.Context(), func() (any, error) { return a.changeTrack(r.Context(), id, body.Title, r.Method == "DELETE") })
}

func page(r *http.Request) (url.Values, int64, int64, error) {
	params, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		return nil, 0, 0, invalid
	}
	for _, v := range params {
		if len(v) != 1 {
			return nil, 0, 0, invalid
		}
	}
	limit, offset := int64(20), int64(0)
	if params.Has("limit") {
		limit, err = strconv.ParseInt(params.Get("limit"), 10, 64)
	}
	if err != nil || limit < 1 || limit > 100 {
		return nil, 0, 0, invalid
	}
	if params.Has("offset") {
		offset, err = strconv.ParseInt(params.Get("offset"), 10, 64)
	}
	if err != nil || offset < 0 {
		return nil, 0, 0, invalid
	}
	return params, limit, offset, nil
}

func (a api) list(r *http.Request) (any, error) {
	p, limit, offset, err := page(r)
	if err != nil {
		return nil, err
	}
	term := p.Get("term")
	ctx := r.Context()
	if term == "" {
		tracks, err := queries.New(a.db).ListTracks(ctx, queries.ListTracksParams{Limit: limit, Offset: offset})
		return map[string]any{"items": tracks}, err
	}
	if !validTitle(term) {
		return nil, invalid
	}
	rows, err := a.db.QueryContext(ctx, "SELECT rowid,title FROM track_terms WHERE track_terms MATCH ? ORDER BY rowid LIMIT ? OFFSET ?", quote(term), limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	tracks := []queries.Track{}
	for rows.Next() {
		var t queries.Track
		if err = rows.Scan(&t.ID, &t.Title); err != nil {
			return nil, err
		}
		tracks = append(tracks, t)
	}
	return map[string]any{"items": tracks}, rows.Err()
}

func quote(s string) string { return `"` + strings.ReplaceAll(s, `"`, `""`) + `"` }

func (a api) storage(r *http.Request) (any, error) {
	info := map[string]any{"writerWaitNs": a.wait.Load()}
	for name, stmt := range map[string]string{"engine": "SELECT sqlite_version()", "journal": "PRAGMA journal_mode", "busyMs": "PRAGMA busy_timeout", "synchronous": "PRAGMA synchronous", "integrity": "PRAGMA integrity_check"} {
		var v any
		if err := a.db.QueryRowContext(r.Context(), stmt).Scan(&v); err != nil {
			return nil, err
		}
		info[name] = v
	}
	return info, nil
}

func (a api) save(r *http.Request) (any, error) {
	if r.ContentLength != 0 || r.URL.RawQuery != "" {
		return nil, invalid
	}
	return a.publishSnapshot(r.Context())
}

func (a api) events(r *http.Request) (any, error) {
	member := r.Header.Get("X-P0-Member")
	if r.Method == "POST" {
		var batch []history.Event
		if !decode(r, &batch) {
			return nil, invalid
		}
		return a.write(r.Context(), func() (any, error) {
			err := history.Record(r.Context(), a.db, member, batch)
			switch err {
			case history.ErrInvalid:
				return nil, invalid
			case history.ErrConflict:
				return nil, problem{409, "event_conflict", "事件载荷冲突"}
			}
			return map[string]int{"accepted": len(batch)}, err
		})
	}
	_, limit, offset, err := page(r)
	if err != nil {
		return nil, err
	}
	items, err := history.List(r.Context(), a.db, member, limit, offset)
	return map[string]any{"items": items}, err
}
