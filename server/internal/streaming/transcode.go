package streaming

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/httpapi"
)

type Options struct {
	FFmpeg, Probe, Source string
	Jobs, Bytes           int
	AAC                   bool
}

func (o Options) ValidateLimits() error {
	if o.Jobs < 0 || o.Jobs > 3 {
		return errors.New("-jobs 超出范围 (0–3)")
	}
	if o.Bytes < 0 {
		return errors.New("-cache-bytes 不能为负")
	}
	return nil
}

type mediaInfo struct {
	Frames   string `json:"nb_frames"`
	Packets  string `json:"nb_read_packets"`
	Codec    string `json:"codec_name"`
	Rate     string `json:"bit_rate"`
	Duration string `json:"duration"`
}

var invalidAudio = errors.New("音频工具或样本无效")

func (o Options) inspect(ctx context.Context, name string) (mediaInfo, error) {
	var result struct{ Streams []mediaInfo }
	var diagnostics bytes.Buffer
	cmd := exec.CommandContext(ctx, o.Probe, "-v", "error", "-protocol_whitelist", "file", "-select_streams", "a:0", "-show_entries", "stream=codec_name,bit_rate,duration,nb_frames,nb_read_packets", "-count_packets", "-of", "json", name)
	cmd.Stderr = &diagnostics
	out, err := cmd.Output()
	if err != nil || diagnostics.Len() > 0 || json.Unmarshal(out, &result) != nil || len(result.Streams) != 1 {
		return mediaInfo{}, invalidAudio
	}
	m := result.Streams[0]
	d, e := strconv.ParseFloat(m.Duration, 64)
	rate, r := strconv.Atoi(m.Rate)
	if e != nil || r != nil || rate <= 0 || !(d > 0 && d <= 300) {
		return mediaInfo{}, invalidAudio
	}
	return m, nil
}

func (s *sample) encode(q string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(s.cache.ctx, 20*time.Second)
	defer cancel()
	select {
	case s.slots <- struct{}{}:
		defer func() { <-s.slots }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	f, _, err := s.open()
	if err != nil {
		return nil, err
	}
	defer f.Close()
	tmp, err := os.CreateTemp(s.dir, "aac-*.m4a")
	if err != nil {
		return nil, err
	}
	name := tmp.Name()
	defer os.Remove(name)
	if err = tmp.Close(); err != nil {
		return nil, err
	}
	cmd := exec.CommandContext(ctx, s.options.FFmpeg, "-v", "error", "-xerror", "-y", "-protocol_whitelist", "file", "-i", "/dev/fd/3", "-map", "0:a:0", "-c:a", "aac", "-b:a", q+"k", "-movflags", "+faststart", name)
	cmd.ExtraFiles = []*os.File{f}
	if err = cmd.Run(); err != nil {
		return nil, err
	}
	meta, err := s.options.inspect(ctx, name)
	duration, _ := strconv.ParseFloat(meta.Duration, 64)
	if err != nil || meta.Codec != "aac" || meta.Frames == "" || meta.Frames != meta.Packets || duration < s.duration-0.1 || duration > s.duration+0.1 {
		return nil, invalidAudio
	}
	return os.ReadFile(name)
}

type product struct {
	done chan struct{}
	data []byte
	etag string
	err  error
	used uint64
}

// 每个样本绑定一个不可变内容摘要。等待者独立取消，清空时替换整代索引。
type cache struct {
	ctx     context.Context
	cancel  context.CancelFunc
	running sync.WaitGroup
	sync.Mutex
	entries map[string]*product
	clock   uint64
	bytes   int
}

func (s *sample) get(ctx context.Context, q string) (*product, error) {
	c := &s.cache
	c.Lock()
	if c.ctx.Err() != nil {
		c.Unlock()
		return nil, c.ctx.Err()
	}
	p := c.entries[q]
	if p == nil {
		p = &product{done: make(chan struct{})}
		c.entries[q] = p
		c.running.Add(1)
		go s.generate(q, p)
	}
	c.clock++
	p.used = c.clock
	c.Unlock()
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-p.done:
		return p, p.err
	}
}

func (s *sample) generate(q string, p *product) {
	defer s.cache.running.Done()
	data, err := s.encode(q)
	tag := fmt.Sprintf(`"%x"`, sha256.Sum256(data))
	c := &s.cache
	c.Lock()
	defer c.Unlock()
	p.data, p.err, p.etag = data, err, tag
	close(p.done)
	if c.entries[q] != p {
		return
	}
	if err != nil || len(data) > s.options.Bytes {
		delete(c.entries, q)
		return
	}
	c.bytes += len(data)
	for c.bytes > s.options.Bytes {
		victim := q
		for k, v := range c.entries {
			if v.data != nil && v.used < c.entries[victim].used {
				victim = k
			}
		}
		c.bytes -= len(c.entries[victim].data)
		delete(c.entries, victim)
	}
}

func (s *sample) clear(w http.ResponseWriter, r *http.Request) {
	httpapi.Begin(w)
	if r.Header.Get("X-P0-Member") != "demo" {
		httpapi.Failure(w, 401, "unauthorized", "需要实验成员身份")
		return
	}
	s.cache.Lock()
	s.cache.entries = make(map[string]*product)
	s.cache.bytes = 0
	s.cache.Unlock()
	w.WriteHeader(204)
}

func Register(mux *http.ServeMux, dir string, o Options) (func(), error) {
	if err := o.ValidateLimits(); err != nil {
		return nil, err
	}
	if o.Source == "" {
		o.Source = dir
	}
	name := "original.wav"
	if o.AAC {
		name = "original.m4a"
	}
	s, err := newSample(filepath.Join(o.Source, name), dir)
	if err != nil {
		return nil, err
	}
	s.dir, s.options = dir, o
	s.slots = make(chan struct{}, o.Jobs)
	s.cache.entries = make(map[string]*product)
	if o.Jobs > 0 || o.AAC {
		if _, err = exec.LookPath(o.FFmpeg); o.Jobs > 0 && err != nil {
			return nil, errors.New("FFmpeg 不可用")
		}
		if _, err = exec.LookPath(o.Probe); err != nil {
			return nil, errors.New("音频工具 ffprobe 不可用")
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		info, err := o.inspect(ctx, s.path)
		if err != nil || o.AAC && info.Codec != "aac" || !o.AAC && info.Codec != "pcm_s16le" {
			return nil, invalidAudio
		}
		s.duration, _ = strconv.ParseFloat(info.Duration, 64)
		if o.AAC {
			s.rate, _ = strconv.Atoi(info.Rate)
		}
	}
	s.cache.ctx, s.cache.cancel = context.WithCancel(context.Background())
	mux.Handle("GET /v1/audio/{id}", s)
	mux.HandleFunc("DELETE /v1/audio-cache", s.clear)
	return func() {
		s.cache.Lock()
		s.cache.cancel()
		s.cache.Unlock()
		s.cache.running.Wait()
	}, nil
}

func (s *sample) deliver(w http.ResponseWriter, r *http.Request, q string) {
	if s.options.Jobs == 0 {
		httpapi.Failure(w, 409, "transcode_disabled", "转码已关闭，请选择原音")
		return
	}
	p, err := s.get(r.Context(), q)
	if err != nil {
		httpapi.Failure(w, 503, "transcode_failed", "转码失败，请重试")
		return
	}
	if !s.available(w) {
		return
	}
	w.Header().Set("ETag", p.etag)
	w.Header().Set("X-Quality", q)
	w.Header().Set("Content-Type", "audio/mp4")
	serve(w, r, bytes.NewReader(p.data), int64(len(p.data)))
}
