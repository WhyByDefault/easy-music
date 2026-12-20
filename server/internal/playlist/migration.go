// Package playlist 提供个人歌单、公开歌单订阅和独立复制。
package playlist

import (
	_ "embed"

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/009_playlists.up.sql
var createPlaylists string

//go:embed sql/009_playlists.down.sql
var dropPlaylists string

//go:embed sql/010_playlist_subscriptions.up.sql
var createSubscriptions string

//go:embed sql/010_playlist_subscriptions.down.sql
var dropSubscriptions string

// Migrations 返回歌单与订阅所需的顺序迁移。
func Migrations() []platform.Migration {
	return []platform.Migration{
		{Version: 9, Module: "playlist", Name: "009_playlists", UpSQL: createPlaylists, DownSQL: dropPlaylists},
		{Version: 10, Module: "playlist", Name: "010_playlist_subscriptions", UpSQL: createSubscriptions, DownSQL: dropSubscriptions},
	}
}
