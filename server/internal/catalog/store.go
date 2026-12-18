package catalog

import (
	"context"
	"database/sql"
	_ "embed"
	"encoding/json"
	"errors"
	"github.com/yongchangsong/easy-music/server/internal/catalog/queries"
	"github.com/yongchangsong/easy-music/server/internal/history"
	"net/url"
	"os"
	"path/filepath"
	"time"
)

//go:embed sql/001_init.up.sql
var schema string

//go:embed sql/004_media.up.sql
var mediaSchema string

//go:embed sql/005_imports.up.sql
var importSchema string

const applicationID = 1162694704

// Open 仅在显式新建的隔离文件初始化。重启时禁止自动修改旧库结构。
func Open(dir string, mode string) (*sql.DB, error) {
	path, err := filepath.Abs(filepath.Join(dir, "p0.db"))
	if err != nil {
		return nil, err
	}
	if mode == "new" {
		entries, err := os.ReadDir(dir)
		if err != nil || len(entries) > 0 {
			return nil, errors.New("需要空目录")
		}
		f, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_RDWR, 0600)
		if err != nil {
			return nil, err
		}
		if err = f.Close(); err != nil {
			return nil, err
		}
	} else if info, e := os.Lstat(path); mode != "open" || e != nil || !info.Mode().IsRegular() {
		return nil, errors.New("实验库不存在")
	}
	uri := url.URL{Scheme: "file", Path: path, RawQuery: "mode=rw&" + options}
	db, err := sql.Open(driver, uri.String())
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(6)
	db.SetMaxIdleConns(6)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err = prepare(ctx, db, mode); err != nil {
		db.Close()
		return nil, err
	}
	return db, nil
}

func prepare(ctx context.Context, db *sql.DB, mode string) error {
	if mode == "open" {
		var app, version int
		if db.QueryRowContext(ctx, "PRAGMA application_id").Scan(&app) != nil || app != applicationID ||
			db.QueryRowContext(ctx, "PRAGMA user_version").Scan(&version) != nil || version != 5 {
			return errors.New("实验库版本不符")
		}
	}
	var journal string
	if db.QueryRowContext(ctx, "PRAGMA journal_mode=WAL").Scan(&journal) != nil || journal != "wal" {
		return errors.New("WAL 不可用")
	}
	if mode == "open" {
		return nil
	}
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, schema+history.Schema+searchSchema+mediaSchema+importSchema); err != nil {
		return err
	}
	return tx.Commit()
}

func (a api) insertTracks(ctx context.Context, rows []queries.Track) (any, error) {
	for _, row := range rows {
		if row.ID < 1 || !validTitle(row.Title) {
			return nil, invalid
		}
	}
	batch, err := json.Marshal(rows)
	if err != nil {
		return nil, err
	}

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

// 快照写入独立临时文件，成功后用硬链接发布，绝不替换已有备份。
func (a api) publishSnapshot(ctx context.Context) (any, error) {
	f, err := os.CreateTemp(a.dataDir, ".snapshot-*")
	if err != nil {
		return nil, err
	}
	defer os.Remove(f.Name())
	if err = f.Close(); err != nil {
		return nil, err
	}
	if _, err = a.db.ExecContext(ctx, "VACUUM INTO ?", f.Name()); err != nil {
		return nil, err
	}
	if err = os.Link(f.Name(), filepath.Join(a.dataDir, "snapshot.db")); errors.Is(err, os.ErrExist) {
		return nil, conflict
	}
	return map[string]bool{"saved": true}, err
}

// 同一实例只让一个短写事务进入 SQLite。等候者可以取消，分页读继续使用连接池。
func (a api) write(ctx context.Context, fn func() (any, error)) (any, error) {
	start := time.Now()
	select {
	case a.writer <- struct{}{}:
		a.wait.Add(time.Since(start).Nanoseconds())
		defer func() { <-a.writer }()
		return fn()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (a api) changeTrack(ctx context.Context, id int64, title string, remove bool) (any, error) {
	q := queries.New(a.db)
	var n int64
	var err error
	var out any
	if remove {
		n, err = q.RemoveTrack(ctx, id)
		out = map[string]bool{"deleted": true}
	} else {
		n, err = q.RenameTrack(ctx, queries.RenameTrackParams{Title: title, ID: id})
		out = queries.Track{ID: id, Title: title}
	}
	if err != nil {
		return nil, err
	}
	if n == 0 && remove {
		var exists bool
		if err = a.db.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM tracks WHERE id=?)", id).Scan(&exists); err != nil {
			return nil, err
		}
		if exists {
			return nil, conflict
		}
	}
	if n == 0 {
		return nil, missing
	}
	return out, nil
}
