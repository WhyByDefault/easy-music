package catalog

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
)

func (a api) present(id string) bool {
	info, err := os.Lstat(filepath.Join(a.dataDir, id+".audio"))
	return err == nil && info.Mode().IsRegular() && info.Size() > 0
}

type titleMatch struct {
	id           string
	count        int
	manual, lost bool
}

func (m titleMatch) selectTrack() (string, error) {
	switch {
	case m.count == 1:
		return m.id, nil
	case m.count > 1:
		return "", expired
	case m.lost:
		return "", interrupted
	case m.manual:
		return "", hidden
	default:
		return "", expired
	}
}

// v5 的 available_titles 包含增量保留的旧路径。按本次请求筛选有效标题，
// 同指纹的多个路径、多个成员任务只算一首。外部标题也可使用同指纹的本地副本。
func (i imports) matches(ctx context.Context, titles []string) (map[string]titleMatch, error) {
	batch, err := json.Marshal(titles)
	if err != nil {
		return nil, err
	}
	rows, err := i.db.QueryContext(ctx, `WITH requested AS (SELECT DISTINCT value FROM json_each(?)),
 candidates AS (
   SELECT title,track FROM locations JOIN requested ON title=value WHERE seen=1
   UNION
   SELECT title,track FROM import_tasks JOIN requested ON title=value WHERE track IS NOT NULL
 )
 SELECT title,track,manual,EXISTS(SELECT 1 FROM locations WHERE track=id AND seen=1)
 FROM candidates JOIN media ON id=track`, string(batch))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	found := make(map[string]titleMatch)
	for rows.Next() {
		var title, id string
		var manual, local bool
		if err = rows.Scan(&title, &id, &manual, &local); err != nil {
			return nil, err
		}
		m := found[title]
		switch {
		case manual:
			m.manual = true
		case !local && !i.present(id):
			m.lost = true
		default:
			m.id = id
			m.count++
		}
		found[title] = m
	}
	return found, rows.Err()
}

func (i imports) playlist(r *http.Request) (any, error) {
	_, limit, offset, err := page(r)
	if err != nil {
		return nil, err
	}
	// 按追加顺序流式读取，先跳过不可用副本再分页，恢复后仍处于原位置。
	rows, err := i.db.QueryContext(r.Context(), `SELECT p.track,p.title,
 EXISTS(SELECT 1 FROM locations WHERE track=p.track AND seen=1),i.track IS NOT NULL
 FROM playlist_items p JOIN media ON id=p.track LEFT JOIN imported i ON i.track=p.track
 WHERE member=? AND manual=0 ORDER BY position`, r.Header.Get("X-P0-Member"))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []any{}
	for int64(len(items)) < limit && rows.Next() {
		var id, title string
		var local, managed bool
		if err = rows.Scan(&id, &title, &local, &managed); err != nil {
			return nil, err
		}
		if !local && !(managed && i.present(id)) {
			continue
		}
		if offset > 0 {
			offset--
			continue
		}
		items = append(items, map[string]string{"id": id, "title": title})
	}
	return map[string]any{"items": items}, rows.Err()
}
