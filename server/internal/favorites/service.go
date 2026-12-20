package favorites

import (
	"context"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"strings"

	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/favorites/queries"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

var (
	errUnknownTrack     = errors.New("unknown_track")
	errTrackUnavailable = errors.New("track_unavailable")
)

type Service struct {
	store *platform.Store
}

func NewService(store *platform.Store) *Service {
	return &Service{store: store}
}

func (s *Service) add(ctx context.Context, userID, trackID string) error {
	return s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		existing, err := q.FavoriteExists(ctx, queries.FavoriteExistsParams{UserID: userID, TrackID: trackID})
		if err != nil || existing {
			return err
		}
		track, err := q.ReadTrackForFavorite(ctx, trackID)
		if errors.Is(err, sql.ErrNoRows) {
			return errUnknownTrack
		}
		if err != nil {
			return err
		}
		if track.Status == "delisted" || track.Status == "missing" {
			return errTrackUnavailable
		}
		title, artist := trackLabels(track.Metadata, trackID, "")
		return q.AddFavorite(ctx, queries.AddFavoriteParams{UserID: userID, TrackID: trackID, Title: title, Artist: artist})
	})
}

func (s *Service) remove(ctx context.Context, userID, trackID string) error {
	return s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		return queries.New(tx).RemoveFavorite(ctx, queries.RemoveFavoriteParams{UserID: userID, TrackID: trackID})
	})
}

func (s *Service) list(ctx context.Context, userID, cursor string, limit int) (contract.FavoritePage, error) {
	page := contract.FavoritePage{Items: make([]contract.AssetTrack, 0, limit)}
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListFavorites(ctx, queries.ListFavoritesParams{
			UserID: userID, Cursor: cursor, PageSize: int64(limit + 1),
		})
		if err != nil {
			return err
		}
		for _, row := range rows {
			if len(page.Items) == limit {
				next := base64.RawURLEncoding.EncodeToString([]byte(page.Items[limit-1].TrackID))
				page.NextCursor = &next
				break
			}
			title, artist := trackLabels(row.Metadata, row.Title, row.Artist)
			page.Items = append(page.Items, contract.AssetTrack{
				TrackID: row.TrackID, Title: title, Artist: artist, Status: row.Status,
			})
		}
		return nil
	})
	return page, err
}

func trackLabels(raw, title, artist string) (string, string) {
	var metadata struct {
		Title   contract.CatalogText   `json:"title"`
		Artists *contract.CatalogNames `json:"artists"`
	}
	if raw != "" && json.Unmarshal([]byte(raw), &metadata) == nil {
		if text := strings.TrimSpace(metadata.Title.Value); text != "" {
			title = text
		}
		if metadata.Artists != nil {
			if text := strings.TrimSpace(strings.Join(metadata.Artists.Value, " / ")); text != "" {
				artist = text
			}
		}
	}
	return title, artist
}
