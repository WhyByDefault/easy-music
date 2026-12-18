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

func TestScanMigrationPreservesSettingsAndV2Snapshot(t *testing.T) {
	ctx := context.Background()
	opts := platform.StoreOptions{
		Path:       filepath.Join(t.TempDir(), "easymusic.db"),
		Migrations: auth.Migrations(),
	}
	previous, err := platform.OpenStore(ctx, opts)
	if err != nil {
		t.Fatal(err)
	}
	if err := previous.UpsertSetting(ctx, platform.SettingScanMaxConcurrency, "4", nil); err != nil {
		t.Fatal(err)
	}
	if err := previous.Close(ctx); err != nil {
		t.Fatal(err)
	}

	up := opts
	up.Migrations = append(auth.Migrations(), catalogscan.ScanMigration())
	current, err := platform.OpenStore(ctx, up)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = current.Close(ctx) })
	if current.SchemaVersion() != 3 {
		t.Fatalf("升级后库版本 = %d，预期 3", current.SchemaVersion())
	}
	settings, err := current.Settings(ctx)
	if err != nil || settings[platform.SettingScanMaxConcurrency] != "4" {
		t.Fatalf("升级后扫描配置丢失，错误 = %v", err)
	}

	opts.Path = current.LastPreUpgradeSnapshot()
	if opts.Path == "" {
		t.Fatal("升级前快照缺失")
	}
	rollback, err := platform.OpenStore(ctx, opts)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = rollback.Close(ctx) })
	settings, err = rollback.Settings(ctx)
	if err != nil || rollback.SchemaVersion() != 2 || settings[platform.SettingScanMaxConcurrency] != "4" {
		t.Fatalf("v2 回退快照不可用，错误 = %v", err)
	}
}

func TestAvailabilityMigrationPreservesV3TrackAndSnapshot(t *testing.T) {
	ctx := context.Background()
	v3 := platform.StoreOptions{
		Path:       filepath.Join(t.TempDir(), "easymusic.db"),
		Migrations: append(auth.Migrations(), catalogscan.ScanMigration()),
	}
	prior, err := platform.OpenStore(ctx, v3)
	if err != nil {
		t.Fatal(err)
	}
	err = prior.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, "INSERT INTO catalog_tracks(id) VALUES (?)", "existing-track")
		return err
	})
	closeErr := prior.Close(ctx)
	if err != nil || closeErr != nil {
		t.Fatalf("准备 v3 曲目失败，写入 = %v，关闭 = %v", err, closeErr)
	}

	v4 := v3
	v4.Migrations = append(v3.Migrations, catalogscan.AvailabilityMigration())
	current, err := platform.OpenStore(ctx, v4)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = current.Close(ctx) })
	if current.SchemaVersion() != 4 || current.LastPreUpgradeSnapshot() == "" {
		t.Fatal("v4 正式库版本或升级前快照缺失")
	}
	v3.Path = current.LastPreUpgradeSnapshot()
	rollback, err := platform.OpenStore(ctx, v3)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = rollback.Close(ctx) })
	for _, store := range []*platform.Store{current, rollback} {
		err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var id string
			if err := tx.QueryRowContext(ctx, "SELECT id FROM catalog_tracks").Scan(&id); err != nil {
				return err
			}
			if id != "existing-track" {
				t.Errorf("版本 %d 的原曲目 ID = %s", store.SchemaVersion(), id)
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
	}
}
