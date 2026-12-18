// EasyMusic 正式服务端入口。纯 Go 构建，仅挂载已实现的正式平台与业务接口，不包含 P0 实验入口或模拟身份。
package main

import (
	"context"
	"os"
	"os/signal"
	"syscall"

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

// version 可通过构建参数 -ldflags "-X main.version=..." 注入。
var version = "0.1.0-dev"

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	if err := platform.Run(ctx, os.Args[1:], os.Environ(), os.Stdout, os.Stderr, version); err != nil {
		os.Exit(1)
	}
}
