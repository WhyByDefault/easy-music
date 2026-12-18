// Package playhistory 提供正式曲库的按成员幂等播放事件写入与本人分页回读。
package playhistory

import (
	_ "embed"

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/007_play_events.up.sql
var playEventsUpSQL string

//go:embed sql/007_play_events.down.sql
var playEventsDownSQL string

// Migration 返回正式库版本 7 的播放事件与下架时间窗迁移定义。
func Migration() platform.Migration {
	return platform.Migration{
		Version: 7,
		Module:  "playhistory",
		Name:    "007_play_events",
		UpSQL:   playEventsUpSQL,
		DownSQL: playEventsDownSQL,
	}
}
