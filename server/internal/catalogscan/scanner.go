package catalogscan

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

type Scanner struct {
	store   *platform.Store
	config  platform.BootstrapConfig
	managed []string
	logger  *platform.Logger
	mu      sync.Mutex
	active  map[string]context.CancelFunc
}

// StartScanner 只领取已持久化的任务。存在检查点时重新核对来源与候选文件，再继续采集。
func StartScanner(ctx context.Context, store *platform.Store, cfg *platform.Config, logger *platform.Logger) (*Scanner, func(), error) {
	b := cfg.Bootstrap
	c := &Scanner{store: store, config: b, logger: logger, active: make(map[string]context.CancelFunc),
		managed: []string{b.DataDir, filepath.Dir(b.DBPath), b.BackupDir, b.CacheDir, b.TempDir}}
	if err := store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(ctx, `UPDATE catalog_scans SET state='queued'
 WHERE state='running' AND EXISTS(SELECT 1 FROM catalog_scan_files WHERE scan_id=id)`); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, `UPDATE catalog_scans SET
 state=CASE WHEN state='canceling' THEN 'canceled' ELSE 'failed' END,
 reason=CASE WHEN state='running' THEN 'interrupted' END
 WHERE state IN ('running','canceling')`); err != nil {
			return err
		}
		_, err := tx.ExecContext(ctx, `DELETE FROM catalog_scan_files WHERE scan_id IN (
 SELECT id FROM catalog_scans WHERE state<>'queued');
 DELETE FROM catalog_scan_covers WHERE scan_id IN (SELECT id FROM catalog_scans WHERE state<>'queued')`)
		return err
	}); err != nil {
		return nil, nil, err
	}
	lifetime, stop := context.WithCancel(context.Background())
	var workers sync.WaitGroup
	for range cfg.Runtime.ScanMaxConcurrency {
		workers.Go(func() { c.worker(lifetime) })
	}
	return c, func() { stop(); workers.Wait() }, nil
}

func newScan(source, mode string) contract.CatalogScan {
	return contract.CatalogScan{ID: rand.Text(), SourceID: source, Mode: mode, State: "queued", Findings: []contract.CatalogScanFinding{}}
}

func insertScan(ctx context.Context, tx *sql.Tx, job contract.CatalogScan) error {
	return queries.New(tx).EnqueueScan(ctx, queries.EnqueueScanParams{
		ID: job.ID, SourceID: job.SourceID, Mode: job.Mode,
	})
}

func (c *Scanner) queue(ctx context.Context, source, mode string) (contract.CatalogScan, error) {
	job := newScan(source, mode)
	err := c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := readSource(ctx, tx, source); err != nil {
			return err
		}
		var busy bool
		if err := tx.QueryRowContext(ctx, `SELECT EXISTS(SELECT 1 FROM catalog_scans
 WHERE source_id=? AND state IN ('queued','running','canceling'))`, source).Scan(&busy); err != nil {
			return err
		}
		if busy {
			return errBusy
		}
		return insertScan(ctx, tx, job)
	})
	return job, err
}

func readScan(ctx context.Context, tx *sql.Tx, id string) (contract.CatalogScan, error) {
	row, err := queries.New(tx).ReadScanJob(ctx, id)
	if err != nil {
		return contract.CatalogScan{}, err
	}
	job := contract.CatalogScan{Findings: []contract.CatalogScanFinding{}}
	if err := json.Unmarshal([]byte(row.Progress), &job); err != nil {
		return job, err
	}
	job.ID, job.SourceID, job.Mode, job.State = row.ID, row.SourceID, row.Mode, row.State
	job.Reason = nil
	if row.Reason.Valid {
		job.Reason = &row.Reason.String
	}
	return job, nil
}

func (c *Scanner) cancel(ctx context.Context, id string) (contract.CatalogScan, error) {
	var job contract.CatalogScan
	err := c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		job, err = readScan(ctx, tx, id)
		if err != nil {
			return err
		}
		switch job.State {
		case "queued":
			job.State = "canceled"
			if err := clearCandidates(ctx, tx, id); err != nil {
				return err
			}
		case "running", "canceling":
			job.State = "canceling"
		default:
			return errBusy
		}
		_, err = tx.ExecContext(ctx, "UPDATE catalog_scans SET state=? WHERE id=?", job.State, id)
		return err
	})
	if err == nil {
		c.mu.Lock()
		if stop := c.active[id]; stop != nil {
			stop()
		}
		c.mu.Unlock()
	}
	return job, err
}

func (c *Scanner) worker(ctx context.Context) {
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	for ctx.Err() == nil {
		job, err := c.claim(ctx)
		if err == nil {
			c.run(ctx, job)
			continue
		}
		select {
		case <-ctx.Done():
		case <-tick.C:
		}
	}
}

func (c *Scanner) claim(ctx context.Context) (contract.CatalogScan, error) {
	var id string
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		id, err = queries.New(tx).NextQueuedScan(ctx)
		return err
	})
	var job contract.CatalogScan
	if err != nil {
		return job, err
	}
	err = c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		job, err = readScan(ctx, tx, id)
		if err != nil {
			return err
		}
		if job.State != "queued" {
			return errBusy
		}
		job.State = "running"
		_, err = tx.ExecContext(ctx, "UPDATE catalog_scans SET state='running' WHERE id=?", id)
		return err
	})
	return job, err
}

func (c *Scanner) run(lifetime context.Context, job contract.CatalogScan) {
	ctx, cancel := context.WithCancel(lifetime)
	c.mu.Lock()
	c.active[job.ID] = cancel
	c.mu.Unlock()
	defer func() {
		cancel()
		c.mu.Lock()
		delete(c.active, job.ID)
		c.mu.Unlock()
	}()

	reason := c.collect(ctx, &job)
	if lifetime.Err() != nil {
		return
	}
	if ctx.Err() != nil {
		reason = "interrupted"
	}
	if reason == "" || reason == "file_errors" {
		if err := c.finish(ctx, job, reason, true); err == nil {
			return
		}
		reason = "commit_failed"
	}
	if lifetime.Err() != nil {
		return
	}
	// 保存最后一份进度与取消状态，即使工作上下文已经结束。
	final, stop := context.WithTimeout(context.Background(), 3*time.Second)
	defer stop()
	for final.Err() == nil {
		if err := c.finish(final, job, reason, false); err == nil {
			return
		}
		select {
		case <-final.Done():
		case <-time.After(100 * time.Millisecond):
		}
	}
	c.logger.ModuleEvent("catalog", "scan_finalize", "failed", "storage")
}

type scanCandidate struct {
	name, fileKey, digest, track, embedded, override string
	covers                                           []scanCover
}

func (c *Scanner) collect(ctx context.Context, job *contract.CatalogScan) string {
	var source scanSource
	old := make(map[string]string)
	staged := make(map[string]string)
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		current, err := readScan(ctx, tx, job.ID)
		if err != nil {
			return err
		}
		if current.State != "running" {
			return context.Canceled
		}
		source, err = readSource(ctx, tx, job.SourceID)
		if err != nil {
			return err
		}
		rows, err := tx.QueryContext(ctx, `SELECT path,digest,0 FROM catalog_copies WHERE source_id=?
 UNION ALL SELECT path,digest,1 FROM catalog_scan_files WHERE scan_id=?`, job.SourceID, job.ID)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var path, digest string
			var pending bool
			if err := rows.Scan(&path, &digest, &pending); err != nil {
				return err
			}
			if pending {
				staged[path] = digest
			} else {
				old[path] = digest
			}
		}
		return rows.Err()
	})
	if err != nil {
		return "storage"
	}

	root, err := c.verifiedRoot(source)
	if err != nil {
		return "source_unavailable"
	}
	defer root.Close()

	if len(staged) > 0 {
		// 只复用已持久化且摘要仍一致的解析结果。重新遍历可补全未提交进度。
		job.Files, job.Unique, job.Duplicates = 0, 0, 0
		job.Unsupported, job.Errors, job.LyricsWarnings = 0, 0, 0
		job.Checkpoint, job.Findings = nil, []contract.CatalogScanFinding{}
	}

	batch := make([]scanCandidate, 0, 16)
	seen := make(map[string]bool)
	media := scanMedia{ffmpeg: c.config.FFmpegPath, ffprobe: c.config.FFprobePath}
	// 增量更新歌词时允许工具临时缺失，遇到确实需要解析的文件时才报告。
	_, ffmpegErr := exec.LookPath(media.ffmpeg)
	_, ffprobeErr := exec.LookPath(media.ffprobe)
	last := time.Now()
	entries, coverBytes := 0, 0
	err = fs.WalkDir(root.FS(), ".", func(name string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		if name == "." || name == source.probe {
			return nil
		}
		if !utf8.ValidString(name) {
			job.Errors++
			noteScan(job, "invalid_name", name)
			if d.IsDir() {
				return fs.SkipDir
			}
			return nil
		}
		switch {
		case d.Type()&fs.ModeSymlink != 0:
			switch strings.ToLower(filepath.Ext(name)) {
			case ".lrc", ".png", ".jpg", ".jpeg":
				// 配套文件由对应音频项独立拒绝并报告。
			default:
				job.Errors++
				noteScan(job, "symlink", name)
			}
		case d.IsDir():
			if reserved(d.Name()) {
				return fs.SkipDir
			}
			return nil
		case !d.Type().IsRegular():
			return nil
		default:
			ext := strings.ToLower(filepath.Ext(name))
			kind, supported := scanFormats[ext]
			if !supported {
				switch ext {
				case ".lrc", ".png", ".jpg", ".jpeg":
					return nil
				}
				job.Unsupported++
				noteScan(job, "unsupported", name)
				break
			}
			job.Files++
			key := fileKey(job.SourceID, name)
			job.Checkpoint = &key
			cached := old[name]
			if job.Mode == "full" {
				cached = ""
			}
			prior := staged[name]
			item, parsed, warnings, err := media.read(ctx, root, name, kind, cached, prior, ffmpegErr == nil && ffprobeErr == nil)
			if prior != "" && err != nil {
				noteScan(job, "input_changed", name)
				return errScanInput
			}
			delete(staged, name)
			if parsed {
				job.Parsed++
			}
			if errors.Is(err, errScanTools) {
				return errScanTools
			}
			if err != nil {
				job.Errors++
				noteScan(job, "audio_error", name)
				break
			}
			for _, warning := range warnings {
				if warning == "lyrics_warning" {
					job.LyricsWarnings++
				}
				noteScan(job, warning, name)
			}
			item.fileKey = key
			batch = append(batch, item)
			for _, cover := range item.covers {
				coverBytes += len(cover.data)
			}
			// 缓存项的曲目 ID 在写入候选时从已发布副本读取。
		}
		entries++
		if entries >= 16 || coverBytes >= 8<<20 || time.Since(last) >= time.Second {
			if err := c.checkpoint(ctx, job, batch, seen); err != nil {
				return err
			}
			clear(batch)
			batch = batch[:0]
			last, entries, coverBytes = time.Now(), 0, 0
		}
		return nil
	})
	switch {
	case errors.Is(err, errScanTools):
		return "tools_unavailable"
	case errors.Is(err, errScanInput):
		return "input_changed"
	case err != nil:
		return "scan_incomplete"
	case len(staged) != 0:
		return "input_changed"
	case c.checkpoint(ctx, job, batch, seen) != nil:
		return "scan_incomplete"
	}
	final, err := c.verifiedRoot(source)
	if err != nil {
		return "source_unavailable"
	}
	final.Close()
	if job.Errors > 0 {
		return "file_errors"
	}
	if job.Unique == 0 && len(old) != 0 {
		return "empty_source"
	}
	return ""
}

func (c *Scanner) verifiedRoot(source scanSource) (*os.Root, error) {
	root, identity, err := c.openSource(source.path)
	if err != nil {
		return nil, err
	}
	if probe, err := source.checkProbe(root); identity != source.identity || err != nil || probe != source.probeDigest {
		root.Close()
		return nil, errSource
	}
	return root, nil
}

func fileKey(source, path string) string {
	return digestBytes([]byte(source + "\x00" + path))
}

func noteScan(job *contract.CatalogScan, code, name string) {
	if len(job.Findings) < 100 {
		job.Findings = append(job.Findings, contract.CatalogScanFinding{Code: code, FileKey: fileKey(job.SourceID, name)})
	}
}

func (c *Scanner) checkpoint(ctx context.Context, job *contract.CatalogScan, batch []scanCandidate, seen map[string]bool) error {
	return c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var state string
		if err := tx.QueryRowContext(ctx, "SELECT state FROM catalog_scans WHERE id=?", job.ID).Scan(&state); err != nil {
			return err
		}
		if state != "running" {
			return context.Canceled
		}
		cached, err := cachedCandidates(ctx, tx, job, batch)
		if err != nil {
			return err
		}
		for _, item := range batch {
			if item.track == "" {
				old, ok := cached[item.name]
				if !ok || old.digest != item.digest {
					return errSource
				}
				item.track, item.embedded = old.track, old.embedded
			}
			for _, cover := range item.covers {
				if _, err := tx.ExecContext(ctx, "INSERT OR IGNORE INTO catalog_scan_covers(scan_id,id,mime,content) VALUES(?,?,?,?)",
					job.ID, cover.id, cover.mime, cover.data); err != nil {
					return err
				}
			}
			if _, err := tx.ExecContext(ctx, `INSERT INTO catalog_scan_files
 VALUES(?,?,?,?,?,?,json_patch(?,?))
 ON CONFLICT(scan_id,path) DO UPDATE SET digest=excluded.digest, track_id=excluded.track_id,
 embedded=excluded.embedded, metadata=excluded.metadata`, job.ID, item.name, item.fileKey, item.digest,
				item.track, item.embedded, item.embedded, item.override); err != nil {
				return err
			}
			if seen[item.track] {
				job.Duplicates++
				noteScan(job, "duplicate", item.name)
			} else {
				seen[item.track] = true
				job.Unique++
			}
		}
		progress, err := json.Marshal(job)
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx, "UPDATE catalog_scans SET progress=? WHERE id=?", string(progress), job.ID)
		return err
	})
}

func cachedCandidates(ctx context.Context, tx *sql.Tx, job *contract.CatalogScan, batch []scanCandidate) (map[string]scanCandidate, error) {
	var paths []string
	for _, item := range batch {
		if item.track == "" {
			paths = append(paths, item.name)
		}
	}
	if len(paths) == 0 {
		return nil, nil
	}
	wanted, err := json.Marshal(paths)
	if err != nil {
		return nil, err
	}
	rows, err := tx.QueryContext(ctx, `WITH wanted AS (SELECT value FROM json_each(?))
 SELECT path,digest,track_id,embedded FROM wanted JOIN catalog_copies ON path=value WHERE source_id=?
 UNION ALL
 SELECT path,digest,track_id,embedded FROM wanted JOIN catalog_scan_files ON path=value WHERE scan_id=?`,
		string(wanted), job.SourceID, job.ID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := make(map[string]scanCandidate, len(paths))
	for rows.Next() {
		var item scanCandidate
		if err := rows.Scan(&item.name, &item.digest, &item.track, &item.embedded); err != nil {
			return nil, err
		}
		items[item.name] = item
	}
	return items, rows.Err()
}

// 只有完整、可核实且无错误的扫描才清理缺失。有效项与任务终态通过同一事务发布。
func (c *Scanner) finish(ctx context.Context, job contract.CatalogScan, reason string, publish bool) error {
	progress, err := json.Marshal(job)
	if err != nil {
		return err
	}
	return c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var state string
		if err := tx.QueryRowContext(ctx, "SELECT state FROM catalog_scans WHERE id=?", job.ID).Scan(&state); err != nil {
			return err
		}
		result, why := "failed", reason
		if state == "canceling" {
			result, why, publish = "canceled", "", false
		} else if publish {
			if _, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO catalog_covers
 SELECT id,mime,content FROM catalog_scan_covers WHERE scan_id=?`, job.ID); err != nil {
				return err
			}
			if _, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO catalog_tracks
 SELECT DISTINCT track_id FROM catalog_scan_files WHERE scan_id=?`, job.ID); err != nil {
				return err
			}
			if _, err := tx.ExecContext(ctx, `INSERT INTO catalog_copies
 SELECT ?,path,file_key,digest,track_id,embedded,metadata FROM catalog_scan_files WHERE scan_id=?
 ON CONFLICT(source_id,path) DO UPDATE SET file_key=excluded.file_key,digest=excluded.digest,
 track_id=excluded.track_id,embedded=excluded.embedded,metadata=excluded.metadata`, job.SourceID, job.ID); err != nil {
				return err
			}
			if reason == "" {
				if _, err := tx.ExecContext(ctx, `DELETE FROM catalog_copies WHERE source_id=? AND NOT EXISTS
 (SELECT 1 FROM catalog_scan_files WHERE scan_id=? AND path=catalog_copies.path)`, job.SourceID, job.ID); err != nil {
					return err
				}
				result = "completed"
			}
		}
		if err := clearCandidates(ctx, tx, job.ID); err != nil {
			return err
		}
		_, err := tx.ExecContext(ctx, "UPDATE catalog_scans SET state=?,reason=nullif(?,''),progress=? WHERE id=?",
			result, why, string(progress), job.ID)
		return err
	})
}

func clearCandidates(ctx context.Context, tx *sql.Tx, id string) error {
	if _, err := tx.ExecContext(ctx, "DELETE FROM catalog_scan_covers WHERE scan_id=?", id); err != nil {
		return err
	}
	_, err := tx.ExecContext(ctx, "DELETE FROM catalog_scan_files WHERE scan_id=?", id)
	return err
}
