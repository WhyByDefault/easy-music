package platform

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	_ "modernc.org/sqlite"
)

func fileSHA256(t *testing.T, path string) string {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read %s: %v", path, err)
	}
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

func TestStoreCreateReopenAndPerConnectionPragmas(t *testing.T) {
	ctx := context.Background()
	dbPath := filepath.Join(t.TempDir(), "easymusic.db")

	store, err := OpenStore(ctx, StoreOptions{Path: dbPath})
	if err != nil {
		t.Fatalf("OpenStore create failed: %v", err)
	}

	if err := store.VerifyConnectionPragmas(ctx, 4); err != nil {
		t.Fatalf("VerifyConnectionPragmas failed: %v", err)
	}

	// 写入配置，验证重复打开不重建
	if err := store.UpsertSetting(ctx, SettingScanMaxConcurrency, "5", nil); err != nil {
		t.Fatalf("UpsertSetting failed: %v", err)
	}
	status, err := store.Status(ctx)
	if err != nil {
		t.Fatalf("Status failed: %v", err)
	}
	if status.JournalMode != "wal" || status.Synchronous != 2 || !status.ForeignKeys || status.BusyTimeoutMs != 5000 || status.SchemaVersion != 1 || status.Integrity != "ok" {
		t.Fatalf("unexpected storage status: %+v", status)
	}
	if err := store.Close(ctx); err != nil {
		t.Fatalf("Close failed: %v", err)
	}

	// 重复打开应保留数据且不重建
	reopened, err := OpenStore(ctx, StoreOptions{Path: dbPath})
	if err != nil {
		t.Fatalf("OpenStore reopen failed: %v", err)
	}
	defer reopened.Close(ctx)

	settings, err := reopened.Settings(ctx)
	if err != nil {
		t.Fatalf("Settings failed: %v", err)
	}
	if settings[SettingScanMaxConcurrency] != "5" {
		t.Fatalf("reopened setting = %q, want 5", settings[SettingScanMaxConcurrency])
	}

	// 验证部署锁定项不可被后台写接口修改
	lockedCfg := &Config{locked: map[string]bool{SettingTranscodeMaxJobs: true}}
	if err := reopened.UpsertSetting(ctx, SettingTranscodeMaxJobs, "2", lockedCfg); !errors.Is(err, ErrSettingLocked) {
		t.Fatalf("UpsertSetting on locked key = %v, want ErrSettingLocked", err)
	}
}

func TestStoreRejectsP0UnknownAndHigherVersionWithoutModifyingBytes(t *testing.T) {
	ctx := context.Background()

	makeSQLite := func(t *testing.T, path string, stmts ...string) {
		t.Helper()
		db, err := sql.Open("sqlite", path)
		if err != nil {
			t.Fatalf("open seed sqlite: %v", err)
		}
		defer db.Close()
		for _, s := range stmts {
			if _, err := db.Exec(s); err != nil {
				t.Fatalf("exec %q: %v", s, err)
			}
		}
	}

	cases := []struct {
		name     string
		wantCode string
		setup    func(t *testing.T, path string)
	}{
		{
			name:     "p0 database",
			wantCode: "store_p0_unsupported",
			setup: func(t *testing.T, path string) {
				makeSQLite(t, path,
					"CREATE TABLE tracks (id INTEGER PRIMARY KEY, title TEXT NOT NULL);",
					"INSERT INTO tracks VALUES (1, 'demo');",
					"PRAGMA application_id = 1162694704;",
					"PRAGMA user_version = 5;",
				)
			},
		},
		{
			name:     "higher version database",
			wantCode: "store_version_too_new",
			setup: func(t *testing.T, path string) {
				makeSQLite(t, path,
					"CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY);",
					fmt.Sprintf("PRAGMA application_id = %d;", ApplicationID),
					"PRAGMA user_version = 99;",
				)
			},
		},
		{
			name:     "unknown sqlite database",
			wantCode: "store_unknown_db",
			setup: func(t *testing.T, path string) {
				makeSQLite(t, path, "CREATE TABLE other (id INTEGER PRIMARY KEY);")
			},
		},
		{
			name:     "corrupt non-sqlite file",
			wantCode: "store_corrupt",
			setup: func(t *testing.T, path string) {
				if err := os.WriteFile(path, []byte("not-a-sqlite-database-at-all"), 0o600); err != nil {
					t.Fatal(err)
				}
			},
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			dbPath := filepath.Join(dir, "easymusic.db")
			tc.setup(t, dbPath)
			beforeHash := fileSHA256(t, dbPath)

			_, err := OpenStore(ctx, StoreOptions{Path: dbPath})
			if err == nil {
				t.Fatalf("expected error %q, got nil", tc.wantCode)
			}
			var se *StoreError
			if !errors.As(err, &se) || se.Code != tc.wantCode {
				t.Fatalf("err = %v, want StoreError code %q", err, tc.wantCode)
			}

			afterHash := fileSHA256(t, dbPath)
			if beforeHash != afterHash {
				t.Fatalf("database bytes modified on rejection: before=%s after=%s", beforeHash, afterHash)
			}
			for _, sidecar := range []string{dbPath + "-wal", dbPath + "-shm"} {
				if _, err := os.Stat(sidecar); !errors.Is(err, os.ErrNotExist) {
					t.Fatalf("unexpected sidecar file created: %s", sidecar)
				}
			}
		})
	}
}

func TestStoreConcurrencyBackpressureCancelAndRollback(t *testing.T) {
	ctx := context.Background()
	dbPath := filepath.Join(t.TempDir(), "easymusic.db")

	migrations := append(DefaultMigrations(), Migration{
		Version: 2,
		Module:  "test",
		Name:    "002_test_items",
		UpSQL: `
CREATE TABLE test_parents (id INTEGER PRIMARY KEY);
CREATE TABLE test_items (
	id INTEGER PRIMARY KEY,
	parent_id INTEGER NOT NULL REFERENCES test_parents(id),
	val TEXT NOT NULL
);
INSERT INTO test_parents (id) VALUES (1);
PRAGMA user_version = 2;`,
		DownSQL: `DROP TABLE IF EXISTS test_items; DROP TABLE IF EXISTS test_parents; PRAGMA user_version = 1;`,
	})

	store, err := OpenStore(ctx, StoreOptions{
		Path:          dbPath,
		Migrations:    migrations,
		MaxWriteQueue: 2,
	})
	if err != nil {
		t.Fatalf("OpenStore failed: %v", err)
	}
	defer store.Close(ctx)

	// 1. 验证外键约束与失败事务无部分写入
	err = store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(ctx, `INSERT INTO test_items (id, parent_id, val) VALUES (1, 1, 'ok')`); err != nil {
			return err
		}
		// 违反外键约束（parent_id = 999 不存在）
		_, err := tx.ExecContext(ctx, `INSERT INTO test_items (id, parent_id, val) VALUES (2, 999, 'bad')`)
		return err
	})
	if err == nil {
		t.Fatal("expected foreign key failure, got nil")
	}
	var count int
	if err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM test_items`).Scan(&count)
	}); err != nil {
		t.Fatalf("ReadTx failed: %v", err)
	}
	if count != 0 {
		t.Fatalf("expected 0 rows after rollback, got %d", count)
	}

	// 2. 验证有界写队列回压与排队取消不落库
	holdStarted := make(chan struct{})
	releaseHold := make(chan struct{})
	var wg sync.WaitGroup

	// 占用唯一活跃写者
	wg.Add(1)
	go func() {
		defer wg.Done()
		_ = store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			close(holdStarted)
			<-releaseHold
			_, err := tx.ExecContext(ctx, `INSERT INTO test_items (id, parent_id, val) VALUES (10, 1, 'holder')`)
			return err
		})
	}()
	<-holdStarted

	// 填满 2 个排队槽位，其中一个在排队期间被取消
	cancelCtx, cancelQueued := context.WithCancel(ctx)
	queuedCancelDone := make(chan error, 1)
	wg.Add(1)
	go func() {
		defer wg.Done()
		queuedCancelDone <- store.WriteTx(cancelCtx, func(ctx context.Context, tx *sql.Tx) error {
			_, err := tx.ExecContext(ctx, `INSERT INTO test_items (id, parent_id, val) VALUES (11, 1, 'should-not-commit')`)
			return err
		})
	}()

	queuedWaitDone := make(chan error, 1)
	wg.Add(1)
	go func() {
		defer wg.Done()
		queuedWaitDone <- store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			_, err := tx.ExecContext(ctx, `INSERT INTO test_items (id, parent_id, val) VALUES (12, 1, 'queued-ok')`)
			return err
		})
	}()

	// 等待两个排队者进入队列
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if store.Metrics().ActiveQueueDepth >= 2 {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	if store.Metrics().ActiveQueueDepth < 2 {
		t.Fatalf("expected ActiveQueueDepth >= 2, got %d", store.Metrics().ActiveQueueDepth)
	}

	// 第 4 个写请求应立即触发有界队列回压
	err = store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return nil
	})
	if !errors.Is(err, ErrWriteQueueFull) {
		t.Fatalf("expected ErrWriteQueueFull, got %v", err)
	}

	// 活跃写者持锁期间，并发只读事务不应被阻塞
	if err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM test_parents`).Scan(&count)
	}); err != nil || count != 1 {
		t.Fatalf("concurrent ReadTx while writer active failed: err=%v count=%d", err, count)
	}

	// 取消排队中的写请求并释放活跃写者
	cancelQueued()
	if err := <-queuedCancelDone; !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled queued write = %v, want context.Canceled", err)
	}
	close(releaseHold)
	if err := <-queuedWaitDone; err != nil {
		t.Fatalf("queued write failed: %v", err)
	}
	wg.Wait()

	// 校验取消的写请求未落库，且排队等待、回压与取消指标均有记录
	var ids []int
	if err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `SELECT id FROM test_items ORDER BY id`)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var id int
			if err := rows.Scan(&id); err != nil {
				return err
			}
			ids = append(ids, id)
		}
		return rows.Err()
	}); err != nil {
		t.Fatal(err)
	}
	if len(ids) != 2 || ids[0] != 10 || ids[1] != 12 {
		t.Fatalf("committed ids = %v, want [10 12]", ids)
	}

	metrics := store.Metrics()
	if metrics.Backpressured < 1 || metrics.Cancelled < 1 || metrics.Failed < 1 || metrics.Committed < 2 || metrics.TotalWaitNs <= 0 {
		t.Fatalf("unexpected store metrics: %+v", metrics)
	}

	// 3. 并发读与短写交错压测，零 SQLITE_BUSY
	var rwWG sync.WaitGroup
	errCh := make(chan error, 60)
	for w := 0; w < 30; w++ {
		id := 100 + w
		rwWG.Add(1)
		go func(itemID int) {
			defer rwWG.Done()
			if err := store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
				_, err := tx.ExecContext(ctx, `INSERT INTO test_items (id, parent_id, val) VALUES (?, 1, 'burst')`, itemID)
				return err
			}); err != nil && !errors.Is(err, ErrWriteQueueFull) {
				errCh <- err
			}
		}(id)
	}
	for r := 0; r < 30; r++ {
		rwWG.Add(1)
		go func() {
			defer rwWG.Done()
			if err := store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
				var n int
				return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM test_items`).Scan(&n)
			}); err != nil {
				errCh <- err
			}
		}()
	}
	rwWG.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatalf("interleaved read/write error: %v", err)
	}
	finalMetrics := store.Metrics()
	t.Logf("v02_concurrency committed=%d failed=%d cancelled=%d backpressured=%d totalWaitMs=%.3f maxWaitMs=%.3f",
		finalMetrics.Committed, finalMetrics.Failed, finalMetrics.Cancelled, finalMetrics.Backpressured,
		float64(finalMetrics.TotalWaitNs)/1e6, float64(finalMetrics.MaxWaitNs)/1e6)
}

func TestStoreUpgradeFailureSnapshotAndRollback(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	dbPath := filepath.Join(dir, "easymusic.db")
	snapDir := filepath.Join(dir, "snapshots")

	// 1. 创建 v1 隔离库并写入已提交清单
	v1, err := OpenStore(ctx, StoreOptions{Path: dbPath, SnapshotDir: snapDir})
	if err != nil {
		t.Fatalf("OpenStore v1 failed: %v", err)
	}
	committed := map[string]string{
		SettingDefaultQuality:         "256",
		SettingScanMaxConcurrency:     "4",
		SettingTranscodeCacheMaxBytes: "4096",
	}
	for k, v := range committed {
		if err := v1.UpsertSetting(ctx, k, v, nil); err != nil {
			t.Fatalf("UpsertSetting %s: %v", k, err)
		}
	}

	// 验证显式原子快照发布、0600 权限且拒绝覆盖
	explicitSnap := filepath.Join(dir, "manual-snapshot.db")
	if err := v1.Snapshot(ctx, explicitSnap); err != nil {
		t.Fatalf("Snapshot failed: %v", err)
	}
	if info, err := os.Stat(explicitSnap); err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("snapshot mode = %o (err=%v), want 0600", info.Mode().Perm(), err)
	}
	if err := v1.Snapshot(ctx, explicitSnap); !errors.Is(err, ErrSnapshotExists) {
		t.Fatalf("duplicate Snapshot = %v, want ErrSnapshotExists", err)
	}
	if err := v1.Close(ctx); err != nil {
		t.Fatal(err)
	}

	// 2. 模拟升级到 v2 在中途失败（创建半成品表后触发 SQL 错误），同时验证结构化日志脱敏
	var upgradeLog bytes.Buffer
	logger, err := NewLogger(&upgradeLog, "info")
	if err != nil {
		t.Fatal(err)
	}
	failingMigrations := append(DefaultMigrations(), Migration{
		Version: 2,
		Module:  "test",
		Name:    "002_failing_upgrade",
		UpSQL: `
CREATE TABLE partial_upgrade_table (id INTEGER PRIMARY KEY);
INSERT INTO partial_upgrade_table VALUES (1);
INSERT INTO nonexistent_table_causes_failure VALUES (1);
PRAGMA user_version = 2;`,
		DownSQL: `DROP TABLE IF EXISTS partial_upgrade_table; PRAGMA user_version = 1;`,
	})

	_, err = OpenStore(ctx, StoreOptions{
		Path:        dbPath,
		SnapshotDir: snapDir,
		Migrations:  failingMigrations,
		Logger:      logger,
	})
	if err == nil {
		t.Fatal("expected migration failure, got nil")
	}
	var se *StoreError
	if !errors.As(err, &se) || se.Code != "migration_failed" {
		t.Fatalf("err = %v, want migration_failed", err)
	}
	// 核验升级失败诊断日志为合法 JSON 且不含宿主机路径或原始 SQLite 错误
	logStr := upgradeLog.String()
	if strings.Contains(logStr, dir) || strings.Contains(logStr, "nonexistent_table_causes_failure") {
		t.Fatalf("upgrade failure log leaked path or raw SQL: %s", logStr)
	}
	var upgradeEvt map[string]any
	if err := json.Unmarshal([]byte(strings.TrimSpace(logStr)), &upgradeEvt); err != nil {
		t.Fatalf("upgrade log invalid json: %v (%s)", err, logStr)
	}
	if upgradeEvt["msg"] != "storage.event" || upgradeEvt["code"] != "migration_failed" {
		t.Fatalf("unexpected upgrade log event: %v", upgradeEvt)
	}

	// 3. 验证升级前快照已原子生成且可被原 v1 程序回读，内容与已提交清单一致且完整性通过
	snaps, err := os.ReadDir(snapDir)
	if err != nil || len(snaps) != 1 {
		t.Fatalf("expected 1 pre-upgrade snapshot in %s, got %v (err=%v)", snapDir, snaps, err)
	}
	snapPath := filepath.Join(snapDir, snaps[0].Name())
	verifyV1DB := func(t *testing.T, path string) {
		t.Helper()
		s, err := OpenStore(ctx, StoreOptions{Path: path})
		if err != nil {
			t.Fatalf("reopen v1 %s failed: %v", path, err)
		}
		defer s.Close(ctx)
		if err := s.IntegrityCheck(ctx); err != nil {
			t.Fatalf("IntegrityCheck %s failed: %v", path, err)
		}
		st, err := s.Status(ctx)
		if err != nil || st.SchemaVersion != 1 {
			t.Fatalf("schema version = %d (err=%v), want 1", st.SchemaVersion, err)
		}
		got, err := s.Settings(ctx)
		if err != nil {
			t.Fatal(err)
		}
		for k, want := range committed {
			if got[k] != want {
				t.Fatalf("setting %s = %q, want %q", k, got[k], want)
			}
		}
		// 确认失败升级的半成品表未残留在库中
		var tableCount int
		if err := s.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM sqlite_master WHERE name = 'partial_upgrade_table'`).Scan(&tableCount)
		}); err != nil {
			t.Fatal(err)
		}
		if tableCount != 0 {
			t.Fatalf("found leftover partial_upgrade_table in %s", path)
		}
	}

	verifyV1DB(t, snapPath)
	verifyV1DB(t, dbPath)
}

func TestStoreSIGKILLCrashRecovery(t *testing.T) {
	dir := t.TempDir()
	dbPath := filepath.Join(dir, "easymusic.db")

	cmd := exec.Command(os.Args[0], "-test.run=^TestCrashHelperProcess$")
	cmd.Env = append(os.Environ(),
		"EASYMUSIC_CRASH_HELPER=1",
		"EASYMUSIC_CRASH_DB="+dbPath,
	)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	cmd.Stderr = os.Stderr
	if err := cmd.Start(); err != nil {
		t.Fatalf("start crash helper: %v", err)
	}

	reader := bufio.NewReader(stdout)
	line, err := reader.ReadString('\n')
	if err != nil {
		_ = cmd.Process.Kill()
		t.Fatalf("read helper ready signal: %v", err)
	}
	if !strings.HasPrefix(line, "COMMITTED=") {
		_ = cmd.Process.Kill()
		t.Fatalf("unexpected helper output: %q", line)
	}

	// 确认 WAL 文件已有活动写入后立即 SIGKILL 强杀子进程
	if info, err := os.Stat(dbPath + "-wal"); err != nil || info.Size() == 0 {
		_ = cmd.Process.Kill()
		t.Fatalf("expected non-empty WAL before SIGKILL, err=%v", err)
	}
	if err := cmd.Process.Kill(); err != nil {
		t.Fatalf("SIGKILL failed: %v", err)
	}
	_ = cmd.Wait()

	// 在隔离库重启回读并校验已提交清单与完整性
	ctx := context.Background()
	restored, err := OpenStore(ctx, StoreOptions{
		Path:       dbPath,
		Migrations: crashTestMigrations(),
	})
	if err != nil {
		t.Fatalf("OpenStore after SIGKILL failed: %v", err)
	}
	defer restored.Close(ctx)

	if err := restored.IntegrityCheck(ctx); err != nil {
		t.Fatalf("IntegrityCheck after SIGKILL failed: %v", err)
	}

	var committedCount, unconfirmedCount int
	if err := restored.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM crash_log WHERE batch = 'committed'`).Scan(&committedCount); err != nil {
			return err
		}
		return tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM crash_log WHERE batch = 'unconfirmed'`).Scan(&unconfirmedCount)
	}); err != nil {
		t.Fatalf("ReadTx after SIGKILL failed: %v", err)
	}
	if committedCount != 200 {
		t.Fatalf("committed rows after SIGKILL = %d, want 200", committedCount)
	}
	// 未确认批次只允许整体存在（50）或整体缺失（0），绝不允许部分写入
	if unconfirmedCount != 0 && unconfirmedCount != 50 {
		t.Fatalf("unconfirmed batch partially committed: got %d rows", unconfirmedCount)
	}
}

func TestStoreDownScriptMissingDownUncheckpointedWALAndCloseTimeout(t *testing.T) {
	ctx := context.Background()

	t.Run("missing down migration rejected", func(t *testing.T) {
		_, err := OpenStore(ctx, StoreOptions{
			Path: filepath.Join(t.TempDir(), "no-down.db"),
			Migrations: []Migration{
				{Version: 1, Module: "platform", Name: "001_no_down", UpSQL: platformInitUpSQL, DownSQL: ""},
			},
		})
		var se *StoreError
		if !errors.As(err, &se) || se.Code != "migration_invalid" {
			t.Fatalf("err = %v, want migration_invalid", err)
		}
	})

	t.Run("001_platform down script cleanly rolls back schema and header", func(t *testing.T) {
		dbPath := filepath.Join(t.TempDir(), "down.db")
		s, err := OpenStore(ctx, StoreOptions{Path: dbPath})
		if err != nil {
			t.Fatal(err)
		}
		if err := s.Close(ctx); err != nil {
			t.Fatal(err)
		}

		raw, err := sql.Open("sqlite", dbPath)
		if err != nil {
			t.Fatal(err)
		}
		defer raw.Close()
		if _, err := raw.Exec(DefaultMigrations()[0].DownSQL); err != nil {
			t.Fatalf("exec down.sql failed: %v", err)
		}
		var tables, userVer, appID int
		if err := raw.QueryRow(`SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('schema_migrations','platform_settings')`).Scan(&tables); err != nil {
			t.Fatal(err)
		}
		if err := raw.QueryRow(`PRAGMA user_version`).Scan(&userVer); err != nil {
			t.Fatal(err)
		}
		if err := raw.QueryRow(`PRAGMA application_id`).Scan(&appID); err != nil {
			t.Fatal(err)
		}
		if tables != 0 || userVer != 0 || appID != 0 {
			t.Fatalf("after down.sql: tables=%d userVer=%d appID=%d, want 0/0/0", tables, userVer, appID)
		}
	})

	t.Run("uncheckpointed WAL higher version rejected without modifying bytes", func(t *testing.T) {
		srcDir := t.TempDir()
		srcDB := filepath.Join(srcDir, "easymusic.db")
		s, err := OpenStore(ctx, StoreOptions{Path: srcDB})
		if err != nil {
			t.Fatal(err)
		}
		if err := s.Close(ctx); err != nil {
			t.Fatal(err)
		}

		// 打开一个禁用自动 checkpoint 的连接并在 WAL 中将 user_version 升至 99，然后拷贝 .db + -wal 到隔离目录
		raw, err := sql.Open("sqlite", srcDB)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := raw.Exec(`PRAGMA wal_autocheckpoint = 0; PRAGMA user_version = 99;`); err != nil {
			raw.Close()
			t.Fatal(err)
		}
		copyDir := t.TempDir()
		copyDB := filepath.Join(copyDir, "easymusic.db")
		copyWAL := copyDB + "-wal"
		dbBytes, err := os.ReadFile(srcDB)
		if err != nil {
			raw.Close()
			t.Fatal(err)
		}
		walBytes, err := os.ReadFile(srcDB + "-wal")
		if err != nil || len(walBytes) == 0 {
			raw.Close()
			t.Fatalf("expected non-empty WAL: err=%v len=%d", err, len(walBytes))
		}
		if err := os.WriteFile(copyDB, dbBytes, 0o600); err != nil {
			raw.Close()
			t.Fatal(err)
		}
		if err := os.WriteFile(copyWAL, walBytes, 0o600); err != nil {
			raw.Close()
			t.Fatal(err)
		}
		raw.Close()

		beforeDB := fileSHA256(t, copyDB)
		beforeWAL := fileSHA256(t, copyWAL)
		_, err = OpenStore(ctx, StoreOptions{Path: copyDB})
		var se *StoreError
		if !errors.As(err, &se) || se.Code != "store_version_too_new" {
			t.Fatalf("OpenStore on uncheckpointed v99 WAL = %v, want store_version_too_new", err)
		}
		if fileSHA256(t, copyDB) != beforeDB || fileSHA256(t, copyWAL) != beforeWAL {
			t.Fatal("uncheckpointed higher-version DB or WAL bytes were modified")
		}
		if _, err := os.Stat(copyDB + "-shm"); !errors.Is(err, os.ErrNotExist) {
			t.Fatal("unexpected -shm file created on rejected WAL DB")
		}
	})

	t.Run("Close returns timeout error when active writer exceeds deadline", func(t *testing.T) {
		s, err := OpenStore(ctx, StoreOptions{Path: filepath.Join(t.TempDir(), "close-timeout.db")})
		if err != nil {
			t.Fatal(err)
		}
		started := make(chan struct{})
		release := make(chan struct{})
		done := make(chan struct{})
		go func() {
			defer close(done)
			_ = s.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
				close(started)
				<-release
				return nil
			})
		}()
		<-started

		shortCtx, cancel := context.WithTimeout(ctx, 20*time.Millisecond)
		defer cancel()
		err = s.Close(shortCtx)
		close(release)
		<-done
		if !errors.Is(err, context.DeadlineExceeded) {
			t.Fatalf("Close with active writer = %v, want context.DeadlineExceeded", err)
		}
	})
}

func TestStoreEnsureInstanceIDStableAcrossReopen(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	dbA := filepath.Join(dir, "a.db")
	dbB := filepath.Join(dir, "b.db")

	storeA, err := OpenStore(ctx, StoreOptions{Path: dbA})
	if err != nil {
		t.Fatal(err)
	}
	id1, err := storeA.EnsureInstanceID(ctx)
	if err != nil {
		t.Fatalf("EnsureInstanceID first call: %v", err)
	}
	if !strings.HasPrefix(id1, "em_") || len(id1) != 35 {
		t.Fatalf("unexpected instanceId format: %q", id1)
	}
	id2, err := storeA.EnsureInstanceID(ctx)
	if err != nil || id2 != id1 {
		t.Fatalf("EnsureInstanceID second call = %q, %v; want %q", id2, err, id1)
	}
	// 内部实例标识不得泄露进可变运行配置，也不得触发 unknown_config
	settings, err := storeA.Settings(ctx)
	if err != nil {
		t.Fatalf("Settings: %v", err)
	}
	for k := range settings {
		if strings.Contains(k, "instance") {
			t.Fatalf("Settings leaked internal key %q", k)
		}
	}
	if err := storeA.Close(ctx); err != nil {
		t.Fatal(err)
	}

	// 重启重开仍保持同一 instanceId
	reopened, err := OpenStore(ctx, StoreOptions{Path: dbA})
	if err != nil {
		t.Fatal(err)
	}
	defer reopened.Close(ctx)
	idReopened, err := reopened.EnsureInstanceID(ctx)
	if err != nil || idReopened != id1 {
		t.Fatalf("EnsureInstanceID after reopen = %q, %v; want %q", idReopened, err, id1)
	}

	// 另一独立实例生成不同标识
	storeB, err := OpenStore(ctx, StoreOptions{Path: dbB})
	if err != nil {
		t.Fatal(err)
	}
	defer storeB.Close(ctx)
	idB, err := storeB.EnsureInstanceID(ctx)
	if err != nil {
		t.Fatalf("EnsureInstanceID storeB: %v", err)
	}
	if idB == id1 {
		t.Fatalf("distinct stores collided on instanceId %q", idB)
	}
}

func crashTestMigrations() []Migration {
	return append(DefaultMigrations(), Migration{
		Version: 2,
		Module:  "test",
		Name:    "002_crash_log",
		UpSQL: `
CREATE TABLE crash_log (
	id INTEGER PRIMARY KEY,
	batch TEXT NOT NULL
);
PRAGMA user_version = 2;`,
		DownSQL: `DROP TABLE IF EXISTS crash_log; PRAGMA user_version = 1;`,
	})
}

func TestCrashHelperProcess(t *testing.T) {
	if os.Getenv("EASYMUSIC_CRASH_HELPER") != "1" {
		return
	}
	ctx := context.Background()
	dbPath := os.Getenv("EASYMUSIC_CRASH_DB")
	store, err := OpenStore(ctx, StoreOptions{
		Path:       dbPath,
		Migrations: crashTestMigrations(),
	})
	if err != nil {
		fmt.Fprintf(os.Stderr, "helper open failed: %v\n", err)
		os.Exit(2)
	}

	// 提交 200 条已确认清单（保留活动 WAL）
	if err := store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for i := 1; i <= 200; i++ {
			if _, err := tx.ExecContext(ctx, `INSERT INTO crash_log (id, batch) VALUES (?, 'committed')`, i); err != nil {
				return err
			}
		}
		return nil
	}); err != nil {
		fmt.Fprintf(os.Stderr, "helper commit failed: %v\n", err)
		os.Exit(3)
	}

	fmt.Println("COMMITTED=200")

	// 开启一个未确认批次并停留，等待父进程 SIGKILL
	_ = store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for i := 201; i <= 250; i++ {
			if _, err := tx.ExecContext(ctx, `INSERT INTO crash_log (id, batch) VALUES (?, 'unconfirmed')`, i); err != nil {
				return err
			}
		}
		time.Sleep(10 * time.Second)
		return nil
	})
	os.Exit(0)
}
