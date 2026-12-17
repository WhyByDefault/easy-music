package catalog

import (
	"context"
	"database/sql"
	_ "embed"
	"errors"
	"net/url"
	"os"
	"path/filepath"
	"time"
)

//go:embed sql/001_init.up.sql
var schema string

const applicationID = 1162694704

// Open 仅在显式新建的隔离文件初始化。重启时禁止自动修改旧库结构。
func Open(dir string, mode string) (*sql.DB, error) {
	path, err := filepath.Abs(filepath.Join(dir, "p0.db"))
	if err != nil {
		return nil, err
	}
	if mode == "new" {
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
			db.QueryRowContext(ctx, "PRAGMA user_version").Scan(&version) != nil || version != 1 {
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
	if _, err = tx.ExecContext(ctx, schema); err != nil {
		return err
	}
	return tx.Commit()
}
