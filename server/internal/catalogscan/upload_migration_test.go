package catalogscan_test

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

func TestUploadMigrationPreservesV4DelistingAndSnapshot(t *testing.T) {
	ctx := context.Background()
	v4 := platform.StoreOptions{
		Path:       filepath.Join(t.TempDir(), "easymusic.db"),
		Migrations: append(auth.Migrations(), catalogscan.ScanMigration(), catalogscan.AvailabilityMigration()),
	}
	prior, err := platform.OpenStore(ctx, v4)
	if err != nil {
		t.Fatal(err)
	}
	err = prior.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `
INSERT INTO catalog_tracks(id) VALUES('existing-track');
INSERT INTO catalog_track_overrides(track_id,delisted,delisted_at)
VALUES('existing-track',1,'2026-12-18T00:00:00Z');`)
		return err
	})
	if closeErr := prior.Close(ctx); err != nil || closeErr != nil {
		t.Fatalf("准备 v4 下架记录失败，写入 = %v，关闭 = %v", err, closeErr)
	}

	v5 := v4
	v5.Migrations = append(v4.Migrations, catalogscan.UploadMigration())
	current, err := platform.OpenStore(ctx, v5)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = current.Close(ctx) })
	if current.SchemaVersion() != 5 || current.LastPreUpgradeSnapshot() == "" {
		t.Fatal("v5 正式库版本或升级前快照缺失")
	}
	v4.Path = current.LastPreUpgradeSnapshot()
	rollback, err := platform.OpenStore(ctx, v4)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = rollback.Close(ctx) })

	for _, store := range []*platform.Store{current, rollback} {
		err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var delisted int
			var at string
			err := tx.QueryRowContext(ctx, "SELECT delisted, delisted_at FROM catalog_track_overrides WHERE track_id='existing-track'").Scan(&delisted, &at)
			if err == nil && (delisted != 1 || at != "2026-12-18T00:00:00Z") {
				t.Errorf("v%d 升级或回退改写了原有的曲目下架记录", store.SchemaVersion())
			}
			return err
		})
		if err != nil {
			t.Fatal(err)
		}
	}
	err = current.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		// 仅在一次性测试库试运行回退 SQL，以验证撤销 v5 结构后 v4 表仍在。
		if _, err := tx.ExecContext(ctx, catalogscan.UploadMigration().DownSQL); err != nil {
			return err
		}
		return tx.QueryRowContext(ctx, "SELECT track_id FROM catalog_track_overrides").Scan(new(string))
	})
	if err != nil {
		t.Fatal(err)
	}
}
