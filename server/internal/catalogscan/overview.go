package catalogscan

import (
	"context"
	"database/sql"
)

// DegradedSource 汇总异常来源标识、状态与最近扫描任务 ID，不含本机目录路径。
type DegradedSource struct {
	ID           string
	Status       string
	LatestScanID string
}

// OverviewStats 表示管理员概览所需的曲库统计与异常来源摘要。
type OverviewStats struct {
	TotalTracks       int64
	ActiveTracks      int64
	DelistedTracks    int64
	UnavailableTracks int64
	MissingTracks     int64
	SourceCount       int64
	DegradedSources   []DegradedSource
}

// OverviewStats 在只读事务中汇总曲目可用性分布与异常来源。
func (c *Scanner) OverviewStats(ctx context.Context) (OverviewStats, error) {
	stats := OverviewStats{DegradedSources: []DegradedSource{}}
	err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM catalog_tracks`).Scan(&stats.TotalTracks); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM catalog_sources`).Scan(&stats.SourceCount); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM catalog_track_overrides WHERE delisted = 1`).Scan(&stats.DelistedTracks); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, `
SELECT COUNT(*)
FROM catalog_tracks t
LEFT JOIN catalog_track_overrides o ON o.track_id = t.id AND o.delisted = 1
WHERE o.track_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM catalog_copies cp WHERE cp.track_id = t.id)`).Scan(&stats.MissingTracks); err != nil {
			return err
		}
		if err := tx.QueryRowContext(ctx, `
SELECT COUNT(*)
FROM catalog_tracks t
LEFT JOIN catalog_track_overrides o ON o.track_id = t.id AND o.delisted = 1
WHERE o.track_id IS NULL
  AND EXISTS (SELECT 1 FROM catalog_copies cp WHERE cp.track_id = t.id)
  AND NOT EXISTS (
    SELECT 1
    FROM catalog_copies cp
    JOIN catalog_source_availability sa ON sa.id = cp.source_id
    WHERE cp.track_id = t.id AND sa.status = 'ready'
  )`).Scan(&stats.UnavailableTracks); err != nil {
			return err
		}
		active := stats.TotalTracks - stats.DelistedTracks - stats.MissingTracks - stats.UnavailableTracks
		if active < 0 {
			active = 0
		}
		stats.ActiveTracks = active

		rows, err := tx.QueryContext(ctx, `
SELECT sa.id, sa.status, coalesce((
    SELECT job.id FROM catalog_scans job
    WHERE job.source_id = sa.id
    ORDER BY job.seq DESC LIMIT 1
), '')
FROM catalog_source_availability sa
WHERE sa.status IN ('degraded', 'suspected_empty')
ORDER BY sa.id ASC`)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var src DegradedSource
			if err := rows.Scan(&src.ID, &src.Status, &src.LatestScanID); err != nil {
				return err
			}
			stats.DegradedSources = append(stats.DegradedSources, src)
		}
		return rows.Err()
	})
	return stats, err
}
