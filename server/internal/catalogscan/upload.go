package catalogscan

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	_ "embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"syscall"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const managedUploadSourceID = "managed-uploads"

//go:embed sql/005_uploads.up.sql
var uploadsUp string

//go:embed sql/005_uploads.down.sql
var uploadsDown string

func UploadMigration() platform.Migration {
	return platform.Migration{Version: 5, Module: "catalog", Name: "005_uploads", UpSQL: uploadsUp, DownSQL: uploadsDown}
}

type Uploads struct {
	scanner *Scanner
	mu      sync.Mutex
}

// StartUploads 在对外提供服务前尽力清理未入账的文件。目录暂不可用时保留日志，供下次上传恢复。
func StartUploads(ctx context.Context, scanner *Scanner) *Uploads {
	u := &Uploads{scanner: scanner}
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	if err := u.recover(ctx); err != nil {
		scanner.logger.ModuleEvent("catalog", "upload_recovery", "warn", "storage_unavailable")
	}
	return u
}

func openManagedUploadRoot(data string, create bool) (*os.Root, string, error) {
	base, err := os.OpenRoot(data)
	if err != nil {
		return nil, "", err
	}
	defer base.Close()
	if create {
		if err := base.Mkdir(platform.UploadsDirName, 0700); err == nil {
			if err := syncUploadDir(base); err != nil {
				return nil, "", err
			}
		} else if !errors.Is(err, fs.ErrExist) {
			return nil, "", err
		}
	}
	// Lstat 与由目录描述符读取的信息须一致，拒绝指向任何目录的链接。
	before, err := base.Lstat(platform.UploadsDirName)
	if err != nil || !before.IsDir() || before.Mode().Perm()&0022 != 0 {
		return nil, "", errSource
	}
	root, err := base.OpenRoot(platform.UploadsDirName)
	if err != nil {
		return nil, "", err
	}
	opened, err := root.Stat(".")
	if err != nil || !os.SameFile(before, opened) {
		root.Close()
		return nil, "", errSource
	}
	stat := opened.Sys().(*syscall.Stat_t)
	return root, fmt.Sprintf("%d:%d", stat.Dev, stat.Ino), nil
}

func syncUploadDir(root *os.Root) error {
	dir, err := root.Open(".")
	if err != nil {
		return err
	}
	defer dir.Close()
	return dir.Sync()
}

func (u *Uploads) root(ctx context.Context, create bool) (*os.Root, scanSource, error) {
	var source scanSource
	err := u.scanner.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		source, err = readSource(ctx, tx, managedUploadSourceID)
		return err
	})
	if errors.Is(err, sql.ErrNoRows) && create {
		root, identity, err := openManagedUploadRoot(u.scanner.config.DataDir, true)
		if err != nil {
			return nil, source, err
		}
		source = scanSource{id: managedUploadSourceID, path: filepath.Join(u.scanner.config.DataDir, platform.UploadsDirName), identity: identity}
		err = u.scanner.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			return queries.New(tx).CreateScanSource(ctx, queries.CreateScanSourceParams{
				ID: source.id, Path: source.path, Identity: identity,
			})
		})
		if err != nil {
			root.Close()
			return nil, source, err
		}
		return root, source, nil
	}
	if err != nil {
		return nil, source, err
	}
	root, err := u.scanner.verifiedRoot(source)
	return root, source, err
}

func (u *Uploads) readBatch(ctx context.Context, batch string) ([]queries.CatalogUploadItem, error) {
	var items []queries.CatalogUploadItem
	err := u.scanner.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		items, err = queries.New(tx).ListUploadBatch(ctx, batch)
		return err
	})
	return items, err
}

func (u *Uploads) reserve(ctx context.Context, batch string, ids []string) ([]queries.CatalogUploadItem, error) {
	items, err := u.readBatch(ctx, batch)
	if err != nil {
		return nil, err
	}
	if len(items) > 0 {
		byID := make(map[string]queries.CatalogUploadItem, len(items))
		for _, item := range items {
			byID[item.ItemID] = item
		}
		results := make([]queries.CatalogUploadItem, 0, len(ids))
		for _, id := range ids {
			item, ok := byID[id]
			if !ok {
				return nil, errUploadConflict
			}
			results = append(results, item)
		}
		err := u.scanner.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			q := queries.New(tx)
			for _, item := range results {
				if !item.TrackID.Valid {
					if err := q.PrepareUploadItem(ctx, queries.PrepareUploadItemParams{ObjectKey: item.ObjectKey}); err != nil {
						return err
					}
				}
			}
			return nil
		})
		return results, err
	}
	err = u.scanner.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		for index, id := range ids {
			item := queries.CatalogUploadItem{BatchID: batch, ItemID: id, Position: int64(index),
				ObjectKey: rand.Text(), Status: "pending"}
			if err := q.InsertUploadItem(ctx, queries.InsertUploadItemParams{
				BatchID: batch, ItemID: id, Position: item.Position, ObjectKey: item.ObjectKey,
			}); err != nil {
				return err
			}
			items = append(items, item)
		}
		return nil
	})
	return items, err
}

func uploadStagePath(item queries.CatalogUploadItem) string { return item.ObjectKey + ".part" }

func (u *Uploads) markFailed(ctx context.Context, root *os.Root, object queries.CatalogUploadItem, code string) error {
	if err := root.Remove(uploadStagePath(object)); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	if object.Extension != "" {
		if err := root.Remove(object.ObjectKey + object.Extension); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return err
		}
	}
	if err := syncUploadDir(root); err != nil {
		return err
	}
	return u.scanner.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).FailUploadItem(ctx, queries.FailUploadItemParams{ObjectKey: object.ObjectKey, Code: code})
	})
}

func (u *Uploads) recover(ctx context.Context) error {
	for {
		var items []queries.CatalogUploadItem
		if err := u.scanner.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var err error
			items, err = queries.New(tx).ListPendingUploads(ctx)
			return err
		}); err != nil || len(items) == 0 {
			return err
		}
		if err := u.discardPending(ctx, items); err != nil {
			return err
		}
	}
}

func (u *Uploads) discardPending(ctx context.Context, items []queries.CatalogUploadItem) error {
	root, _, err := u.root(ctx, false)
	if err != nil {
		return err
	}
	defer root.Close()
	for _, item := range items {
		// 只回收日志中尚未提交的随机文件名。成功回执与副本记录具有相同事务边界。
		if err := u.markFailed(ctx, root, item, "interrupted"); err != nil {
			return err
		}
	}
	return nil
}

func (u *Uploads) stageFile(ctx context.Context, root *os.Root, item queries.CatalogUploadItem, input io.Reader) (int64, error) {
	if err := u.scanner.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).PrepareUploadItem(ctx, queries.PrepareUploadItemParams{
			ObjectKey: item.ObjectKey, Extension: item.Extension,
		})
	}); err != nil {
		return 0, err
	}
	file, err := root.OpenFile(uploadStagePath(item), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		return 0, err
	}
	n, err := io.Copy(file, io.LimitReader(scanReader{ctx, input}, maxUploadItemBytes+1))
	if err == nil && n <= maxUploadItemBytes {
		err = file.Sync()
	}
	return n, errors.Join(err, file.Close())
}

func (u *Uploads) accept(ctx context.Context, root *os.Root, source scanSource, object queries.CatalogUploadItem, name string, media scanMedia) error {
	bounded, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	fail := func(code string) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		if bounded.Err() != nil {
			code = "processing_timeout"
		}
		return u.markFailed(ctx, root, object, code)
	}

	path := uploadStagePath(object)
	file, before, err := openRegular(root, path)
	if err != nil {
		return fail("item_unavailable")
	}
	defer file.Close()
	hash := sha256.New()
	_, err = io.Copy(hash, scanReader{bounded, file})
	if err != nil || bounded.Err() != nil {
		return fail("item_unavailable")
	}
	digest := hex.EncodeToString(hash.Sum(nil))
	meta, cover, _, track, err := media.extract(bounded, file, name, scanFormats[object.Extension])
	if err != nil || bounded.Err() != nil {
		return fail("invalid_audio")
	}
	metadata, err := json.Marshal(meta)
	if err != nil {
		return err
	}
	verified, err := u.scanner.verifiedRoot(source)
	if err != nil {
		return err
	}
	defer verified.Close()
	if !unchanged(verified, path, before) {
		return fail("item_unavailable")
	}
	existing, err := u.readManagedCopy(ctx, track)
	exists := err == nil
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	if (exists && !managedCopyMatches(bounded, verified, existing)) || bounded.Err() != nil {
		return fail("item_unavailable")
	}
	published := object.ObjectKey + object.Extension
	if !exists {
		// 硬链接发布完整文件并同步目录，且不会覆盖已存在的文件。最终名在此操作前已写入上传日志。
		if err := verified.Link(path, published); err != nil {
			return err
		}
	}
	if err := verified.Remove(path); err != nil {
		return err
	}
	if err := syncUploadDir(verified); err != nil {
		return err
	}
	return u.commit(ctx, object, track, digest, published, string(metadata), cover, exists)
}

func (u *Uploads) readManagedCopy(ctx context.Context, track string) (queries.ReadManagedTrackCopyRow, error) {
	var existing queries.ReadManagedTrackCopyRow
	err := u.scanner.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		existing, err = queries.New(tx).ReadManagedTrackCopy(ctx, track)
		return err
	})
	return existing, err
}

func managedCopyMatches(ctx context.Context, root *os.Root, existing queries.ReadManagedTrackCopyRow) bool {
	file, before, err := openRegular(root, existing.Path)
	if err != nil {
		return false
	}
	defer file.Close()
	hash := sha256.New()
	if _, err := io.Copy(hash, scanReader{ctx, file}); err != nil {
		return false
	}
	return hex.EncodeToString(hash.Sum(nil)) == existing.Digest && unchanged(root, existing.Path, before)
}

func (u *Uploads) commit(ctx context.Context, object queries.CatalogUploadItem, track, digest, name, metadata string, cover *scanCover, copyExists bool) error {
	return u.scanner.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		status := "duplicate"
		if !copyExists {
			added, err := q.AddUploadTrack(ctx, track)
			if err != nil {
				return err
			}
			if added == 1 {
				status = "created"
			}
			if cover != nil {
				if err := q.AddUploadCover(ctx, queries.AddUploadCoverParams{ID: cover.id, Mime: cover.mime, Content: cover.data}); err != nil {
					return err
				}
			}
			if err := q.AddUploadCopy(ctx, queries.AddUploadCopyParams{
				Path: name, FileKey: fileKey(managedUploadSourceID, name), Digest: digest, TrackID: track, Metadata: metadata,
			}); err != nil {
				return err
			}
		}
		n, err := q.CommitUploadItem(ctx, queries.CommitUploadItemParams{
			ObjectKey: object.ObjectKey, TrackID: sql.NullString{String: track, Valid: true}, Result: status,
		})
		if err == nil && n != 1 {
			return errUploadConflict
		}
		return err
	})
}

func (u *Uploads) mediaTools() (scanMedia, error) {
	ffmpeg, err := exec.LookPath(u.scanner.config.FFmpegPath)
	if err != nil {
		return scanMedia{}, err
	}
	ffprobe, err := exec.LookPath(u.scanner.config.FFprobePath)
	return scanMedia{ffmpeg: ffmpeg, ffprobe: ffprobe}, err
}
