package catalogscan

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

var (
	scanToken      = regexp.MustCompile(`^[A-Z2-7]{26}$`)
	mediaToken     = regexp.MustCompile(`^[0-9a-f]{64}$`)
	errScanRequest = errors.New("扫描请求无效")
)

type catalogHandler func(http.ResponseWriter, *http.Request) (any, error)

func (c *Scanner) Register(mux *http.ServeMux, admin func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("POST /v1/admin/catalog/sources", admin(true, serveCatalog(202, c.postSource)))
	mux.HandleFunc("GET /v1/admin/catalog/sources", admin(false, serveCatalog(200, c.listSources)))
	mux.HandleFunc("POST /v1/admin/catalog/sources/{sourceId}/scans", admin(true, serveCatalog(202, c.postScan)))
	mux.HandleFunc("GET /v1/admin/catalog/scans/{scanId}", admin(false, serveCatalog(200, c.getScan)))
	mux.HandleFunc("POST /v1/admin/catalog/scans/{scanId}/cancel", admin(true, serveCatalog(202, c.postCancel)))
	mux.HandleFunc("GET /v1/admin/catalog/tracks", admin(false, serveCatalog(200, c.listCatalogTracks)))
	mux.HandleFunc("GET /v1/admin/catalog/tracks/{trackId}/copies", admin(false, serveCatalog(200, c.listCatalogCopies)))
	mux.HandleFunc("GET /v1/admin/catalog/covers/{coverId}", admin(false, serveCatalog(200, c.getCover)))
}

func serveCatalog(status int, handler catalogHandler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ctx, cancel := context.WithTimeout(r.Context(), 5*time.Second)
		defer cancel()
		value, err := handler(w, r.WithContext(ctx))
		if err == nil {
			if cover, ok := value.(scanCover); ok {
				w.Header().Set("Content-Type", cover.mime)
				w.Header().Set("Content-Length", strconv.Itoa(len(cover.data)))
				w.WriteHeader(status)
				if r.Method != http.MethodHead {
					_, _ = w.Write(cover.data)
				}
				return
			}
			catalogJSON(w, r, status, value)
			return
		}
		problem := contract.Problem{Status: 503, Code: "catalog_storage", Detail: "曲库存储暂不可用",
			RequestID: w.Header().Get("X-Request-Id")}
		switch {
		case errors.Is(err, errSource):
			problem.Status, problem.Code, problem.Detail = 400, "invalid_source", "来源或探针不在允许范围内，或暂时不可读取"
		case errors.Is(err, errScanRequest):
			problem.Status, problem.Code, problem.Detail = 400, "invalid_request", "请检查扫描请求参数"
		case errors.Is(err, sql.ErrNoRows):
			problem.Status, problem.Code, problem.Detail = 404, "catalog_not_found", "曲库资源不存在"
		case errors.Is(err, errBusy):
			problem.Status, problem.Code, problem.Detail = 409, "catalog_conflict", "来源重复或任务状态冲突"
		}
		platform.SetDiagnosticErrorCode(w, problem.Code)
		catalogJSON(w, r, int(problem.Status), problem)
	}
}

func catalogJSON(w http.ResponseWriter, r *http.Request, status int, payload any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if r.Method != http.MethodHead {
		_ = json.NewEncoder(w).Encode(payload)
	}
}

func catalogBody(w http.ResponseWriter, r *http.Request, dst any) bool {
	contentType, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || contentType != "application/json" || r.URL.RawQuery != "" {
		return false
	}
	r.Body = http.MaxBytesReader(w, r.Body, 16<<10)
	decoder := json.NewDecoder(r.Body)
	decoder.DisallowUnknownFields()
	return decoder.Decode(dst) == nil && decoder.Decode(new(any)) == io.EOF
}

func (c *Scanner) postSource(w http.ResponseWriter, r *http.Request) (any, error) {
	var body contract.CreateCatalogSourceRequest
	if !catalogBody(w, r, &body) {
		return nil, errScanRequest
	}
	return c.createSource(r.Context(), body)
}

func (c *Scanner) postScan(w http.ResponseWriter, r *http.Request) (any, error) {
	var body contract.StartCatalogScanRequest
	id := r.PathValue("sourceId")
	if !scanToken.MatchString(id) || !catalogBody(w, r, &body) || (body.Mode != "full" && body.Mode != "incremental") {
		return nil, errScanRequest
	}
	return c.queue(r.Context(), id, body.Mode)
}

func emptyCatalogRequest(r *http.Request) bool {
	if r.URL.RawQuery != "" || r.ContentLength != 0 {
		return false
	}
	_, err := io.Copy(io.Discard, io.LimitReader(r.Body, 1))
	return err == nil
}

func (c *Scanner) postCancel(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("scanId")
	if !scanToken.MatchString(id) || !emptyCatalogRequest(r) {
		return nil, errScanRequest
	}
	return c.cancel(r.Context(), id)
}

func (c *Scanner) getScan(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("scanId")
	if !scanToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errScanRequest
	}
	var job contract.CatalogScan
	err := c.store.ReadTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var err error
		job, err = readScan(ctx, tx, id)
		return err
	})
	return job, err
}

func catalogPage(r *http.Request, token *regexp.Regexp) (string, int, error) {
	values, err := url.ParseQuery(r.URL.RawQuery)
	limit, cursor := 20, values.Get("cursor")
	if err != nil {
		return "", 0, errScanRequest
	}
	for key, list := range values {
		if len(list) != 1 || (key != "cursor" && key != "limit") {
			return "", 0, errScanRequest
		}
	}
	if values.Has("limit") {
		limit, err = strconv.Atoi(values.Get("limit"))
		if err != nil || limit < 1 || limit > 100 {
			return "", 0, errScanRequest
		}
	}
	if values.Has("cursor") && !token.MatchString(cursor) {
		return "", 0, errScanRequest
	}
	return cursor, limit, nil
}

func (c *Scanner) listSources(_ http.ResponseWriter, r *http.Request) (any, error) {
	cursor, size, err := catalogPage(r, scanToken)
	if err != nil {
		return nil, err
	}
	page := contract.CatalogSourcePage{Items: []contract.CatalogSource{}}
	err = c.store.ReadTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, `SELECT id,(SELECT id FROM catalog_scans
 WHERE source_id=catalog_sources.id ORDER BY seq DESC LIMIT 1)
 FROM catalog_sources WHERE id>? ORDER BY id LIMIT ?`, cursor, size+1)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var item contract.CatalogSource
			if err := rows.Scan(&item.ID, &item.LatestScanID); err != nil {
				return err
			}
			if len(page.Items) == size {
				page.NextCursor = &page.Items[size-1].ID
				break
			}
			page.Items = append(page.Items, item)
		}
		return rows.Err()
	})
	return page, err
}

func (c *Scanner) listCatalogTracks(_ http.ResponseWriter, r *http.Request) (any, error) {
	cursor, size, err := catalogPage(r, mediaToken)
	if err != nil {
		return nil, err
	}
	page := contract.CatalogTrackPage{Items: []contract.CatalogTrack{}}
	err = c.store.ReadTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		// 每个字段单独选择来源。相同优先级使用稳定的来源与文件顺序。
		rows, err := tx.QueryContext(ctx, `WITH picked AS (
 SELECT id FROM catalog_tracks WHERE id>? AND EXISTS(
 SELECT 1 FROM catalog_copies WHERE track_id=id) ORDER BY id LIMIT ?
 ), fields AS (
 SELECT track_id,key,value, row_number() OVER(PARTITION BY track_id,key
 ORDER BY CASE json_extract(value,'$.source') WHEN 'sidecar' THEN 0 WHEN 'embedded' THEN 1 ELSE 2 END,
 catalog_copies.source_id,catalog_copies.path) AS priority
 FROM picked JOIN catalog_copies ON track_id=picked.id, json_each(metadata)
 ), metadata AS (
 SELECT track_id,json_group_object(key,json(value)) AS fields FROM fields WHERE priority=1 GROUP BY track_id
 )
 SELECT id,(SELECT count(*) FROM catalog_copies WHERE track_id=id),fields
 FROM picked JOIN metadata ON track_id=id ORDER BY id`, cursor, size+1)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var item contract.CatalogTrack
			var metadata []byte
			if err := rows.Scan(&item.ID, &item.Copies, &metadata); err != nil {
				return err
			}
			if len(page.Items) == size {
				page.NextCursor = &page.Items[size-1].ID
				break
			}
			if err := json.Unmarshal(metadata, &item.Metadata); err != nil {
				return err
			}
			page.Items = append(page.Items, item)
		}
		return rows.Err()
	})
	return page, err
}

func (c *Scanner) listCatalogCopies(_ http.ResponseWriter, r *http.Request) (any, error) {
	track := r.PathValue("trackId")
	cursor, size, err := catalogPage(r, mediaToken)
	if err != nil || !mediaToken.MatchString(track) {
		return nil, errScanRequest
	}
	page := contract.CatalogCopyPage{Items: []contract.CatalogCopy{}}
	err = c.store.ReadTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var exists int
		if err := tx.QueryRowContext(ctx, "SELECT 1 FROM catalog_tracks WHERE id=?", track).Scan(&exists); err != nil {
			return err
		}
		rows, err := tx.QueryContext(ctx, `SELECT source_id,file_key,metadata FROM catalog_copies
 WHERE track_id=? AND file_key>? ORDER BY file_key LIMIT ?`, track, cursor, size+1)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var item contract.CatalogCopy
			var metadata []byte
			if err := rows.Scan(&item.SourceID, &item.FileKey, &metadata); err != nil {
				return err
			}
			if len(page.Items) == size {
				page.NextCursor = &page.Items[size-1].FileKey
				break
			}
			if err := json.Unmarshal(metadata, &item.Metadata); err != nil {
				return err
			}
			page.Items = append(page.Items, item)
		}
		return rows.Err()
	})
	return page, err
}

func (c *Scanner) getCover(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("coverId")
	if !mediaToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errScanRequest
	}
	cover := scanCover{id: id}
	err := c.store.ReadTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, `SELECT mime,content FROM catalog_covers WHERE id=? AND EXISTS(
 SELECT 1 FROM catalog_copies WHERE json_extract(metadata,'$.cover.value')=?)`, id, id).Scan(&cover.mime, &cover.data)
	})
	return cover, err
}
