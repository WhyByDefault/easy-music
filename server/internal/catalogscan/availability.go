package catalogscan

import (
	"context"
	"database/sql"
	"errors"
	"os"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
)

var errNoAvailableCopy = errors.New("曲目没有可用副本")

func (c *Scanner) availability(ctx context.Context, id string) (queries.ReadTrackAvailabilityRow, error) {
	var track queries.ReadTrackAvailabilityRow
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		track, err = queries.New(tx).ReadTrackAvailability(ctx, id)
		return err
	})
	return track, err
}

func (c *Scanner) delist(ctx context.Context, id string) (queries.ReadTrackAvailabilityRow, error) {
	var track queries.ReadTrackAvailabilityRow
	err := c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		exists, err := q.CatalogTrackExists(ctx, id)
		if err != nil {
			return err
		}
		if !exists {
			return sql.ErrNoRows
		}
		now := time.Now().UTC().Format(time.RFC3339Nano)
		if err := q.DelistTrack(ctx, queries.DelistTrackParams{
			TrackID: id, DelistedAt: now,
		}); err != nil {
			return err
		}
		if err := q.OpenTrackDelistWindow(ctx, queries.OpenTrackDelistWindowParams{
			TrackID: id, DelistedAt: now,
		}); err != nil {
			return err
		}
		track, err = q.ReadTrackAvailability(ctx, id)
		return err
	})
	return track, err
}

func (c *Scanner) restore(ctx context.Context, id string) (queries.ReadTrackAvailabilityRow, error) {
	track, err := c.availability(ctx, id)
	if err != nil {
		return track, err
	}
	if track.Status != "manual" && track.Status != "active" {
		return track, errNoAvailableCopy
	}
	copy, file, _, err := c.openVerifiedCopy(ctx, id)
	if err != nil {
		return track, err
	}
	file.Close()
	expectedDelisting := track.DelistedAt
	err = c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		track, err = q.ReadTrackAvailability(ctx, id)
		if err != nil {
			return err
		}
		if track.DelistedAt != expectedDelisting {
			return errBusy
		}
		stillUsable, err := q.StillRestorableCopy(ctx, queries.StillRestorableCopyParams{
			FileKey: copy.FileKey, TrackID: id, Digest: copy.Digest,
		})
		if err != nil {
			return err
		}
		if !stillUsable {
			return errNoAvailableCopy
		}
		if track.Status == "active" {
			return nil
		}
		if track.Status != "manual" {
			return errBusy
		}
		now := sql.NullString{
			String: time.Now().UTC().Format(time.RFC3339Nano), Valid: true,
		}
		if err := q.RestoreTrack(ctx, queries.RestoreTrackParams{TrackID: id, RestoredAt: now}); err != nil {
			return err
		}
		if err := q.CloseTrackDelistWindow(ctx, queries.CloseTrackDelistWindowParams{
			TrackID: id, RestoredAt: now,
		}); err != nil {
			return err
		}
		track, err = q.ReadTrackAvailability(ctx, id)
		return err
	})
	return track, err
}

// 在事务外逐份核对文件，失败时尝试下一份。写事务再次核对所选关联及手工状态。
func (c *Scanner) openVerifiedCopy(ctx context.Context, id string) (queries.ListRestorableCopiesRow, *os.File, os.FileInfo, error) {
	var cursor string
	for ctx.Err() == nil {
		var candidates []queries.ListRestorableCopiesRow
		err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var err error
			candidates, err = queries.New(tx).ListRestorableCopies(ctx, queries.ListRestorableCopiesParams{TrackID: id, Cursor: cursor})
			return err
		})
		if err != nil {
			return queries.ListRestorableCopiesRow{}, nil, nil, err
		}
		if len(candidates) == 0 {
			return queries.ListRestorableCopiesRow{}, nil, nil, errNoAvailableCopy
		}
		for _, candidate := range candidates {
			if ctx.Err() != nil {
				break
			}
			file, info, ok := c.verifyCopy(ctx, candidate)
			if ok {
				return candidate, file, info, nil
			}
			cursor = candidate.FileKey
		}
	}
	return queries.ListRestorableCopiesRow{}, nil, nil, ctx.Err()
}
