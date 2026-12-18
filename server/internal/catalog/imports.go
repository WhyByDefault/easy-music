package catalog

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/importer"
)

type imports struct {
	api
	relay importer.Relay
	dir   string
	slot  chan struct{}
}

var (
	disabled    = problem{409, "relay_disabled", "外部导入未开启"}
	expired     = problem{409, "select_again", "请重新搜索并选择候选"}
	interrupted = problem{502, "transfer_failed", "交接失败，请重试"}
	hidden      = problem{410, "delisted", "曲目已下架"}
)

func (a api) registerImports(mux *http.ServeMux, dir string, port int) {
	i := imports{a, importer.Relay{Port: port, Key: os.Getenv("AUDIORELAY_API_KEY")}, dir, make(chan struct{}, 1)}
	mux.Handle("POST /v1/imports/search", endpoint(i.search))
	mux.Handle("POST /v1/imports/preview", endpoint(i.preview))
	mux.Handle("POST /v1/imports/add", endpoint(i.addItem))
	mux.Handle("GET /v1/imports/playlist", endpoint(i.playlist))
}

func (i imports) search(r *http.Request) (any, error) {
	var body struct {
		Title string
		Page  int
	}
	if !decode(r, &body) || !validTitle(body.Title) || body.Page < 0 || body.Page > 100 {
		return nil, invalid
	}
	if i.relay.Port == 0 {
		return nil, disabled
	}
	items, err := i.relay.Search(r.Context(), body.Title, max(1, body.Page))
	if err != nil {
		return nil, interrupted
	}
	return map[string]any{"items": items}, nil
}

func (i imports) preview(r *http.Request) (any, error) {
	var b struct {
		Titles []string
		Input  string
	}
	if !decode(r, &b) {
		return nil, invalid
	}
	if b.Input != "" {
		if b.Titles != nil || !validTitle(b.Input) {
			return nil, invalid
		}
		if i.relay.Port == 0 {
			return nil, disabled
		}
		titles, err := i.relay.Parse(r.Context(), b.Input)
		if err != nil {
			return nil, interrupted
		}
		b.Titles = titles
	}
	if len(b.Titles) < 1 || len(b.Titles) > 50 {
		return nil, invalid
	}
	for _, t := range b.Titles {
		if !validTitle(t) {
			return nil, invalid
		}
	}
	batch, _ := json.Marshal(b.Titles)
	rows, err := i.db.QueryContext(r.Context(), `SELECT j.value,count(DISTINCT m.id)
 FROM json_each(?) j LEFT JOIN available_titles t ON t.title=j.value
 LEFT JOIN media m ON m.id=t.track AND manual=0 GROUP BY j.key ORDER BY j.key`, string(batch))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []any{}
	for rows.Next() {
		var title string
		var n int
		if err = rows.Scan(&title, &n); err != nil {
			return nil, err
		}
		items = append(items, map[string]any{"title": title, "matched": n == 1})
	}
	return map[string]any{"items": items}, rows.Err()
}

type selection struct {
	Title, Key string
	Page       int
	Append     bool
}

func (i imports) addItem(r *http.Request) (any, error) {
	var b selection
	if !decode(r, &b) || !validTitle(b.Title) || b.Page < 0 || b.Page > 100 || len(b.Key) > 256 || strings.TrimSpace(b.Key) != b.Key {
		return nil, invalid
	}
	ctx := r.Context()
	select {
	case i.slot <- struct{}{}:
		defer func() { <-i.slot }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	member := r.Header.Get("X-P0-Member")
	id, err := i.resolve(ctx, member, b)
	if err != nil {
		return nil, err
	}
	return i.write(ctx, func() (any, error) {
		var manual bool
		var lyrics string
		if err := i.db.QueryRowContext(ctx, `SELECT manual,coalesce(imported.lyrics,(SELECT max(lyrics) FROM locations WHERE track=id),'')
 FROM media LEFT JOIN imported ON id=track WHERE id=? AND (track IS NOT NULL OR EXISTS(SELECT 1 FROM locations WHERE track=id))`, id).Scan(&manual, &lyrics); err != nil {
			return nil, err
		}
		if manual {
			return nil, hidden
		}
		if b.Append {
			if _, err := i.db.ExecContext(ctx, "INSERT OR IGNORE INTO playlist_items(member,track,title) VALUES(?,?,?)", member, id, b.Title); err != nil {
				return nil, err
			}
		}
		return map[string]string{"id": id, "title": b.Title, "member": member, "lyrics": lyrics}, nil
	})
}

// 外部调用前保存任务号，交接失败保留它。仅上游明确过期或失败才换号。
func (i imports) resolve(ctx context.Context, member string, b selection) (string, error) {
	var id string
	if b.Key == "" {
		var n, total int
		err := i.db.QueryRowContext(ctx, `SELECT coalesce(min(track) FILTER (WHERE manual=0),''),count(DISTINCT track) FILTER (WHERE manual=0), count(*)
 FROM available_titles JOIN media ON id=track WHERE title=?`, b.Title).Scan(&id, &n, &total)
		if err != nil {
			return "", err
		}
		if total > 0 && n == 0 {
			return "", hidden
		}
		if n != 1 {
			return "", expired
		}
		var managed bool
		if err = i.db.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM imported WHERE track=?) AND NOT EXISTS(SELECT 1 FROM locations WHERE track=?)", id, id).Scan(&managed); err != nil {
			return "", err
		}
		if managed && !i.present(id) {
			return "", interrupted
		}
		return id, nil
	}
	if i.relay.Port == 0 {
		return "", disabled
	}
	// 并发预览后别的成员可能已补齐同一候选。
	err := i.db.QueryRowContext(ctx, "SELECT track FROM import_tasks WHERE title=? AND candidate=? AND track IS NOT NULL LIMIT 1", b.Title, b.Key).Scan(&id)
	if err == nil {
		if !i.present(id) {
			return "", interrupted
		}
		return id, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return "", err
	}
	var job string
	_, err = i.write(ctx, func() (any, error) {
		return i.db.ExecContext(ctx, "INSERT OR IGNORE INTO import_tasks(member,title,candidate,job) VALUES(?,?,?,?)", member, b.Title, b.Key, rand.Text())
	})
	if err != nil {
		return "", err
	}
	err = i.db.QueryRowContext(ctx, "SELECT job,coalesce(track,'') FROM import_tasks WHERE member=? AND title=? AND candidate=?", member, b.Title, b.Key).Scan(&job, &id)
	if err != nil || id != "" {
		return id, err
	}
	audio, lyrics, err := i.relay.Fetch(ctx, job, b.Title, b.Key, max(1, b.Page))
	if errors.Is(err, importer.ErrExpired) {
		_, err = i.write(ctx, func() (any, error) {
			return i.db.ExecContext(ctx, "UPDATE import_tasks SET job=? WHERE job=?", rand.Text(), job)
		})
		if err != nil {
			return "", err
		}
		return "", expired
	}
	if err != nil {
		return "", interrupted
	}
	id, created, err := i.accept(ctx, audio)
	if err != nil {
		return "", interrupted
	}
	_, err = i.write(ctx, func() (any, error) {
		tx, e := i.db.BeginTx(ctx, nil)
		if e != nil {
			return nil, e
		}
		defer tx.Rollback()
		if _, e = tx.ExecContext(ctx, "INSERT OR IGNORE INTO media(id) VALUES(?)", id); e != nil {
			return nil, e
		}
		if _, e = tx.ExecContext(ctx, "INSERT OR IGNORE INTO imported(track,lyrics) VALUES(?,?)", id, lyrics); e != nil {
			return nil, e
		}
		if _, e = tx.ExecContext(ctx, "UPDATE import_tasks SET track=? WHERE job=?", id, job); e != nil {
			return nil, e
		}
		return nil, tx.Commit()
	})
	if err != nil && created {
		// 仅补偿本次新建且未被提交引用的测试文件。
		var refs int
		check, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		if i.db.QueryRowContext(check, "SELECT count(*) FROM imported WHERE track=?", id).Scan(&refs) == nil && refs == 0 {
			os.Remove(filepath.Join(i.dir, id+".audio"))
		}
	}
	return id, err
}

// 暂存永远位于隔离数据目录，校验后按主音频指纹发布，不覆盖已存在的文件。
func (i imports) accept(ctx context.Context, audio []byte) (string, bool, error) {
	f, err := os.CreateTemp(i.dir, ".stage-*")
	if err != nil {
		return "", false, err
	}
	defer os.Remove(f.Name())
	defer f.Close()
	if _, err = f.Write(audio); err != nil {
		return "", false, err
	}
	if _, err = f.Seek(0, 0); err != nil {
		return "", false, err
	}
	id, err := Fingerprint(ctx, f)
	if err != nil {
		return "", false, err
	}
	target := filepath.Join(i.dir, id+".audio")
	if err = os.Link(f.Name(), target); errors.Is(err, os.ErrExist) {
		info, e := os.Lstat(target)
		if e != nil || !info.Mode().IsRegular() {
			return "", false, invalid
		}
		existing, e := os.Open(target)
		if e != nil {
			return "", false, e
		}
		defer existing.Close()
		other, e := Fingerprint(ctx, existing)
		if e != nil || other != id {
			return "", false, invalid
		}
		return id, false, nil
	}
	return id, err == nil, err
}

func (i imports) playlist(r *http.Request) (any, error) {
	_, limit, offset, err := page(r)
	if err != nil {
		return nil, err
	}
	rows, err := i.db.QueryContext(r.Context(), `SELECT track,title FROM playlist_items JOIN media ON id=track
 WHERE member=? AND manual=0 AND EXISTS(SELECT 1 FROM available_titles t WHERE t.track=media.id) ORDER BY position LIMIT ? OFFSET ?`, r.Header.Get("X-P0-Member"), limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []any{}
	for rows.Next() {
		var id, t string
		if err = rows.Scan(&id, &t); err != nil {
			return nil, err
		}
		items = append(items, map[string]string{"id": id, "title": t})
	}
	return map[string]any{"items": items}, rows.Err()
}

func (i imports) present(id string) bool {
	info, err := os.Lstat(filepath.Join(i.dir, id+".audio"))
	return err == nil && info.Mode().IsRegular() && info.Size() > 0
}
