package platform

import (
	"context"
	"crypto/rand"
	"database/sql"
	_ "embed"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/platform/queries"
	_ "modernc.org/sqlite"
)

const (
	// ApplicationID 为正式 EasyMusic 数据库的唯一 SQLite application_id（ASCII "EMDB" = 0x454D4442）。
	ApplicationID   = 1162691650
	p0ApplicationID = 1162694704 // P0 实验库标识（"EMP0"），正式服务一律拒绝写入或接管。

	sqliteDriver  = "sqlite"
	sqlitePragmas = "_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)&_pragma=synchronous(FULL)"

	internalSettingPrefix = "_system."
	internalInstanceIDKey = "_system.instance_id"
)

//go:embed sql/001_platform.up.sql
var platformInitUpSQL string

//go:embed sql/001_platform.down.sql
var platformInitDownSQL string

var (
	// ErrWriteQueueFull 表示有界单写者排队已满，调用方应执行回压或稍后重试。
	ErrWriteQueueFull = errors.New("写入队列已满")
	// ErrStoreClosed 表示存储已进入关闭流程，不再接收新事务。
	ErrStoreClosed = errors.New("存储已关闭")
	// ErrSnapshotExists 表示目标快照文件已存在，拒绝覆盖已有备份。
	ErrSnapshotExists = errors.New("快照文件已存在")
	// ErrSettingLocked 表示目标配置已被部署环境或配置文件锁定为只读。
	ErrSettingLocked = errors.New("配置项已被部署锁定，不可修改")
)

// StoreError 表示脱敏后的存储初始化或迁移错误，不泄露宿主机路径或原始 SQLite 细节。
type StoreError struct {
	Code    string
	Message string
	cause   error
}

func (e *StoreError) Error() string {
	return e.Message
}

func (e *StoreError) Unwrap() error {
	return e.cause
}

func (e *StoreError) SanitizedCode() string {
	return e.Code
}

func (e *StoreError) SanitizedMessage() string {
	return e.Message
}

// Migration 描述单个版本化 SQL 迁移及其回退脚本。
type Migration struct {
	Version int
	Module  string
	Name    string
	UpSQL   string
	DownSQL string
}

// DefaultMigrations 返回平台基座内置的版本化迁移列表。
func DefaultMigrations() []Migration {
	return []Migration{
		{
			Version: 1,
			Module:  "platform",
			Name:    "001_platform",
			UpSQL:   platformInitUpSQL,
			DownSQL: platformInitDownSQL,
		},
	}
}

// StoreOptions 控制正式 SQLite 存储的打开、连接池、写队列深度与升级快照行为。
type StoreOptions struct {
	Path          string
	SnapshotDir   string
	Migrations    []Migration
	MaxOpenConns  int
	MaxWriteQueue int
	Logger        *Logger
}

// StoreMetrics 记录单写者写队列的等待、提交、失败、取消和回压统计。
type StoreMetrics struct {
	Committed        uint64 `json:"committed"`
	Failed           uint64 `json:"failed"`
	Cancelled        uint64 `json:"cancelled"`
	Backpressured    uint64 `json:"backpressured"`
	ActiveQueueDepth int64  `json:"activeQueueDepth"`
	MaxQueueDepth    int    `json:"maxQueueDepth"`
	TotalWaitNs      int64  `json:"totalWaitNs"`
	MaxWaitNs        int64  `json:"maxWaitNs"`
}

// StorageStatus 汇总当前数据库引擎、连接参数、版本与完整性核验结果。
type StorageStatus struct {
	Engine        string       `json:"engine"`
	JournalMode   string       `json:"journalMode"`
	Synchronous   int          `json:"synchronous"`
	ForeignKeys   bool         `json:"foreignKeys"`
	BusyTimeoutMs int          `json:"busyTimeoutMs"`
	ApplicationID int          `json:"applicationId"`
	SchemaVersion int          `json:"schemaVersion"`
	Integrity     string       `json:"integrity"`
	Metrics       StoreMetrics `json:"metrics"`
}

// Store 统一管理纯 Go SQLite 连接池、只读事务与有界可取消单写者队列。
type Store struct {
	db            *sql.DB
	path          string
	snapshotDir   string
	schemaVersion int
	migrationTime time.Duration
	lastSnapshot  string
	logger        *Logger

	writerSem     chan struct{}
	queueSem      chan struct{}
	maxWriteQueue int

	closing   chan struct{}
	closed    atomic.Bool
	closeOnce sync.Once

	committed     atomic.Uint64
	failed        atomic.Uint64
	cancelled     atomic.Uint64
	backpressured atomic.Uint64
	activeQueue   atomic.Int64
	totalWaitNs   atomic.Int64
	maxWaitNs     atomic.Int64
}

// OpenStore 打开或首次创建正式 EasyMusic SQLite 数据库。
// 对既有文件先做零写入的 100 字节头部检查，拒绝 P0、未知库与更高版本而不改动任何字节。
func OpenStore(ctx context.Context, opts StoreOptions) (*Store, error) {
	if opts.Path == "" {
		return nil, &StoreError{Code: "store_invalid_path", Message: "数据库路径不能为空"}
	}
	absPath, err := filepath.Abs(opts.Path)
	if err != nil {
		return nil, &StoreError{Code: "store_invalid_path", Message: "数据库路径无效", cause: err}
	}

	migrations := opts.Migrations
	if len(migrations) == 0 {
		migrations = DefaultMigrations()
	}
	migrations, err = normalizeMigrations(migrations)
	if err != nil {
		return nil, err
	}
	targetVersion := migrations[len(migrations)-1].Version

	maxOpen := opts.MaxOpenConns
	if maxOpen <= 0 {
		maxOpen = 6
	}
	maxQueue := opts.MaxWriteQueue
	if maxQueue <= 0 {
		maxQueue = 64
	}
	snapDir := opts.SnapshotDir
	if snapDir == "" {
		snapDir = filepath.Join(filepath.Dir(absPath), "snapshots")
	}

	// 检查既有文件状态：存在时做只读 100 字节头部检查，确保拒绝时不写入任何字节或 WAL/SHM。
	isNew, err := inspectTargetFile(absPath, targetVersion)
	if err != nil {
		return nil, err
	}

	if isNew {
		f, err := os.OpenFile(absPath, os.O_CREATE|os.O_EXCL|os.O_RDWR, 0o600)
		if err != nil {
			return nil, &StoreError{Code: "store_open_failed", Message: "无法创建新数据库文件", cause: err}
		}
		if err := f.Close(); err != nil {
			_ = os.Remove(absPath)
			return nil, &StoreError{Code: "store_open_failed", Message: "无法初始化新数据库文件", cause: err}
		}
	}

	cleanupNewFile := func() {
		if isNew {
			_ = os.Remove(absPath)
			_ = os.Remove(absPath + "-wal")
			_ = os.Remove(absPath + "-shm")
		}
	}

	uri := url.URL{Scheme: "file", Path: absPath, RawQuery: "mode=rw&" + sqlitePragmas}
	db, err := sql.Open(sqliteDriver, uri.String())
	if err != nil {
		cleanupNewFile()
		return nil, &StoreError{Code: "store_open_failed", Message: "无法打开数据库驱动", cause: err}
	}
	db.SetMaxOpenConns(maxOpen)
	db.SetMaxIdleConns(maxOpen)

	store := &Store{
		db:            db,
		path:          absPath,
		snapshotDir:   snapDir,
		logger:        opts.Logger,
		writerSem:     make(chan struct{}, 1),
		queueSem:      make(chan struct{}, 1+maxQueue),
		maxWriteQueue: maxQueue,
		closing:       make(chan struct{}),
	}

	if err := store.initialize(ctx, isNew, migrations, targetVersion); err != nil {
		_ = db.Close()
		cleanupNewFile()
		return nil, err
	}

	return store, nil
}

func normalizeMigrations(in []Migration) ([]Migration, error) {
	out := make([]Migration, len(in))
	copy(out, in)
	sort.Slice(out, func(i, j int) bool { return out[i].Version < out[j].Version })
	for i, m := range out {
		expected := i + 1
		if m.Version != expected || m.Module == "" || m.Name == "" || m.UpSQL == "" || m.DownSQL == "" {
			return nil, &StoreError{Code: "migration_invalid", Message: "迁移版本序列无效或缺少必需的升级/回退脚本"}
		}
	}
	return out, nil
}

// inspectTargetFile 在调用 SQLite 前以纯只读方式校验既有文件的 SQLite 头及未 checkpoint 的 WAL 帧。
func inspectTargetFile(path string, targetVersion int) (isNew bool, err error) {
	info, err := os.Lstat(path)
	if errors.Is(err, os.ErrNotExist) {
		return true, nil
	}
	if err != nil {
		return false, &StoreError{Code: "store_open_failed", Message: "无法检查数据库文件状态", cause: err}
	}
	if !info.Mode().IsRegular() {
		return false, &StoreError{Code: "store_invalid_file", Message: "数据库路径必须指向普通文件"}
	}
	if info.Size() < 100 {
		return false, &StoreError{Code: "store_corrupt", Message: "既有数据库文件不完整或非有效 SQLite 文件"}
	}

	f, err := os.Open(path)
	if err != nil {
		return false, &StoreError{Code: "store_open_failed", Message: "无法读取既有数据库文件", cause: err}
	}
	defer f.Close()

	var hdr [100]byte
	if _, err := io.ReadFull(f, hdr[:]); err != nil {
		return false, &StoreError{Code: "store_corrupt", Message: "无法读取数据库文件头", cause: err}
	}
	if string(hdr[:16]) != "SQLite format 3\x00" {
		return false, &StoreError{Code: "store_corrupt", Message: "既有文件不是有效的 SQLite 数据库"}
	}

	userVer := int(binary.BigEndian.Uint32(hdr[60:64]))
	appID := int(binary.BigEndian.Uint32(hdr[68:72]))

	// 若存在未 checkpoint 的 -wal 文件，以纯只读方式扫描已提交的 1 号页帧覆盖版本号与标识，
	// 防止对 P0 或更高版本活动 WAL 副本触发 SQLite 写操作或创建 -shm 文件。
	if walUserVer, walAppID, ok, err := inspectCommittedWALPage1(path + "-wal"); err != nil {
		return false, &StoreError{Code: "store_corrupt", Message: "无法只读解析既有 WAL 日志", cause: err}
	} else if ok {
		userVer = walUserVer
		appID = walAppID
	}

	switch appID {
	case p0ApplicationID:
		return false, &StoreError{Code: "store_p0_unsupported", Message: "检测到 P0 实验库，正式服务禁止接管或写入"}
	case ApplicationID:
		if userVer > targetVersion {
			return false, &StoreError{Code: "store_version_too_new", Message: "数据库版本高于当前程序支持的版本，已拒绝打开"}
		}
		return false, nil
	default:
		return false, &StoreError{Code: "store_unknown_db", Message: "检测到未知来源的数据库文件，已拒绝打开"}
	}
}

// inspectCommittedWALPage1 纯只读扫描 SQLite WAL 文件中已提交事务的最后一个 1 号页头。
func inspectCommittedWALPage1(walPath string) (userVer int, appID int, found bool, err error) {
	info, err := os.Lstat(walPath)
	if errors.Is(err, os.ErrNotExist) || (err == nil && info.Size() == 0) {
		return 0, 0, false, nil
	}
	if err != nil || !info.Mode().IsRegular() {
		return 0, 0, false, errors.New("invalid wal file")
	}
	if info.Size() < 32 {
		return 0, 0, false, nil
	}

	f, err := os.Open(walPath)
	if err != nil {
		return 0, 0, false, err
	}
	defer f.Close()

	var walHdr [32]byte
	if _, err := io.ReadFull(f, walHdr[:]); err != nil {
		return 0, 0, false, err
	}
	magic := binary.BigEndian.Uint32(walHdr[0:4])
	if magic != 0x377f0682 && magic != 0x377f0683 {
		return 0, 0, false, nil
	}
	pageSize := int(binary.BigEndian.Uint32(walHdr[8:12]))
	if pageSize < 512 || pageSize > 65536 || pageSize&(pageSize-1) != 0 {
		return 0, 0, false, nil
	}
	salt1 := binary.BigEndian.Uint32(walHdr[16:20])
	salt2 := binary.BigEndian.Uint32(walHdr[20:24])

	frame := make([]byte, 24+pageSize)
	var pendingPage1 []byte
	var committedPage1 []byte

	for {
		_, readErr := io.ReadFull(f, frame)
		if errors.Is(readErr, io.EOF) || errors.Is(readErr, io.ErrUnexpectedEOF) {
			break
		}
		if readErr != nil {
			return 0, 0, false, readErr
		}
		fSalt1 := binary.BigEndian.Uint32(frame[8:12])
		fSalt2 := binary.BigEndian.Uint32(frame[12:16])
		if fSalt1 != salt1 || fSalt2 != salt2 {
			// WAL 循环复用时后续帧属于旧代盐值，当前有效日志到此结束。
			break
		}
		pgno := binary.BigEndian.Uint32(frame[0:4])
		dbSize := binary.BigEndian.Uint32(frame[4:8])
		if pgno == 1 && len(frame) >= 24+100 {
			pendingPage1 = append(pendingPage1[:0], frame[24:24+100]...)
		}
		if dbSize > 0 && len(pendingPage1) == 100 {
			committedPage1 = append(committedPage1[:0], pendingPage1...)
		}
	}
	if len(committedPage1) != 100 || string(committedPage1[:16]) != "SQLite format 3\x00" {
		return 0, 0, false, nil
	}
	return int(binary.BigEndian.Uint32(committedPage1[60:64])), int(binary.BigEndian.Uint32(committedPage1[68:72])), true, nil
}

func (s *Store) initialize(ctx context.Context, isNew bool, migrations []Migration, targetVersion int) error {
	if !isNew {
		var appID, userVer int
		if err := s.db.QueryRowContext(ctx, "PRAGMA application_id").Scan(&appID); err != nil {
			return &StoreError{Code: "store_corrupt", Message: "无法校验数据库标识", cause: err}
		}
		if appID == p0ApplicationID {
			return &StoreError{Code: "store_p0_unsupported", Message: "检测到 P0 实验库，正式服务禁止接管或写入"}
		}
		if appID != ApplicationID {
			return &StoreError{Code: "store_unknown_db", Message: "检测到未知来源的数据库文件"}
		}
		if err := s.db.QueryRowContext(ctx, "PRAGMA user_version").Scan(&userVer); err != nil {
			return &StoreError{Code: "store_corrupt", Message: "无法校验数据库结构版本", cause: err}
		}
		if userVer > targetVersion {
			return &StoreError{Code: "store_version_too_new", Message: "数据库版本高于当前程序支持的版本，已拒绝打开"}
		}
		if userVer < 1 {
			return &StoreError{Code: "store_corrupt", Message: "既有数据库版本号无效"}
		}

		// 确保 WAL 模式可用并核验连接参数
		var journal string
		if err := s.db.QueryRowContext(ctx, "PRAGMA journal_mode=WAL").Scan(&journal); err != nil || journal != "wal" {
			return &StoreError{Code: "store_wal_unavailable", Message: "SQLite WAL 模式不可用", cause: err}
		}
		if err := s.VerifyConnectionPragmas(ctx, 1); err != nil {
			return err
		}

		// 校验 schema_migrations 记录与 user_version 一致
		recordedRows, err := queries.New(s.db).ListMigrations(ctx)
		if err != nil {
			return &StoreError{Code: "store_corrupt", Message: "无法核验迁移元数据表", cause: err}
		}
		recorded := 0
		if len(recordedRows) > 0 {
			recorded = int(recordedRows[len(recordedRows)-1].Version)
		}
		if recorded != userVer {
			return &StoreError{Code: "store_corrupt", Message: "数据库迁移记录与结构版本不一致"}
		}

		if userVer == targetVersion {
			s.schemaVersion = userVer
			s.logger.StorageEvent("open", "ok", s.schemaVersion, 0)
			return nil
		}

		// 存在待升级版本：先创建并校验升级前一致快照，再逐版本事务升级。
		migStart := time.Now()
		if err := os.MkdirAll(s.snapshotDir, 0o700); err != nil {
			return &StoreError{Code: "snapshot_failed", Message: "无法创建升级前快照目录", cause: err}
		}
		snapName := fmt.Sprintf("pre-upgrade-v%d-to-v%d-%s.db", userVer, targetVersion, time.Now().UTC().Format("20060102T150405.000000000Z"))
		snapPath := filepath.Join(s.snapshotDir, snapName)
		if err := s.Snapshot(ctx, snapPath); err != nil {
			return &StoreError{Code: "snapshot_failed", Message: "升级前创建一致快照失败，已停止升级", cause: err}
		}
		s.lastSnapshot = snapPath

		if err := s.applyMigrations(ctx, migrations[userVer:]); err != nil {
			s.logger.StorageEvent("upgrade", "migration_failed", userVer, time.Since(migStart))
			return err
		}
		if err := s.checkpointHeader(ctx); err != nil {
			return err
		}
		s.schemaVersion = targetVersion
		s.migrationTime = time.Since(migStart)
		s.logger.StorageEvent("upgrade", "ok", s.schemaVersion, s.migrationTime)
		return nil
	}

	// 首次创建空白库：先在默认回滚日志模式下提交初始迁移，确保主文件第 1 页原子写入 application_id 与 user_version，再切换 WAL。
	migStart := time.Now()
	if err := s.applyMigrations(ctx, migrations); err != nil {
		return err
	}
	var journal string
	if err := s.db.QueryRowContext(ctx, "PRAGMA journal_mode=WAL").Scan(&journal); err != nil || journal != "wal" {
		return &StoreError{Code: "store_wal_unavailable", Message: "SQLite WAL 模式不可用", cause: err}
	}
	if err := s.checkpointHeader(ctx); err != nil {
		return err
	}
	if err := s.VerifyConnectionPragmas(ctx, 1); err != nil {
		return err
	}
	s.schemaVersion = targetVersion
	s.migrationTime = time.Since(migStart)
	s.logger.StorageEvent("init", "ok", s.schemaVersion, s.migrationTime)
	return nil
}

func (s *Store) applyMigrations(ctx context.Context, list []Migration) error {
	for _, m := range list {
		tx, err := s.db.BeginTx(ctx, nil)
		if err != nil {
			return &StoreError{Code: "migration_failed", Message: "无法开启数据库迁移事务", cause: err}
		}
		if _, err := tx.ExecContext(ctx, m.UpSQL); err != nil {
			_ = tx.Rollback()
			return &StoreError{Code: "migration_failed", Message: "数据库迁移执行失败，已回滚并停止写入", cause: err}
		}
		if _, err := tx.ExecContext(ctx, fmt.Sprintf("PRAGMA application_id = %d", ApplicationID)); err != nil {
			_ = tx.Rollback()
			return &StoreError{Code: "migration_failed", Message: "设置数据库标识失败", cause: err}
		}
		if _, err := tx.ExecContext(ctx, fmt.Sprintf("PRAGMA user_version = %d", m.Version)); err != nil {
			_ = tx.Rollback()
			return &StoreError{Code: "migration_failed", Message: "更新数据库结构版本失败", cause: err}
		}
		if err := queries.New(tx).RecordMigration(ctx, queries.RecordMigrationParams{
			Version:   int64(m.Version),
			Module:    m.Module,
			Name:      m.Name,
			AppliedAt: time.Now().UTC().Format(time.RFC3339Nano),
		}); err != nil {
			_ = tx.Rollback()
			return &StoreError{Code: "migration_failed", Message: "记录迁移版本元数据失败", cause: err}
		}
		if err := tx.Commit(); err != nil {
			_ = tx.Rollback()
			return &StoreError{Code: "migration_failed", Message: "提交数据库迁移事务失败", cause: err}
		}
	}
	return nil
}

func (s *Store) checkpointHeader(ctx context.Context) error {
	var busy, logFrames, checkpointed int
	if err := s.db.QueryRowContext(ctx, "PRAGMA wal_checkpoint(TRUNCATE)").Scan(&busy, &logFrames, &checkpointed); err != nil {
		return &StoreError{Code: "store_open_failed", Message: "无法同步数据库文件头", cause: err}
	}
	return nil
}

// SchemaVersion 返回当前已生效的数据库版本号。
func (s *Store) SchemaVersion() int {
	return s.schemaVersion
}

// MigrationDuration 返回启动阶段初始化或升级耗时（独立计时）。
func (s *Store) MigrationDuration() time.Duration {
	return s.migrationTime
}

// LastPreUpgradeSnapshot 返回本次启动执行升级前生成的快照路径（未升级时为空）。
func (s *Store) LastPreUpgradeSnapshot() string {
	return s.lastSnapshot
}

// VerifyConnectionPragmas 从连接池同时借出 count 条连接并逐连接核验 WAL、FULL 同步、外键与 5000 ms 忙等待。
func (s *Store) VerifyConnectionPragmas(ctx context.Context, count int) error {
	if count < 1 {
		count = 1
	}
	conns := make([]*sql.Conn, 0, count)
	defer func() {
		for _, c := range conns {
			_ = c.Close()
		}
	}()
	for i := 0; i < count; i++ {
		conn, err := s.db.Conn(ctx)
		if err != nil {
			return &StoreError{Code: "store_pragma_invalid", Message: "无法获取数据库连接核验参数", cause: err}
		}
		conns = append(conns, conn)

		var journal string
		var syncMode, fk, busyMs, appID int
		if err := conn.QueryRowContext(ctx, "PRAGMA journal_mode").Scan(&journal); err != nil || journal != "wal" {
			return &StoreError{Code: "store_pragma_invalid", Message: "数据库连接未启用 WAL 模式", cause: err}
		}
		if err := conn.QueryRowContext(ctx, "PRAGMA synchronous").Scan(&syncMode); err != nil || syncMode != 2 {
			return &StoreError{Code: "store_pragma_invalid", Message: "数据库连接未启用 FULL 同步", cause: err}
		}
		if err := conn.QueryRowContext(ctx, "PRAGMA foreign_keys").Scan(&fk); err != nil || fk != 1 {
			return &StoreError{Code: "store_pragma_invalid", Message: "数据库连接未启用外键约束", cause: err}
		}
		if err := conn.QueryRowContext(ctx, "PRAGMA busy_timeout").Scan(&busyMs); err != nil || busyMs != 5000 {
			return &StoreError{Code: "store_pragma_invalid", Message: "数据库连接忙等待未配置为 5000 ms", cause: err}
		}
		if err := conn.QueryRowContext(ctx, "PRAGMA application_id").Scan(&appID); err != nil || appID != ApplicationID {
			return &StoreError{Code: "store_pragma_invalid", Message: "数据库连接应用标识不匹配", cause: err}
		}
	}
	return nil
}

// ReadTx 在只读事务中执行查询，可与单写者并发运行而不进入写队列。
func (s *Store) ReadTx(ctx context.Context, fn func(ctx context.Context, tx *sql.Tx) error) error {
	if s.closed.Load() {
		return ErrStoreClosed
	}
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := fn(ctx, tx); err != nil {
		return err
	}
	return tx.Commit()
}

// WriteTx 通过有界可取消的单写者队列串行执行短写事务。
// 队列满时立即返回 ErrWriteQueueFull；排队期间取消的请求保证不进入 SQLite；回调失败时整笔回滚。
func (s *Store) WriteTx(ctx context.Context, fn func(ctx context.Context, tx *sql.Tx) error) error {
	if err := ctx.Err(); err != nil {
		s.cancelled.Add(1)
		return err
	}
	if s.closed.Load() {
		return ErrStoreClosed
	}

	// 1. 占用有界排队名额（1 个活跃写者 + maxWriteQueue 个排队者）
	select {
	case s.queueSem <- struct{}{}:
		defer func() { <-s.queueSem }()
	default:
		s.backpressured.Add(1)
		return ErrWriteQueueFull
	}

	// 2. 等待唯一活跃写者槽位，记录排队耗时并支持取消与关闭中断
	start := time.Now()
	s.activeQueue.Add(1)
	var acquired bool
	select {
	case s.writerSem <- struct{}{}:
		acquired = true
		s.activeQueue.Add(-1)
		s.recordWait(time.Since(start).Nanoseconds())
	case <-ctx.Done():
		s.activeQueue.Add(-1)
		s.cancelled.Add(1)
		return ctx.Err()
	case <-s.closing:
		s.activeQueue.Add(-1)
		return ErrStoreClosed
	}
	if acquired {
		defer func() { <-s.writerSem }()
	}

	// 获得锁后再次检查上下文与关闭状态，防止 select 随机选中已取消请求导致落库。
	if err := ctx.Err(); err != nil {
		s.cancelled.Add(1)
		return err
	}
	if s.closed.Load() {
		return ErrStoreClosed
	}

	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		s.failed.Add(1)
		return err
	}
	committed := false
	defer func() {
		if !committed {
			_ = tx.Rollback()
		}
	}()

	if err := fn(ctx, tx); err != nil {
		if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
			s.cancelled.Add(1)
		} else {
			s.failed.Add(1)
		}
		return err
	}
	if err := ctx.Err(); err != nil {
		s.cancelled.Add(1)
		return err
	}
	if err := tx.Commit(); err != nil {
		s.failed.Add(1)
		return err
	}
	committed = true
	s.committed.Add(1)
	return nil
}

func (s *Store) recordWait(waitNs int64) {
	if waitNs < 0 {
		waitNs = 0
	}
	s.totalWaitNs.Add(waitNs)
	for {
		prev := s.maxWaitNs.Load()
		if waitNs <= prev || s.maxWaitNs.CompareAndSwap(prev, waitNs) {
			break
		}
	}
}

// Metrics 返回写队列实时统计快照。
func (s *Store) Metrics() StoreMetrics {
	return StoreMetrics{
		Committed:        s.committed.Load(),
		Failed:           s.failed.Load(),
		Cancelled:        s.cancelled.Load(),
		Backpressured:    s.backpressured.Load(),
		ActiveQueueDepth: s.activeQueue.Load(),
		MaxQueueDepth:    s.maxWriteQueue,
		TotalWaitNs:      s.totalWaitNs.Load(),
		MaxWaitNs:        s.maxWaitNs.Load(),
	}
}

// Settings 通过只读事务读取全部后台持久化可变运行配置（排除内部系统元数据键）。
func (s *Store) Settings(ctx context.Context) (map[string]string, error) {
	out := make(map[string]string)
	err := s.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListSettings(ctx)
		if err != nil {
			return err
		}
		for _, row := range rows {
			if strings.HasPrefix(row.Key, internalSettingPrefix) {
				continue
			}
			out[row.Key] = row.Value
		}
		return nil
	})
	return out, err
}

// EnsureInstanceID 读取或原子初始化当前服务器实例的稳定不透明标识（写入 platform_settings，不新增表结构）。
func (s *Store) EnsureInstanceID(ctx context.Context) (string, error) {
	var existing string
	err := s.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		err := tx.QueryRowContext(ctx, `SELECT value FROM platform_settings WHERE key = ?`, internalInstanceIDKey).Scan(&existing)
		if errors.Is(err, sql.ErrNoRows) {
			return nil
		}
		return err
	})
	if err != nil {
		return "", err
	}
	if strings.TrimSpace(existing) != "" {
		return existing, nil
	}

	var raw [16]byte
	if _, err := rand.Read(raw[:]); err != nil {
		return "", err
	}
	candidate := "em_" + hex.EncodeToString(raw[:])

	var resolved string
	err = s.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(
			ctx,
			`INSERT OR IGNORE INTO platform_settings (key, value, updated_at) VALUES (?, ?, ?)`,
			internalInstanceIDKey,
			candidate,
			time.Now().UTC().Format(time.RFC3339Nano),
		); err != nil {
			return err
		}
		return tx.QueryRowContext(ctx, `SELECT value FROM platform_settings WHERE key = ?`, internalInstanceIDKey).Scan(&resolved)
	})
	if err != nil {
		return "", err
	}
	return resolved, nil
}

// UpsertSetting 校验键与锁定状态后持久化单个可变业务配置。
func (s *Store) UpsertSetting(ctx context.Context, key, value string, activeCfg *Config) error {
	if !IsMutableSettingKey(key) {
		return &ConfigError{Code: "unknown_config", Message: "存在未知或不可变配置项"}
	}
	if activeCfg != nil && activeCfg.IsLocked(key) {
		return ErrSettingLocked
	}
	if err := ValidateSettingValue(key, value); err != nil {
		return err
	}
	return s.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).UpsertSetting(ctx, queries.UpsertSettingParams{
			Key:       key,
			Value:     value,
			UpdatedAt: time.Now().UTC().Format(time.RFC3339Nano),
		})
	})
}

// Snapshot 使用 VACUUM INTO 写入同目录临时文件、核验完整性后以硬链接原子发布，绝不覆盖既有快照。
func (s *Store) Snapshot(ctx context.Context, destPath string) error {
	if s.closed.Load() {
		return ErrStoreClosed
	}
	absDest, err := filepath.Abs(destPath)
	if err != nil {
		return err
	}
	dir := filepath.Dir(absDest)
	tmpDir, err := os.MkdirTemp(dir, ".easymusic-snapshot-*")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmpDir)
	tmpPath := filepath.Join(tmpDir, "snapshot.db")

	if _, err := s.db.ExecContext(ctx, "VACUUM INTO ?", tmpPath); err != nil {
		return err
	}
	if err := os.Chmod(tmpPath, 0o600); err != nil {
		return err
	}
	if err := verifyStandaloneIntegrity(ctx, tmpPath); err != nil {
		return err
	}
	if err := os.Link(tmpPath, absDest); err != nil {
		if errors.Is(err, os.ErrExist) {
			return ErrSnapshotExists
		}
		return err
	}
	return nil
}

func verifyStandaloneIntegrity(ctx context.Context, path string) error {
	uri := url.URL{Scheme: "file", Path: path, RawQuery: "mode=ro&immutable=1"}
	db, err := sql.Open(sqliteDriver, uri.String())
	if err != nil {
		return err
	}
	defer db.Close()

	var result string
	if err := db.QueryRowContext(ctx, "PRAGMA integrity_check").Scan(&result); err != nil || result != "ok" {
		return &StoreError{Code: "snapshot_corrupt", Message: "快照完整性校验未通过", cause: err}
	}
	return nil
}

// IntegrityCheck 对当前数据库执行 PRAGMA integrity_check 与 foreign_key_check。
func (s *Store) IntegrityCheck(ctx context.Context) error {
	if s.closed.Load() {
		return ErrStoreClosed
	}
	var result string
	if err := s.db.QueryRowContext(ctx, "PRAGMA integrity_check").Scan(&result); err != nil || result != "ok" {
		return &StoreError{Code: "store_corrupt", Message: "数据库完整性校验未通过", cause: err}
	}
	rows, err := s.db.QueryContext(ctx, "PRAGMA foreign_key_check")
	if err != nil {
		return &StoreError{Code: "store_corrupt", Message: "数据库外键完整性校验失败", cause: err}
	}
	defer rows.Close()
	if rows.Next() {
		return &StoreError{Code: "store_corrupt", Message: "数据库存在外键完整性违规"}
	}
	return rows.Err()
}

// Ping 执行轻量只读探针，用于运行时就绪检查。
func (s *Store) Ping(ctx context.Context) error {
	if s.closed.Load() {
		return ErrStoreClosed
	}
	var ok int
	return s.db.QueryRowContext(ctx, "SELECT 1").Scan(&ok)
}

// Status 返回当前数据库的连接参数、完整性与写队列指标。
func (s *Store) Status(ctx context.Context) (StorageStatus, error) {
	var st StorageStatus
	if s.closed.Load() {
		return st, ErrStoreClosed
	}
	var fk int
	if err := s.db.QueryRowContext(ctx, "SELECT sqlite_version()").Scan(&st.Engine); err != nil {
		return st, err
	}
	if err := s.db.QueryRowContext(ctx, "PRAGMA journal_mode").Scan(&st.JournalMode); err != nil {
		return st, err
	}
	if err := s.db.QueryRowContext(ctx, "PRAGMA synchronous").Scan(&st.Synchronous); err != nil {
		return st, err
	}
	if err := s.db.QueryRowContext(ctx, "PRAGMA foreign_keys").Scan(&fk); err != nil {
		return st, err
	}
	st.ForeignKeys = fk == 1
	if err := s.db.QueryRowContext(ctx, "PRAGMA busy_timeout").Scan(&st.BusyTimeoutMs); err != nil {
		return st, err
	}
	if err := s.db.QueryRowContext(ctx, "PRAGMA application_id").Scan(&st.ApplicationID); err != nil {
		return st, err
	}
	if err := s.db.QueryRowContext(ctx, "PRAGMA user_version").Scan(&st.SchemaVersion); err != nil {
		return st, err
	}
	if err := s.db.QueryRowContext(ctx, "PRAGMA integrity_check").Scan(&st.Integrity); err != nil {
		return st, err
	}
	st.Metrics = s.Metrics()
	return st, nil
}

// Close 停止接收新写入，在 ctx 时限内等待当前写事务收尾并关闭连接池。
func (s *Store) Close(ctx context.Context) error {
	var closeErr error
	s.closeOnce.Do(func() {
		s.closed.Store(true)
		close(s.closing)
		var drainErr error
		select {
		case s.writerSem <- struct{}{}:
			defer func() { <-s.writerSem }()
		case <-ctx.Done():
			drainErr = ctx.Err()
		}
		closeErr = errors.Join(drainErr, s.db.Close())
	})
	return closeErr
}
