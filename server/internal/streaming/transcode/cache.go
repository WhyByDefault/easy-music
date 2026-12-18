package transcode

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	cacheMetaVersion  = 1
	cacheSubdirName   = "transcode"
	cacheTempSubdir   = ".tmp"
	outputMIME        = "audio/mp4"
	maxCacheMetaBytes = 16 << 10
)

var hex64Re = regexp.MustCompile(`^[0-9a-f]{64}$`)

type cacheMetadata struct {
	Version            int     `json:"version"`
	Key                string  `json:"key"`
	TrackID            string  `json:"trackId"`
	SourceDigest       string  `json:"sourceDigest"`
	Quality            Quality `json:"quality"`
	ProfileVersion     string  `json:"profileVersion"`
	MIME               string  `json:"mime"`
	Size               int64   `json:"size"`
	SHA256             string  `json:"sha256"`
	LastAccessUnixNano int64   `json:"lastAccessUnixNano"`
}

type cacheEntry struct {
	meta      cacheMetadata
	audioPath string
	metaPath  string
	lastUsed  int64
}

// Artifact 持有已校验转码产物的只读文件描述符与引用计数；
// 即使后台执行缓存清空，已打开的 Artifact 仍能无损完成读取直至所有读者关闭。
type Artifact struct {
	Size    int64
	Digest  string
	MIME    string
	Quality Quality

	shared *sharedFile
	closed atomic.Bool
}

type sharedFile struct {
	file *os.File
	refs atomic.Int32
}

func newSharedFile(f *os.File, refs int32) *sharedFile {
	sf := &sharedFile{file: f}
	sf.refs.Store(refs)
	return sf
}

func (sf *sharedFile) release() error {
	if sf == nil {
		return nil
	}
	if sf.refs.Add(-1) == 0 {
		return sf.file.Close()
	}
	return nil
}

func (sf *sharedFile) artifact(size int64, digest, mime string, q Quality) *Artifact {
	return &Artifact{
		Size:    size,
		Digest:  digest,
		MIME:    mime,
		Quality: q,
		shared:  sf,
	}
}

// Reader 返回并发安全的只读流读取器，响应上下文取消。
func (a *Artifact) Reader(ctx context.Context) io.ReadSeeker {
	return io.NewSectionReader(artifactReaderAt{ctx: ctx, file: a.shared.file}, 0, a.Size)
}

// Close 释放当前读者的引用，最后一位读者关闭时释放底层文件描述符。
func (a *Artifact) Close() error {
	if a == nil || !a.closed.CompareAndSwap(false, true) {
		return nil
	}
	return a.shared.release()
}

type artifactReaderAt struct {
	ctx  context.Context
	file *os.File
}

func (r artifactReaderAt) ReadAt(p []byte, off int64) (int, error) {
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	return r.file.ReadAt(p, off)
}

type diskCache struct {
	dir            string
	tmpDir         string
	maxBytes       int64
	profileVersion string

	mu        sync.Mutex
	entries   map[string]*cacheEntry
	usedBytes int64
	clock     int64
	epoch     uint64
}

func newDiskCache(cacheRoot string, maxBytes int64, profileVersion string) (*diskCache, error) {
	if strings.TrimSpace(cacheRoot) == "" {
		return nil, errors.New("转码缓存目录不能为空")
	}
	dir := filepath.Join(cacheRoot, cacheSubdirName)
	tmpDir := filepath.Join(dir, cacheTempSubdir)
	if err := ensurePrivateDir(dir); err != nil {
		return nil, err
	}
	if err := ensurePrivateDir(tmpDir); err != nil {
		return nil, err
	}
	dc := &diskCache{
		dir:            dir,
		tmpDir:         tmpDir,
		maxBytes:       maxBytes,
		profileVersion: profileVersion,
		entries:        make(map[string]*cacheEntry),
		epoch:          1,
	}
	if err := dc.recover(); err != nil {
		return nil, err
	}
	return dc, nil
}

func ensurePrivateDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	info, err := os.Lstat(dir)
	if err != nil {
		return err
	}
	if info.Mode()&os.ModeSymlink != 0 || !info.IsDir() {
		return errors.New("转码缓存路径不是普通目录")
	}
	return os.Chmod(dir, 0o700)
}

func (c *diskCache) cleanTempDir() error {
	entries, err := os.ReadDir(c.tmpDir)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return ensurePrivateDir(c.tmpDir)
		}
		return err
	}
	for _, entry := range entries {
		_ = os.RemoveAll(filepath.Join(c.tmpDir, entry.Name()))
	}
	return nil
}

// recover 在启动时清理残留临时文件、核验已落盘缓存完整性，并按 LRU 裁剪超额字节。
func (c *diskCache) recover() error {
	c.mu.Lock()
	defer c.mu.Unlock()

	if err := c.cleanTempDir(); err != nil {
		return err
	}
	entries, err := os.ReadDir(c.dir)
	if err != nil {
		return err
	}

	jsonFiles := make(map[string]string)
	m4aFiles := make(map[string]string)
	for _, de := range entries {
		name := de.Name()
		if name == cacheTempSubdir {
			continue
		}
		full := filepath.Join(c.dir, name)
		info, err := os.Lstat(full)
		if err != nil || !info.Mode().IsRegular() {
			_ = os.Remove(full)
			continue
		}
		if key, ok := strings.CutSuffix(name, ".json"); ok && hex64Re.MatchString(key) {
			jsonFiles[key] = full
			continue
		}
		if key, ok := strings.CutSuffix(name, ".m4a"); ok && hex64Re.MatchString(key) {
			m4aFiles[key] = full
			continue
		}
		_ = os.Remove(full)
	}

	var loaded []*cacheEntry
	for key, metaPath := range jsonFiles {
		audioPath, hasAudio := m4aFiles[key]
		if !hasAudio {
			_ = os.Remove(metaPath)
			continue
		}
		entry, ok := c.loadAndVerifyEntry(key, audioPath, metaPath)
		if !ok {
			_ = os.Remove(audioPath)
			_ = os.Remove(metaPath)
			delete(m4aFiles, key)
			continue
		}
		delete(m4aFiles, key)
		loaded = append(loaded, entry)
	}
	// 删除无合法元数据的孤立 .m4a 文件
	for _, orphan := range m4aFiles {
		_ = os.Remove(orphan)
	}

	// 按上次访问时间升序分配单调逻辑时钟，重启后维持 LRU 顺序。
	sort.Slice(loaded, func(i, j int) bool {
		return loaded[i].meta.LastAccessUnixNano < loaded[j].meta.LastAccessUnixNano
	})
	for _, entry := range loaded {
		c.clock++
		entry.lastUsed = c.clock
		c.entries[entry.meta.Key] = entry
		c.usedBytes += entry.meta.Size
	}
	c.evictLocked("")
	return nil
}

func (c *diskCache) loadAndVerifyEntry(key, audioPath, metaPath string) (*cacheEntry, bool) {
	raw, err := readRegularFileLimited(metaPath, maxCacheMetaBytes)
	if err != nil || len(raw) == 0 {
		return nil, false
	}
	var meta cacheMetadata
	if err := json.Unmarshal(raw, &meta); err != nil {
		return nil, false
	}
	if !c.validMetadata(key, meta) {
		return nil, false
	}
	size, digest, err := hashRegularFile(audioPath)
	if err != nil || size != meta.Size || digest != meta.SHA256 {
		return nil, false
	}
	_ = os.Chmod(audioPath, 0o600)
	_ = os.Chmod(metaPath, 0o600)
	if meta.LastAccessUnixNano <= 0 {
		if info, err := os.Stat(audioPath); err == nil {
			meta.LastAccessUnixNano = info.ModTime().UnixNano()
		}
	}
	return &cacheEntry{
		meta:      meta,
		audioPath: audioPath,
		metaPath:  metaPath,
	}, true
}

func (c *diskCache) validMetadata(key string, meta cacheMetadata) bool {
	if meta.Version != cacheMetaVersion || meta.Key != key {
		return false
	}
	if meta.ProfileVersion != c.profileVersion || meta.MIME != outputMIME {
		return false
	}
	if q, ok := ParseQuality(string(meta.Quality)); !ok || q == QualityOriginal {
		return false
	}
	if meta.Size <= 0 || !hex64Re.MatchString(meta.SHA256) {
		return false
	}
	return true
}

func readRegularFileLimited(path string, maxBytes int64) ([]byte, error) {
	linfo, err := os.Lstat(path)
	if err != nil || !linfo.Mode().IsRegular() {
		return nil, errors.New("缓存元数据不可读或非普通文件")
	}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	finfo, err := f.Stat()
	if err != nil || !os.SameFile(linfo, finfo) || !finfo.Mode().IsRegular() {
		return nil, errors.New("缓存元数据身份变化")
	}
	raw, err := io.ReadAll(io.LimitReader(f, maxBytes+1))
	if err != nil {
		return nil, err
	}
	if int64(len(raw)) > maxBytes {
		return nil, errors.New("缓存元数据超过大小上限")
	}
	return raw, nil
}

func hashRegularFile(path string) (int64, string, error) {
	linfo, err := os.Lstat(path)
	if err != nil || !linfo.Mode().IsRegular() {
		return 0, "", errors.New("缓存文件不可读或非普通文件")
	}
	f, err := os.Open(path)
	if err != nil {
		return 0, "", err
	}
	defer f.Close()
	finfo, err := f.Stat()
	if err != nil || !os.SameFile(linfo, finfo) {
		return 0, "", errors.New("缓存文件身份变化")
	}
	h := sha256.New()
	n, err := io.Copy(h, f)
	if err != nil || n != finfo.Size() || n == 0 {
		return 0, "", errors.New("缓存文件校验失败")
	}
	return n, hex.EncodeToString(h.Sum(nil)), nil
}

func (c *diskCache) createTempAudioPath() (string, error) {
	if err := ensurePrivateDir(c.tmpDir); err != nil {
		return "", err
	}
	name := filepath.Join(c.tmpDir, "aac-"+rand.Text()+".m4a")
	f, err := os.OpenFile(name, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		return "", err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(name)
		return "", err
	}
	return name, nil
}

// openHit 尝试从磁盘缓存命中并核验文件完整性；文件截断、篡改或参数签名不符时自动清理返回未命中。
func (c *diskCache) openHit(key string) (*Artifact, bool) {
	c.mu.Lock()
	entry, ok := c.entries[key]
	if !ok {
		c.mu.Unlock()
		return nil, false
	}
	meta := entry.meta
	audioPath := entry.audioPath
	metaPath := entry.metaPath
	c.mu.Unlock()

	if !c.validMetadata(key, meta) {
		c.dropCorrupt(key, entry)
		return nil, false
	}
	f, err := openAndVerifyRegular(audioPath, meta.Size, meta.SHA256)
	if err != nil {
		c.dropCorrupt(key, entry)
		return nil, false
	}

	// 核验元数据文件本身未被篡改（如外部修改了 profileVersion 或替换为符号链接/超限文件）。
	if rawMeta, err := readRegularFileLimited(metaPath, maxCacheMetaBytes); err != nil {
		_ = f.Close()
		c.dropCorrupt(key, entry)
		return nil, false
	} else {
		var diskMeta cacheMetadata
		if json.Unmarshal(rawMeta, &diskMeta) != nil || !c.validMetadata(key, diskMeta) || diskMeta.SHA256 != meta.SHA256 || diskMeta.Size != meta.Size {
			_ = f.Close()
			c.dropCorrupt(key, entry)
			return nil, false
		}
	}

	c.mu.Lock()
	if cur, exists := c.entries[key]; exists && cur == entry {
		c.clock++
		cur.lastUsed = c.clock
		cur.meta.LastAccessUnixNano = time.Now().UTC().UnixNano()
		now := time.Now()
		_ = os.Chtimes(audioPath, now, now)
		c.persistMetaBestEffort(cur)
	}
	c.mu.Unlock()

	sf := newSharedFile(f, 1)
	return sf.artifact(meta.Size, meta.SHA256, meta.MIME, meta.Quality), true
}

func openAndVerifyRegular(path string, wantSize int64, wantDigest string) (*os.File, error) {
	linfo, err := os.Lstat(path)
	if err != nil || !linfo.Mode().IsRegular() || linfo.Size() != wantSize {
		return nil, errors.New("缓存文件已变化")
	}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	finfo, err := f.Stat()
	if err != nil || !os.SameFile(linfo, finfo) || finfo.Size() != wantSize {
		_ = f.Close()
		return nil, errors.New("缓存文件大小或身份不符")
	}
	h := sha256.New()
	n, err := io.Copy(h, f)
	if err != nil || n != wantSize || hex.EncodeToString(h.Sum(nil)) != wantDigest {
		_ = f.Close()
		return nil, errors.New("缓存文件摘要不符")
	}
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		_ = f.Close()
		return nil, err
	}
	return f, nil
}

func (c *diskCache) dropCorrupt(key string, target *cacheEntry) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if cur, ok := c.entries[key]; ok && cur == target {
		delete(c.entries, key)
		c.usedBytes -= cur.meta.Size
		if c.usedBytes < 0 {
			c.usedBytes = 0
		}
		_ = os.Remove(cur.audioPath)
		_ = os.Remove(cur.metaPath)
	}
}

func (c *diskCache) persistMetaBestEffort(entry *cacheEntry) {
	raw, err := json.Marshal(entry.meta)
	if err != nil {
		return
	}
	tmp, err := os.CreateTemp(c.tmpDir, "meta-*.json")
	if err != nil {
		return
	}
	tmpPath := tmp.Name()
	if _, err := tmp.Write(raw); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpPath)
		return
	}
	_ = tmp.Chmod(0o600)
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmpPath)
		return
	}
	if err := os.Rename(tmpPath, entry.metaPath); err != nil {
		_ = os.Remove(tmpPath)
	}
}

// publish 将已校验临时产物原子发布到磁盘缓存，或在不应留盘（代际过期/超大单项/上限为 0）时
// 转为仅交付本次等待者的临时只读句柄（unlink-while-open）。
func (c *diskCache) publish(jobEpoch uint64, meta cacheMetadata, tmpAudioPath string, waiters int32) (*sharedFile, error) {
	var cleanupTmp = true
	defer func() {
		if cleanupTmp {
			_ = os.Remove(tmpAudioPath)
		}
	}()

	// 先对临时产物落盘规范权限并刷盘。
	if err := os.Chmod(tmpAudioPath, 0o600); err != nil {
		return nil, err
	}

	c.mu.Lock()
	shouldCache := jobEpoch == c.epoch && c.maxBytes > 0 && meta.Size <= c.maxBytes
	if !shouldCache {
		c.mu.Unlock()
		if waiters <= 0 {
			return nil, nil
		}
		f, err := os.Open(tmpAudioPath)
		if err != nil {
			return nil, err
		}
		// POSIX unlink-while-open：立即移除路径不留磁盘残留，已打开的只读句柄继续完整交付。
		_ = os.Remove(tmpAudioPath)
		cleanupTmp = false
		return newSharedFile(f, waiters), nil
	}

	// 准备元数据临时文件并原子重命名（先音频再元数据，确保元数据仅在音频完整就位后出现）。
	meta.Version = cacheMetaVersion
	meta.LastAccessUnixNano = time.Now().UTC().UnixNano()
	rawMeta, err := json.Marshal(meta)
	if err != nil {
		c.mu.Unlock()
		return nil, err
	}
	tmpMeta, err := os.CreateTemp(c.tmpDir, "meta-*.json")
	if err != nil {
		c.mu.Unlock()
		return nil, err
	}
	tmpMetaPath := tmpMeta.Name()
	if _, err := tmpMeta.Write(rawMeta); err != nil {
		_ = tmpMeta.Close()
		_ = os.Remove(tmpMetaPath)
		c.mu.Unlock()
		return nil, err
	}
	if err := tmpMeta.Chmod(0o600); err != nil {
		_ = tmpMeta.Close()
		_ = os.Remove(tmpMetaPath)
		c.mu.Unlock()
		return nil, err
	}
	if err := tmpMeta.Sync(); err != nil {
		_ = tmpMeta.Close()
		_ = os.Remove(tmpMetaPath)
		c.mu.Unlock()
		return nil, err
	}
	if err := tmpMeta.Close(); err != nil {
		_ = os.Remove(tmpMetaPath)
		c.mu.Unlock()
		return nil, err
	}

	finalAudio := filepath.Join(c.dir, meta.Key+".m4a")
	finalMeta := filepath.Join(c.dir, meta.Key+".json")
	if err := os.Rename(tmpAudioPath, finalAudio); err != nil {
		_ = os.Remove(tmpMetaPath)
		c.mu.Unlock()
		return nil, err
	}
	cleanupTmp = false
	if err := os.Rename(tmpMetaPath, finalMeta); err != nil {
		_ = os.Remove(finalAudio)
		_ = os.Remove(tmpMetaPath)
		c.mu.Unlock()
		return nil, err
	}

	if old, existed := c.entries[meta.Key]; existed {
		c.usedBytes -= old.meta.Size
	}
	c.clock++
	c.entries[meta.Key] = &cacheEntry{
		meta:      meta,
		audioPath: finalAudio,
		metaPath:  finalMeta,
		lastUsed:  c.clock,
	}
	c.usedBytes += meta.Size
	c.evictLocked(meta.Key)

	var sf *sharedFile
	if waiters > 0 {
		f, err := os.Open(finalAudio)
		if err != nil {
			c.mu.Unlock()
			return nil, err
		}
		sf = newSharedFile(f, waiters)
	}
	c.mu.Unlock()
	return sf, nil
}

func (c *diskCache) evictLocked(protectKey string) {
	for c.usedBytes > c.maxBytes && len(c.entries) > 0 {
		var victimKey string
		var victim *cacheEntry
		for k, e := range c.entries {
			if k == protectKey && len(c.entries) > 1 {
				continue
			}
			if victim == nil || e.lastUsed < victim.lastUsed {
				victimKey = k
				victim = e
			}
		}
		if victim == nil {
			break
		}
		delete(c.entries, victimKey)
		c.usedBytes -= victim.meta.Size
		if c.usedBytes < 0 {
			c.usedBytes = 0
		}
		_ = os.Remove(victim.audioPath)
		_ = os.Remove(victim.metaPath)
	}
}

// clear 递增代际号并仅删除派生转码缓存目录中的普通缓存文件，不中断已打开的读取。
func (c *diskCache) clear() error {
	c.mu.Lock()
	defer c.mu.Unlock()

	c.epoch++
	c.entries = make(map[string]*cacheEntry)
	c.usedBytes = 0

	entries, err := os.ReadDir(c.dir)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return ensurePrivateDir(c.dir)
		}
		return err
	}
	for _, de := range entries {
		name := de.Name()
		if name == cacheTempSubdir {
			continue
		}
		full := filepath.Join(c.dir, name)
		info, err := os.Lstat(full)
		if err != nil {
			continue
		}
		// 仅移除缓存目录下的普通文件，绝不跟随符号链接或删除子目录。
		if info.Mode().IsRegular() {
			_ = os.Remove(full)
		}
	}
	return nil
}

func (c *diskCache) currentEpoch() uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.epoch
}

func (c *diskCache) stats() (maxBytes, usedBytes int64, count int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.maxBytes, c.usedBytes, len(c.entries)
}
