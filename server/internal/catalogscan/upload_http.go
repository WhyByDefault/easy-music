package catalogscan

import (
	"context"
	"errors"
	"io"
	"mime"
	"mime/multipart"
	"net"
	"net/http"
	"path/filepath"
	"regexp"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	maxUploadItems     = 8
	maxUploadItemBytes = 16 << 20
	maxUploadBodyBytes = 64 << 20
	maxUploadManifest  = maxUploadItems*65 - 1
)

var (
	uploadToken       = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
	errUploadRequest  = errors.New("上传请求结构无效")
	errUploadLimit    = errors.New("上传批次超出限制")
	errUploadNotFound = errors.New("批次不存在")
	errUploadConflict = errors.New("上传批次或处理状态冲突")
)

func (u *Uploads) Register(mux *http.ServeMux, handlers *auth.HTTPHandlers) {
	const route = "/v1/admin/catalog/uploads/{batchId}"
	mux.HandleFunc("GET "+route, handlers.RequireAdmin(false, serveUpload(5*time.Second, u.get)))
	mux.HandleFunc("POST "+route, handlers.RequireAdminUpload(serveUpload(25*time.Second, u.post)))
}

func serveUpload(timeout time.Duration, handle catalogHandler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ctx, cancel := context.WithTimeout(r.Context(), timeout)
		defer cancel()
		value, err := handle(w, r.WithContext(ctx))
		if err == nil {
			catalogJSON(w, r, http.StatusOK, value)
			return
		}
		problem := contract.Problem{Status: 503, Code: "upload_unavailable", Detail: "上传处理暂不可用，请先回读批次再重试",
			RequestID: w.Header().Get("X-Request-Id")}
		var oversized *http.MaxBytesError
		switch {
		case errors.Is(err, errUploadRequest):
			problem.Status, problem.Code, problem.Detail = 400, "invalid_upload_request", "请检查上传批次标识和表单结构"
		case errors.Is(err, errUploadNotFound):
			problem.Status, problem.Code, problem.Detail = 404, "upload_not_found", "上传批次不存在"
		case errors.Is(err, errUploadConflict):
			problem.Status, problem.Code, problem.Detail = 409, "upload_conflict", "已有上传请求处理中，或条目标识不属于原批次"
		case errors.Is(err, errUploadLimit), errors.As(err, &oversized):
			problem.Status, problem.Code, problem.Detail = 413, "upload_batch_limit", "上传批次超过数量或大小限制"
		}
		platform.SetDiagnosticErrorCode(w, problem.Code)
		catalogJSON(w, r, int(problem.Status), problem)
	}
}

func (u *Uploads) get(_ http.ResponseWriter, r *http.Request) (any, error) {
	batch := r.PathValue("batchId")
	if !uploadToken.MatchString(batch) || r.URL.RawQuery != "" {
		return nil, errUploadRequest
	}
	items, err := u.readBatch(r.Context(), batch)
	if err != nil {
		return nil, err
	}
	if len(items) == 0 {
		return nil, errUploadNotFound
	}
	result := contract.CatalogUploadBatch{BatchID: batch, Items: make([]contract.CatalogUploadItem, 0, len(items))}
	for _, item := range items {
		entry := contract.CatalogUploadItem{ItemID: item.ItemID, Status: item.Status}
		if item.TrackID.Valid {
			entry.TrackID = &item.TrackID.String
		}
		if item.Code != "" {
			entry.Code = &item.Code
		}
		result.Items = append(result.Items, entry)
	}
	return result, nil
}

func uploadPartError(err error) error {
	var oversized *http.MaxBytesError
	var interrupted net.Error
	if errors.As(err, &oversized) || errors.As(err, &interrupted) || errors.Is(err, io.ErrUnexpectedEOF) {
		return err
	}
	return errUploadRequest
}

func uploadManifest(reader *multipart.Reader) ([]string, error) {
	manifest, err := reader.NextRawPart()
	if err != nil {
		return nil, uploadPartError(err)
	}
	if manifest.FormName() != "itemIds" || manifest.FileName() != "" || manifest.Header.Get("Content-Transfer-Encoding") != "" {
		return nil, errUploadRequest
	}
	bytes, err := io.ReadAll(io.LimitReader(manifest, maxUploadManifest+1))
	if err != nil {
		return nil, err
	}
	ids := strings.Split(string(bytes), ",")
	if len(bytes) > maxUploadManifest || len(ids) > maxUploadItems {
		return nil, errUploadLimit
	}
	seen := make(map[string]bool, len(ids))
	for _, id := range ids {
		if !uploadToken.MatchString(id) || seen[id] {
			return nil, errUploadRequest
		}
		seen[id] = true
	}
	return ids, nil
}

func (u *Uploads) post(w http.ResponseWriter, r *http.Request) (any, error) {
	batch := r.PathValue("batchId")
	if !uploadToken.MatchString(batch) || r.URL.RawQuery != "" {
		return nil, errUploadRequest
	}
	if r.ContentLength > maxUploadBodyBytes {
		return nil, errUploadLimit
	}
	r.Body = http.MaxBytesReader(w, r.Body, maxUploadBodyBytes)
	mediaType, params, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	boundary := params["boundary"]
	if err != nil || mediaType != "multipart/form-data" || len(boundary) == 0 || len(boundary) > 70 {
		return nil, errUploadRequest
	}
	if !u.mu.TryLock() {
		return nil, errUploadConflict
	}
	defer u.mu.Unlock()

	ctx := r.Context()
	reader := multipart.NewReader(r.Body, boundary)
	ids, err := uploadManifest(reader)
	if err != nil {
		return nil, err
	}
	if err := u.recover(ctx); err != nil {
		return nil, err
	}
	root, source, err := u.root(ctx, true)
	if err != nil {
		return nil, err
	}
	defer root.Close()
	items, err := u.reserve(ctx, batch, ids)
	if err != nil {
		return nil, err
	}
	defer func() {
		// 即使客户端已离开，也立即尝试结算中断。重启可重复同一恢复操作。
		cleanup, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		if err := u.recover(cleanup); err != nil {
			u.scanner.logger.ModuleEvent("catalog", "upload_recovery", "warn", "storage_unavailable")
		}
	}()

	files := make([]stagedUpload, 0, len(items))
	for _, item := range items {
		part, err := reader.NextRawPart()
		if err != nil {
			return nil, uploadPartError(err)
		}
		kind, fields, err := mime.ParseMediaType(part.Header.Get("Content-Disposition"))
		if err != nil || kind != "form-data" || fields["name"] != "files" || part.Header.Get("Content-Transfer-Encoding") != "" {
			return nil, errUploadRequest
		}
		if item.TrackID.Valid {
			// 成功回执是永久结果。收到重复条目时仍读入正文，以校验整批边界。
			if _, err := io.Copy(io.Discard, scanReader{ctx, part}); err != nil {
				return nil, err
			}
			continue
		}
		file := stagedUpload{item: item, name: fields["filename"]}
		file.item.Extension, file.code = validateUploadName(file.name)
		if file.code == "" {
			n, err := u.stageFile(ctx, root, file.item, part)
			if err != nil {
				return nil, err
			}
			if n > maxUploadItemBytes {
				file.code = "item_too_large"
			}
		}
		if _, err := io.Copy(io.Discard, scanReader{ctx, part}); err != nil {
			return nil, err
		}
		files = append(files, file)
	}
	if _, err := reader.NextRawPart(); err != io.EOF {
		return nil, uploadPartError(err)
	}
	if _, err := io.Copy(io.Discard, scanReader{ctx, r.Body}); err != nil {
		return nil, err
	}
	// 只有完整请求通过整批边界检查后，才探测和发布任何条目。
	var media scanMedia
	for _, file := range files {
		if file.code != "" {
			if err := u.markFailed(ctx, root, file.item, file.code); err != nil {
				return nil, err
			}
			continue
		}
		if media.ffmpeg == "" {
			media, err = u.mediaTools()
			if err != nil {
				return nil, err
			}
		}
		if err := u.accept(ctx, root, source, file.item, file.name, media); err != nil {
			return nil, err
		}
	}
	return u.get(w, r)
}

type stagedUpload struct {
	item       queries.CatalogUploadItem
	name, code string
}

func validateUploadName(name string) (string, string) {
	if name == "" || len(name) > 255 || !utf8.ValidString(name) || strings.TrimSpace(name) != name ||
		strings.HasPrefix(name, ".") || strings.ContainsAny(name, "/\\:") || strings.ContainsFunc(name, unicode.IsControl) {
		return "", "invalid_filename"
	}
	extension := strings.ToLower(filepath.Ext(name))
	if _, ok := scanFormats[extension]; !ok {
		return "", "unsupported_format"
	}
	return extension, ""
}
