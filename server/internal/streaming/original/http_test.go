package original

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/streaming/transcode"
)

type stubRunner struct {
	probeFn  func(ctx context.Context, in *os.File, demuxer string) (transcode.SourceProbe, error)
	encodeFn func(ctx context.Context, in *os.File, demuxer string, q transcode.Quality, outPath string) error
}

func (s *stubRunner) ProbeSource(ctx context.Context, in *os.File, demuxer string) (transcode.SourceProbe, error) {
	if s.probeFn != nil {
		return s.probeFn(ctx, in, demuxer)
	}
	return transcode.SourceProbe{Codec: "flac", BitrateBps: 900000, DurationSec: 8.0}, nil
}

func (s *stubRunner) EncodeAAC(ctx context.Context, in *os.File, demuxer string, q transcode.Quality, outPath string) error {
	if s.encodeFn != nil {
		return s.encodeFn(ctx, in, demuxer, q, outPath)
	}
	return os.WriteFile(outPath, bytes.Repeat([]byte("0123456789abcdef"), 32), 0o600)
}

func (s *stubRunner) VerifyOutput(ctx context.Context, path string, expectedDuration float64) (transcode.OutputProbe, error) {
	return transcode.OutputProbe{
		Codec:       "aac",
		BitrateBps:  128000,
		DurationSec: expectedDuration,
		Frames:      200,
		ReadPackets: 200,
	}, nil
}

func makeOpenedMedia(t *testing.T, root, id, mime, demuxer string, data []byte) *openedMedia {
	t.Helper()
	p := filepath.Join(root, "orig-"+id[:8]+".bin")
	if err := os.WriteFile(p, data, 0o600); err != nil {
		t.Fatal(err)
	}
	f, err := os.Open(p)
	if err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(data)
	digest := hex.EncodeToString(sum[:])
	return &openedMedia{
		trackID: id,
		digest:  digest,
		mime:    mime,
		demuxer: demuxer,
		size:    int64(len(data)),
		reader:  func(ctx context.Context) io.ReadSeeker { return io.NewSectionReader(f, 0, int64(len(data))) },
		toInput: func() *transcode.SourceInput {
			return &transcode.SourceInput{
				TrackID: id,
				Digest:  digest,
				MIME:    mime,
				Demuxer: demuxer,
				File:    f,
			}
		},
		closeFunc: f.Close,
	}
}

func TestTranscodeHTTPHeadersRangesConditionsAndRechecks(t *testing.T) {
	root := t.TempDir()
	tid := strings.Repeat("a", 64)
	encoded := bytes.Repeat([]byte("0123456789abcdef"), 32)
	encSum := sha256.Sum256(encoded)
	encETag := `"` + hex.EncodeToString(encSum[:]) + `"`

	type errBox struct{ err error }
	var openErr atomic.Value
	openErr.Store(errBox{})
	var authOK atomic.Bool
	authOK.Store(true)

	encodeStarted := make(chan struct{})
	encodeRelease := make(chan struct{})
	var gateOnce atomic.Bool

	runner := &stubRunner{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, q transcode.Quality, outPath string) error {
			if gateOnce.CompareAndSwap(true, false) {
				close(encodeStarted)
				<-encodeRelease
			}
			return os.WriteFile(outPath, encoded, 0o600)
		},
	}

	svc, err := transcode.NewService(transcode.Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           true,
		ConfiguredMaxJobs: 2,
		CPUQuota:          2,
		CacheMaxBytes:     1 << 20,
		Runner:            runner,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	mux := http.NewServeMux()
	passAuth := func(_ bool, next http.HandlerFunc) http.HandlerFunc { return next }
	Register(mux, Options{
		Transcoder:  svc,
		RequireAuth: passAuth,
		RevalidateAuth: func(w http.ResponseWriter, r *http.Request) bool {
			if !authOK.Load() {
				writeProblem(w, r, http.StatusUnauthorized, "unauthorized", "会话已失效")
				return false
			}
			return true
		},
		openMedia: func(ctx context.Context, id string) (*openedMedia, error) {
			if box, ok := openErr.Load().(errBox); ok && box.err != nil {
				return nil, box.err
			}
			return makeOpenedMedia(t, root, id, "audio/flac", "flac", []byte("original-flac-bytes")), nil
		},
	})
	svc.RegisterAdmin(mux, passAuth)

	// 1. 非法 quality 参数返回 400 invalid_quality
	for _, q := range []string{"?quality=", "?quality=128", "?quality=aac_128&quality=aac_64", "?quality=unknown"} {
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+q, nil)
		mux.ServeHTTP(rec, req)
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("%s status = %d, want 400", q, rec.Code)
		}
		var prob contract.Problem
		if err := json.Unmarshal(rec.Body.Bytes(), &prob); err != nil || prob.Code != "invalid_quality" {
			t.Fatalf("%s problem = %+v err=%v", q, prob, err)
		}
	}

	// 2. 完整读取、HEAD、单段/多段 Range、416、If-Match/412、If-None-Match/304、If-Range
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil))
	if rec.Code != http.StatusOK || rec.Header().Get("X-Quality") != "aac_128" ||
		rec.Header().Get("Content-Type") != "audio/mp4" || rec.Header().Get("ETag") != encETag ||
		!bytes.Equal(rec.Body.Bytes(), encoded) {
		t.Fatalf("unexpected 200 transcode response: status=%d headers=%v", rec.Code, rec.Header())
	}

	headRec := httptest.NewRecorder()
	headReq := httptest.NewRequest(http.MethodHead, "/v1/audio/"+tid+"?quality=aac_128", nil)
	headReq.Header.Set("Range", "bytes=0-9")
	mux.ServeHTTP(headRec, headReq)
	if headRec.Code != http.StatusOK || headRec.Body.Len() != 0 || headRec.Header().Get("ETag") != encETag ||
		headRec.Header().Get("X-Quality") != "aac_128" {
		t.Fatalf("unexpected HEAD response: status=%d bodyLen=%d", headRec.Code, headRec.Body.Len())
	}

	rangeRec := httptest.NewRecorder()
	rangeReq := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil)
	rangeReq.Header.Set("Range", "bytes=10-29")
	rangeReq.Header.Set("If-Range", encETag)
	mux.ServeHTTP(rangeRec, rangeReq)
	if rangeRec.Code != http.StatusPartialContent || !bytes.Equal(rangeRec.Body.Bytes(), encoded[10:30]) ||
		rangeRec.Header().Get("X-Quality") != "aac_128" {
		t.Fatalf("unexpected 206 response: status=%d", rangeRec.Code)
	}

	staleIfRangeRec := httptest.NewRecorder()
	staleIfRangeReq := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil)
	staleIfRangeReq.Header.Set("Range", "bytes=10-29")
	staleIfRangeReq.Header.Set("If-Range", `"stale-etag"`)
	mux.ServeHTTP(staleIfRangeRec, staleIfRangeReq)
	if staleIfRangeRec.Code != http.StatusOK || !bytes.Equal(staleIfRangeRec.Body.Bytes(), encoded) {
		t.Fatalf("stale If-Range should return full 200, got %d", staleIfRangeRec.Code)
	}

	badRangeRec := httptest.NewRecorder()
	badRangeReq := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil)
	badRangeReq.Header.Set("Range", "bytes=999999-")
	mux.ServeHTTP(badRangeRec, badRangeReq)
	if badRangeRec.Code != http.StatusRequestedRangeNotSatisfiable ||
		badRangeRec.Header().Get("Content-Range") != "bytes */512" {
		t.Fatalf("unexpected 416 response: status=%d cr=%q", badRangeRec.Code, badRangeRec.Header().Get("Content-Range"))
	}

	ifMatchRec := httptest.NewRecorder()
	ifMatchReq := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil)
	ifMatchReq.Header.Set("If-Match", `"other"`)
	mux.ServeHTTP(ifMatchRec, ifMatchReq)
	if ifMatchRec.Code != http.StatusPreconditionFailed {
		t.Fatalf("If-Match mismatch status = %d, want 412", ifMatchRec.Code)
	}

	inmRec := httptest.NewRecorder()
	inmReq := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil)
	inmReq.Header.Set("If-None-Match", encETag)
	mux.ServeHTTP(inmRec, inmReq)
	if inmRec.Code != http.StatusNotModified || inmRec.Body.Len() != 0 {
		t.Fatalf("If-None-Match status = %d, want 304", inmRec.Code)
	}

	// 3. 管理员状态端点与清空缓存端点
	stRec := httptest.NewRecorder()
	mux.ServeHTTP(stRec, httptest.NewRequest(http.MethodGet, "/v1/admin/transcode", nil))
	if stRec.Code != http.StatusOK {
		t.Fatalf("GET /v1/admin/transcode status = %d", stRec.Code)
	}
	var st contract.AdminTranscodeStatus
	if err := json.Unmarshal(stRec.Body.Bytes(), &st); err != nil || !st.Enabled || st.CacheEntryCount != 1 {
		t.Fatalf("unexpected admin status: %+v err=%v", st, err)
	}

	delRec := httptest.NewRecorder()
	mux.ServeHTTP(delRec, httptest.NewRequest(http.MethodDelete, "/v1/admin/transcode/cache", nil))
	if delRec.Code != http.StatusNoContent {
		t.Fatalf("DELETE /v1/admin/transcode/cache status = %d", delRec.Code)
	}

	// 4. 等待转码期间曲目被下架 -> 交付前复核拒绝 410 track_delisted
	gateOnce.Store(true)
	done := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		r := httptest.NewRecorder()
		mux.ServeHTTP(r, httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_256", nil))
		done <- r
	}()
	<-encodeStarted
	openErr.Store(errBox{err: catalogscan.ErrDelistedTrack})
	close(encodeRelease)
	delistedRec := <-done
	if delistedRec.Code != http.StatusGone {
		t.Fatalf("delist during wait status = %d, want 410 (body=%s)", delistedRec.Code, delistedRec.Body.String())
	}

	// 5. 等待转码期间会话失效 -> 交付前复核拒绝 401
	openErr.Store(errBox{})
	encodeStarted = make(chan struct{})
	encodeRelease = make(chan struct{})
	gateOnce.Store(true)
	doneAuth := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		r := httptest.NewRecorder()
		mux.ServeHTTP(r, httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_64", nil))
		doneAuth <- r
	}()
	<-encodeStarted
	authOK.Store(false)
	close(encodeRelease)
	revokedRec := <-doneAuth
	if revokedRec.Code != http.StatusUnauthorized {
		t.Fatalf("auth revoked during wait status = %d, want 401", revokedRec.Code)
	}
}

func TestTranscodeRecheckRejectsSourceDigestChange(t *testing.T) {
	root := t.TempDir()
	tid := strings.Repeat("b", 64)
	encodeStarted := make(chan struct{})
	encodeRelease := make(chan struct{})
	var sourceContent atomic.Value
	sourceContent.Store([]byte("original-version-1"))

	runner := &stubRunner{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, q transcode.Quality, outPath string) error {
			close(encodeStarted)
			<-encodeRelease
			return os.WriteFile(outPath, bytes.Repeat([]byte("m4a-v1-"), 32), 0o600)
		},
	}
	svc, err := transcode.NewService(transcode.Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CPUQuota:          1,
		CacheMaxBytes:     1 << 20,
		Runner:            runner,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	mux := http.NewServeMux()
	passAuth := func(_ bool, next http.HandlerFunc) http.HandlerFunc { return next }
	Register(mux, Options{
		Transcoder:  svc,
		RequireAuth: passAuth,
		openMedia: func(ctx context.Context, id string) (*openedMedia, error) {
			data := sourceContent.Load().([]byte)
			return makeOpenedMedia(t, root, id, "audio/flac", "flac", data), nil
		},
	})

	done := make(chan *httptest.ResponseRecorder, 1)
	go func() {
		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil))
		done <- rec
	}()

	<-encodeStarted
	// 等待转码期间源副本被替换为不同字节
	sourceContent.Store([]byte("replaced-version-2"))
	close(encodeRelease)

	rec := <-done
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("digest change during wait status = %d, want 503 (body=%s)", rec.Code, rec.Body.String())
	}
	var prob contract.Problem
	if err := json.Unmarshal(rec.Body.Bytes(), &prob); err != nil || prob.Code != "audio_unavailable" {
		t.Fatalf("digest change problem = %+v err=%v, want audio_unavailable", prob, err)
	}
}

func TestTranscodeClientCancelDoesNotWrite503OrTranscodeFailed(t *testing.T) {
	root := t.TempDir()
	tid := strings.Repeat("c", 64)
	encodeStarted := make(chan struct{})

	runner := &stubRunner{
		encodeFn: func(ctx context.Context, in *os.File, demuxer string, q transcode.Quality, outPath string) error {
			close(encodeStarted)
			<-ctx.Done()
			return ctx.Err()
		},
	}
	svc, err := transcode.NewService(transcode.Options{
		CacheDir:          filepath.Join(root, "cache"),
		Enabled:           true,
		ConfiguredMaxJobs: 1,
		CPUQuota:          1,
		CacheMaxBytes:     1 << 20,
		Runner:            runner,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()

	var logBuf bytes.Buffer
	logger, err := platform.NewLogger(&logBuf, "info")
	if err != nil {
		t.Fatal(err)
	}
	passAuth := func(_ bool, next http.HandlerFunc) http.HandlerFunc { return next }
	handler := platform.NewHTTPHandler(platform.HTTPOptions{
		Logger: logger,
		Register: func(mux *http.ServeMux) {
			Register(mux, Options{
				Transcoder:  svc,
				RequireAuth: passAuth,
				openMedia: func(ctx context.Context, id string) (*openedMedia, error) {
					return makeOpenedMedia(t, root, id, "audio/flac", "flac", []byte("cancel-source")), nil
				},
			})
		},
	})

	reqCtx, cancel := context.WithCancel(context.Background())
	rec := httptest.NewRecorder()
	done := make(chan struct{})
	go func() {
		defer close(done)
		req := httptest.NewRequest(http.MethodGet, "/v1/audio/"+tid+"?quality=aac_128", nil).WithContext(reqCtx)
		handler.ServeHTTP(rec, req)
	}()

	<-encodeStarted
	cancel()
	<-done

	if rec.Body.Len() != 0 {
		t.Fatalf("canceled request should not write problem body, got status=%d body=%s", rec.Code, rec.Body.String())
	}
	if strings.Contains(logBuf.String(), "transcode_failed") {
		t.Fatalf("canceled request polluted diagnostic error_code with transcode_failed: %s", logBuf.String())
	}
}
