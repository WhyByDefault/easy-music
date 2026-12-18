package catalogscan

import (
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"strings"

	"github.com/yongchangsong/easy-music/server/internal/contract"
)

const memberTrackFields = `t.id,t.copies,t.metadata,CASE WHEN EXISTS(
	SELECT 1 FROM catalog_copies cp JOIN catalog_source_availability src ON src.id=cp.source_id
	WHERE cp.track_id=t.id AND src.status='ready'
) THEN 'active' ELSE 'unavailable' END`

func scanMemberTrack(row interface{ Scan(...any) error }, item *contract.MemberTrack, more ...any) error {
	var metadata string
	if err := row.Scan(append([]any{&item.ID, &item.Copies, &metadata, &item.Status}, more...)...); err != nil {
		return err
	}
	return json.Unmarshal([]byte(metadata), &item.Metadata)
}

func (c *MemberCatalog) getMemberTrack(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("trackId")
	if !mediaToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errMemberQuery
	}
	var item contract.MemberTrack
	err := c.read(r.Context(), func(ctx context.Context, tx *sql.Tx, _ int64) error {
		return scanMemberTrack(tx.QueryRowContext(ctx, "SELECT "+memberTrackFields+" FROM member_catalog_tracks t WHERE t.id=?", id), &item)
	})
	return item, err
}

func (c *MemberCatalog) getMemberCover(_ http.ResponseWriter, r *http.Request) (any, error) {
	id := r.PathValue("coverId")
	if !mediaToken.MatchString(id) || r.URL.RawQuery != "" {
		return nil, errMemberQuery
	}
	cover := scanCover{id: id}
	err := c.read(r.Context(), func(ctx context.Context, tx *sql.Tx, _ int64) error {
		return tx.QueryRowContext(ctx, `SELECT mime,content FROM catalog_covers WHERE id=?1 AND EXISTS(
			SELECT 1 FROM member_catalog_tracks WHERE cover_id=?1 AND cover_id<>''
		)`, id).Scan(&cover.mime, &cover.data)
	})
	return cover, err
}

func (c *MemberCatalog) listMemberTracks(_ http.ResponseWriter, r *http.Request) (any, error) {
	kinds := []string{"artist", "album", "genre", "folder"}
	params, err := memberQuery(r, "limit", "cursor", "artistId", "albumId", "genreId", "folderId")
	if err != nil {
		return nil, err
	}
	var filters []string
	var args []any
	for _, kind := range kinds {
		if id := params.Get(kind + "Id"); id != "" {
			if !mediaToken.MatchString(id) {
				return nil, errMemberQuery
			}
			filters = append(filters, `EXISTS(SELECT 1 FROM member_catalog_membership m
				JOIN member_catalog_groups g ON g.id=m.group_id
				WHERE m.track_id=t.id AND m.group_id=? AND g.kind=?)`)
			args = append(args, id, kind)
		}
	}
	limit, cursor, err := c.memberPage(r, params)
	if err != nil {
		return nil, err
	}
	where := " FROM member_catalog_tracks t WHERE 1=1"
	if len(filters) > 0 {
		where += " AND " + strings.Join(filters, " AND ")
	}
	sort := "t.sort_name,t.id"
	anchor := "sort_name,id"
	if params.Has("albumId") {
		sort = "t.disc,t.track_no,t.id"
		anchor = "disc,track_no,id"
	}
	page := contract.MemberTrackPage{Items: make([]contract.MemberTrack, 0, limit)}
	err = c.read(r.Context(), func(ctx context.Context, tx *sql.Tx, rev int64) error {
		if err := cursor.check(rev); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, "SELECT count(*)"+where, args...).Scan(&page.Total); err != nil {
			return err
		}
		query := "SELECT " + memberTrackFields + where
		if cursor.Key != "" {
			query += " AND (" + sort + ")>(SELECT " + anchor + " FROM member_catalog_tracks WHERE id=?)"
			args = append(args, cursor.Key)
		}
		rows, err := tx.QueryContext(ctx, query+" ORDER BY "+sort+" LIMIT ?", append(args, limit+1)...)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			if len(page.Items) == limit {
				cursor.Revision, cursor.Key = rev, page.Items[limit-1].ID
				page.NextCursor = c.encodeCursor(cursor)
				break
			}
			var item contract.MemberTrack
			if err := scanMemberTrack(rows, &item); err != nil {
				return err
			}
			page.Items = append(page.Items, item)
		}
		return rows.Err()
	})
	return page, err
}

const memberGroupFields = `g.id,g.metadata,(SELECT count(*) FROM member_catalog_membership m WHERE m.group_id=g.id)`

func scanMemberGroup(row interface{ Scan(...any) error }, item *contract.MemberCatalogGroup) error {
	var metadata string
	if err := row.Scan(&item.ID, &metadata, &item.TrackCount); err != nil {
		return err
	}
	return json.Unmarshal([]byte(metadata), item)
}

func (c *MemberCatalog) getMemberGroup(kind string) catalogHandler {
	return func(_ http.ResponseWriter, r *http.Request) (any, error) {
		id := r.PathValue("groupId")
		if !mediaToken.MatchString(id) || r.URL.RawQuery != "" {
			return nil, errMemberQuery
		}
		var item contract.MemberCatalogGroup
		err := c.read(r.Context(), func(ctx context.Context, tx *sql.Tx, _ int64) error {
			return scanMemberGroup(tx.QueryRowContext(ctx, "SELECT "+memberGroupFields+" FROM member_catalog_groups g WHERE kind=? AND id=?", kind, id), &item)
		})
		return item, err
	}
}

func (c *MemberCatalog) listMemberGroups(kind string) catalogHandler {
	return func(_ http.ResponseWriter, r *http.Request) (any, error) {
		allowed := []string{"limit", "cursor"}
		if kind == "folder" {
			allowed = append(allowed, "parentId")
		}
		params, err := memberQuery(r, allowed...)
		if err != nil {
			return nil, err
		}
		where := " FROM member_catalog_groups g WHERE kind=?"
		args := []any{kind}
		if id := params.Get("parentId"); id != "" {
			if !mediaToken.MatchString(id) {
				return nil, errMemberQuery
			}
			where += " AND parent_id=?"
			args = append(args, id)
		}
		limit, cursor, err := c.memberPage(r, params)
		if err != nil {
			return nil, err
		}
		page := contract.MemberCatalogGroupPage{Items: make([]contract.MemberCatalogGroup, 0, limit)}
		err = c.read(r.Context(), func(ctx context.Context, tx *sql.Tx, revision int64) error {
			if err := cursor.check(revision); err != nil {
				return err
			}
			if err := tx.QueryRowContext(ctx, "SELECT count(*)"+where, args...).Scan(&page.Total); err != nil {
				return err
			}
			query := "SELECT " + memberGroupFields + where
			if cursor.Key != "" {
				query += " AND (g.sort_name,g.id)>(SELECT sort_name,id FROM member_catalog_groups WHERE id=?)"
				args = append(args, cursor.Key)
			}
			rows, err := tx.QueryContext(ctx, query+" ORDER BY g.sort_name,g.id LIMIT ?", append(args, limit+1)...)
			if err != nil {
				return err
			}
			defer rows.Close()
			for rows.Next() {
				if len(page.Items) == limit {
					cursor.Revision, cursor.Key = revision, page.Items[limit-1].ID
					page.NextCursor = c.encodeCursor(cursor)
					break
				}
				var item contract.MemberCatalogGroup
				if err := scanMemberGroup(rows, &item); err != nil {
					return err
				}
				page.Items = append(page.Items, item)
			}
			return rows.Err()
		})
		return page, err
	}
}
