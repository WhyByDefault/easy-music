package catalogscan

import (
	"context"
	"crypto/rand"
	"database/sql"
	_ "embed"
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
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/recover_scans.sql
var recoverScansSQL string

//go:embed sql/cached_candidates.sql
var cachedCandidatesSQL string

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
		_, err := tx.ExecContext(ctx, recoverScansSQL)
		return err
	}); err != nil {
		return nil, nil, err
	}
	lifetime, stop := context.WithCancel(context.Background())
	var workers sync.WaitGroup
	for range cfg.Runtime.ScanMaxConcurrency {
		workers.Go(func() { c.worker(lifetime) })
	}
	return c, func() {
		stop()
		done := make(chan struct{})
		go func() {
			workers.Wait()
			close(done)
		}()
		// 阻塞在挂载 I/O 的内核调用可能无法取消，退出时仍应让平台关闭存储。
		select {
		case <-done:
		case <-time.After(min(cfg.Bootstrap.ShutdownTimeout, 2*time.Second)):
			c.logger.ModuleEvent("catalog", "scan_shutdown", "warn", "mount_io_pending")
		}
	}, nil
}

func newScan(source, mode string) scanJob {
	return scanJob{ID: rand.Text(), SourceID: source, Mode: mode, State: "queued", Findings: []scanFinding{}}
}

func insertScan(ctx context.Context, tx *sql.Tx, job scanJob) error {
	return queries.New(tx).EnqueueScan(ctx, queries.EnqueueScanParams{
		ID: job.ID, SourceID: job.SourceID, Mode: job.Mode,
	})
}

func (c *Scanner) queue(ctx context.Context, source, mode string) (scanJob, error) {
	job := newScan(source, mode)
	err := c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := readSource(ctx, tx, source); err != nil {
			return err
		}
		busy, err := queries.New(tx).CatalogSourceBusy(ctx, source)
		if err != nil {
			return err
		}
		if busy {
			return errBusy
		}
		return insertScan(ctx, tx, job)
	})
	return job, err
}

func readScan(ctx context.Context, tx *sql.Tx, id string) (scanJob, error) {
	row, err := queries.New(tx).ReadScanJob(ctx, id)
	if err != nil {
		return scanJob{}, err
	}
	job := scanJob{Findings: []scanFinding{}}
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

func (c *Scanner) cancel(ctx context.Context, id string) (scanJob, error) {
	var job scanJob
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
		return queries.New(tx).UpdateScanState(ctx, queries.UpdateScanStateParams{ID: id, State: job.State})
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

func (c *Scanner) claim(ctx context.Context) (scanJob, error) {
	var id string
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		id, err = queries.New(tx).NextQueuedScan(ctx)
		return err
	})
	var job scanJob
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
		return queries.New(tx).UpdateScanState(ctx, queries.UpdateScanStateParams{ID: id, State: job.State})
	})
	return job, err
}

func (c *Scanner) run(lifetime context.Context, job scanJob) {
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
	publish := ctx.Err() == nil && (reason == "" || reason == "file_errors")
	if ctx.Err() != nil {
		reason = "interrupted"
	}
	// 写入暂时不可用时保留任务所有权。存储恢复后结算，停服则交回持久化恢复流程。
	delay := 100 * time.Millisecond
	logged := false
	for lifetime.Err() == nil {
		attempt := ctx
		stop := func() {}
		if publish && logged {
			// 队列回压后，提交之前重新核实来源，避免使用等待期间失联的输入。
			if err := c.recheckSource(ctx, job.SourceID); err != nil {
				publish, reason = false, "source_unavailable"
			}
		}
		if !publish {
			attempt, stop = context.WithTimeout(lifetime, 3*time.Second)
		}
		err := c.finish(attempt, job, reason, publish)
		stop()
		if err == nil {
			return
		}
		if publish {
			if ctx.Err() != nil {
				publish, reason = false, "interrupted"
			} else if !errors.Is(err, platform.ErrWriteQueueFull) {
				publish, reason = false, "commit_failed"
			}
		}
		if !logged {
			c.logger.TaskWarning("catalog", job.ID, "scan_finalize_retry")
			logged = true
		}
		select {
		case <-lifetime.Done():
		case <-time.After(delay):
		}
		delay = min(2*delay, 2*time.Second)
	}
}

type scanCandidate struct {
	name, fileKey, digest, track, embedded, override string
	covers                                           []scanCover
	parsed                                           int64
}

func (c *Scanner) collect(ctx context.Context, job *scanJob) string {
	var source scanSource
	old := make(map[string]string)
	staged := make(map[string]queries.ScanInputsRow)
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
		rows, err := queries.New(tx).ScanInputs(ctx, queries.ScanInputsParams{SourceID: job.SourceID, ScanID: job.ID})
		if err != nil {
			return err
		}
		for _, row := range rows {
			if row.Pending == 1 {
				staged[row.Path] = row
			} else {
				old[row.Path] = row.Digest
			}
		}
		return nil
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
		job.Files, job.Unique, job.Duplicates, job.Parsed = 0, 0, 0, 0
		job.Unsupported, job.Errors, job.LyricsWarnings = 0, 0, 0
		job.Checkpoint, job.Findings = nil, []scanFinding{}
		if err := c.resetReport(ctx, job); err != nil {
			return "storage"
		}
	}

	batch := make([]scanCandidate, 0, 16)
	seen := make(map[string]bool)
	media := scanMedia{ffmpeg: c.config.FFmpegPath, ffprobe: c.config.FFprobePath}
	// 增量更新歌词时允许工具临时缺失，遇到确实需要解析的文件时才报告。
	_, ffmpegErr := exec.LookPath(media.ffmpeg)
	_, ffprobeErr := exec.LookPath(media.ffprobe)
	last := time.Now()
	entries, batchBytes := 0, 0
	err = walkScanSource(ctx, root, ".", func(dir *os.Root, name string, d fs.DirEntry, sidecars sidecarSet) error {
		if name == source.probe {
			return nil
		}
		skipDir := false
		ext := strings.ToLower(filepath.Ext(name))
		switch {
		case !utf8.ValidString(name):
			job.Errors++
			noteScan(job, "invalid_name", name)
			skipDir = d.IsDir()
		case d.Type()&fs.ModeSymlink != 0:
			if !sidecarExtension(ext) {
				job.Errors++
				noteScan(job, "symlink", name)
			}
		case d.IsDir():
			if reserved(d.Name()) {
				return fs.SkipDir
			}
			return nil
		case !d.Type().IsRegular() || sidecarExtension(ext):
			return nil
		default:
			kind, supported := scanFormats[ext]
			if !supported {
				job.Unsupported++
				noteScan(job, "unsupported", name)
				break
			}
			job.Files++
			key := fileKey(job.SourceID, name)
			cached := old[name]
			if job.Mode == "full" {
				cached = ""
			}
			prior := staged[name]
			item, parsed, warnings, err := media.read(ctx, dir, d.Name(), kind, cached, prior.Digest, sidecars, ffmpegErr == nil && ffprobeErr == nil)
			if prior.Digest != "" && err != nil {
				noteScan(job, "input_changed", name)
				return errScanInput
			}
			delete(staged, name)
			item.parsed = prior.Parsed
			if parsed {
				item.parsed = 1
			}
			job.Parsed += item.parsed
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
			item.name, item.fileKey = name, key
			job.Checkpoint = &key
			batch = append(batch, item)
			batchBytes += len(item.embedded) + len(item.override)
			for _, cover := range item.covers {
				batchBytes += len(cover.data)
			}
		}
		entries++
		if entries >= 16 || batchBytes >= 8<<20 || time.Since(last) >= time.Second {
			if err := c.checkpoint(ctx, job, batch, seen); err != nil {
				return err
			}
			clear(batch)
			batch = batch[:0]
			last, entries, batchBytes = time.Now(), 0, 0
		}
		if skipDir {
			return fs.SkipDir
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
		snapshot, err := c.emptySnapshot(ctx, source)
		if err != nil {
			return "scan_incomplete"
		}
		job.Empty = &emptyScan{Snapshot: snapshot}
		return "empty_source"
	}
	return ""
}

func (c *Scanner) recheckSource(ctx context.Context, id string) error {
	var source scanSource
	if err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		source, err = readSource(ctx, tx, id)
		return err
	}); err != nil {
		return err
	}
	root, err := c.verifiedRoot(source)
	if err == nil {
		root.Close()
	}
	return err
}

func (c *Scanner) verifiedRoot(source scanSource) (*os.Root, error) {
	var root *os.Root
	var identity string
	var err error
	if source.id == managedUploadSourceID {
		if source.path != filepath.Join(c.config.DataDir, platform.UploadsDirName) {
			return nil, errSource
		}
		root, identity, err = openManagedUploadRoot(c.config.DataDir, false)
	} else {
		root, identity, err = c.openSource(source.path)
	}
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

func noteScan(job *scanJob, code, name string) {
	finding := scanFinding{Code: code, FileKey: fileKey(job.SourceID, name)}
	job.pending = append(job.pending, finding)
	if len(job.Findings) < 100 {
		job.Findings = append(job.Findings, finding)
		return
	}
	if code == "duplicate" || code == "unsupported" {
		return
	}
	for i := len(job.Findings) - 1; i >= 0; i-- {
		if job.Findings[i].Code == "duplicate" || job.Findings[i].Code == "unsupported" {
			job.Findings[i] = finding
			break
		}
	}
}

func saveFindings(ctx context.Context, q *queries.Queries, job *scanJob) error {
	for _, item := range job.pending {
		if err := q.StageFinding(ctx, queries.StageFindingParams{ScanID: job.ID, Code: item.Code, FileKey: item.FileKey}); err != nil {
			return err
		}
	}
	return nil
}

func updateProgress(ctx context.Context, q *queries.Queries, job *scanJob) error {
	progress, err := json.Marshal(job)
	if err != nil {
		return err
	}
	return q.UpdateScanProgress(ctx, queries.UpdateScanProgressParams{ID: job.ID, Progress: string(progress)})
}

func (c *Scanner) resetReport(ctx context.Context, job *scanJob) error {
	return c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if err := q.ClearScanFindings(ctx, job.ID); err != nil {
			return err
		}
		return updateProgress(ctx, q, job)
	})
}

func (c *Scanner) checkpoint(ctx context.Context, job *scanJob, batch []scanCandidate, seen map[string]bool) error {
	err := c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		state, err := q.ReadScanState(ctx, job.ID)
		if err != nil {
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
				if err := q.StageCover(ctx, queries.StageCoverParams{ScanID: job.ID, ID: cover.id, Mime: cover.mime, Content: cover.data}); err != nil {
					return err
				}
			}
			if err := q.StageScanFile(ctx, queries.StageScanFileParams{ScanID: job.ID, FilePath: item.name,
				FileKey: item.fileKey, Digest: item.digest, TrackID: item.track, Embedded: item.embedded, Sidecar: item.override,
				Parsed: item.parsed}); err != nil {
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
		if err := saveFindings(ctx, q, job); err != nil {
			return err
		}
		return updateProgress(ctx, q, job)
	})
	if err == nil {
		job.pending = job.pending[:0]
	}
	return err
}

func cachedCandidates(ctx context.Context, tx *sql.Tx, job *scanJob, batch []scanCandidate) (map[string]scanCandidate, error) {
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
	rows, err := tx.QueryContext(ctx, cachedCandidatesSQL, string(wanted), job.SourceID, job.ID)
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
func (c *Scanner) finish(ctx context.Context, job scanJob, reason string, publish bool) error {
	return c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		state, err := q.ReadScanState(ctx, job.ID)
		if err != nil {
			return err
		}
		if state != "running" && state != "canceling" {
			return nil
		}
		result, why := "failed", reason
		if state == "canceling" {
			result, why = "canceled", ""
		} else if publish {
			if reason == "file_errors" {
				// 路径被换曲也会清除旧关联，只有完整成功时才允许。
				if err := q.DropUnconfirmedReplacements(ctx, queries.DropUnconfirmedReplacementsParams{
					ScanID: job.ID, SourceID: job.SourceID,
				}); err != nil {
					return err
				}
			}
			if err := q.PublishCovers(ctx, job.ID); err != nil {
				return err
			}
			if err := q.PublishTracks(ctx, job.ID); err != nil {
				return err
			}
			if err := q.PublishCopies(ctx, queries.PublishCopiesParams{SourceID: job.SourceID, ScanID: job.ID}); err != nil {
				return err
			}
			if reason == "" {
				if err := q.SettleMissingCopies(ctx, queries.SettleMissingCopiesParams{SourceID: job.SourceID, ScanID: job.ID}); err != nil {
					return err
				}
				result = "completed"
			}
		}
		if err := saveFindings(ctx, q, &job); err != nil {
			return err
		}
		if err := clearCandidates(ctx, tx, job.ID); err != nil {
			return err
		}
		if why == "empty_source" {
			expires := time.Now().UTC().Add(emptyConfirmationLifetime).Format(time.RFC3339Nano)
			preview, err := previewEmpty(ctx, tx, job.SourceID, job.Empty.Snapshot, expires)
			if err != nil {
				return err
			}
			job.Empty = &preview
		} else {
			job.Empty = nil
		}
		job.State = result
		return writeScanResult(ctx, q, job, why)
	})
}

func writeScanResult(ctx context.Context, q *queries.Queries, job scanJob, reason string) error {
	progress, err := json.Marshal(job)
	if err != nil {
		return err
	}
	return q.FinishScan(ctx, queries.FinishScanParams{ID: job.ID, State: job.State, FinishReason: reason, Progress: string(progress)})
}

func clearCandidates(ctx context.Context, tx *sql.Tx, id string) error {
	q := queries.New(tx)
	if err := q.DeleteScanCovers(ctx, id); err != nil {
		return err
	}
	return q.DeleteScanFiles(ctx, id)
}
