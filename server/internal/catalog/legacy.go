package catalog

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"sync"
	"syscall"
)

type legacy struct {
	api
	dir                     string
	mu                      sync.Mutex
	cancel                  context.CancelFunc
	token, manifest, source string
}

func (a api) registerLegacy(mux *http.ServeMux, dir string) {
	l := &legacy{api: a, dir: dir}
	mux.Handle("POST /v1/legacy/{action}", endpoint(l.run))
	mux.Handle("GET /v1/legacy/tracks", endpoint(l.list))
	mux.Handle("POST /v1/legacy/tracks/{id}/delist", endpoint(l.delist))
}

func (l *legacy) run(r *http.Request) (any, error) {
	action := r.PathValue("action")
	var b struct{ Token string }
	if action == "confirm" && !decode(r, &b) {
		return nil, invalid
	}
	return l.scan(r.Context(), action, b.Token)
}

func (l *legacy) scan(parent context.Context, action, token string) (any, error) {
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
	ctx, cancel := context.WithCancel(parent)
	l.cancel = cancel
	l.mu.Unlock()
	defer func() { cancel(); l.mu.Lock(); l.cancel = nil; l.mu.Unlock() }()
	var old map[string]location
	var err error
	switch action {
	case "confirm":
		if token == "" || token != l.token {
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
	info := before.Sys().(*syscall.Stat_t)
	source := fmt.Sprintf("%d:%d", info.Dev, info.Ino)
	var bound string
	err = l.db.QueryRowContext(ctx, "SELECT identity FROM legacy_source").Scan(&bound)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return nil, err
	}
	stats, files, err := l.inspect(ctx, l.dir, old)
	after, e := os.Lstat(l.dir)
	if err != nil || e != nil || !os.SameFile(before, after) || ctx.Err() != nil {
		return nil, unavailable
	}
	if action != "preview" && (len(files) == 0 || stats.Errors != 0) {
		return nil, unavailable
	}
	if bound != "" && (bound != source || action == "confirm") {
		return nil, conflict
	}
	batch, err := json.Marshal(files)
	if err != nil {
		return nil, err
	}
	if action == "preview" {
		if bound == "" && stats.Errors == 0 && len(files) > 0 {
			l.token = rand.Text()
			l.manifest = string(batch)
			l.source = source
			stats.Token = l.token
		}
		return stats, nil
	}

	if action == "confirm" && (l.source != source || l.manifest != string(batch)) {
		return nil, conflict
	}
	for _, item := range files {
		if v, exists := old[item.Path]; exists && v.Track != item.Track {
			return nil, conflict
		}
	}
	_, err = l.write(ctx, func() (any, error) {
		return nil, l.apply(ctx, string(batch), source, action != "incremental")
	})
	if err != nil {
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
func (l *legacy) apply(ctx context.Context, batch, source string, full bool) error {
	tx, err := l.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if full {
		if _, err = tx.ExecContext(ctx, "INSERT OR REPLACE INTO legacy_source VALUES (?,strftime('%Y-%m-%dT%H:%M:%SZ','now'))", source); err != nil {
			return err
		}
		if _, err = tx.ExecContext(ctx, "DELETE FROM locations"); err != nil {
			return err
		}
	} else if _, err = tx.ExecContext(ctx, "UPDATE locations SET seen=0 WHERE seen=1 AND path NOT IN (SELECT value->>'Path' FROM json_each(?))", batch); err != nil {
		return err
	}
	if _, err = tx.ExecContext(ctx, `INSERT OR IGNORE INTO media(id) SELECT value->>'Track' FROM json_each(?)`, batch); err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO locations(path,digest,track,lyrics,title)
 SELECT value->>'Path',value->>'Digest',value->>'Track',value->>'Lyrics',value->>'Title' FROM json_each(?) WHERE true
 ON CONFLICT(path) DO UPDATE SET digest=excluded.digest,track=excluded.track,lyrics=excluded.lyrics,seen=1
 WHERE digest<>excluded.digest OR lyrics<>excluded.lyrics OR seen=0`, batch)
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
	// 增量未见的路径不计副本，但只有全量清理关联后才能判定缺失。
	rows, err := l.db.QueryContext(r.Context(), `SELECT id,count(path) FILTER (WHERE seen=1),
 coalesce(max(l.lyrics) FILTER (WHERE seen=1),''),i.lyrics,manual,count(path)>0
 FROM media LEFT JOIN locations l ON l.track=id LEFT JOIN imported i ON i.track=id
 GROUP BY id ORDER BY id LIMIT ? OFFSET ?`, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []any{}
	for rows.Next() {
		var id, lyrics string
		var imported sql.NullString
		var manual, linked bool
		var copies int
		if err = rows.Scan(&id, &copies, &lyrics, &imported, &manual, &linked); err != nil {
			return nil, err
		}
		if imported.Valid && l.present(id) {
			copies++
		}
		if copies > 0 && lyrics == "" {
			lyrics = imported.String
		}
		status := "active"
		if manual {
			status = "manual"
		} else if !linked && copies == 0 {
			status = "missing"
		}
		items = append(items, map[string]any{"id": id, "copies": copies, "lyrics": lyrics, "status": status})
	}
	return map[string]any{"items": items}, rows.Err()
}

func (l *legacy) delist(r *http.Request) (any, error) {
	id := r.PathValue("id")
	if len(id) != 64 {
		return nil, invalid
	}
	if _, err := hex.DecodeString(id); err != nil {
		return nil, invalid
	}
	return l.write(r.Context(), func() (any, error) {
		res, err := l.db.ExecContext(r.Context(), "UPDATE media SET manual=1 WHERE id=?", id)
		if err != nil {
			return nil, err
		}
		if n, _ := res.RowsAffected(); n == 0 {
			return nil, missing
		}
		return map[string]bool{"ok": true}, nil
	})
}
