// Package streaming 提供仅用于本机合成样本的原音读取。
package streaming

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/httpapi"
)

type sample struct {
	dir                  string
	options              Options
	slots                chan struct{}
	duration             float64
	rate                 int
	cache                cache
	path, delisted, etag string
	info                 os.FileInfo
}

// newSample 在启动阶段计算强标识，范围读取不重复扫描整首音频。
func newSample(name, dir string) (*sample, error) {
	s := &sample{path: name, delisted: filepath.Join(dir, "delisted")}
	f, info, err := s.open()
	if err != nil {
		return nil, err
	}
	defer f.Close()
	digest := sha256.New()
	n, err := io.Copy(digest, f)
	if err != nil || n != info.Size() || n == 0 {
		return nil, errors.New("原音样本无效")
	}
	s.info = info
	s.etag = fmt.Sprintf(`"%x"`, digest.Sum(nil))
	return s, nil
}

func (s *sample) open() (*os.File, os.FileInfo, error) {
	invalid := errors.New("原音样本不可读或已变更")
	before, err := os.Lstat(s.path)
	if err != nil || !before.Mode().IsRegular() {
		return nil, nil, invalid
	}
	f, err := os.Open(s.path)
	if err != nil {
		return nil, nil, invalid
	}
	info, err := f.Stat()
	if err != nil || !os.SameFile(before, info) || (s.info != nil &&
		(!os.SameFile(s.info, info) || info.Size() != s.info.Size() || !info.ModTime().Equal(s.info.ModTime()))) {
		f.Close()
		return nil, nil, invalid
	}
	return f, info, nil
}

func (s *sample) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	httpapi.Begin(w)
	w.Header().Set("Cache-Control", "private, no-store")
	if r.Header.Get("X-P0-Member") != "demo" {
		httpapi.Failure(w, 401, "unauthorized", "需要实验成员身份")
		return
	}
	if r.PathValue("id") != "1" {
		httpapi.Failure(w, 404, "unknown_track", "曲目不存在")
		return
	}
	if !s.available(w) {
		return
	}
	f, _, err := s.open()
	if err != nil {
		httpapi.Failure(w, 503, "unavailable", "原音暂不可用")
		return
	}
	defer f.Close()
	params, e := url.ParseQuery(r.URL.RawQuery)
	q := params.Get("quality")
	if e != nil || len(params["quality"]) > 1 || params.Has("quality") && q != "original" && q != "64" && q != "128" && q != "256" {
		httpapi.Failure(w, 400, "invalid_quality", "音质无效")
		return
	}
	rate, _ := strconv.Atoi(q)
	// 兼容 AAC 同档实测码率允许高出目标 1%，仅对目标值做整数运算。
	target := rate * 1000
	if target > 0 && (!s.options.AAC || s.rate > target+target/100) {
		s.deliver(w, r, q)
		return
	}
	w.Header().Set("X-Quality", "original")
	w.Header().Set("ETag", s.etag)
	if s.options.AAC {
		w.Header().Set("Content-Type", "audio/mp4")
	} else {
		w.Header().Set("Content-Type", "audio/wav")
	}
	serve(w, r, f, s.info.Size())
}

func (s *sample) available(w http.ResponseWriter) bool {
	if _, err := os.Lstat(s.delisted); err == nil {
		httpapi.Failure(w, 410, "delisted", "曲目已下架")
		return false
	} else if !errors.Is(err, os.ErrNotExist) {
		httpapi.Failure(w, 503, "unavailable", "无法核实曲目状态")
		return false
	}
	return true
}

func serve(w http.ResponseWriter, r *http.Request, f io.ReadSeeker, size int64) {
	out := &audioResponse{ResponseWriter: w, size: size}
	if r.Method == http.MethodHead {
		r = r.Clone(r.Context())
		r.Header.Del("Range")
	}
	ranges := r.Header.Values("Range")
	if len(ranges) > 1 || !validRange(r.Header.Get("Range")) {
		out.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
		return
	}
	http.ServeContent(out, r, "", time.Time{}, f)
}

// 标准库处理区间裁切与总读取量。额外限制段数，拒绝空段和零长度后缀。
func validRange(value string) bool {
	if value == "" {
		return true
	}
	parts, ok := strings.CutPrefix(value, "bytes=")
	if !ok || strings.Count(parts, ",") >= 8 {
		return false
	}
	for part := range strings.SplitSeq(parts, ",") {
		span := strings.TrimSpace(part)
		lo, hi, ok := strings.Cut(span, "-")
		if !ok || strings.Trim(lo+hi, "0123456789") != "" || (lo == "" && strings.Trim(hi, "0") == "") {
			return false
		}
	}
	return true
}

// 将 ServeContent 的错误转成契约 JSON，丢弃随后写入的纯文本。
type audioResponse struct {
	http.ResponseWriter
	size     int64
	rejected bool
}

func (w *audioResponse) WriteHeader(code int) {
	if code < 400 {
		w.ResponseWriter.WriteHeader(code)
		return
	}
	w.rejected = true
	w.Header().Del("ETag")
	w.Header().Del("Content-Length")
	switch code {
	case http.StatusRequestedRangeNotSatisfiable:
		w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", w.size))
		httpapi.Failure(w.ResponseWriter, code, "invalid_range", "无效的字节范围")
	case http.StatusPreconditionFailed:
		httpapi.Failure(w.ResponseWriter, code, "precondition_failed", "原音已变更")
	default:
		httpapi.Failure(w.ResponseWriter, code, "stream_failed", "读取原音失败")
	}
}

func (w *audioResponse) Write(b []byte) (int, error) {
	if w.rejected {
		return len(b), nil
	}
	return w.ResponseWriter.Write(b)
}
