package playhistory_test

import (
	"context"
	"database/sql"
	"os"
	"path/filepath"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory"
)

func v6Migrations() []platform.Migration {
	return append(auth.Migrations(),
		catalogscan.ScanMigration(),
		catalogscan.AvailabilityMigration(),
		catalogscan.UploadMigration(),
		catalogscan.MemberCatalogMigration(),
	)
}

func v7Migrations() []platform.Migration {
	return append(v6Migrations(), playhistory.Migration())
}

func TestPlayHistoryMigrationUpgradeBackfillSnapshotAndDown(t *testing.T) {
	ctx := context.Background()
	dbPath := filepath.Join(t.TempDir(), "easymusic.db")

	v6Opts := platform.StoreOptions{
		Path:       dbPath,
		Migrations: v6Migrations(),
	}
	prior, err := platform.OpenStore(ctx, v6Opts)
	if err != nil {
		t.Fatalf("打开 v6 库失败: %v", err)
	}
	if prior.SchemaVersion() != 6 {
		t.Fatalf("v6 版本 = %d，预期 6", prior.SchemaVersion())
	}

	const (
		trackOpen     = "1111111111111111111111111111111111111111111111111111111111111111"
		trackRestored = "2222222222222222222222222222222222222222222222222222222222222222"
		trackRelisted = "3333333333333333333333333333333333333333333333333333333333333333"
	)
	err = prior.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `
INSERT INTO catalog_tracks(id) VALUES(?1), (?2), (?3);
INSERT INTO catalog_track_overrides(track_id, delisted, delisted_at, restored_at) VALUES
    (?1, 1, '2026-01-01T10:00:00Z', NULL),
    (?2, 0, '2026-01-01T10:00:00Z', '2026-01-01T12:00:00Z'),
    (?3, 1, '2026-01-01T14:00:00Z', '2026-01-01T12:00:00Z');`,
			trackOpen, trackRestored, trackRelisted)
		return err
	})
	closeErr := prior.Close(ctx)
	if err != nil || closeErr != nil {
		t.Fatalf("写入 v6 夹具失败: write=%v close=%v", err, closeErr)
	}

	v7Opts := platform.StoreOptions{
		Path:       dbPath,
		Migrations: v7Migrations(),
	}
	current, err := platform.OpenStore(ctx, v7Opts)
	if err != nil {
		t.Fatalf("升级 v6 -> v7 失败: %v", err)
	}
	t.Cleanup(func() { _ = current.Close(ctx) })

	if current.SchemaVersion() != 7 {
		t.Fatalf("升级后版本 = %d，预期 7", current.SchemaVersion())
	}
	snapPath := current.LastPreUpgradeSnapshot()
	if snapPath == "" {
		t.Fatal("升级前快照路径为空")
	}
	info, err := os.Stat(snapPath)
	if err != nil {
		t.Fatalf("读取升级前快照元信息失败: %v", err)
	}
	if perm := info.Mode().Perm(); perm != 0o600 {
		t.Fatalf("升级前快照权限 = %04o，预期 0600", perm)
	}

	// 验证升级前快照可按 v6 完整回读。
	v6SnapOpts := v6Opts
	v6SnapOpts.Path = snapPath
	rollbackStore, err := platform.OpenStore(ctx, v6SnapOpts)
	if err != nil {
		t.Fatalf("以 v6 打开升级前快照失败: %v", err)
	}
	t.Cleanup(func() { _ = rollbackStore.Close(ctx) })
	if rollbackStore.SchemaVersion() != 6 {
		t.Fatalf("快照版本 = %d，预期 6", rollbackStore.SchemaVersion())
	}
	err = rollbackStore.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var count int
		if err := tx.QueryRowContext(ctx, "SELECT count(*) FROM catalog_track_overrides").Scan(&count); err != nil {
			return err
		}
		if count != 3 {
			t.Fatalf("快照中下架覆盖记录数 = %d，预期 3", count)
		}
		return nil
	})
	if err != nil {
		t.Fatalf("回读 v6 快照失败: %v", err)
	}

	// 验证 v7 回填了全部三类下架状态，且再次下架未错误继承旧 restored_at。
	type window struct {
		delistedAt string
		restoredAt sql.NullString
	}
	readWindows := func(trackID string) []window {
		t.Helper()
		var out []window
		err := current.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			rows, err := tx.QueryContext(ctx,
				"SELECT delisted_at, restored_at FROM catalog_track_delist_windows WHERE track_id=? ORDER BY seq ASC",
				trackID)
			if err != nil {
				return err
			}
			defer rows.Close()
			for rows.Next() {
				var w window
				if err := rows.Scan(&w.delistedAt, &w.restoredAt); err != nil {
					return err
				}
				out = append(out, w)
			}
			return rows.Err()
		})
		if err != nil {
			t.Fatalf("读取下架窗口失败: %v", err)
		}
		return out
	}

	gotOpen := readWindows(trackOpen)
	if len(gotOpen) != 1 || gotOpen[0].delistedAt != "2026-01-01T10:00:00Z" || gotOpen[0].restoredAt.Valid {
		t.Fatalf("在架下架回填异常: %+v", gotOpen)
	}
	gotRestored := readWindows(trackRestored)
	if len(gotRestored) != 1 || gotRestored[0].delistedAt != "2026-01-01T10:00:00Z" ||
		!gotRestored[0].restoredAt.Valid || gotRestored[0].restoredAt.String != "2026-01-01T12:00:00Z" {
		t.Fatalf("已恢复窗口回填异常: %+v", gotRestored)
	}
	gotRelisted := readWindows(trackRelisted)
	if len(gotRelisted) != 1 || gotRelisted[0].delistedAt != "2026-01-01T14:00:00Z" || gotRelisted[0].restoredAt.Valid {
		t.Fatalf("二次下架残留 restored_at 回填异常: %+v", gotRelisted)
	}

	// 验证触发器自动维护多轮下架/恢复窗口。
	err = current.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		// 对 trackRestored 再次下架 -> 恢复 -> 第三次下架
		if _, err := tx.ExecContext(ctx,
			`UPDATE catalog_track_overrides SET delisted=1, delisted_at='2026-01-02T08:00:00Z' WHERE track_id=? AND delisted=0`,
			trackRestored); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			`UPDATE catalog_track_overrides SET delisted=0, restored_at='2026-01-02T09:00:00Z' WHERE track_id=?`,
			trackRestored); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx,
			`UPDATE catalog_track_overrides SET delisted=1, delisted_at='2026-01-03T08:00:00Z' WHERE track_id=? AND delisted=0`,
			trackRestored); err != nil {
			return err
		}
		return nil
	})
	if err != nil {
		t.Fatalf("多轮下架/恢复触发器写入失败: %v", err)
	}
	multi := readWindows(trackRestored)
	if len(multi) != 3 {
		t.Fatalf("多轮下架窗口数 = %d，预期 3: %+v", len(multi), multi)
	}
	if multi[0].delistedAt != "2026-01-01T10:00:00Z" || multi[0].restoredAt.String != "2026-01-01T12:00:00Z" ||
		multi[1].delistedAt != "2026-01-02T08:00:00Z" || multi[1].restoredAt.String != "2026-01-02T09:00:00Z" ||
		multi[2].delistedAt != "2026-01-03T08:00:00Z" || multi[2].restoredAt.Valid {
		t.Fatalf("多轮下架窗口内容不符: %+v", multi)
	}

	// 验证 007_play_events.down.sql 回退后，v6 表与数据完好无损，v7 对象已移除。
	err = current.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(ctx, playhistory.Migration().DownSQL); err != nil {
			return err
		}
		var cnt int
		if err := tx.QueryRowContext(ctx, "SELECT count(*) FROM catalog_track_overrides").Scan(&cnt); err != nil {
			return err
		}
		if cnt != 3 {
			t.Fatalf("回退后原有下架记录数 = %d，预期 3", cnt)
		}
		var leftover int
		if err := tx.QueryRowContext(ctx,
			"SELECT count(*) FROM sqlite_master WHERE name IN ('member_play_events','catalog_track_delist_windows')").Scan(&leftover); err != nil {
			return err
		}
		if leftover != 0 {
			t.Fatalf("回退后仍有 v7 表残留: %d", leftover)
		}
		return nil
	})
	if err != nil {
		t.Fatalf("执行 v7 回退 SQL 失败: %v", err)
	}
}
