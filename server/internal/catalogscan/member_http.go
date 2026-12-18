package catalogscan

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/contract"
)

var (
	errMemberQuery   = errors.New("曲库查询参数无效")
	errStaleCursor   = errors.New("曲库游标已失效")
	errSearchTimeout = errors.New("搜索超时")
	errRebuildBusy   = errors.New("曲库索引正在重建")
)

func (c *MemberCatalog) Register(mux *http.ServeMux, member, admin func(bool, http.HandlerFunc) http.HandlerFunc) {
	register := func(path string, handler catalogHandler) {
		mux.HandleFunc("GET /v1/catalog"+path, member(false, serveCatalog(200, handler)))
	}
	register("/tracks", c.listMemberTracks)
	register("/tracks/{trackId}", c.getMemberTrack)
	register("/covers/{coverId}", c.getMemberCover)
	register("/search", c.getMemberSearch)
	for _, kind := range []string{"artist", "album", "genre", "folder"} {
		register("/"+kind+"s", c.listMemberGroups(kind))
		register("/"+kind+"s/{groupId}", c.getMemberGroup(kind))
	}
	mux.HandleFunc("POST /v1/admin/catalog/search/rebuild", admin(true, serveCatalogWithTimeout(200, 30*time.Second, c.rebuild)))
}

func memberQuery(r *http.Request, keys ...string) (url.Values, error) {
	if len(r.URL.RawQuery) > 8192 {
		return nil, errMemberQuery
	}
	params, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		return nil, errMemberQuery
	}
	for key, values := range params {
		valid := false
		for _, allowed := range keys {
			valid = valid || key == allowed
		}
		if !valid || len(values) != 1 || values[0] == "" {
			return nil, errMemberQuery
		}
	}
	return params, nil
}

type memberCursor struct {
	Revision int64  `json:"r"`
	Scope    string `json:"s"`
	Key      string `json:"k"`
	Rank     int    `json:"n,omitempty"`
}

func (c *MemberCatalog) signature(value []byte) []byte {
	sum := hmac.New(sha256.New, c.cursorKey[:])
	sum.Write(value)
	return sum.Sum(nil)
}

func (c *MemberCatalog) encodeCursor(cursor memberCursor) *string {
	data, _ := json.Marshal(cursor)
	token := base64.RawURLEncoding.EncodeToString(append(data, c.signature(data)...))
	return &token
}

func (c *MemberCatalog) memberPage(r *http.Request, params url.Values) (int, memberCursor, error) {
	var cursor memberCursor
	limit := 20
	if raw := params.Get("limit"); raw != "" {
		number, err := strconv.Atoi(raw)
		if err != nil || number < 1 || number > 100 || strconv.Itoa(number) != raw {
			return 0, cursor, errMemberQuery
		}
		limit = number
	}
	token := params.Get("cursor")
	params.Del("cursor")
	params.Set("limit", strconv.Itoa(limit))
	actor, ok := auth.AuthenticatedFromContext(r.Context())
	if !ok {
		return 0, cursor, errMemberQuery
	}
	scope := digestBytes([]byte(actor.User.ID + "\n" + r.URL.Path + "\n" + params.Encode()))
	if token == "" {
		cursor.Scope = scope
		return limit, cursor, nil
	}
	if len(token) > 512 {
		return 0, cursor, errMemberQuery
	}
	signed, err := base64.RawURLEncoding.Strict().DecodeString(token)
	if err != nil || len(signed) <= sha256.Size || base64.RawURLEncoding.EncodeToString(signed) != token {
		return 0, cursor, errMemberQuery
	}
	body, signature := signed[:len(signed)-sha256.Size], signed[len(signed)-sha256.Size:]
	if !hmac.Equal(signature, c.signature(body)) || json.Unmarshal(body, &cursor) != nil || cursor.Scope != scope {
		return 0, cursor, errMemberQuery
	}
	return limit, cursor, nil
}

func (c memberCursor) check(revision int64) error {
	if c.Key != "" && c.Revision != revision {
		return errStaleCursor
	}
	return nil
}

func (c *MemberCatalog) rebuild(_ http.ResponseWriter, r *http.Request) (any, error) {
	if r.URL.RawQuery != "" || r.ContentLength != 0 {
		return nil, errMemberQuery
	}
	select {
	case c.rebuilding <- struct{}{}:
		defer func() { <-c.rebuilding }()
	default:
		return nil, errRebuildBusy
	}
	// 重建标记和全量候选在一个事务中写入。单次中止不会丢失
	// 尚待处理的曲目，每批完成后可交还单写者供其他模块使用。
	err := c.store.WriteTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO member_catalog_pending SELECT id FROM catalog_tracks;
			DELETE FROM member_catalog_fts WHERE rowid NOT IN (SELECT seq FROM member_catalog_tracks);
			UPDATE member_catalog_revision SET revision=revision+1`)
		return err
	})
	if err != nil {
		return nil, err
	}
	var result contract.MemberSearchRebuild
	for {
		var n int64
		err := c.store.WriteTx(r.Context(), func(ctx context.Context, tx *sql.Tx) error {
			var err error
			n, err = projectCatalogBatch(ctx, tx)
			return err
		})
		if err != nil {
			return nil, err
		}
		result.Indexed += n
		if n == 0 {
			return result, nil
		}
	}
}
