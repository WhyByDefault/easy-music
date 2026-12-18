// Package original 交付正式曲库中经过核实的原音字节与受控 AAC 转码产物。
package original

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/streaming/transcode"
)

const (
	writeIdleTimeout = 30 * time.Second
	verifyTimeout    = 20 * time.Second
)

var trackID = regexp.MustCompile(`^[0-9a-f]{64}$`)

// CatalogSource 抽象正式曲库对原音副本的核验与打开能力。
type CatalogSource interface {
	OpenOriginal(ctx context.Context, id string) (*catalogscan.OriginalAudio, error)
}

type openedMedia struct {
	trackID   string
	digest    string
	mime      string
	demuxer   string
	size      int64
	reader    func(context.Context) io.ReadSeeker
	toInput   func() *transcode.SourceInput
	closeFunc func() error
}

// Options 提供正式音频交付路由所需的曲库、转码与鉴权依赖。
type Options struct {
	Catalog        CatalogSource
	Transcoder     *transcode.Service
	RequireAuth    func(bool, http.HandlerFunc) http.HandlerFunc
	RevalidateAuth func(http.ResponseWriter, *http.Request) bool
	openMedia      func(ctx context.Context, id string) (*openedMedia, error)
}

// Register 挂载正式音频读取路由（支持原音、兼容 AAC 直传与并发共享 AAC 转码）。
func Register(mux *http.ServeMux, opts Options) {
	openFn := opts.openMedia
	if openFn == nil {
		openFn = func(ctx context.Context, id string) (*openedMedia, error) {
			media, err := opts.Catalog.OpenOriginal(ctx, id)
			if err != nil {
				return nil, err
			}
			return &openedMedia{
				trackID:   media.TrackID,
				digest:    media.Digest,
				mime:      media.MIME,
				demuxer:   media.Demuxer,
				size:      media.Size,
				reader:    media.Reader,
				toInput:   func() *transcode.SourceInput { return transcode.FromOriginal(media) },
				closeFunc: media.Close,
			}, nil
		}
	}

	mux.HandleFunc("GET /v1/audio/{id}", opts.RequireAuth(false, func(w http.ResponseWriter, r *http.Request) {
		id := r.PathValue("id")
		if !trackID.MatchString(id) {
			writeProblem(w, r, http.StatusNotFound, "unknown_track", "曲目不存在")
			return
		}
		quality, ok := parseQualityQuery(r.URL.RawQuery)
		if !ok {
			writeProblem(w, r, http.StatusBadRequest, "invalid_quality", "音质无效")
			return
		}

		ctx, cancel := context.WithTimeout(r.Context(), verifyTimeout)
		media, err := openFn(ctx, id)
		cancel()
		if err != nil {
			writeCatalogError(w, r, err)
			return
		}

		if quality == transcode.QualityOriginal {
			defer media.closeFunc()
			serveStream(w, r, media.mime, media.digest, string(transcode.QualityOriginal), media.size, media.reader(r.Context()))
			return
		}

		if opts.Transcoder == nil {
			_ = media.closeFunc()
			writeProblem(w, r, http.StatusConflict, "transcode_disabled", "转码已关闭，请选择原音")
			return
		}

		src := media.toInput()
		// 兼容 AAC 源（MP4 容器且实测码率 <= 目标 101%）直接交付原音，即使转码关闭也零编码直传。
		if passthrough, _ := opts.Transcoder.CanPassthrough(r.Context(), src, quality); passthrough {
			defer src.Close()
			serveStream(w, r, media.mime, media.digest, string(transcode.QualityOriginal), media.size, media.reader(r.Context()))
			return
		}

		// 延长等待转码阶段的响应写截止时间，避免长任务被默认 30s WriteTimeout 提前断开。
		if rc := http.NewResponseController(w); rc != nil {
			_ = rc.SetWriteDeadline(time.Now().Add(opts.Transcoder.MaxWaitAndEncodeDuration() + writeIdleTimeout))
		}

		art, waited, err := opts.Transcoder.Acquire(r.Context(), src, quality)
		if err != nil {
			switch {
			case errors.Is(err, transcode.ErrDisabled):
				writeProblem(w, r, http.StatusConflict, "transcode_disabled", "转码已关闭，请选择原音")
			case errors.Is(err, transcode.ErrBusy):
				writeProblem(w, r, http.StatusServiceUnavailable, "transcode_busy", "转码队列繁忙，请稍后重试")
			case r.Context().Err() != nil:
				return
			default:
				writeProblem(w, r, http.StatusServiceUnavailable, "transcode_failed", "转码失败，请重试")
			}
			return
		}
		defer art.Close()

		// 经历转码等待后，交付前必须再次核验会话权限、曲目可用性与源摘要一致性。
		if waited {
			if opts.RevalidateAuth != nil && !opts.RevalidateAuth(w, r) {
				return
			}
			recheckCtx, recheckCancel := context.WithTimeout(r.Context(), verifyTimeout)
			recheckMedia, recheckErr := openFn(recheckCtx, id)
			recheckCancel()
			if recheckErr != nil {
				writeCatalogError(w, r, recheckErr)
				return
			}
			recheckDigest := recheckMedia.digest
			_ = recheckMedia.closeFunc()
			if recheckDigest != media.digest {
				writeProblem(w, r, http.StatusServiceUnavailable, "audio_unavailable", "原音已变更，暂不可用")
				return
			}
		}

		serveStream(w, r, art.MIME, art.Digest, string(art.Quality), art.Size, art.Reader(r.Context()))
	}))
}

func parseQualityQuery(rawQuery string) (transcode.Quality, bool) {
	params, err := url.ParseQuery(rawQuery)
	if err != nil {
		return "", false
	}
	if !params.Has("quality") {
		return transcode.QualityOriginal, true
	}
	vals := params["quality"]
	if len(vals) != 1 || vals[0] == "" {
		return "", false
	}
	return transcode.ParseQuality(vals[0])
}

func writeCatalogError(w http.ResponseWriter, r *http.Request, err error) {
	switch {
	case errors.Is(err, catalogscan.ErrUnknownTrack):
		writeProblem(w, r, http.StatusNotFound, "unknown_track", "曲目不存在")
	case errors.Is(err, catalogscan.ErrMissingTrack):
		writeProblem(w, r, http.StatusNotFound, "track_missing", "曲目已确认缺失")
	case errors.Is(err, catalogscan.ErrDelistedTrack):
		writeProblem(w, r, http.StatusGone, "track_delisted", "曲目已手工下架")
	default:
		writeProblem(w, r, http.StatusServiceUnavailable, "audio_unavailable", "原音暂不可用")
	}
}

func serveStream(w http.ResponseWriter, r *http.Request, mimeType, digest, quality string, size int64, content io.ReadSeeker) {
	etag := `"` + digest + `"`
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
	w.Header().Set("Content-Type", mimeType)
	w.Header().Set("ETag", etag)
	w.Header().Set("X-Quality", quality)
	out := &audioResponse{ResponseWriter: w, method: r.Method, size: size, deadline: http.NewResponseController(w)}
	// 文件修改时间不能区分来自不同挂载的副本，只使用强 ETag 作续传验证条件。
	http.ServeContent(out, r, "", time.Time{}, content)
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
	method   string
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
		writeProblemWithMethod(w.ResponseWriter, w.method, status, "invalid_range", "无效的字节范围")
	case http.StatusPreconditionFailed:
		writeProblemWithMethod(w.ResponseWriter, w.method, status, "precondition_failed", "音频已变更")
	default:
		writeProblemWithMethod(w.ResponseWriter, w.method, http.StatusServiceUnavailable, "audio_unavailable", "音频暂不可用")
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

func writeProblem(w http.ResponseWriter, r *http.Request, status int, code, detail string) {
	writeProblemWithMethod(w, r.Method, status, code, detail)
}

func writeProblemWithMethod(w http.ResponseWriter, method string, status int, code, detail string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	platform.SetDiagnosticErrorCode(w, code)
	w.WriteHeader(status)
	if method == http.MethodHead {
		return
	}
	_ = json.NewEncoder(w).Encode(contract.Problem{
		Status: status, Code: code, Detail: detail, RequestID: w.Header().Get("X-Request-Id"),
	})
}
