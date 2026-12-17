// Package history 按成员隔离已达有效播放门槛的事件。
package history

import (
	"context"
	"database/sql"
	_ "embed"
	"encoding/json"
	"errors"
	"github.com/yongchangsong/easy-music/server/internal/history/queries"
	"time"
)

//go:embed sql/002_events.up.sql
var Schema string

type Event struct {
	ID       int64  `json:"id"`
	TrackID  int64  `json:"trackId"`
	PlayedAt string `json:"playedAt"`
}

var ErrInvalid = errors.New("无效播放事件")
var ErrConflict = errors.New("事件载荷冲突")

// Record 在同一写事务内插入缺失项，再逐载荷核验。并发重放不改写先前记录。
func Record(ctx context.Context, db *sql.DB, member string, events []Event) error {
	if member == "" || len(events) < 1 || len(events) > 100 {
		return ErrInvalid
	}
	for _, e := range events {
		const layout = "2006-01-02T15:04:05Z"
		t, err := time.Parse(layout, e.PlayedAt)
		if e.ID <= 0 || e.TrackID <= 0 || err != nil || t.Format(layout) != e.PlayedAt {
			return ErrInvalid
		}
	}
	data, err := json.Marshal(events)
	if err != nil {
		return err
	}
	tx, err := db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	const batch = `WITH batch AS (
        SELECT json_extract(value,'$.id') AS id, json_extract(value,'$.trackId') AS track,
               json_extract(value,'$.playedAt') AS at FROM json_each(?1)
    ) `
	_, err = tx.ExecContext(ctx, batch+`INSERT OR IGNORE INTO play_events(member,event_id,track_id,played_at)
        SELECT ?2,b.id,b.track,b.at FROM batch b JOIN tracks t ON t.id=b.track`, string(data), member)
	if err != nil {
		return err
	}
	var known, matched int
	err = tx.QueryRowContext(ctx, batch+`SELECT count(t.id),count(e.event_id) FROM batch b
        LEFT JOIN tracks t ON t.id=b.track
        LEFT JOIN play_events e ON e.member=?2 AND e.event_id=b.id AND e.track_id=b.track AND e.played_at=b.at`, string(data), member).Scan(&known, &matched)
	if err != nil {
		return err
	}
	if known != len(events) {
		return ErrInvalid
	}
	if matched != known {
		return ErrConflict
	}
	return tx.Commit()
}

func List(ctx context.Context, db *sql.DB, member string, limit, offset int64) ([]Event, error) {
	rows, err := queries.New(db).ListEvents(ctx, queries.ListEventsParams{Member: member, Limit: limit, Offset: offset})
	if err != nil {
		return nil, err
	}
	items := make([]Event, len(rows))
	for i, row := range rows {
		items[i] = Event{ID: row.EventID, TrackID: row.TrackID, PlayedAt: row.PlayedAt}
	}
	return items, nil
}
