// Package auth 实现 EasyMusic 正式服务的首次初始化、Argon2id 密码派生、有状态会话、CSRF 与限流能力。
package auth

import (
	_ "embed"

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/002_auth.up.sql
var authInitUpSQL string

//go:embed sql/002_auth.down.sql
var authInitDownSQL string

// Migrations 返回包含平台基座与身份认证模块在内的完整版本化迁移列表。
func Migrations() []platform.Migration {
	base := platform.DefaultMigrations()
	out := make([]platform.Migration, 0, len(base)+1)
	out = append(out, base...)
	out = append(out, platform.Migration{
		Version: 2,
		Module:  "auth",
		Name:    "002_auth",
		UpSQL:   authInitUpSQL,
		DownSQL: authInitDownSQL,
	})
	return out
}
