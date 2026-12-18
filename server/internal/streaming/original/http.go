// Package original 交付正式曲库中经过核实的原音字节。
package original

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	writeIdleTimeout = 30 * time.Second
	verifyTimeout    = 20 * time.Second
)

var trackID = regexp.MustCompile(`^[0-9a-f]{64}$`)

func Register(mux *http.ServeMux, catalog *catalogscan.Scanner, requireAuth func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("GET /v1/audio/{id}", requireAuth(false, func(w http.ResponseWriter, r *http.Request) {
		id := r.PathValue("id")
		if !trackID.MatchString(id) {
			writeProblem(w, http.StatusNotFound, "unknown_track", "曲目不存在")
			return
		}
		params, err := url.ParseQuery(r.URL.RawQuery)
		if err != nil || params.Has("quality") && (len(params["quality"]) != 1 || params.Get("quality") != "original") {
			writeProblem(w, http.StatusBadRequest, "invalid_quality", "音质无效")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), verifyTimeout)
		media, err := catalog.OpenOriginal(ctx, id)
		cancel()
		switch {
		case errors.Is(err, catalogscan.ErrUnknownTrack):
			writeProblem(w, http.StatusNotFound, "unknown_track", "曲目不存在")
		case errors.Is(err, catalogscan.ErrMissingTrack):
			writeProblem(w, http.StatusNotFound, "track_missing", "曲目已确认缺失")
		case errors.Is(err, catalogscan.ErrDelistedTrack):
			writeProblem(w, http.StatusGone, "track_delisted", "曲目已手工下架")
		case err != nil:
			writeProblem(w, http.StatusServiceUnavailable, "audio_unavailable", "原音暂不可用")
		default:
			defer media.Close()
			serve(w, r, media)
		}
	}))
}

func serve(w http.ResponseWriter, r *http.Request, media *catalogscan.OriginalAudio) {
	etag := `"` + media.Digest + `"`
	ifRange := r.Header.Values("If-Range")
	switch {
	case r.Method == http.MethodHead:
		r.Header.Del("Range")
	case len(ifRange) > 0 && (len(ifRange) != 1 || ifRange[0] != etag):
		// 验证值不符时忽略整个 Range，ServeContent 仍先核对 If-Match 等前置条件。
		r.Header.Del("Range")
	case !validRange(r.Header.Values("Range")):
		r.Header.Set("Range", "bytes=invalid")
	}
	r.Header.Del("If-Range")
	for _, name := range [...]string{"If-Match", "If-None-Match"} {
		if values := r.Header.Values(name); len(values) > 1 {
			r.Header.Set(name, strings.Join(values, ","))
		}
	}
	w.Header().Set("Content-Type", media.MIME)
	w.Header().Set("ETag", etag)
	w.Header().Set("X-Quality", "original")
	out := &audioResponse{ResponseWriter: w, size: media.Size, deadline: http.NewResponseController(w)}
	// 文件修改时间不能区分来自不同挂载的副本，只使用强 ETag 作续传验证条件。
	http.ServeContent(out, r, "", time.Time{}, media.Reader(r.Context()))
	if r.Method == http.MethodGet && !out.rejected {
		// ServeContent 会忽略响应开始后的复制错误。对比已写入字节和声明长度以保留截断诊断。
		if length, err := strconv.ParseInt(w.Header().Get("Content-Length"), 10, 64); err == nil && out.written < length {
			platform.SetDiagnosticErrorCode(w, "audio_stream_interrupted")
		}
	}
}

// 额外限制段数和语法。区间裁切、重叠总量和多段封装由标准库处理。
func validRange(headers []string) bool {
	if len(headers) == 0 {
		return true
	}
	parts, ok := strings.CutPrefix(headers[0], "bytes=")
	if !ok || len(headers) != 1 || strings.Count(parts, ",") >= 8 {
		return false
	}
	for part := range strings.SplitSeq(parts, ",") {
		first, last, ok := strings.Cut(strings.TrimSpace(part), "-")
		if !ok || strings.Trim(first+last, "0123456789") != "" {
			return false
		}
		if first == "" {
			suffix, err := strconv.ParseInt(last, 10, 64)
			if err != nil || suffix == 0 {
				return false
			}
			continue
		}
		start, err := strconv.ParseInt(first, 10, 64)
		if err != nil {
			return false
		}
		if last != "" {
			end, err := strconv.ParseInt(last, 10, 64)
			if err != nil || end < start {
				return false
			}
		}
	}
	return true
}

type audioResponse struct {
	http.ResponseWriter
	size     int64
	deadline *http.ResponseController
	rejected bool
	written  int64
}

func (w *audioResponse) WriteHeader(status int) {
	if status < 400 {
		w.ResponseWriter.WriteHeader(status)
		return
	}
	w.rejected = true
	h := w.Header()
	h.Del("ETag")
	h.Del("X-Quality")
	h.Del("Content-Length")
	switch status {
	case http.StatusRequestedRangeNotSatisfiable:
		h.Set("Content-Range", fmt.Sprintf("bytes */%d", w.size))
		writeProblem(w.ResponseWriter, status, "invalid_range", "无效的字节范围")
	case http.StatusPreconditionFailed:
		writeProblem(w.ResponseWriter, status, "precondition_failed", "原音已变更")
	default:
		writeProblem(w.ResponseWriter, http.StatusServiceUnavailable, "audio_unavailable", "原音暂不可用")
	}
}

func (w *audioResponse) Write(data []byte) (int, error) {
	if w.rejected {
		return len(data), nil
	}
	// 每次写入重新给出空闲时限，持续读取的客户端可以播放超过全局写入时限的音频。
	if err := w.deadline.SetWriteDeadline(time.Now().Add(writeIdleTimeout)); err != nil && !errors.Is(err, http.ErrNotSupported) {
		return 0, err
	}
	n, err := w.ResponseWriter.Write(data)
	w.written += int64(n)
	return n, err
}

func writeProblem(w http.ResponseWriter, status int, code, detail string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	platform.SetDiagnosticErrorCode(w, code)
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(contract.Problem{
		Status: status, Code: code, Detail: detail, RequestID: w.Header().Get("X-Request-Id"),
	})
}
