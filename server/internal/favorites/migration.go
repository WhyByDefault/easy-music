// Package favorites 提供按成员隔离的幂等收藏与曲目状态回读。
package favorites

import (
	_ "embed"

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/008_favorites.up.sql
var upSQL string

//go:embed sql/008_favorites.down.sql
var downSQL string

// Migration 返回正式库 v8 收藏迁移。
func Migration() platform.Migration {
	return platform.Migration{
		Version: 8,
		Module:  "favorites",
		Name:    "008_favorites",
		UpSQL:   upSQL,
		DownSQL: downSQL,
	}
}
