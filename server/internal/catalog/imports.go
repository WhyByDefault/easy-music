package catalog

import (
	"context"
	"crypto/rand"
	"database/sql"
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
	slot  chan struct{}
}

var (
	disabled    = problem{409, "relay_disabled", "外部导入未开启"}
	expired     = problem{409, "select_again", "请重新搜索并选择候选"}
	interrupted = problem{502, "transfer_failed", "交接失败，请重试"}
	hidden      = problem{410, "delisted", "曲目已下架"}
)

func (a api) registerImports(mux *http.ServeMux, relay importer.Relay) {
	i := imports{a, relay, make(chan struct{}, 1)}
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
	badTitles := invalid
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
		badTitles = interrupted
	}
	if len(b.Titles) < 1 || len(b.Titles) > 50 {
		return nil, badTitles
	}
	for _, t := range b.Titles {
		if !validTitle(t) {
			return nil, badTitles
		}
	}
	found, err := i.matches(r.Context(), b.Titles)
	if err != nil {
		return nil, err
	}
	items := make([]any, 0, len(b.Titles))
	for _, title := range b.Titles {
		items = append(items, map[string]any{"title": title, "matched": found[title].count == 1})
	}
	return map[string]any{"items": items}, nil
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
		return nil, problem{503, "import_busy", "导入排队超时，请重试"}
	}
	member := r.Header.Get("X-P0-Member")
	var task importTask
	if b.Key != "" {
		if i.relay.Port == 0 {
			return nil, disabled
		}
		var err error
		task, err = i.resolve(ctx, member, b)
		if err != nil {
			return nil, err
		}
	}
	return i.write(ctx, func() (any, error) {
		if b.Key == "" {
			// 与扫描写入串行，避免匹配成功后、追加前标题已失效。
			found, err := i.matches(ctx, []string{b.Title})
			if err != nil {
				return nil, err
			}
			task.track, err = found[b.Title].selectTrack()
			if err != nil {
				return nil, err
			}
		}
		return i.finish(ctx, member, b, task)
	})
}

type importTask struct {
	owner, job, track string
}

// 正式入库独立提交。最终状态核验、复用登记与可选追加共享一个短事务。
func (i imports) finish(ctx context.Context, member string, b selection, task importTask) (any, error) {
	tx, err := i.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	var manual bool
	var lyrics string
	err = tx.QueryRowContext(ctx, `SELECT manual,
 coalesce(nullif((SELECT max(lyrics) FROM locations WHERE track=id AND seen=1),''),imported.lyrics,'')
 FROM media LEFT JOIN imported ON id=track WHERE id=?`, task.track).Scan(&manual, &lyrics)
	if err != nil {
		return nil, err
	}
	if manual {
		return nil, hidden
	}
	if b.Key != "" && task.owner != member {
		// v5 的 job 唯一。复用项记录本地引用和首次命中的上游号，不提交伪造的下载任务。
		_, err = tx.ExecContext(ctx, `INSERT INTO import_tasks(member,title,candidate,job,track)
 VALUES(?,?,?,?,?) ON CONFLICT(member,title,candidate) DO UPDATE SET job=excluded.job,track=excluded.track
 WHERE import_tasks.track IS NULL`, member, b.Title, b.Key, "reuse:"+member+":"+task.job, task.track)
		if err != nil {
			return nil, err
		}
	}
	if b.Append {
		if _, err = tx.ExecContext(ctx, "INSERT OR IGNORE INTO playlist_items(member,track,title) VALUES(?,?,?)", member, task.track, b.Title); err != nil {
			return nil, err
		}
	}
	if err = tx.Commit(); err != nil {
		return nil, err
	}
	return map[string]string{"id": task.track, "title": b.Title, "member": member, "lyrics": lyrics}, nil
}

// 按候选复用真实上游任务。已入库的文件丢失后，仍以原指纹约束重新交接。
func (i imports) resolve(ctx context.Context, member string, b selection) (importTask, error) {
	var task importTask
	var manual bool
	// 首选已完成的任务。即使是另一成员在丢回执后重试，也先按原号查询。
	err := i.db.QueryRowContext(ctx, `SELECT member,job,coalesce(track,''),coalesce(manual,0)
 FROM import_tasks LEFT JOIN media ON track=id WHERE title=? AND candidate=? AND job NOT GLOB 'reuse:*'
 ORDER BY track IS NULL,member<>?,member LIMIT 1`, b.Title, b.Key, member).Scan(&task.owner, &task.job, &task.track, &manual)
	switch {
	case errors.Is(err, sql.ErrNoRows):
		task.owner, task.job = member, rand.Text()
		_, err = i.write(ctx, func() (any, error) {
			return i.db.ExecContext(ctx, "INSERT INTO import_tasks(member,title,candidate,job) VALUES(?,?,?,?)", member, b.Title, b.Key, task.job)
		})
		if err != nil {
			return task, err
		}
	case err != nil:
		return task, err
	case manual:
		return task, hidden
	case task.track != "" && i.present(task.track):
		return task, nil
	}
	audio, lyrics, err := i.relay.Fetch(ctx, task.job, b.Title, b.Key, max(1, b.Page))
	if errors.Is(err, importer.ErrExpired) {
		_, err = i.write(ctx, func() (any, error) {
			return i.db.ExecContext(ctx, "UPDATE import_tasks SET job=? WHERE job=?", rand.Text(), task.job)
		})
		if err != nil {
			return task, err
		}
		return task, expired
	}
	if err != nil {
		return task, interrupted
	}
	id, created, err := i.accept(ctx, audio, task.track)
	if err != nil {
		return task, interrupted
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
		if _, e = tx.ExecContext(ctx, `INSERT INTO imported(track,lyrics) VALUES(?,?)
 ON CONFLICT(track) DO UPDATE SET lyrics=excluded.lyrics WHERE imported.lyrics='' AND excluded.lyrics<>''`, id, lyrics); e != nil {
			return nil, e
		}
		if _, e = tx.ExecContext(ctx, "UPDATE import_tasks SET track=? WHERE job=?", id, task.job); e != nil {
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
			os.Remove(filepath.Join(i.dataDir, id+".audio"))
		}
	}
	task.track = id
	return task, err
}

// 暂存永远位于隔离数据目录，校验后按主音频指纹发布，不覆盖已存在的文件。
func (i imports) accept(ctx context.Context, audio []byte, expected string) (string, bool, error) {
	f, err := os.CreateTemp(i.dataDir, ".stage-*")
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
	id, err := i.fingerprint(ctx, f)
	if err != nil {
		return "", false, err
	}
	if expected != "" && id != expected {
		return "", false, invalid
	}
	target := filepath.Join(i.dataDir, id+".audio")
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
		other, e := i.fingerprint(ctx, existing)
		if e != nil || other != id {
			return "", false, invalid
		}
		return id, false, nil
	}
	return id, err == nil, err
}
