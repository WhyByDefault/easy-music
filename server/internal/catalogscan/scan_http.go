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

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

var (
	scanToken      = regexp.MustCompile(`^[A-Z2-7]{26}$`)
	findingCursor  = regexp.MustCompile(`^[1-9][0-9]{0,18}$`)
	mediaToken     = regexp.MustCompile(`^[0-9a-f]{64}$`)
	errScanRequest = errors.New("扫描请求无效")
)

type catalogHandler func(http.ResponseWriter, *http.Request) (any, error)

func (c *Scanner) Register(mux *http.ServeMux, admin func(bool, http.HandlerFunc) http.HandlerFunc) {
	mux.HandleFunc("POST /v1/admin/catalog/sources", admin(true, serveCatalog(202, c.postSource)))
	mux.HandleFunc("GET /v1/admin/catalog/sources", admin(false, serveCatalog(200, c.listSources)))
	mux.HandleFunc("POST /v1/admin/catalog/sources/{sourceId}/scans", admin(true, serveCatalog(202, c.postScan)))
	mux.HandleFunc("GET /v1/admin/catalog/scans/{scanId}", admin(false, serveCatalog(200, c.getScan)))
	mux.HandleFunc("GET /v1/admin/catalog/scans/{scanId}/findings", admin(false, serveCatalog(200, c.listScanFindings)))
	mux.HandleFunc("POST /v1/admin/catalog/scans/{scanId}/cancel", admin(true, serveCatalog(202, c.postCancel)))
	mux.HandleFunc("POST /v1/admin/catalog/scans/{scanId}/confirm-empty", admin(true, serveCatalog(200, c.postConfirmEmpty)))
	mux.HandleFunc("GET /v1/admin/catalog/tracks", admin(false, serveCatalog(200, c.listCatalogTracks)))
	mux.HandleFunc("GET /v1/admin/catalog/tracks/{trackId}/copies", admin(false, serveCatalog(200, c.listCatalogCopies)))
	mux.HandleFunc("GET /v1/admin/catalog/tracks/{trackId}/availability", admin(false, serveCatalog(200, c.getAvailability)))
	mux.HandleFunc("POST /v1/admin/catalog/tracks/{trackId}/delist", admin(true, serveCatalog(200, changeAvailability(c.delist))))
	mux.HandleFunc("POST /v1/admin/catalog/tracks/{trackId}/restore", admin(true, serveCatalog(200, changeAvailability(c.restore))))
	mux.HandleFunc("GET /v1/admin/catalog/covers/{coverId}", admin(false, serveCatalog(200, c.getCover)))
}

func serveCatalog(status int, handler catalogHandler) http.HandlerFunc {
	return serveCatalogWithTimeout(status, 5*time.Second, handler)
}

func serveCatalogWithTimeout(status int, timeout time.Duration, handler catalogHandler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ctx, cancel := context.WithTimeout(r.Context(), timeout)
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
		case errors.Is(err, errStaleCursor):
			problem.Status, problem.Code, problem.Detail = 400, "stale_cursor", "曲库已更新，请重新查询"
		case errors.Is(err, errMemberQuery):
			problem.Status, problem.Code, problem.Detail = 400, "invalid_request", "请检查曲库查询参数"
		case errors.Is(err, errSearchTimeout):
			problem.Status, problem.Code, problem.Detail = 503, "search_timeout", "搜索超时，请缩小查询范围或重试"
		case errors.Is(err, errRebuildBusy):
			problem.Status, problem.Code, problem.Detail = 409, "search_rebuild_busy", "曲库索引正在重建"
		case errors.Is(err, errScanRequest):
			problem.Status, problem.Code, problem.Detail = 400, "invalid_request", "请检查扫描请求参数"
		case errors.Is(err, sql.ErrNoRows):
			problem.Status, problem.Code, problem.Detail = 404, "catalog_not_found", "曲库资源不存在"
		case errors.Is(err, errBusy):
			problem.Status, problem.Code, problem.Detail = 409, "catalog_conflict", "来源重复或任务状态冲突"
		case errors.Is(err, errStaleEmpty):
			problem.Status, problem.Code, problem.Detail = 409, "stale_empty_confirmation", "空来源确认已失效，请重新扫描"
		case errors.Is(err, errNoAvailableCopy):
			problem.Status, problem.Code, problem.Detail = 409, "no_available_copy", "曲目没有可用副本"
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
	var body struct {
		Path  string          `json:"path"`
		Probe json.RawMessage `json:"probe"`
	}
	if !catalogBody(w, r, &body) {
		return nil, errScanRequest
	}
	var probe *string
	if len(body.Probe) > 0 {
		if err := json.Unmarshal(body.Probe, &probe); err != nil || probe == nil {
			return nil, errScanRequest
		}
	}
	job, err := c.createSource(r.Context(), body.Path, probe)
	return scanResponse(job), err
}

func (c *Scanner) postScan(w http.ResponseWriter, r *http.Request) (any, error) {
	var body contract.StartCatalogScanRequest
	id := r.PathValue("sourceId")
	if !scanToken.MatchString(id) || !catalogBody(w, r, &body) || (body.Mode != "full" && body.Mode != "incremental") {
		return nil, errScanRequest
	}
	job, err := c.queue(r.Context(), id, body.Mode)
	return scanResponse(job), err
}

func emptyCatalogRequest(r *http.Request) bool {
	if r.URL.RawQuery != "" || r.ContentLength != 0 {
		return false
	}
	n, err := io.Copy(io.Discard, io.LimitReader(r.Body, 1))
	return n == 0 && err == nil
}

func (c *Scanner) postConfirmEmpty(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("scanId")
	if !scanToken.MatchString(id) || !emptyCatalogRequest(r) {
		return nil, errScanRequest
	}
	job, err := c.confirmEmpty(r.Context(), id)
	return scanResponse(job), err
}

func (c *Scanner) getAvailability(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("trackId")
	if !mediaToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errScanRequest
	}
	track, err := c.availability(r.Context(), id)
	return availabilityResponse(track), err
}

func changeAvailability(change func(context.Context, string) (queries.ReadTrackAvailabilityRow, error)) catalogHandler {
	return func(_ http.ResponseWriter, r *http.Request) (any, error) {
		id := r.PathValue("trackId")
		if !mediaToken.MatchString(id) || !emptyCatalogRequest(r) {
			return nil, errScanRequest
		}
		track, err := change(r.Context(), id)
		return availabilityResponse(track), err
	}
}

func availabilityResponse(track queries.ReadTrackAvailabilityRow) contract.CatalogTrackAvailability {
	out := contract.CatalogTrackAvailability{ID: track.ID, Copies: track.Copies, Status: track.Status}
	if track.DelistedAt.Valid {
		out.DelistedAt = &track.DelistedAt.String
	}
	if track.RestoredAt.Valid {
		out.RestoredAt = &track.RestoredAt.String
	}
	return out
}

func (c *Scanner) postCancel(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("scanId")
	if !scanToken.MatchString(id) || !emptyCatalogRequest(r) {
		return nil, errScanRequest
	}
	job, err := c.cancel(r.Context(), id)
	return scanResponse(job), err
}

func (c *Scanner) getScan(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("scanId")
	if !scanToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errScanRequest
	}
	var job scanJob
	err := c.store.ReadTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		var err error
		job, err = readScan(ctx, tx, id)
		return err
	})
	return scanResponse(job), err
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
	result, err := c.sources(r.Context(), cursor, int64(size))
	page := contract.CatalogSourcePage{Items: []contract.CatalogSource{}}
	for _, src := range result.items {
		out := contract.CatalogSource{ID: src.id, LatestScanID: &src.latest}
		if src.status != "ready" {
			out.Status = &src.status
		}
		page.Items = append(page.Items, out)
	}
	page.NextCursor = result.next
	return page, err
}

func (c *Scanner) listCatalogTracks(_ http.ResponseWriter, r *http.Request) (any, error) {
	cursor, size, err := catalogPage(r, mediaToken)
	if err != nil {
		return nil, err
	}
	result, err := c.tracks(r.Context(), cursor, size)
	page := contract.CatalogTrackPage{Items: []contract.CatalogTrack{}, NextCursor: result.next}
	for _, track := range result.items {
		page.Items = append(page.Items, contract.CatalogTrack{
			ID: track.id, Copies: track.copies, Metadata: metadataResponse(track.metadata),
		})
	}
	return page, err
}

func (c *Scanner) listCatalogCopies(_ http.ResponseWriter, r *http.Request) (any, error) {
	track := r.PathValue("trackId")
	cursor, size, err := catalogPage(r, mediaToken)
	if err != nil || !mediaToken.MatchString(track) {
		return nil, errScanRequest
	}
	result, err := c.copies(r.Context(), track, cursor, int64(size))
	page := contract.CatalogCopyPage{Items: []contract.CatalogCopy{}, NextCursor: result.next}
	for _, copy := range result.items {
		page.Items = append(page.Items, contract.CatalogCopy{
			SourceID: copy.source, FileKey: copy.key, Metadata: metadataResponse(copy.metadata),
		})
	}
	return page, err
}

func (c *Scanner) listScanFindings(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("scanId")
	cursor, size, err := catalogPage(r, findingCursor)
	if err != nil || !scanToken.MatchString(id) {
		return nil, errScanRequest
	}
	var offset int64
	if cursor != "" {
		offset, err = strconv.ParseInt(cursor, 10, 64)
		if err != nil {
			return nil, errScanRequest
		}
	}
	result, err := c.findings(r.Context(), id, offset, int64(size))
	page := contract.CatalogFindingPage{Items: []contract.CatalogScanFinding{}, NextCursor: result.next}
	for _, finding := range result.items {
		page.Items = append(page.Items, contract.CatalogScanFinding(finding))
	}
	return page, err
}

func (c *Scanner) getCover(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("coverId")
	if !mediaToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errScanRequest
	}
	return c.cover(r.Context(), id)
}

func scanResponse(job scanJob) contract.CatalogScan {
	out := contract.CatalogScan{
		ID: job.ID, SourceID: job.SourceID, Mode: job.Mode, State: job.State, Reason: job.Reason,
		Checkpoint: job.Checkpoint, Files: job.Files, Unique: job.Unique, Duplicates: job.Duplicates,
		Parsed: job.Parsed, Unsupported: job.Unsupported, Errors: job.Errors, LyricsWarnings: job.LyricsWarnings,
		Findings: []contract.CatalogScanFinding{},
	}
	for _, finding := range job.Findings {
		out.Findings = append(out.Findings, contract.CatalogScanFinding(finding))
	}
	if job.Empty != nil {
		impact := contract.CatalogEmptyImpact(job.Empty.Impact)
		out.EmptyImpact = &impact
	}
	return out
}

func metadataResponse(meta trackMetadata) contract.CatalogMetadata {
	out := contract.CatalogMetadata{
		Title: contract.CatalogText(meta.Title), Artists: (*contract.CatalogNames)(meta.Artists),
		Album: (*contract.CatalogText)(meta.Album), AlbumArtists: (*contract.CatalogNames)(meta.AlbumArtists),
		Disc: (*contract.CatalogNumber)(meta.Disc), Track: (*contract.CatalogNumber)(meta.Track),
		Genre: (*contract.CatalogText)(meta.Genre), Cover: (*contract.CatalogText)(meta.Cover),
	}
	if meta.Lyrics != nil {
		out.Lyrics = &contract.CatalogLyrics{Value: meta.Lyrics.Value, Source: meta.Lyrics.Source}
		for _, line := range meta.Lyrics.Lines {
			item := contract.CatalogLyricLine{AtMs: line.AtMs, Text: line.Text}
			for _, word := range line.Words {
				item.Words = append(item.Words, contract.CatalogLyricWord(word))
			}
			out.Lyrics.Lines = append(out.Lyrics.Lines, item)
		}
	}
	return out
}
