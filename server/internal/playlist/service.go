package playlist

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"regexp"
	"strings"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playlist/queries"
)

const (
	maxTracks      = 1000
	maxTitle       = 200
	maxDescription = 2000
)

var (
	errInvalid         = errors.New("歌单请求参数无效")
	errMissing         = errors.New("歌单不可见或不存在")
	errVersion         = errors.New("歌单已经更新，请读取新版本并保留本次编辑")
	errTracks          = errors.New("不能加入未知、已下架或缺少副本的曲目")
	errOwnSubscription = errors.New("不能订阅本人歌单")
	trackIDPattern     = regexp.MustCompile(`^[a-f0-9]{64}$`)
)

// Service 通过平台短事务维护歌单、封面及订阅。
type Service struct {
	store *platform.Store
}

// NewService 创建个人歌单服务。
func NewService(store *platform.Store) *Service {
	return &Service{store: store}
}

func (s *Service) list(ctx context.Context, userID, cursor string, limit int, public bool) (page contract.PlaylistPage, err error) {
	publicFlag := int64(0)
	if public {
		publicFlag = 1
	}
	page.Items = make([]contract.PlaylistSummary, 0, limit)
	err = s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListVisiblePlaylists(ctx, queries.ListVisiblePlaylistsParams{
			UserID: userID, Cursor: cursor, PageSize: int64(limit + 1), OnlyPublic: publicFlag,
		})
		if err != nil {
			return err
		}
		for _, row := range rows {
			if len(page.Items) == limit {
				page.NextCursor = &page.Items[limit-1].ID
				break
			}
			page.Items = append(page.Items, summary(queries.ReadVisiblePlaylistRow(row), userID))
		}
		return nil
	})
	return page, err
}

func summary(row queries.ReadVisiblePlaylistRow, userID string) contract.PlaylistSummary {
	return contract.PlaylistSummary{
		ID: row.ID, Title: row.Title, Description: row.Description, Public: row.Public != 0,
		Version: row.Version, Owned: row.OwnerID == userID, Subscribed: row.Subscribed != 0,
		HasCover: row.CoverType != "",
	}
}

func visibleRow(ctx context.Context, q *queries.Queries, userID, id string) (queries.ReadVisiblePlaylistRow, error) {
	row, err := q.ReadVisiblePlaylist(ctx, queries.ReadVisiblePlaylistParams{UserID: userID, PlaylistID: id})
	if errors.Is(err, sql.ErrNoRows) {
		err = errMissing
	}
	return row, err
}

func detail(ctx context.Context, q *queries.Queries, userID, id string) (contract.PlaylistDetail, error) {
	row, err := visibleRow(ctx, q, userID, id)
	if err != nil {
		return contract.PlaylistDetail{}, err
	}
	tracks, err := q.ReadPlaylistTracks(ctx, id)
	if err != nil {
		return contract.PlaylistDetail{}, err
	}
	items := make([]contract.AssetTrack, 0, len(tracks))
	for _, track := range tracks {
		items = append(items, contract.AssetTrack{
			TrackID: track.TrackID, Title: track.DisplayTitle,
			Artist: artistText(track.DisplayArtists, track.Artist), Status: track.Status,
		})
	}
	return contract.PlaylistDetail{Playlist: summary(row, userID), Tracks: items}, nil
}

func artistText(raw, fallback string) string {
	if raw == "" {
		return fallback
	}
	var names []string
	if err := json.Unmarshal([]byte(raw), &names); err != nil {
		return fallback
	}
	return strings.Join(names, " / ")
}

func (s *Service) read(ctx context.Context, userID, id string) (result contract.PlaylistDetail, err error) {
	err = s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		result, err = detail(ctx, queries.New(tx), userID, id)
		return err
	})
	return result, err
}

func (s *Service) create(ctx context.Context, userID string, request contract.PlaylistCreate) (result contract.PlaylistDetail, err error) {
	title, err := validateText(request.Title, request.Description)
	if err != nil {
		return result, err
	}
	id := rand.Text()
	err = s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if err := q.InsertPlaylist(ctx, queries.InsertPlaylistParams{
			PlaylistID: id, UserID: userID, Title: title, Description: request.Description,
		}); err != nil {
			return err
		}
		result, err = detail(ctx, q, userID, id)
		return err
	})
	return result, err
}

func validateText(title, description string) (string, error) {
	title = strings.TrimSpace(title)
	if title == "" || strings.ContainsRune(title, 0) || strings.ContainsRune(description, 0) ||
		utf8.RuneCountInString(title) > maxTitle || utf8.RuneCountInString(description) > maxDescription {
		return "", errInvalid
	}
	return title, nil
}

func ensureOwnerVersion(ctx context.Context, q *queries.Queries, userID, id string, want int64) error {
	version, err := q.ReadVersionedPlaylist(ctx, queries.ReadVersionedPlaylistParams{UserID: userID, PlaylistID: id})
	if errors.Is(err, sql.ErrNoRows) {
		return errMissing
	}
	if err != nil {
		return err
	}
	if version != want {
		return errVersion
	}
	return nil
}

func (s *Service) update(ctx context.Context, userID, id string, request contract.PlaylistUpdate) (result contract.PlaylistDetail, err error) {
	title, err := validateText(request.Title, request.Description)
	if err != nil || request.Version < 1 || len(request.TrackIds) > maxTracks {
		return result, errInvalid
	}
	seen := make(map[string]struct{}, len(request.TrackIds))
	for _, id := range request.TrackIds {
		if !trackIDPattern.MatchString(id) {
			return result, errInvalid
		}
		if _, duplicate := seen[id]; duplicate {
			return result, errInvalid
		}
		seen[id] = struct{}{}
	}

	err = s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if err := ensureOwnerVersion(ctx, q, userID, id, request.Version); err != nil {
			return err
		}
		if err := replaceTracks(ctx, tx, q, id, request.TrackIds); err != nil {
			return err
		}
		public := int64(0)
		if request.Public {
			public = 1
		} else if err := q.RemovePlaylistSubscriptions(ctx, id); err != nil {
			return err
		}
		if err := q.UpdatePlaylist(ctx, queries.UpdatePlaylistParams{
			PlaylistID: id, UserID: userID, Title: title, Description: request.Description, Public: public,
		}); err != nil {
			return err
		}
		result, err = detail(ctx, q, userID, id)
		return err
	})
	return result, err
}

type trackSnapshot struct {
	TrackID string `json:"trackId"`
	Title   string `json:"title"`
	Artist  string `json:"artist"`
}

// 单次读取新增曲目身份与现状，单次插入完整顺序。json_each 的数量由领域上限限制。
func replaceTracks(ctx context.Context, tx *sql.Tx, q *queries.Queries, id string, trackIDs []string) error {
	existing, err := q.ReadPlaylistTracks(ctx, id)
	if err != nil {
		return err
	}
	known := make(map[string]trackSnapshot, len(existing))
	for _, track := range existing {
		known[track.TrackID] = trackSnapshot{
			TrackID: track.TrackID, Title: track.DisplayTitle, Artist: artistText(track.DisplayArtists, track.Artist),
		}
	}
	var additions []string
	for _, trackID := range trackIDs {
		if _, ok := known[trackID]; !ok {
			additions = append(additions, trackID)
		}
	}
	if len(additions) > 0 {
		if err := loadAdditions(ctx, tx, additions, known); err != nil {
			return err
		}
	}
	if err := q.DeletePlaylistTracks(ctx, id); err != nil {
		return err
	}
	if len(trackIDs) == 0 {
		return nil
	}
	ordered := make([]trackSnapshot, 0, len(trackIDs))
	for _, trackID := range trackIDs {
		ordered = append(ordered, known[trackID])
	}
	body, err := json.Marshal(ordered)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `
INSERT INTO member_playlist_tracks(playlist_id,track_id,position,title,artist)
SELECT ?,json_extract(e.value,'$.trackId'),CAST(e.key AS INTEGER),
    json_extract(e.value,'$.title'),json_extract(e.value,'$.artist')
FROM json_each(?) e`, id, string(body))
	return err
}

func loadAdditions(ctx context.Context, tx *sql.Tx, additions []string, known map[string]trackSnapshot) error {
	body, err := json.Marshal(additions)
	if err != nil {
		return err
	}
	rows, err := tx.QueryContext(ctx, `
WITH requested AS (
    SELECT value AS track_id FROM json_each(?)
), metadata AS (
    SELECT t.id,coalesce(p.metadata, (SELECT c.metadata FROM catalog_copies c
        WHERE c.track_id=t.id ORDER BY c.file_key LIMIT 1),'{}') AS body
    FROM requested r JOIN catalog_tracks t ON t.id=r.track_id
    LEFT JOIN member_catalog_tracks p ON p.id=t.id
    WHERE NOT EXISTS(SELECT 1 FROM catalog_track_overrides o WHERE o.track_id=t.id AND o.delisted=1)
        AND EXISTS(SELECT 1 FROM catalog_copies c WHERE c.track_id=t.id)
)
SELECT id,coalesce(json_extract(body,'$.title.value'),''),coalesce(json_extract(body,'$.artists.value'),'')
FROM metadata`, string(body))
	if err != nil {
		return err
	}
	defer rows.Close()
	count := 0
	for rows.Next() {
		var item trackSnapshot
		var artists string
		if err := rows.Scan(&item.TrackID, &item.Title, &artists); err != nil {
			return err
		}
		item.Artist = artistText(artists, "")
		known[item.TrackID] = item
		count++
	}
	if err := rows.Err(); err != nil {
		return err
	}
	if count != len(additions) {
		return errTracks
	}
	return nil
}

func (s *Service) delete(ctx context.Context, userID, id string, version int64) error {
	return s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if err := ensureOwnerVersion(ctx, q, userID, id, version); err != nil {
			return err
		}
		return q.DeletePlaylist(ctx, queries.DeletePlaylistParams{PlaylistID: id, UserID: userID})
	})
}

func (s *Service) cover(ctx context.Context, userID, id string) (cover queries.ReadPlaylistCoverRow, err error) {
	err = s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		cover, err = queries.New(tx).ReadPlaylistCover(ctx, queries.ReadPlaylistCoverParams{PlaylistID: id, UserID: userID})
		if errors.Is(err, sql.ErrNoRows) {
			return errMissing
		}
		return err
	})
	return cover, err
}

func (s *Service) setCover(ctx context.Context, userID, id string, version int64, mimeType string, content []byte) (result contract.PlaylistDetail, err error) {
	err = s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		if err := ensureOwnerVersion(ctx, q, userID, id, version); err != nil {
			return err
		}
		if err := q.SetPlaylistCover(ctx, queries.SetPlaylistCoverParams{
			PlaylistID: id, UserID: userID, CoverType: mimeType, CoverContent: content,
		}); err != nil {
			return err
		}
		result, err = detail(ctx, q, userID, id)
		return err
	})
	return result, err
}

func (s *Service) subscribe(ctx context.Context, userID, id string) error {
	return s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		row, err := visibleRow(ctx, q, userID, id)
		if err != nil {
			return err
		}
		if row.OwnerID == userID {
			return errOwnSubscription
		}
		return q.InsertPlaylistSubscription(ctx, queries.InsertPlaylistSubscriptionParams{PlaylistID: id, UserID: userID})
	})
}

func (s *Service) unsubscribe(ctx context.Context, userID, id string) error {
	return s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).DeletePlaylistSubscription(ctx, queries.DeletePlaylistSubscriptionParams{PlaylistID: id, UserID: userID})
	})
}

func (s *Service) copy(ctx context.Context, userID, id string) (result contract.PlaylistDetail, err error) {
	newID := rand.Text()
	err = s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		count, err := q.CopyPublicPlaylist(ctx, queries.CopyPublicPlaylistParams{UserID: userID, NewPlaylistID: newID, SourcePlaylistID: id})
		if err != nil {
			return err
		}
		if count == 0 {
			return errMissing
		}
		if err := q.CopyPlaylistTracks(ctx, queries.CopyPlaylistTracksParams{NewPlaylistID: newID, SourcePlaylistID: id}); err != nil {
			return err
		}
		result, err = detail(ctx, q, userID, newID)
		return err
	})
	return result, err
}
