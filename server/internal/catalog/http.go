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
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/catalog/queries"
)

type api struct {
	db       *sql.DB
	snapshot string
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
	if r.Header.Get("X-P0-Member") != "demo" {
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

func Register(mux *http.ServeMux, db *sql.DB, dir string) {
	a := api{db, filepath.Join(dir, "snapshot.db")}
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
	for _, row := range rows {
		if row.ID < 1 || !validTitle(row.Title) {
			return nil, invalid
		}
	}
	batch, err := json.Marshal(rows)
	if err != nil {
		return nil, err
	}
	ctx := r.Context()
	tx, err := a.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	n, err := queries.New(tx).AddTracks(ctx, string(batch))
	if err != nil {
		return nil, err
	}
	if n != int64(len(rows)) {
		return nil, conflict
	}
	return map[string]int{"written": len(rows)}, tx.Commit()
}

func (a api) change(r *http.Request) (any, error) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil || id < 1 {
		return nil, invalid
	}
	q := queries.New(a.db)
	var n int64
	var out any
	if r.Method == "DELETE" {
		n, err = q.RemoveTrack(r.Context(), id)
		out = map[string]bool{"deleted": true}
	} else {
		var body struct{ Title string }
		if !decode(r, &body) || !validTitle(body.Title) {
			return nil, invalid
		}
		n, err = q.RenameTrack(r.Context(), queries.RenameTrackParams{Title: body.Title, ID: id})
		out = queries.Track{ID: id, Title: body.Title}
	}
	if err != nil {
		return nil, err
	}
	if n == 0 {
		return nil, missing
	}
	return out, nil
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
	info := map[string]any{}
	for name, stmt := range map[string]string{"engine": "SELECT sqlite_version()", "journal": "PRAGMA journal_mode", "busyMs": "PRAGMA busy_timeout", "synchronous": "PRAGMA synchronous", "integrity": "PRAGMA integrity_check"} {
		var v any
		if err := a.db.QueryRowContext(r.Context(), stmt).Scan(&v); err != nil {
			return nil, err
		}
		info[name] = v
	}
	return info, nil
}

// 快照写入独立临时文件，成功后用硬链接发布，绝不替换已有备份。
func (a api) save(r *http.Request) (any, error) {
	f, err := os.CreateTemp(filepath.Dir(a.snapshot), ".snapshot-*")
	if err != nil {
		return nil, err
	}
	defer os.Remove(f.Name())
	if err = f.Close(); err != nil {
		return nil, err
	}
	if _, err = a.db.ExecContext(r.Context(), "VACUUM INTO ?", f.Name()); err != nil {
		return nil, err
	}
	if err = os.Link(f.Name(), a.snapshot); errors.Is(err, os.ErrExist) {
		return nil, conflict
	}
	return map[string]bool{"saved": true}, err
}
