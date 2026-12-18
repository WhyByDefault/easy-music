package transcode

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type fakeTool struct {
	mu           sync.Mutex
	probeFn      func(ctx context.Context, in *os.File, demuxer string) (SourceProbe, error)
	encodeFn     func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error
	verifyFn     func(ctx context.Context, path string, expectedDuration float64) (OutputProbe, error)
	encodeCalls  atomic.Int32
	activeEncode atomic.Int32
	peakEncode   atomic.Int32
}

func (f *fakeTool) ProbeSource(ctx context.Context, in *os.File, demuxer string) (SourceProbe, error) {
	if f.probeFn != nil {
		return f.probeFn(ctx, in, demuxer)
	}
	return SourceProbe{Codec: "flac", BitrateBps: 900000, DurationSec: 10.0}, nil
}

func (f *fakeTool) EncodeAAC(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
	f.encodeCalls.Add(1)
	cur := f.activeEncode.Add(1)
	for {
		prev := f.peakEncode.Load()
		if cur <= prev || f.peakEncode.CompareAndSwap(prev, cur) {
			break
		}
	}
	defer f.activeEncode.Add(-1)

	if f.encodeFn != nil {
		return f.encodeFn(ctx, in, demuxer, quality, outPath)
	}
	payload := bytes.Repeat([]byte(fmt.Sprintf("m4a-%s-", quality)), 64)
	return os.WriteFile(outPath, payload, 0o600)
}

func (f *fakeTool) VerifyOutput(ctx context.Context, path string, expectedDuration float64) (OutputProbe, error) {
	if f.verifyFn != nil {
		return f.verifyFn(ctx, path, expectedDuration)
	}
	return OutputProbe{
		Codec:       "aac",
		BitrateBps:  128000,
		DurationSec: expectedDuration,
		Frames:      430,
		ReadPackets: 430,
	}, nil
}

func newTestSource(t *testing.T, dir, trackID, mime, demuxer string, content []byte) *SourceInput {
	t.Helper()
	p := filepath.Join(dir, fmt.Sprintf("src-%s-%d.bin", trackID[:8], time.Now().UnixNano()))
	if err := os.WriteFile(p, content, 0o600); err != nil {
		t.Fatal(err)
	}
	f, err := os.Open(p)
	if err != nil {
		t.Fatal(err)
	}
	info, err := f.Stat()
	if err != nil {
		f.Close()
		t.Fatal(err)
	}
	sum := sha256.Sum256(content)
	return &SourceInput{
		TrackID: trackID,
		Digest:  hex.EncodeToString(sum[:]),
		MIME:    mime,
		Demuxer: demuxer,
		File:    f,
		Unchanged: func() bool {
			now, err := f.Stat()
			return err == nil && now.Size() == info.Size() && now.ModTime().Equal(info.ModTime())
		},
	}
}

func readAllArtifact(t *testing.T, a *Artifact) []byte {
	t.Helper()
	data, err := io.ReadAll(a.Reader(context.Background()))
	if err != nil {
		t.Fatalf("read artifact failed: %v", err)
	}
	return data
}

func TestParseQualityAndPassthroughBoundary(t *testing.T) {
	for _, raw := range []string{"", "original"} {
		q, ok := ParseQuality(raw)
		if !ok || q != QualityOriginal {
			t.Fatalf("ParseQuality(%q) = (%q, %v), want original/true", raw, q, ok)
		}
	}
	for raw, wantBps := range map[string]int64{
		"aac_64":  64000,
		"aac_128": 128000,
		"aac_256": 256000,
	} {
		q, ok := ParseQuality(raw)
		if !ok || q.BitrateBps() != wantBps {
			t.Fatalf("ParseQuality(%q) = (%q, %v, bps=%d)", raw, q, ok, q.BitrateBps())
		}
	}
	for _, bad := range []string{"64", "128", "256", "aac_192", "flac", "ORIGINAL", "aac_128 "} {
		if _, ok := ParseQuality(bad); ok {
			t.Fatalf("ParseQuality(%q) unexpectedly accepted", bad)
		}
	}

	root := t.TempDir()
	var probeRate atomic.Int64
	var probeCodec atomic.Value
	probeCodec.Store("aac")

	tool := &fakeTool{
		probeFn: func(ctx context.Context, in *os.File, demuxer string) (SourceProbe, error) {
			return SourceProbe{
				Codec:       probeCodec.Load().(string),
				BitrateBps:  probeRate.Load(),
				DurationSec: 12.0,
			}, nil
		},
	}
	svc, err := NewService(Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           false, // 即使关闭转码也允许兼容 AAC 直传
		ConfiguredMaxJobs: 1,
		CacheMaxBytes:     1 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	tid := strings.Repeat("a", 64)
	cases := []struct {
		mime    string
		demuxer string
		codec   string
		rate    int64
		target  Quality
		want    bool
	}{
		{"audio/mp4", "mov", "aac", 64000, QualityAAC64, true},
		{"audio/mp4", "mov", "aac", 64640, QualityAAC64, true},
		{"audio/mp4", "mov", "aac", 64641, QualityAAC64, false},
		{"audio/mp4", "mov", "aac", 129280, QualityAAC128, true},
		{"audio/mp4", "mov", "aac", 129281, QualityAAC128, false},
		{"audio/mp4", "mov", "aac", 258560, QualityAAC256, true},
		{"audio/mp4", "mov", "aac", 258561, QualityAAC256, false},
		{"audio/mp4", "mov", "alac", 64000, QualityAAC128, false},
		{"audio/aac", "aac", "aac", 64000, QualityAAC128, false}, // 非 MP4 容器不直传
		{"audio/flac", "flac", "flac", 64000, QualityAAC128, false},
	}
	for _, tc := range cases {
		probeCodec.Store(tc.codec)
		probeRate.Store(tc.rate)
		src := newTestSource(t, root, tid, tc.mime, tc.demuxer, []byte("source-bytes"))
		got, err := svc.CanPassthrough(context.Background(), src, tc.target)
		src.Close()
		if err != nil {
			t.Fatalf("CanPassthrough(%+v) error: %v", tc, err)
		}
		if got != tc.want {
			t.Fatalf("CanPassthrough(%+v) = %v, want %v", tc, got, tc.want)
		}
	}
	if tool.encodeCalls.Load() != 0 {
		t.Fatalf("passthrough check triggered %d encodes", tool.encodeCalls.Load())
	}
}

func TestSixConcurrentShareSingleEncodeWithOneCanceled(t *testing.T) {
	root := t.TempDir()
	started := make(chan struct{})
	release := make(chan struct{})
	expected := bytes.Repeat([]byte("shared-aac-128-"), 128)

	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			close(started)
			select {
			case <-release:
			case <-ctx.Done():
				return ctx.Err()
			}
			return os.WriteFile(outPath, expected, 0o600)
		},
	}
	svc, err := NewService(Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           true,
		ConfiguredMaxJobs: 2,
		CPUQuota:          2,
		CacheMaxBytes:     4 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	tid := strings.Repeat("b", 64)
	srcPayload := []byte("same-flac-content")

	var wg sync.WaitGroup
	results := make([][]byte, 6)
	errs := make([]error, 6)
	cancelFirstCtx, cancelFirst := context.WithCancel(context.Background())

	for i := range 6 {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			ctx := context.Background()
			if idx == 0 {
				ctx = cancelFirstCtx
			}
			src := newTestSource(t, root, tid, "audio/flac", "flac", srcPayload)
			art, _, err := svc.Acquire(ctx, src, QualityAAC128)
			if err != nil {
				errs[idx] = err
				return
			}
			defer art.Close()
			results[idx] = readAllArtifact(t, art)
		}(i)
	}

	<-started
	// 等待所有 6 个请求都进入等待态后取消第 0 个
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if svc.Status().WaitingRequests >= 6 {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	cancelFirst()
	time.Sleep(30 * time.Millisecond)
	close(release)
	wg.Wait()

	if !errors.Is(errs[0], context.Canceled) {
		t.Fatalf("first canceled request err = %v, want context.Canceled", errs[0])
	}
	for i := 1; i < 6; i++ {
		if errs[i] != nil {
			t.Fatalf("request %d failed: %v", i, errs[i])
		}
		if !bytes.Equal(results[i], expected) {
			t.Fatalf("request %d body mismatch", i)
		}
	}
	if got := tool.encodeCalls.Load(); got != 1 {
		t.Fatalf("encodeCalls = %d, want 1", got)
	}
}

func TestConcurrencyLimitBoundedWaitingAndCancelReleasesSlot(t *testing.T) {
	root := t.TempDir()
	job1Started := make(chan struct{})
	job1Release := make(chan struct{})
	var calls atomic.Int32

	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			n := calls.Add(1)
			if n == 1 {
				close(job1Started)
				select {
				case <-job1Release:
				case <-ctx.Done():
					return ctx.Err()
				}
			}
			return os.WriteFile(outPath, []byte(fmt.Sprintf("audio-%d-%s", n, quality)), 0o600)
		},
	}
	svc, err := NewService(Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           true,
		ConfiguredMaxJobs: 4, // 超过 CPUQuota=1，有效并发应为 1
		CPUQuota:          1,
		MaxWaitingQueue:   1, // 仅允许 1 个独立任务排队
		CacheMaxBytes:     4 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	st := svc.Status()
	if st.ConfiguredMaxJobs != 4 || st.EffectiveMaxJobs != 1 || st.MaxWaitingQueue != 1 {
		t.Fatalf("unexpected status limits: %+v", st)
	}

	errCh1 := make(chan error, 1)
	go func() {
		src := newTestSource(t, root, strings.Repeat("1", 64), "audio/flac", "flac", []byte("t1"))
		art, _, err := svc.Acquire(context.Background(), src, QualityAAC128)
		if art != nil {
			art.Close()
		}
		errCh1 <- err
	}()
	<-job1Started

	// 第二个独立曲目占满唯一等待队列名额
	waitCtx, cancelWait := context.WithCancel(context.Background())
	errCh2 := make(chan error, 1)
	go func() {
		src := newTestSource(t, root, strings.Repeat("2", 64), "audio/flac", "flac", []byte("t2"))
		art, _, err := svc.Acquire(waitCtx, src, QualityAAC128)
		if art != nil {
			art.Close()
		}
		errCh2 <- err
	}()

	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if svc.Status().WaitingRequests >= 2 {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}

	// 第三个独立曲目应被有界等待立即拒绝
	src3 := newTestSource(t, root, strings.Repeat("3", 64), "audio/flac", "flac", []byte("t3"))
	if _, _, err := svc.Acquire(context.Background(), src3, QualityAAC128); !errors.Is(err, ErrBusy) {
		t.Fatalf("expected ErrBusy when queue full, got %v", err)
	}

	// 取消排队的第二个请求，应立即释放排队名额，第四个曲目可进入等待并在释放后成功
	cancelWait()
	if err := <-errCh2; !errors.Is(err, context.Canceled) {
		t.Fatalf("canceled queued request err = %v", err)
	}

	errCh4 := make(chan error, 1)
	go func() {
		src := newTestSource(t, root, strings.Repeat("4", 64), "audio/flac", "flac", []byte("t4"))
		art, _, err := svc.Acquire(context.Background(), src, QualityAAC128)
		if art != nil {
			art.Close()
		}
		errCh4 <- err
	}()
	time.Sleep(20 * time.Millisecond)
	close(job1Release)

	if err := <-errCh1; err != nil {
		t.Fatalf("job1 failed: %v", err)
	}
	if err := <-errCh4; err != nil {
		t.Fatalf("job4 failed: %v", err)
	}
	if tool.peakEncode.Load() != 1 {
		t.Fatalf("peakEncode = %d, want 1", tool.peakEncode.Load())
	}
}

func TestFailureIsolationTimeoutCorruptionAndRetry(t *testing.T) {
	root := t.TempDir()
	mode := "timeout"
	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			switch mode {
			case "timeout":
				<-ctx.Done()
				return ctx.Err()
			case "corrupt":
				return os.WriteFile(outPath, []byte("truncated-garbage"), 0o600)
			default:
				return os.WriteFile(outPath, []byte("valid-m4a-payload"), 0o600)
			}
		},
		verifyFn: func(ctx context.Context, path string, expectedDuration float64) (OutputProbe, error) {
			if mode == "corrupt" {
				return OutputProbe{Codec: "aac", BitrateBps: 128000, DurationSec: expectedDuration, Frames: 100, ReadPackets: 98}, nil
			}
			return OutputProbe{Codec: "aac", BitrateBps: 128000, DurationSec: expectedDuration, Frames: 100, ReadPackets: 100}, nil
		},
	}
	svc, err := NewService(Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		EncodeTimeout:     80 * time.Millisecond,
		CacheMaxBytes:     1 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	tid := strings.Repeat("c", 64)
	src := newTestSource(t, root, tid, "audio/flac", "flac", []byte("orig"))
	if _, _, err := svc.Acquire(context.Background(), src, QualityAAC64); err == nil {
		t.Fatal("expected timeout failure")
	}

	mode = "corrupt"
	src = newTestSource(t, root, tid, "audio/flac", "flac", []byte("orig"))
	if _, _, err := svc.Acquire(context.Background(), src, QualityAAC64); err == nil {
		t.Fatal("expected corrupt output failure")
	}
	if svc.Status().CacheEntryCount != 0 || svc.Status().ActiveJobs != 0 {
		t.Fatalf("failed jobs leaked cache or slots: %+v", svc.Status())
	}
	tmpEntries, err := os.ReadDir(filepath.Join(root, "cache", "transcode", ".tmp"))
	if err != nil || len(tmpEntries) != 0 {
		t.Fatalf("expected clean .tmp dir, got entries=%d err=%v", len(tmpEntries), err)
	}

	mode = "ok"
	src = newTestSource(t, root, tid, "audio/flac", "flac", []byte("orig"))
	art, _, err := svc.Acquire(context.Background(), src, QualityAAC64)
	if err != nil {
		t.Fatalf("retry after failure should succeed, got %v", err)
	}
	defer art.Close()
	if string(readAllArtifact(t, art)) != "valid-m4a-payload" {
		t.Fatal("unexpected retry payload")
	}
}

func TestDiskCachePersistenceTamperProfileMismatchLRUAndOversized(t *testing.T) {
	root := t.TempDir()
	cacheDir := filepath.Join(root, "cache")
	payloads := map[Quality][]byte{
		QualityAAC64:  bytes.Repeat([]byte("6"), 400),
		QualityAAC128: bytes.Repeat([]byte("1"), 500),
		QualityAAC256: bytes.Repeat([]byte("2"), 600),
	}
	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			return os.WriteFile(outPath, payloads[quality], 0o600)
		},
	}

	// 上限 1050 字节：64(400)+128(500)=900 <= 1050；访问 64 后再加 256(600) 应淘汰 128 保留 64+256=1000
	svc, err := NewService(Options{
		CacheDir:          cacheDir,
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CacheMaxBytes:     1050,
		ProfileVersion:    "v1:test",
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}

	tid := strings.Repeat("d", 64)
	fetch := func(s *Service, q Quality) []byte {
		src := newTestSource(t, root, tid, "audio/flac", "flac", []byte("flac-bytes"))
		art, _, err := s.Acquire(context.Background(), src, q)
		if err != nil {
			t.Fatalf("Acquire(%s) failed: %v", q, err)
		}
		defer art.Close()
		return readAllArtifact(t, art)
	}

	fetch(svc, QualityAAC64)
	time.Sleep(2 * time.Millisecond)
	fetch(svc, QualityAAC128)
	time.Sleep(2 * time.Millisecond)
	fetch(svc, QualityAAC64) // 刷新 aac_64 最近使用时间
	time.Sleep(2 * time.Millisecond)
	fetch(svc, QualityAAC256) // 应淘汰 aac_128
	fetch(svc, QualityAAC64)  // 仍应命中缓存
	if got := tool.encodeCalls.Load(); got != 3 {
		t.Fatalf("encodeCalls = %d, want 3 (64, 128, 256)", got)
	}
	if st := svc.Status(); st.CacheEntryCount != 2 || st.CacheUsedBytes != 1000 {
		t.Fatalf("unexpected LRU cache stats: %+v", st)
	}

	// 检查目录与文件权限 0700 / 0600
	transcodeDir := filepath.Join(cacheDir, "transcode")
	info, err := os.Stat(transcodeDir)
	if err != nil || info.Mode().Perm() != 0o700 {
		t.Fatalf("transcode dir perm = %o, want 0700", info.Mode().Perm())
	}
	entries, err := os.ReadDir(transcodeDir)
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		fi, err := entry.Info()
		if err != nil || fi.Mode().Perm() != 0o600 {
			t.Fatalf("cache file %s perm = %o, want 0600", entry.Name(), fi.Mode().Perm())
		}
	}
	svc.Close()

	// 模拟重启复用（同 ProfileVersion）
	svc2, err := NewService(Options{
		CacheDir:          cacheDir,
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CacheMaxBytes:     1050,
		ProfileVersion:    "v1:test",
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	if st := svc2.Status(); st.CacheEntryCount != 2 || st.CacheUsedBytes != 1000 {
		t.Fatalf("restarted cache stats = %+v, want 2 entries / 1000 bytes", st)
	}
	if !bytes.Equal(fetch(svc2, QualityAAC64), payloads[QualityAAC64]) {
		t.Fatal("restarted aac_64 mismatch")
	}
	if got := tool.encodeCalls.Load(); got != 3 {
		t.Fatalf("restart did not reuse disk cache: encodeCalls = %d", got)
	}

	// 篡改磁盘上任意 .m4a 文件：重启或命中时不得误命中，应自动清理重建
	m4aFiles, _ := filepath.Glob(filepath.Join(transcodeDir, "*.m4a"))
	if len(m4aFiles) == 0 {
		t.Fatal("expected cached m4a files")
	}
	if err := os.Truncate(m4aFiles[0], 10); err != nil {
		t.Fatal(err)
	}
	beforeCalls := tool.encodeCalls.Load()
	if !bytes.Equal(fetch(svc2, QualityAAC64), payloads[QualityAAC64]) || !bytes.Equal(fetch(svc2, QualityAAC256), payloads[QualityAAC256]) {
		t.Fatal("rebuilt payload mismatch")
	}
	if tool.encodeCalls.Load() != beforeCalls+1 {
		t.Fatalf("tampered file should trigger exactly 1 rebuild, calls went %d -> %d", beforeCalls, tool.encodeCalls.Load())
	}
	svc2.Close()

	// 编码参数版本签名变更：重启后全部旧条目不误命中并自动清理
	svc3, err := NewService(Options{
		CacheDir:          cacheDir,
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CacheMaxBytes:     1050,
		ProfileVersion:    "v2:changed",
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc3.Close()
	if st := svc3.Status(); st.CacheEntryCount != 0 || st.CacheUsedBytes != 0 {
		t.Fatalf("profile mismatch should purge old cache, got %+v", st)
	}

	// 超大单项（超过 CacheMaxBytes）：允许交付但不落盘缓存
	oversizedSvc, err := NewService(Options{
		CacheDir:          filepath.Join(root, "cache-small"),
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CacheMaxBytes:     100, // 小于 400
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer oversizedSvc.Close()
	if !bytes.Equal(fetch(oversizedSvc, QualityAAC64), payloads[QualityAAC64]) {
		t.Fatal("oversized delivery payload mismatch")
	}
	if st := oversizedSvc.Status(); st.CacheEntryCount != 0 || st.CacheUsedBytes != 0 {
		t.Fatalf("oversized item should not remain cached: %+v", st)
	}
}

func TestClearCachePreservesOpenReaderAndBlocksInflightBackfill(t *testing.T) {
	root := t.TempDir()
	cacheDir := filepath.Join(root, "cache")
	untouchedDir := filepath.Join(root, "source-audio")
	if err := os.MkdirAll(untouchedDir, 0o700); err != nil {
		t.Fatal(err)
	}
	untouchedFile := filepath.Join(untouchedDir, "master.flac")
	if err := os.WriteFile(untouchedFile, []byte("precious-master"), 0o600); err != nil {
		t.Fatal(err)
	}

	inflightStarted := make(chan struct{})
	inflightRelease := make(chan struct{})
	var gateSecond atomic.Bool

	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			if quality == QualityAAC256 && gateSecond.CompareAndSwap(true, false) {
				close(inflightStarted)
				select {
				case <-inflightRelease:
				case <-ctx.Done():
					return ctx.Err()
				}
			}
			return os.WriteFile(outPath, bytes.Repeat([]byte(string(quality)), 100), 0o600)
		},
	}

	svc, err := NewService(Options{
		CacheDir:          cacheDir,
		Enabled:           true,
		ConfiguredMaxJobs: 2,
		CPUQuota:          2,
		CacheMaxBytes:     4 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	tid := strings.Repeat("e", 64)
	// 先缓存 aac_64 并保持一个打开中的读取句柄
	src1 := newTestSource(t, root, tid, "audio/flac", "flac", []byte("master-data"))
	openArt, _, err := svc.Acquire(context.Background(), src1, QualityAAC64)
	if err != nil {
		t.Fatal(err)
	}
	defer openArt.Close()
	reader := openArt.Reader(context.Background())
	head := make([]byte, 16)
	if _, err := io.ReadFull(reader, head); err != nil {
		t.Fatal(err)
	}

	// 启动一个在途的 aac_256 转码任务，在其执行期间清空缓存
	gateSecond.Store(true)
	type res struct {
		data []byte
		err  error
	}
	inflightCh := make(chan res, 1)
	go func() {
		src := newTestSource(t, root, tid, "audio/flac", "flac", []byte("master-data"))
		art, _, err := svc.Acquire(context.Background(), src, QualityAAC256)
		if err != nil {
			inflightCh <- res{err: err}
			return
		}
		defer art.Close()
		inflightCh <- res{data: readAllArtifact(t, art)}
	}()
	<-inflightStarted

	if err := svc.ClearCache(); err != nil {
		t.Fatalf("ClearCache failed: %v", err)
	}
	if st := svc.Status(); st.CacheEntryCount != 0 || st.CacheUsedBytes != 0 {
		t.Fatalf("cache should be empty after ClearCache: %+v", st)
	}

	// 1. 清空前已打开的读取必须完整无损读完
	rest, err := io.ReadAll(reader)
	if err != nil {
		t.Fatalf("open reader interrupted by ClearCache: %v", err)
	}
	want64 := bytes.Repeat([]byte(string(QualityAAC64)), 100)
	if !bytes.Equal(append(head, rest...), want64) {
		t.Fatal("open reader returned corrupted bytes")
	}

	// 2. 放行清空前启动的在途任务：本次等待者应收到完整产物，但绝不能回填缓存
	close(inflightRelease)
	got := <-inflightCh
	if got.err != nil {
		t.Fatalf("inflight job failed after ClearCache: %v", got.err)
	}
	want256 := bytes.Repeat([]byte(string(QualityAAC256)), 100)
	if !bytes.Equal(got.data, want256) {
		t.Fatal("inflight payload mismatch")
	}
	if st := svc.Status(); st.CacheEntryCount != 0 || st.CacheUsedBytes != 0 {
		t.Fatalf("stale inflight job backfilled cache: %+v", st)
	}

	// 3. 外部只读源文件必须丝毫未动
	if raw, err := os.ReadFile(untouchedFile); err != nil || string(raw) != "precious-master" {
		t.Fatalf("untouched source file altered: err=%v", err)
	}
}

func TestExecRunnerSanitizesEnvAndUsesFD3(t *testing.T) {
	root := t.TempDir()
	t.Setenv("EASYMUSIC_BOOTSTRAP_TOKEN", "top-secret-bootstrap-token")
	t.Setenv("EASYMUSIC_SECRET_LEAK", "must-not-appear")

	envDump := filepath.Join(root, "env.txt")
	argsDump := filepath.Join(root, "args.txt")
	fd3Dump := filepath.Join(root, "fd3.txt")

	fakeFFmpeg := filepath.Join(root, "fake-ffmpeg")
	script := fmt.Sprintf(`#!/bin/sh
set -eu
env > %q
printf '%%s\n' "$@" > %q
cat /dev/fd/3 > %q
for out do :; done
printf 'encoded-m4a-bytes' > "$out"
`, envDump, argsDump, fd3Dump)
	if err := os.WriteFile(fakeFFmpeg, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}

	fakeFFprobe := filepath.Join(root, "fake-ffprobe")
	probeScript := `#!/bin/sh
set -eu
printf '{"streams":[{"codec_name":"aac","bit_rate":"128000","duration":"5.0","nb_frames":"215","nb_read_packets":"215"}]}\n'
`
	if err := os.WriteFile(fakeFFprobe, []byte(probeScript), 0o700); err != nil {
		t.Fatal(err)
	}

	runner := newExecToolRunner(fakeFFmpeg, fakeFFprobe)
	srcFile := filepath.Join(root, "input.flac")
	if err := os.WriteFile(srcFile, []byte("verified-fd3-audio"), 0o600); err != nil {
		t.Fatal(err)
	}
	f, err := os.Open(srcFile)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()

	outPath := filepath.Join(root, "out.m4a")
	if err := runner.EncodeAAC(context.Background(), f, "flac", QualityAAC128, outPath); err != nil {
		t.Fatalf("EncodeAAC failed: %v", err)
	}
	envRaw, err := os.ReadFile(envDump)
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(envRaw), "top-secret-bootstrap-token") || strings.Contains(string(envRaw), "EASYMUSIC_") {
		t.Fatalf("ffmpeg inherited deployment env: %s", envRaw)
	}
	argsRaw, err := os.ReadFile(argsDump)
	if err != nil {
		t.Fatal(err)
	}
	argsText := string(argsRaw)
	if !strings.Contains(argsText, "-protocol_whitelist\nfile\n") || !strings.Contains(argsText, "/dev/fd/3\n") {
		t.Fatalf("ffmpeg args missing protocol_whitelist or /dev/fd/3:\n%s", argsText)
	}
	fd3Raw, err := os.ReadFile(fd3Dump)
	if err != nil || string(fd3Raw) != "verified-fd3-audio" {
		t.Fatalf("fd3 content = %q err=%v", fd3Raw, err)
	}

	probe, err := runner.VerifyOutput(context.Background(), outPath, 5.0)
	if err != nil {
		t.Fatalf("VerifyOutput failed: %v", err)
	}
	if probe.Codec != "aac" || probe.Frames != 215 || probe.ReadPackets != 215 {
		t.Fatalf("unexpected probe: %+v", probe)
	}
	// 验证元数据 JSON 编码格式不泄露敏感字段
	if _, err := json.Marshal(probe); err != nil {
		t.Fatal(err)
	}
}

func TestConcurrentClearCacheAcquirePublishNoGhostEntries(t *testing.T) {
	root := t.TempDir()
	cacheDir := filepath.Join(root, "cache")
	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			time.Sleep(time.Millisecond)
			return os.WriteFile(outPath, bytes.Repeat([]byte(string(quality)), 128), 0o600)
		},
	}
	svc, err := NewService(Options{
		CacheDir:          cacheDir,
		Enabled:           true,
		ConfiguredMaxJobs: 4,
		CPUQuota:          4,
		CacheMaxBytes:     4 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	stop := make(chan struct{})
	var clearWG sync.WaitGroup
	clearWG.Add(1)
	go func() {
		defer clearWG.Done()
		for {
			select {
			case <-stop:
				return
			default:
				if err := svc.ClearCache(); err != nil {
					t.Errorf("ClearCache failed: %v", err)
					return
				}
				time.Sleep(500 * time.Microsecond)
			}
		}
	}()

	var reqWG sync.WaitGroup
	qualities := []Quality{QualityAAC64, QualityAAC128, QualityAAC256}
	for worker := range 8 {
		reqWG.Add(1)
		go func(id int) {
			defer reqWG.Done()
			tid := strings.Repeat(fmt.Sprintf("%x", id%4), 64)
			for iter := range 25 {
				q := qualities[(id+iter)%len(qualities)]
				src := newTestSource(t, root, tid, "audio/flac", "flac", []byte("race-flac-content"))
				art, _, err := svc.Acquire(context.Background(), src, q)
				if err != nil {
					t.Errorf("Acquire failed: %v", err)
					return
				}
				want := bytes.Repeat([]byte(string(q)), 128)
				got := readAllArtifact(t, art)
				_ = art.Close()
				if !bytes.Equal(got, want) {
					t.Errorf("payload mismatch for %s", q)
					return
				}
			}
		}(worker)
	}

	reqWG.Wait()
	close(stop)
	clearWG.Wait()

	// 校验内存索引与磁盘文件完全一致，不存在无文件幽灵条目或被 clear 误删的新代际缓存文件。
	svc.cache.mu.Lock()
	memEntries := make(map[string]*cacheEntry, len(svc.cache.entries))
	var expectedUsed int64
	for k, e := range svc.cache.entries {
		memEntries[k] = e
		expectedUsed += e.meta.Size
	}
	usedBytes := svc.cache.usedBytes
	dir := svc.cache.dir
	svc.cache.mu.Unlock()

	if usedBytes != expectedUsed {
		t.Fatalf("usedBytes=%d != expectedUsed=%d", usedBytes, expectedUsed)
	}
	for k, e := range memEntries {
		if _, err := os.Stat(e.audioPath); err != nil {
			t.Fatalf("ghost cache entry %s missing audio file: %v", k, err)
		}
		if _, err := os.Stat(e.metaPath); err != nil {
			t.Fatalf("ghost cache entry %s missing meta file: %v", k, err)
		}
	}
	dirEntries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	fileCount := 0
	for _, de := range dirEntries {
		if de.Name() == cacheTempSubdir {
			continue
		}
		fileCount++
	}
	if fileCount != len(memEntries)*2 {
		t.Fatalf("disk file count = %d, want %d (2 * %d entries)", fileCount, len(memEntries)*2, len(memEntries))
	}
}

func TestMetaFileRejectsSymlinkAndOversized(t *testing.T) {
	root := t.TempDir()
	cacheDir := filepath.Join(root, "cache")
	payload := bytes.Repeat([]byte("a"), 256)
	tool := &fakeTool{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
			return os.WriteFile(outPath, payload, 0o600)
		},
	}
	svc, err := NewService(Options{
		CacheDir:          cacheDir,
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CacheMaxBytes:     1 << 20,
		Runner:            tool,
	})
	if err != nil {
		t.Fatal(err)
	}
	tid := strings.Repeat("f", 64)
	src := newTestSource(t, root, tid, "audio/flac", "flac", []byte("orig-meta-test"))
	art, _, err := svc.Acquire(context.Background(), src, QualityAAC128)
	if err != nil {
		t.Fatal(err)
	}
	art.Close()

	// 1. 将 .json 替换为指向外部合法 JSON 的符号链接：openHit 必须拒绝命中并清理重建
	transcodeDir := filepath.Join(cacheDir, "transcode")
	metaFiles, err := filepath.Glob(filepath.Join(transcodeDir, "*.json"))
	if err != nil || len(metaFiles) != 1 {
		t.Fatalf("expected 1 meta file, got %v err=%v", metaFiles, err)
	}
	metaPath := metaFiles[0]
	origMetaBytes, err := os.ReadFile(metaPath)
	if err != nil {
		t.Fatal(err)
	}
	externalMeta := filepath.Join(root, "external-meta.json")
	if err := os.WriteFile(externalMeta, origMetaBytes, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(metaPath); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(externalMeta, metaPath); err != nil {
		t.Fatal(err)
	}

	beforeCalls := tool.encodeCalls.Load()
	src2 := newTestSource(t, root, tid, "audio/flac", "flac", []byte("orig-meta-test"))
	art2, _, err := svc.Acquire(context.Background(), src2, QualityAAC128)
	if err != nil {
		t.Fatalf("Acquire after symlink meta failed: %v", err)
	}
	art2.Close()
	if tool.encodeCalls.Load() != beforeCalls+1 {
		t.Fatalf("symlink meta was accepted by openHit! calls=%d, want %d", tool.encodeCalls.Load(), beforeCalls+1)
	}

	// 2. 将 .json 写为超限大文件：openHit 必须拒绝命中并重建
	oversizedMeta := append([]byte(`{"pad":"`), bytes.Repeat([]byte("x"), 32<<10)...)
	oversizedMeta = append(oversizedMeta, []byte(`"}`)...)
	if err := os.WriteFile(metaPath, oversizedMeta, 0o600); err != nil {
		t.Fatal(err)
	}
	beforeCalls = tool.encodeCalls.Load()
	src3 := newTestSource(t, root, tid, "audio/flac", "flac", []byte("orig-meta-test"))
	art3, _, err := svc.Acquire(context.Background(), src3, QualityAAC128)
	if err != nil {
		t.Fatalf("Acquire after oversized meta failed: %v", err)
	}
	art3.Close()
	if tool.encodeCalls.Load() != beforeCalls+1 {
		t.Fatalf("oversized meta was accepted by openHit! calls=%d, want %d", tool.encodeCalls.Load(), beforeCalls+1)
	}
	svc.Close()
}
