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

func TestMemberCatalogMigrationKeepsOriginalMetadataAndSnapshot(t *testing.T) {
	ctx := context.Background()
	opts := platform.StoreOptions{
		Path:       filepath.Join(t.TempDir(), "easymusic.db"),
		Migrations: append(auth.Migrations(), catalogscan.ScanMigration(), catalogscan.AvailabilityMigration(), catalogscan.UploadMigration()),
	}
	prior, err := platform.OpenStore(ctx, opts)
	if err != nil {
		t.Fatal(err)
	}
	const metadata = `{"title":{"source":"embedded","value":"迁移曲目"}}`
	writeErr := prior.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO catalog_tracks(id) VALUES('existing-track');
			INSERT INTO catalog_sources(id,path,identity,probe,probe_digest) VALUES('source','synthetic','identity','','');
			INSERT INTO catalog_copies(source_id,path,file_key,digest,track_id,embedded,metadata)
				VALUES('source','fixture.flac','fixture-key','fixture-digest','existing-track',?1,?1);
			INSERT INTO catalog_track_overrides(track_id,delisted,delisted_at) VALUES('existing-track',1,'2026-01-01T00:00:00Z');
			INSERT INTO catalog_upload_items(batch_id,item_id,position,object_key,status,track_id)
				VALUES('fixture-batch','fixture-item',0,'fixture-object','created','existing-track')`, metadata)
		return err
	})
	closeErr := prior.Close(ctx)
	if writeErr != nil || closeErr != nil {
		t.Fatalf("准备正式曲库失败，写入 = %v，关闭 = %v", writeErr, closeErr)
	}

	// 读模型升级前创建平台快照。直接下行 SQL 也应保留相同源数据。
	migration := catalogscan.MemberCatalogMigration()
	up := opts
	up.Migrations = append(opts.Migrations, migration)
	current, err := platform.OpenStore(ctx, up)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = current.Close(ctx) })
	if current.LastPreUpgradeSnapshot() == "" || current.SchemaVersion() != migration.Version {
		t.Fatal("浏览投影升级版本或升级前快照缺失")
	}
	if err := current.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var id string
		if err := tx.QueryRowContext(ctx, `SELECT track_id FROM member_catalog_pending`).Scan(&id); err != nil {
			return err
		}
		if id != "existing-track" {
			t.Errorf("已有曲目 %q 未登记到待投影队列", id)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	if err := current.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, migration.DownSQL)
		return err
	}); err != nil {
		t.Fatalf("下行 SQL 失败，错误 = %v", err)
	}
	opts.Path = current.LastPreUpgradeSnapshot()
	snapshot, err := platform.OpenStore(ctx, opts)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = snapshot.Close(ctx) })
	for _, store := range []*platform.Store{current, snapshot} {
		err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var id, got, receiptStatus string
			var hidden int
			if err := tx.QueryRowContext(ctx, `SELECT t.id,c.metadata,o.delisted,u.status FROM catalog_tracks t
					JOIN catalog_copies c ON c.track_id=t.id
					JOIN catalog_track_overrides o ON o.track_id=t.id
					JOIN catalog_upload_items u ON u.track_id=t.id
					WHERE u.batch_id='fixture-batch' AND u.item_id='fixture-item'`).Scan(&id, &got, &hidden, &receiptStatus); err != nil {
				return err
			}
			if id != "existing-track" || got != metadata || hidden != 1 || receiptStatus != "created" {
				t.Errorf("版本 %d 的曲目身份、元数据、下架状态或上传回执变化", store.SchemaVersion())
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
	}
}
