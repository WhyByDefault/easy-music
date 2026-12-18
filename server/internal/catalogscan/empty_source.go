package catalogscan

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
)

const emptyConfirmationLifetime = 15 * time.Minute

var errStaleEmpty = errors.New("空来源确认已失效")

// 确认绑定到一次完整遍历的目录快照，来源身份和探针在遍历前后都须一致。
func (c *Scanner) emptySnapshot(ctx context.Context, source scanSource) (string, error) {
	root, err := c.verifiedRoot(source)
	if err != nil {
		return "", err
	}
	defer root.Close()
	before, err := root.Stat(".")
	if err != nil {
		return "", err
	}
	hash := sha256.New()
	record := func(name string, info fs.FileInfo) {
		stat := info.Sys().(*syscall.Stat_t)
		fmt.Fprintf(hash, "%q:%d:%d:%d:%d:%d\n", name, stat.Dev, stat.Ino, info.Mode(), info.Size(), info.ModTime().UnixNano())
	}
	record(".", before)
	err = walkScanSource(ctx, root, ".", func(_ *os.Root, name string, entry fs.DirEntry, _ sidecarSet) error {
		if name == source.probe {
			return nil
		}
		if !utf8.ValidString(name) {
			return errStaleEmpty
		}
		if entry.IsDir() && reserved(entry.Name()) {
			return fs.SkipDir
		}
		ext := strings.ToLower(filepath.Ext(name))
		_, audio := scanFormats[ext]
		if entry.Type().IsRegular() && audio || entry.Type()&fs.ModeSymlink != 0 && !sidecarExtension(ext) {
			return errStaleEmpty
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		record(name, info)
		return nil
	})
	if err != nil {
		return "", err
	}
	current, err := c.verifiedRoot(source)
	if err != nil {
		return "", err
	}
	defer current.Close()
	if !unchanged(current, ".", before) {
		return "", errStaleEmpty
	}
	return hex.EncodeToString(hash.Sum(nil)), nil
}

func previewEmpty(ctx context.Context, q *queries.Queries, source, expiresAt string) (emptyImpact, error) {
	counts, err := q.PreviewEmptySource(ctx, source)
	return emptyImpact{Copies: counts.Copies, Tracks: counts.Tracks,
		TracksWithoutOtherCopies: counts.TracksWithoutOtherCopies, ExpiresAt: expiresAt}, err
}

func readConfirmableScan(ctx context.Context, tx *sql.Tx, id string) (scanJob, error) {
	job, err := readScan(ctx, tx, id)
	if err != nil {
		return job, err
	}
	if job.State != "failed" || job.Reason == nil || *job.Reason != "empty_source" || job.Empty == nil {
		return job, errStaleEmpty
	}
	expires, err := time.Parse(time.RFC3339Nano, job.Empty.Impact.ExpiresAt)
	if err != nil || !time.Now().Before(expires) {
		return job, errStaleEmpty
	}
	latest, err := queries.New(tx).LatestSourceScan(ctx, job.SourceID)
	if err == nil && latest != id {
		err = errStaleEmpty
	}
	return job, err
}

func (c *Scanner) confirmEmpty(ctx context.Context, id string) (scanJob, error) {
	var job scanJob
	var source scanSource
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		job, err = readConfirmableScan(ctx, tx, id)
		if err != nil {
			return err
		}
		source, err = readSource(ctx, tx, job.SourceID)
		return err
	})
	if err != nil {
		return job, err
	}
	snapshot, err := c.emptySnapshot(ctx, source)
	if ctx.Err() != nil {
		return job, ctx.Err()
	}
	if err != nil || snapshot != job.Empty.Snapshot {
		return job, errStaleEmpty
	}
	err = c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		job, err = readConfirmableScan(ctx, tx, id)
		if err != nil {
			return err
		}
		q := queries.New(tx)
		impact, err := previewEmpty(ctx, q, job.SourceID, job.Empty.Impact.ExpiresAt)
		if err != nil {
			return err
		}
		if impact != job.Empty.Impact {
			return errStaleEmpty
		}
		if err := q.SettleMissingCopies(ctx, queries.SettleMissingCopiesParams{SourceID: job.SourceID, ScanID: id}); err != nil {
			return err
		}
		job.State, job.Reason, job.Empty = "completed", nil, nil
		return writeScanResult(ctx, q, job, "")
	})
	return job, err
}
