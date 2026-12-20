package playlist_test

import (
	"context"
	"database/sql"
	"os"
	"path/filepath"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playlist"
)

func TestPlaylistMigrationsRollbackAndSnapshots(t *testing.T) {
	ctx := context.Background()
	db := filepath.Join(t.TempDir(), "easymusic.db")
	before := openStore(t, db, baseline())
	if err := before.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `
INSERT INTO playlist_test_baseline(n) VALUES(42);
INSERT INTO users(id,username,display_name,role,status,password_hash,created_at,updated_at)
VALUES('fixture-owner','test-owner','Test Owner','member','active','fixture','2026-01-01T00:00:00Z','2026-01-01T00:00:00Z');
INSERT INTO catalog_tracks(id) VALUES(?1);`, trackA)
		return err
	}); err != nil {
		t.Fatal(err)
	}
	if err := before.Close(ctx); err != nil {
		t.Fatal(err)
	}

	migrations := playlist.Migrations()
	broken := migrations[0]
	broken.UpSQL += "\nINSERT INTO absent_playlist_fixture_table VALUES(1);"
	if failed, err := platform.OpenStore(ctx, platform.StoreOptions{
		Path: db, Migrations: append(baseline(), broken),
	}); err == nil {
		_ = failed.Close(ctx)
		t.Fatal("故障迁移应失败")
	}
	restored := openStore(t, db, baseline())
	if err := restored.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var tables, marker int
		if err := tx.QueryRowContext(ctx, `SELECT count(*) FROM sqlite_master
WHERE name IN ('member_playlists','member_playlist_tracks','member_playlist_subscriptions')`).Scan(&tables); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, "SELECT n FROM playlist_test_baseline").Scan(&marker); err != nil {
			return err
		}
		if tables != 0 || marker != 42 || restored.SchemaVersion() != 8 {
			t.Fatalf("失败迁移未完整回滚: 表=%d、标记=%d、版本=%d", tables, marker, restored.SchemaVersion())
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if err := restored.Close(ctx); err != nil {
		t.Fatal(err)
	}

	v9Migrations := append(baseline(), migrations[0])
	v9 := openStore(t, db, v9Migrations)
	v8SnapshotPath := v9.LastPreUpgradeSnapshot()
	if v9.SchemaVersion() != 9 {
		t.Fatalf("歌单迁移版本错误: %d", v9.SchemaVersion())
	}
	verifySnapshot(t, v8SnapshotPath, baseline(), 8, false)
	if err := v9.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `
INSERT INTO member_playlists(id,owner_id,title,description) VALUES('fixture-playlist','fixture-owner','Fixture','');
INSERT INTO member_playlist_tracks(playlist_id,track_id,position,title,artist) VALUES('fixture-playlist',?1,0,'Song','Artist');`, trackA)
		return err
	}); err != nil {
		t.Fatal(err)
	}
	if err := v9.Close(ctx); err != nil {
		t.Fatal(err)
	}

	v10 := openStore(t, db, append(baseline(), migrations...))
	if v10.SchemaVersion() != 10 {
		t.Fatalf("订阅迁移版本错误: %d", v10.SchemaVersion())
	}
	verifySnapshot(t, v10.LastPreUpgradeSnapshot(), v9Migrations, 9, true)
	if err := v10.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var id string
		if err := tx.QueryRowContext(ctx, "SELECT track_id FROM member_playlist_tracks").Scan(&id); err != nil {
			return err
		}
		if id != trackA {
			t.Fatalf("订阅升级改变原歌单曲序: %s", id)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if err := v10.Close(ctx); err != nil {
		t.Fatal(err)
	}
	if unsafe, err := platform.OpenStore(ctx, platform.StoreOptions{Path: db, Migrations: v9Migrations}); err == nil {
		_ = unsafe.Close(ctx)
		t.Fatal("旧程序应拒绝直接打开已升级的库")
	}
}

func verifySnapshot(t *testing.T, file string, migrations []platform.Migration, version int, hasPlaylist bool) {
	t.Helper()
	info, err := os.Stat(file)
	if err != nil {
		t.Fatalf("升级前快照不可读: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("快照权限错误: %04o", info.Mode().Perm())
	}
	snapshot := openStore(t, file, migrations)
	if snapshot.SchemaVersion() != version {
		t.Fatalf("快照版本为 %d，预期 %d", snapshot.SchemaVersion(), version)
	}
	if err := snapshot.ReadTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		var integrity string
		if err := tx.QueryRowContext(ctx, "PRAGMA integrity_check").Scan(&integrity); err != nil {
			return err
		}
		if integrity != "ok" {
			t.Fatalf("快照完整性校验失败: %s", integrity)
		}
		var marker int
		if err := tx.QueryRowContext(ctx, "SELECT n FROM playlist_test_baseline").Scan(&marker); err != nil {
			return err
		}
		if marker != 42 {
			t.Fatalf("快照旧数据发生变化: %d", marker)
		}
		if hasPlaylist {
			var trackID string
			if err := tx.QueryRowContext(ctx, "SELECT track_id FROM member_playlist_tracks").Scan(&trackID); err != nil {
				return err
			}
			if trackID != trackA {
				t.Fatal("歌单快照曲目不匹配")
			}
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
}
