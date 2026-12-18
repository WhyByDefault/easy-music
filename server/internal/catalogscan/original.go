package catalogscan

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
)

var (
	ErrUnknownTrack        = errors.New("曲目不存在")
	ErrMissingTrack        = errors.New("曲目已确认缺失")
	ErrDelistedTrack       = errors.New("曲目已手工下架")
	ErrOriginalUnavailable = errors.New("原音暂不可用")
)

// OriginalAudio 持有已经核实的容器。整个 HTTP 响应都使用同一个文件描述符。
type OriginalAudio struct {
	TrackID string
	Digest  string
	MIME    string
	Demuxer string
	Size    int64
	file    *os.File
	info    os.FileInfo
}

func (a *OriginalAudio) Close() error { return a.file.Close() }

// File 返回核准副本的只读文件句柄，供受控媒体工具经只读描述符读取。
func (a *OriginalAudio) File() *os.File { return a.file }

// Unchanged 核验已打开文件句柄当前版本是否仍与核验时完全一致。
func (a *OriginalAudio) Unchanged() bool {
	if a == nil || a.file == nil || a.info == nil {
		return false
	}
	info, err := a.file.Stat()
	return err == nil && sameAudioVersion(a.info, info)
}

func (a *OriginalAudio) Reader(ctx context.Context) io.ReadSeeker {
	return io.NewSectionReader(verifiedAudioReader{ctx, a.file, a.info}, 0, a.Size)
}

// OpenOriginal 按当前曲库状态选择副本，在事务外核实实际字节，然后复核已提交状态。
func (c *Scanner) OpenOriginal(ctx context.Context, id string) (*OriginalAudio, error) {
	state, err := c.availability(ctx, id)
	if err := playableTrack(state.Status, err); err != nil {
		return nil, err
	}
	copy, file, info, verifyErr := c.openVerifiedCopy(ctx, id)
	if verifyErr != nil && !errors.Is(verifyErr, errNoAvailableCopy) {
		return nil, verifyErr
	}
	if file != nil {
		defer func() {
			if file != nil {
				file.Close()
			}
		}()
	}
	err = c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		state, err := q.ReadTrackAvailability(ctx, id)
		if err := playableTrack(state.Status, err); err != nil {
			return err
		}
		if verifyErr != nil {
			return ErrOriginalUnavailable
		}
		ok, err := q.StillRestorableCopy(ctx, queries.StillRestorableCopyParams{
			FileKey: copy.FileKey, TrackID: id, Digest: copy.Digest,
		})
		if err != nil {
			return err
		}
		if !ok {
			return ErrOriginalUnavailable
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	format, ok := scanFormats[strings.ToLower(filepath.Ext(copy.Path))]
	if !ok {
		return nil, ErrOriginalUnavailable
	}
	media := &OriginalAudio{
		TrackID: id,
		Digest:  copy.Digest,
		MIME:    format.mime,
		Demuxer: format.demuxer,
		Size:    info.Size(),
		file:    file,
		info:    info,
	}
	file = nil
	return media, nil
}

func playableTrack(state string, err error) error {
	if errors.Is(err, sql.ErrNoRows) {
		return ErrUnknownTrack
	}
	if err != nil {
		return err
	}
	switch state {
	case "active":
		return nil
	case "missing":
		return ErrMissingTrack
	case "manual":
		return ErrDelistedTrack
	default:
		return ErrOriginalUnavailable
	}
}

func (c *Scanner) verifyCopy(ctx context.Context, copy queries.ListRestorableCopiesRow) (*os.File, os.FileInfo, bool) {
	source := scanSource{id: copy.SourceID, path: copy.SourcePath, identity: copy.Identity,
		probe: copy.Probe, probeDigest: copy.ProbeDigest}
	root, err := c.verifiedRoot(source)
	if err != nil {
		return nil, nil, false
	}
	defer root.Close()
	file, before, err := openRegular(root, copy.Path)
	if err != nil {
		return nil, nil, false
	}
	if !c.copyMatches(ctx, source, copy, file, before) {
		file.Close()
		return nil, nil, false
	}
	return file, before, true
}

func (c *Scanner) copyMatches(ctx context.Context, source scanSource, copy queries.ListRestorableCopiesRow, f *os.File, before os.FileInfo) bool {
	hash := sha256.New()
	n, err := io.Copy(hash, scanReader{ctx, io.NewSectionReader(f, 0, before.Size())})
	if err != nil || n == 0 || n != before.Size() || hex.EncodeToString(hash.Sum(nil)) != copy.Digest {
		return false
	}
	current, err := c.verifiedRoot(source)
	if err != nil {
		return false
	}
	defer current.Close()
	after, err := current.Lstat(copy.Path)
	return err == nil && os.SameFile(before, after) && sameAudioVersion(before, after)
}

type verifiedAudioReader struct {
	ctx  context.Context
	file *os.File
	info os.FileInfo
}

func (r verifiedAudioReader) ReadAt(p []byte, offset int64) (int, error) {
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	n, err := r.file.ReadAt(p, offset)
	info, statErr := r.file.Stat()
	if statErr != nil || !sameAudioVersion(r.info, info) {
		// 文件被就地修改时结束传输，客户端可以通过 Content-Length 检出截断并重新读取。
		return 0, ErrOriginalUnavailable
	}
	return n, err
}

func sameAudioVersion(before, after os.FileInfo) bool {
	return before.Size() == after.Size() && before.ModTime().Equal(after.ModTime()) &&
		audioChangeTime(before) == audioChangeTime(after)
}
