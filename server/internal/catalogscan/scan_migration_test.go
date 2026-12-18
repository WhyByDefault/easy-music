package catalogscan_test

import (
	"context"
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
