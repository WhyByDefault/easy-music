package streaming

import (
	"bytes"
	"context"
	"crypto/rand"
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
)

type Options struct {
	FFmpeg, Probe, Source string
	Jobs, Bytes           int
	AAC                   bool
}

type mediaInfo struct {
	Codec    string `json:"codec_name"`
	Rate     string `json:"bit_rate"`
	Duration string `json:"duration"`
}

var invalidAudio = errors.New("音频工具或样本无效")

func (o Options) inspect(ctx context.Context, name string) (mediaInfo, error) {
	var result struct{ Streams []mediaInfo }
	out, err := exec.CommandContext(ctx, o.Probe, "-v", "error", "-protocol_whitelist", "file", "-select_streams", "a:0", "-show_entries", "stream=codec_name,bit_rate,duration", "-of", "json", name).Output()
	if err != nil || json.Unmarshal(out, &result) != nil || len(result.Streams) != 1 {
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
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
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
	cmd := exec.CommandContext(ctx, s.options.FFmpeg, "-v", "error", "-xerror", "-y", "-protocol_whitelist", "pipe", "-i", "pipe:0", "-map", "0:a:0", "-c:a", "aac", "-b:a", q+"k", "-movflags", "+faststart", name)
	cmd.Stdin = f
	if err = cmd.Run(); err != nil {
		return nil, err
	}
	meta, err := s.options.inspect(ctx, name)
	duration, _ := strconv.ParseFloat(meta.Duration, 64)
	if err != nil || meta.Codec != "aac" || duration < s.duration-0.1 || duration > s.duration+0.1 {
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
	sync.Mutex
	entries map[string]*product
	clock   uint64
	bytes   int
}

func (s *sample) get(ctx context.Context, q string) (*product, error) {
	c := &s.cache
	c.Lock()
	p := c.entries[q]
	if p == nil {
		p = &product{done: make(chan struct{})}
		c.entries[q] = p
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
	w.Header().Set("X-Request-Id", rand.Text())
	if r.Header.Get("X-P0-Member") != "demo" {
		failure(w, 401, "unauthorized", "需要实验成员身份")
		return
	}
	s.cache.Lock()
	s.cache.entries = make(map[string]*product)
	s.cache.bytes = 0
	s.cache.Unlock()
	w.WriteHeader(204)
}

func Register(mux *http.ServeMux, dir string, o Options) error {
	if o.Jobs < 0 || o.Jobs > 3 || o.Bytes < 0 {
		return errors.New("转码并发须为 0–3，容量不能为负")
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
		return err
	}
	s.dir, s.options = dir, o
	s.slots = make(chan struct{}, o.Jobs)
	s.cache.entries = make(map[string]*product)
	if o.Jobs > 0 || o.AAC {
		if _, err = exec.LookPath(o.FFmpeg); o.Jobs > 0 && err != nil {
			return errors.New("FFmpeg 不可用")
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		info, err := o.inspect(ctx, s.path)
		if err != nil || o.AAC && info.Codec != "aac" || !o.AAC && info.Codec != "pcm_s16le" {
			return invalidAudio
		}
		s.duration, _ = strconv.ParseFloat(info.Duration, 64)
		if o.AAC {
			s.rate, _ = strconv.Atoi(info.Rate)
		}
	}
	mux.Handle("GET /v1/audio/{id}", s)
	mux.HandleFunc("DELETE /v1/audio-cache", s.clear)
	return nil
}

func (s *sample) deliver(w http.ResponseWriter, r *http.Request, q string) {
	if s.options.Jobs == 0 {
		failure(w, 409, "transcode_disabled", "转码已关闭，请选择原音")
		return
	}
	p, err := s.get(r.Context(), q)
	if err != nil {
		failure(w, 503, "transcode_failed", "转码失败，请重试")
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
