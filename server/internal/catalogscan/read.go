package catalogscan

import (
	"context"
	"database/sql"
	_ "embed"
	"encoding/json"
	"strconv"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
)

// sqlc 暂不识别 SQLite 的 json_each 虚拟列。查询仍独立保存在模块的 SQL 目录。
//
//go:embed sql/list_tracks.sql
var listTracksSQL string

type readPage[T any] struct {
	items []T
	next  *string
}

type sourceSummary struct{ id, latest, status string }

type trackSummary struct {
	id       string
	copies   int64
	metadata trackMetadata
}

type copySummary struct {
	source, key string
	metadata    trackMetadata
}

func (c *Scanner) sources(ctx context.Context, cursor string, limit int64) (readPage[sourceSummary], error) {
	var page readPage[sourceSummary]
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListScanSources(ctx, queries.ListScanSourcesParams{Cursor: cursor, PageSize: limit + 1})
		if err != nil {
			return err
		}
		for index, row := range rows {
			if int64(index) == limit {
				page.next = &page.items[index-1].id
				break
			}
			page.items = append(page.items, sourceSummary{id: row.ID, latest: row.LatestScanID, status: row.Status})
		}
		return nil
	})
	return page, err
}

func (c *Scanner) tracks(ctx context.Context, cursor string, limit int) (readPage[trackSummary], error) {
	var page readPage[trackSummary]
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, listTracksSQL, cursor, limit+1)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			if len(page.items) == limit {
				page.next = &page.items[limit-1].id
				break
			}
			var item trackSummary
			var metadata []byte
			if err := rows.Scan(&item.id, &item.copies, &metadata); err != nil {
				return err
			}
			if err := json.Unmarshal(metadata, &item.metadata); err != nil {
				return err
			}
			page.items = append(page.items, item)
		}
		return rows.Err()
	})
	return page, err
}

func (c *Scanner) copies(ctx context.Context, track, cursor string, limit int64) (readPage[copySummary], error) {
	var page readPage[copySummary]
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		exists, err := q.CatalogTrackExists(ctx, track)
		if err != nil {
			return err
		}
		if !exists {
			return sql.ErrNoRows
		}
		rows, err := q.ListTrackCopies(ctx, queries.ListTrackCopiesParams{TrackID: track, Cursor: cursor, PageSize: limit + 1})
		if err != nil {
			return err
		}
		for index, row := range rows {
			if int64(index) == limit {
				page.next = &page.items[index-1].key
				break
			}
			item := copySummary{source: row.SourceID, key: row.FileKey}
			if err := json.Unmarshal([]byte(row.Metadata), &item.metadata); err != nil {
				return err
			}
			page.items = append(page.items, item)
		}
		return nil
	})
	return page, err
}

func (c *Scanner) findings(ctx context.Context, id string, cursor, limit int64) (readPage[scanFinding], error) {
	var page readPage[scanFinding]
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		exists, err := q.ScanExists(ctx, id)
		if err != nil {
			return err
		}
		if !exists {
			return sql.ErrNoRows
		}
		rows, err := q.ListScanFindings(ctx, queries.ListScanFindingsParams{ScanID: id, Cursor: cursor, PageSize: limit + 1})
		if err != nil {
			return err
		}
		for index, row := range rows {
			if int64(index) == limit {
				next := strconv.FormatInt(rows[index-1].Seq, 10)
				page.next = &next
				break
			}
			page.items = append(page.items, scanFinding{Code: row.Code, FileKey: row.FileKey})
		}
		return nil
	})
	return page, err
}

func (c *Scanner) cover(ctx context.Context, id string) (scanCover, error) {
	cover := scanCover{id: id}
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		row, err := queries.New(tx).ReadReferencedCover(ctx, id)
		cover.mime, cover.data = row.Mime, row.Content
		return err
	})
	return cover, err
}
