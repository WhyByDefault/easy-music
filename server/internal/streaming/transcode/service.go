package transcode

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"os"
	"runtime"
	"slices"
	"sync"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

var (
	// ErrDisabled 表示服务端未启用转码或有效并发上限为 0。
	ErrDisabled = errors.New("转码已关闭")
	// ErrBusy 表示转码等待队列已满或等待槽位超时。
	ErrBusy = errors.New("转码队列繁忙")
	// ErrFailed 表示受控媒体工具执行失败、超时或产物未通过完整性校验。
	ErrFailed = errors.New("转码失败")
)

// SourceInput 封装待探测或转码的核准源音频句柄，移交后由转码服务负责关闭。
type SourceInput struct {
	TrackID   string
	Digest    string
	MIME      string
	Demuxer   string
	File      *os.File
	Unchanged func() bool
	closeFn   func() error
	closed    bool
}

// FromOriginal 将已核实的原音句柄包装为 SourceInput。
func FromOriginal(media *catalogscan.OriginalAudio) *SourceInput {
	if media == nil {
		return nil
	}
	return &SourceInput{
		TrackID:   media.TrackID,
		Digest:    media.Digest,
		MIME:      media.MIME,
		Demuxer:   media.Demuxer,
		File:      media.File(),
		Unchanged: media.Unchanged,
		closeFn:   media.Close,
	}
}

// Close 幂等关闭底层只读源文件句柄。
func (s *SourceInput) Close() error {
	if s == nil || s.closed {
		return nil
	}
	s.closed = true
	if s.closeFn != nil {
		return s.closeFn()
	}
	if s.File != nil {
		return s.File.Close()
	}
	return nil
}

// Options 配置正式转码服务的并发上限、等待边界、超时与磁盘缓存。
type Options struct {
	CacheDir          string
	FFmpegPath        string
	FFprobePath       string
	Enabled           bool
	ConfiguredMaxJobs int
	CPUQuota          int
	MaxWaitingQueue   int
	WaitTimeout       time.Duration
	EncodeTimeout     time.Duration
	ProbeTimeout      time.Duration
	CacheMaxBytes     int64
	ProfileVersion    string
	Runner            ToolRunner
}

// Status 表示转码服务的运行状态与派生磁盘缓存统计（领域视图）。
type Status struct {
	Enabled            bool
	ConfiguredMaxJobs  int
	EffectiveMaxJobs   int
	ActiveJobs         int
	WaitingRequests    int
	MaxWaitingQueue    int
	CacheMaxBytes      int64
	CacheUsedBytes     int64
	CacheEntryCount    int
	CleanupScope       string
	SupportedQualities []string
	ProfileVersion     string
}

type slotWaiter struct {
	grant chan struct{}
}

type inflightJob struct {
	key        string
	quality    Quality
	epoch      uint64
	ctx        context.Context
	cancel     context.CancelFunc
	done       chan struct{}
	slotWaiter *slotWaiter
	waiters    int32
	completed  bool
	shared     *sharedFile
	meta       cacheMetadata
	err        error
}

// Service 管理并发去重的 AAC 转码任务、槽位队列与磁盘 LRU 缓存。
type Service struct {
	enabled           bool
	configuredMaxJobs int
	effectiveMaxJobs  int
	maxWaitingQueue   int
	waitTimeout       time.Duration
	encodeTimeout     time.Duration
	probeTimeout      time.Duration
	profileVersion    string
	runner            ToolRunner
	cache             *diskCache

	ctx    context.Context
	cancel context.CancelFunc
	wg     sync.WaitGroup

	mu              sync.Mutex
	inflight        map[string]*inflightJob
	activeJobs      int
	slotQueue       []*slotWaiter
	waitingRequests int
}

// NewService 初始化正式转码服务与受控磁盘缓存目录。
func NewService(opts Options) (*Service, error) {
	profile := opts.ProfileVersion
	if profile == "" {
		profile = DefaultProfileVersion
	}
	cpuQuota := opts.CPUQuota
	if cpuQuota <= 0 {
		cpuQuota = runtime.GOMAXPROCS(0)
	}
	configured := opts.ConfiguredMaxJobs
	if configured < 0 {
		configured = 0
	}
	if configured > 8 {
		configured = 8
	}
	effective := platform.EffectiveTranscodeMaxJobs(opts.Enabled, configured, cpuQuota)
	maxWait := opts.MaxWaitingQueue
	if maxWait <= 0 {
		if effective > 0 {
			maxWait = max(16, effective*8)
		} else {
			maxWait = 0
		}
	}
	waitTimeout := opts.WaitTimeout
	if waitTimeout <= 0 {
		waitTimeout = 30 * time.Second
	}
	encodeTimeout := opts.EncodeTimeout
	if encodeTimeout <= 0 {
		encodeTimeout = 30 * time.Second
	}
	probeTimeout := opts.ProbeTimeout
	if probeTimeout <= 0 {
		probeTimeout = 15 * time.Second
	}
	runner := opts.Runner
	if runner == nil {
		runner = newExecToolRunner(opts.FFmpegPath, opts.FFprobePath)
	}
	cache, err := newDiskCache(opts.CacheDir, opts.CacheMaxBytes, profile)
	if err != nil {
		return nil, err
	}

	ctx, cancel := context.WithCancel(context.Background())
	return &Service{
		enabled:           opts.Enabled,
		configuredMaxJobs: configured,
		effectiveMaxJobs:  effective,
		maxWaitingQueue:   maxWait,
		waitTimeout:       waitTimeout,
		encodeTimeout:     encodeTimeout,
		probeTimeout:      probeTimeout,
		profileVersion:    profile,
		runner:            runner,
		cache:             cache,
		ctx:               ctx,
		cancel:            cancel,
		inflight:          make(map[string]*inflightJob),
	}, nil
}

// Close 取消所有在途转码任务并等待后台协程回收完毕。
func (s *Service) Close() {
	if s == nil {
		return
	}
	s.cancel()
	s.wg.Wait()
	_ = s.cache.cleanTempDir()
}

// Enabled 返回转码是否处于实际可用状态（开关打开且有效并发数大于 0）。
func (s *Service) Enabled() bool {
	return s != nil && s.enabled && s.effectiveMaxJobs > 0
}

// MaxWaitAndEncodeDuration 返回单次转码请求最长可能经历的等待、探测与编码总耗时，
// 供 HTTP 层在等待期间放宽响应写截止时间。
func (s *Service) MaxWaitAndEncodeDuration() time.Duration {
	if s == nil {
		return 0
	}
	return s.waitTimeout + s.encodeTimeout + 2*s.probeTimeout
}

// Status 返回脱敏的转码运行状态与缓存统计。
func (s *Service) Status() Status {
	s.mu.Lock()
	active := s.activeJobs
	waiting := s.waitingRequests
	maxBytes, usedBytes, entryCount := s.cache.stats()
	s.mu.Unlock()
	return Status{
		Enabled:            s.Enabled(),
		ConfiguredMaxJobs:  s.configuredMaxJobs,
		EffectiveMaxJobs:   s.effectiveMaxJobs,
		ActiveJobs:         active,
		WaitingRequests:    waiting,
		MaxWaitingQueue:    s.maxWaitingQueue,
		CacheMaxBytes:      maxBytes,
		CacheUsedBytes:     usedBytes,
		CacheEntryCount:    entryCount,
		CleanupScope:       DefaultCleanupScope,
		SupportedQualities: SupportedQualities(),
		ProfileVersion:     s.profileVersion,
	}
}

// ClearCache 清空派生磁盘转码缓存，解绑旧代际在途任务（不中止已有读取，也不允许旧任务回填缓存）。
func (s *Service) ClearCache() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	err := s.cache.clear()
	s.inflight = make(map[string]*inflightJob)
	return err
}

// CanPassthrough 判断核准源是否属于容器适配且实测码率在 1% 容差内的兼容 AAC，可直接交付原音。
func (s *Service) CanPassthrough(ctx context.Context, src *SourceInput, target Quality) (bool, error) {
	if src == nil || target == QualityOriginal {
		return true, nil
	}
	// 仅 MP4 容器（.m4a）中的首音频流 AAC 视为容器适配的兼容直传源。
	if src.MIME != outputMIME {
		return false, nil
	}
	probeCtx, cancel := context.WithTimeout(ctx, s.probeTimeout)
	defer cancel()
	probe, err := s.runner.ProbeSource(probeCtx, src.File, src.Demuxer)
	if err != nil {
		// 探测失败时不误判为可直传；后续若转码开启会走转码失败，若关闭则返回 transcode_disabled。
		return false, nil
	}
	return probe.Codec == "aac" && target.WithinPassthroughTolerance(probe.BitrateBps), nil
}

func (s *Service) cacheKey(trackID, sourceDigest string, q Quality) string {
	h := sha256.New()
	h.Write([]byte(trackID))
	h.Write([]byte{0})
	h.Write([]byte(sourceDigest))
	h.Write([]byte{0})
	h.Write([]byte(q))
	h.Write([]byte{0})
	h.Write([]byte(s.profileVersion))
	return hex.EncodeToString(h.Sum(nil))
}

// Acquire 获取指定档位的转码产物。调用后 src 的所有权归 Acquire 管理，无论成功失败都会自动关闭。
// waited 为真表示本次请求经历了在途转码等待，调用方应在交付前复核权限与曲目状态。
func (s *Service) Acquire(ctx context.Context, src *SourceInput, target Quality) (*Artifact, bool, error) {
	if src == nil || target == QualityOriginal {
		_ = src.Close()
		return nil, false, ErrFailed
	}
	if !s.Enabled() {
		_ = src.Close()
		return nil, false, ErrDisabled
	}
	if err := ctx.Err(); err != nil {
		_ = src.Close()
		return nil, false, err
	}

	key := s.cacheKey(src.TrackID, src.Digest, target)

	// 1. 优先命中并校验磁盘缓存
	if art, ok := s.cache.openHit(key); ok {
		_ = src.Close()
		return art, false, nil
	}

	// 2. 查重或启动在途任务
	s.mu.Lock()
	if s.ctx.Err() != nil {
		s.mu.Unlock()
		_ = src.Close()
		return nil, false, ErrFailed
	}
	// 再次在锁内检查是否有同键在途任务
	job, exists := s.inflight[key]
	if exists {
		job.waiters++
		s.waitingRequests++
		s.mu.Unlock()
		_ = src.Close()
		return s.waitJob(ctx, job)
	}

	// 新任务准入：必须有空闲槽位或等待队列未满
	hasSlot := s.activeJobs < s.effectiveMaxJobs
	if !hasSlot && len(s.slotQueue) >= s.maxWaitingQueue {
		s.mu.Unlock()
		_ = src.Close()
		return nil, false, ErrBusy
	}

	var waiter *slotWaiter
	if hasSlot {
		s.activeJobs++
	} else {
		waiter = &slotWaiter{grant: make(chan struct{})}
		s.slotQueue = append(s.slotQueue, waiter)
	}

	jobCtx, jobCancel := context.WithCancel(s.ctx)
	job = &inflightJob{
		key:        key,
		quality:    target,
		epoch:      s.cache.currentEpoch(),
		ctx:        jobCtx,
		cancel:     jobCancel,
		done:       make(chan struct{}),
		slotWaiter: waiter,
		waiters:    1,
	}
	s.inflight[key] = job
	s.waitingRequests++
	s.wg.Add(1)
	s.mu.Unlock()

	go s.runJob(job, src)
	return s.waitJob(ctx, job)
}

func (s *Service) waitJob(ctx context.Context, job *inflightJob) (*Artifact, bool, error) {
	select {
	case <-job.done:
		s.mu.Lock()
		s.waitingRequests--
		err := job.err
		sf := job.shared
		meta := job.meta
		s.mu.Unlock()
		if err != nil {
			return nil, true, err
		}
		return sf.artifact(meta.Size, meta.SHA256, meta.MIME, meta.Quality), true, nil

	case <-ctx.Done():
		s.mu.Lock()
		s.waitingRequests--
		if job.completed {
			// 任务已完成并已为本等待者分配 1 份引用，必须归还。
			sf := job.shared
			s.mu.Unlock()
			_ = sf.release()
			return nil, true, ctx.Err()
		}
		job.waiters--
		if job.waiters == 0 {
			if cur := s.inflight[job.key]; cur == job {
				delete(s.inflight, job.key)
			}
			// 先释放排队名额，再向最后一个等待者返回取消。
			s.removeSlotWaiterLocked(job.slotWaiter)
			job.cancel()
		}
		s.mu.Unlock()
		return nil, true, ctx.Err()
	}
}

func (s *Service) runJob(job *inflightJob, src *SourceInput) {
	defer s.wg.Done()
	defer job.cancel()
	defer src.Close()

	// 若尚未持有编码槽位，则在有界等待时间内等待槽位分配或取消。
	if job.slotWaiter != nil {
		if err := s.awaitSlot(job.ctx, job.slotWaiter); err != nil {
			s.finishJob(job, nil, cacheMetadata{}, err)
			return
		}
	}
	defer s.releaseSlot()

	// 拿到槽位后再检查一次磁盘缓存（可能排队期间已有同键任务完成）。
	if art, ok := s.cache.openHit(job.key); ok {
		s.finishJobFromHit(job, art)
		return
	}

	tmpPath, meta, err := s.executeEncode(job, src)
	if err != nil {
		s.finishJob(job, nil, cacheMetadata{}, err)
		return
	}

	// 先以 1 份临时引用发布并打开只读句柄，随后在持锁关闭 job.done 前按实时 waiters 精确设置引用计数。
	sf, pubErr := s.cache.publish(job.epoch, meta, tmpPath, 1)
	if pubErr != nil {
		s.finishJob(job, nil, cacheMetadata{}, ErrFailed)
		return
	}

	var dropSF *sharedFile
	s.mu.Lock()
	if cur := s.inflight[job.key]; cur == job {
		delete(s.inflight, job.key)
	}
	if job.waiters <= 0 {
		dropSF = sf
		sf = nil
	} else if sf != nil {
		sf.refs.Store(job.waiters)
	}
	job.shared = sf
	job.meta = meta
	job.err = nil
	job.completed = true
	close(job.done)
	s.mu.Unlock()
	if dropSF != nil {
		_ = dropSF.release()
	}
}

func (s *Service) finishJobFromHit(job *inflightJob, art *Artifact) {
	defer art.Close()
	s.mu.Lock()
	if cur := s.inflight[job.key]; cur == job {
		delete(s.inflight, job.key)
	}
	var sf *sharedFile
	if job.waiters > 0 {
		// 复用已打开的只读 fd，按等待者数量增加引用计数。
		art.shared.refs.Add(job.waiters)
		sf = art.shared
	}
	job.shared = sf
	job.meta = cacheMetadata{
		Key:     job.key,
		Quality: art.Quality,
		MIME:    art.MIME,
		Size:    art.Size,
		SHA256:  art.Digest,
	}
	job.err = nil
	job.completed = true
	close(job.done)
	s.mu.Unlock()
}

func (s *Service) finishJob(job *inflightJob, sf *sharedFile, meta cacheMetadata, err error) {
	s.mu.Lock()
	if cur := s.inflight[job.key]; cur == job {
		delete(s.inflight, job.key)
	}
	job.shared = sf
	job.meta = meta
	job.err = err
	job.completed = true
	close(job.done)
	s.mu.Unlock()
}

func (s *Service) awaitSlot(ctx context.Context, waiter *slotWaiter) error {
	timer := time.NewTimer(s.waitTimeout)
	defer timer.Stop()

	select {
	case <-waiter.grant:
		return nil
	case <-ctx.Done():
		s.cancelSlotWaiter(waiter)
		return ctx.Err()
	case <-timer.C:
		s.cancelSlotWaiter(waiter)
		return ErrBusy
	}
}

func (s *Service) cancelSlotWaiter(waiter *slotWaiter) {
	s.mu.Lock()
	removed := s.removeSlotWaiterLocked(waiter)
	s.mu.Unlock()
	if !removed {
		// 槽位已在取消前授予给该 waiter，必须立刻归还槽位避免泄露。
		select {
		case <-waiter.grant:
			s.releaseSlot()
		default:
		}
	}
}

// removeSlotWaiterLocked 仅移除仍在队列中的等待项。已授予的编码槽位由工作协程归还。
func (s *Service) removeSlotWaiterLocked(waiter *slotWaiter) bool {
	index := slices.Index(s.slotQueue, waiter)
	if index < 0 {
		return false
	}
	s.slotQueue = slices.Delete(s.slotQueue, index, index+1)
	return true
}

func (s *Service) releaseSlot() {
	s.mu.Lock()
	if len(s.slotQueue) > 0 {
		next := s.slotQueue[0]
		s.slotQueue = s.slotQueue[1:]
		close(next.grant)
		s.mu.Unlock()
		return
	}
	s.activeJobs--
	if s.activeJobs < 0 {
		s.activeJobs = 0
	}
	s.mu.Unlock()
}

func (s *Service) executeEncode(job *inflightJob, src *SourceInput) (string, cacheMetadata, error) {
	probeCtx, cancelProbe := context.WithTimeout(job.ctx, s.probeTimeout)
	srcProbe, err := s.runner.ProbeSource(probeCtx, src.File, src.Demuxer)
	cancelProbe()
	if err != nil {
		return "", cacheMetadata{}, ErrFailed
	}

	tmpPath, err := s.cache.createTempAudioPath()
	if err != nil {
		return "", cacheMetadata{}, ErrFailed
	}
	keepTmp := false
	defer func() {
		if !keepTmp {
			_ = os.Remove(tmpPath)
		}
	}()

	encCtx, cancelEnc := context.WithTimeout(job.ctx, s.encodeTimeout)
	err = s.runner.EncodeAAC(encCtx, src.File, src.Demuxer, job.quality, tmpPath)
	cancelEnc()
	if err != nil {
		return "", cacheMetadata{}, ErrFailed
	}
	if src.Unchanged != nil && !src.Unchanged() {
		return "", cacheMetadata{}, ErrFailed
	}

	verCtx, cancelVer := context.WithTimeout(job.ctx, s.probeTimeout)
	outProbe, err := s.runner.VerifyOutput(verCtx, tmpPath, srcProbe.DurationSec)
	cancelVer()
	if err != nil || !validOutputProbe(outProbe, srcProbe.DurationSec) {
		return "", cacheMetadata{}, ErrFailed
	}

	size, digest, err := hashRegularFile(tmpPath)
	if err != nil {
		return "", cacheMetadata{}, ErrFailed
	}

	keepTmp = true
	return tmpPath, cacheMetadata{
		Version:        cacheMetaVersion,
		Key:            job.key,
		TrackID:        src.TrackID,
		SourceDigest:   src.Digest,
		Quality:        job.quality,
		ProfileVersion: s.profileVersion,
		MIME:           outputMIME,
		Size:           size,
		SHA256:         digest,
	}, nil
}
