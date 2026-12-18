package catalogscan

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"io"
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
		if err := q.DelistTrack(ctx, queries.DelistTrackParams{
			TrackID: id, DelistedAt: time.Now().UTC().Format(time.RFC3339Nano),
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
	copy, err := c.findVerifiedCopy(ctx, id)
	if err != nil {
		return track, err
	}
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
		if err := q.RestoreTrack(ctx, queries.RestoreTrackParams{TrackID: id, RestoredAt: sql.NullString{
			String: time.Now().UTC().Format(time.RFC3339Nano), Valid: true,
		}}); err != nil {
			return err
		}
		track, err = q.ReadTrackAvailability(ctx, id)
		return err
	})
	return track, err
}

// 在事务外逐份核对文件，失败时尝试下一份。写事务再次核对所选关联及手工状态。
func (c *Scanner) findVerifiedCopy(ctx context.Context, id string) (queries.ListRestorableCopiesRow, error) {
	var cursor string
	for ctx.Err() == nil {
		var candidates []queries.ListRestorableCopiesRow
		err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
			var err error
			candidates, err = queries.New(tx).ListRestorableCopies(ctx, queries.ListRestorableCopiesParams{TrackID: id, Cursor: cursor})
			return err
		})
		if err != nil {
			return queries.ListRestorableCopiesRow{}, err
		}
		if len(candidates) == 0 {
			return queries.ListRestorableCopiesRow{}, errNoAvailableCopy
		}
		for _, candidate := range candidates {
			if ctx.Err() != nil {
				break
			}
			if c.verifyCopy(ctx, candidate) {
				return candidate, nil
			}
			cursor = candidate.FileKey
		}
	}
	return queries.ListRestorableCopiesRow{}, ctx.Err()
}

func (c *Scanner) verifyCopy(ctx context.Context, copy queries.ListRestorableCopiesRow) bool {
	source := scanSource{id: copy.SourceID, path: copy.SourcePath, identity: copy.Identity,
		probe: copy.Probe, probeDigest: copy.ProbeDigest}
	root, err := c.verifiedRoot(source)
	if err != nil {
		return false
	}
	defer root.Close()
	file, before, err := openRegular(root, copy.Path)
	if err != nil {
		return false
	}
	defer file.Close()
	hash := sha256.New()
	_, err = io.Copy(hash, scanReader{ctx, file})
	if err != nil || hex.EncodeToString(hash.Sum(nil)) != copy.Digest {
		return false
	}
	current, err := c.verifiedRoot(source)
	if err != nil {
		return false
	}
	defer current.Close()
	return unchanged(current, copy.Path, before)
}
