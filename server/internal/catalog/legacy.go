package catalog

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"net/http"
	"os"
	"sync"
)

type legacy struct {
	db              *sql.DB
	dir             string
	mu              sync.Mutex
	cancel          context.CancelFunc
	token, manifest string
}

func RegisterLegacy(mux *http.ServeMux, db *sql.DB, dir string) {
	l := &legacy{db: db, dir: dir}
	mux.Handle("POST /v1/legacy/{action}", endpoint(l.run))
	mux.Handle("GET /v1/legacy/tracks", endpoint(l.list))
	mux.Handle("POST /v1/legacy/tracks/{id}/delist", endpoint(l.delist))
}

func (l *legacy) run(r *http.Request) (any, error) {
	action := r.PathValue("action")
	l.mu.Lock()
	if action == "cancel" {
		defer l.mu.Unlock()
		if l.cancel == nil {
			return nil, conflict
		}
		l.cancel()
		return map[string]bool{"ok": true}, nil
	}
	if l.cancel != nil {
		l.mu.Unlock()
		return nil, conflict
	}
	ctx, cancel := context.WithCancel(r.Context())
	l.cancel = cancel
	l.mu.Unlock()
	defer func() { cancel(); l.mu.Lock(); l.cancel = nil; l.mu.Unlock() }()
	var old map[string]location
	var err error
	switch action {
	case "confirm":
		var b struct{ Token string }
		if !decode(r, &b) || b.Token == "" || b.Token != l.token {
			return nil, conflict
		}
	case "preview":
		l.token = ""
	case "full", "incremental":
		old, err = l.previous(ctx)
		if err != nil {
			return nil, err
		}
		if len(old) == 0 {
			return nil, conflict
		}
		if action == "full" {
			old = nil
		}
	default:
		return nil, invalid
	}
	before, err := os.Lstat(l.dir)
	if err != nil || !before.IsDir() {
		return nil, unavailable
	}
	stats, files, err := inspect(ctx, l.dir, old)
	after, e := os.Lstat(l.dir)
	if err != nil || e != nil || !os.SameFile(before, after) || ctx.Err() != nil {
		return nil, unavailable
	}
	batch, err := json.Marshal(files)
	if err != nil {
		return nil, err
	}
	if action == "preview" {
		if stats.Errors == 0 && len(files) > 0 {
			l.token = rand.Text()
			l.manifest = string(batch)
			stats.Token = l.token
		}
		return stats, nil
	}
	if len(files) == 0 || stats.Errors != 0 {
		return nil, unavailable
	}
	if action == "confirm" && l.manifest != string(batch) {
		return nil, conflict
	}
	if err = l.apply(ctx, string(batch), action == "full"); err != nil {
		return nil, err
	}
	l.token, l.manifest = "", ""
	return stats, nil
}

func (l *legacy) previous(ctx context.Context) (map[string]location, error) {
	rows, err := l.db.QueryContext(ctx, "SELECT path,digest,track FROM locations")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]location{}
	for rows.Next() {
		var v location
		if err = rows.Scan(&v.Path, &v.Digest, &v.Track); err != nil {
			return nil, err
		}
		out[v.Path] = v
	}
	return out, rows.Err()
}

// 在完整校验后一次性关联路径。保留消失的指纹及其手工状态。
func (l *legacy) apply(ctx context.Context, batch string, full bool) error {
	tx, err := l.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if full {
		if _, err = tx.ExecContext(ctx, "DELETE FROM locations"); err != nil {
			return err
		}
	}
	if _, err = tx.ExecContext(ctx, `INSERT OR IGNORE INTO media(id) SELECT value->>'Track' FROM json_each(?)`, batch); err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT OR REPLACE INTO locations(path,digest,track,lyrics)
 SELECT value->>'Path',value->>'Digest',value->>'Track',value->>'Lyrics' FROM json_each(?)`, batch)
	if err != nil {
		return err
	}
	return tx.Commit()
}

func (l *legacy) list(r *http.Request) (any, error) {
	_, limit, offset, err := page(r)
	if err != nil {
		return nil, err
	}
	rows, err := l.db.QueryContext(r.Context(), `SELECT id,count(path),coalesce(max(lyrics),''),
 CASE WHEN manual THEN 'manual' WHEN count(path)=0 THEN 'missing' ELSE 'active' END
 FROM media LEFT JOIN locations ON id=track GROUP BY id ORDER BY id LIMIT ? OFFSET ?`, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []any{}
	for rows.Next() {
		var id, lyrics, status string
		var copies int
		if err = rows.Scan(&id, &copies, &lyrics, &status); err != nil {
			return nil, err
		}
		items = append(items, map[string]any{"id": id, "copies": copies, "lyrics": lyrics, "status": status})
	}
	return map[string]any{"items": items}, rows.Err()
}

func (l *legacy) delist(r *http.Request) (any, error) {
	res, err := l.db.ExecContext(r.Context(), "UPDATE media SET manual=1 WHERE id=?", r.PathValue("id"))
	if err != nil {
		return nil, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return nil, missing
	}
	return map[string]bool{"ok": true}, nil
}
