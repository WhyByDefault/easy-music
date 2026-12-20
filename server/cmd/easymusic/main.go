// EasyMusic 正式服务端入口。纯 Go 构建，仅挂载已实现的正式平台与业务接口，不包含 P0 实验入口或模拟身份。
package main

import (
	"context"
	"net/http"
	"os"
	"os/signal"
	"syscall"

	"github.com/yongchangsong/easy-music/server/internal/adminops"
	"github.com/yongchangsong/easy-music/server/internal/adminui"
	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/favorites"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory"
	"github.com/yongchangsong/easy-music/server/internal/playlist"
	"github.com/yongchangsong/easy-music/server/internal/streaming/original"
	"github.com/yongchangsong/easy-music/server/internal/streaming/transcode"
)

// version 可通过构建参数 -ldflags "-X main.version=..." 注入。
var version = "0.1.0-dev"

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	migrations := append(auth.Migrations(),
		catalogscan.ScanMigration(), catalogscan.AvailabilityMigration(),
		catalogscan.UploadMigration(), catalogscan.MemberCatalogMigration(),
		playhistory.Migration(), favorites.Migration())
	migrations = append(migrations, playlist.Migrations()...)
	err := platform.RunWithOptions(ctx, platform.RunOptions{
		Args:                  os.Args[1:],
		Environ:               os.Environ(),
		Stdout:                os.Stdout,
		Stderr:                os.Stderr,
		Version:               version,
		Audio:                 true,
		Transcode:             true,
		Favorites:             true,
		Playlists:             true,
		PlaylistSubscriptions: true,
		PlaylistCopy:          true,
		Migrations:            migrations,
		Setup: func(ctx context.Context, cfg *platform.Config, store *platform.Store, logger *platform.Logger) (func(mux *http.ServeMux), func(), error) {
			authSvc, err := auth.NewService(ctx, auth.ServiceOptions{
				Store:              store,
				DataDir:            cfg.Bootstrap.DataDir,
				BootstrapToken:     cfg.Bootstrap.BootstrapToken,
				BootstrapTokenFile: cfg.Bootstrap.BootstrapTokenFile,
				Logger:             logger,
			})
			if err != nil {
				return nil, nil, err
			}
			initialized, err := authSvc.BootstrapStatus(ctx)
			if err != nil {
				return nil, nil, err
			}
			bootstrapState := "pending"
			if initialized {
				bootstrapState = "initialized"
			}
			logger.ModuleEvent("auth", "bootstrap_state", bootstrapState, string(authSvc.BootstrapTokenSource()))

			authHTTP := auth.NewHTTPHandlers(auth.HTTPOptions{
				Service:      authSvc,
				CookieSecure: cfg.Bootstrap.CookieSecure,
			})
			scanner, stopScan, err := catalogscan.StartScanner(ctx, store, cfg, logger)
			if err != nil {
				return nil, nil, err
			}
			transcodeSvc, err := transcode.NewService(transcode.Options{
				CacheDir:          cfg.Bootstrap.CacheDir,
				FFmpegPath:        cfg.Bootstrap.FFmpegPath,
				FFprobePath:       cfg.Bootstrap.FFprobePath,
				Enabled:           cfg.Runtime.TranscodeEnabled,
				ConfiguredMaxJobs: cfg.Runtime.TranscodeMaxJobs,
				CacheMaxBytes:     cfg.Runtime.TranscodeCacheMaxBytes,
			})
			if err != nil {
				stopScan()
				return nil, nil, err
			}
			uploads := catalogscan.StartUploads(ctx, scanner)
			memberCatalog := catalogscan.NewMemberCatalog(store)
			playHistory := playhistory.NewService(playhistory.ServiceOptions{Store: store})
			favoriteLibrary := favorites.NewService(store)
			playlists := playlist.NewService(store)
			adminOps := adminops.NewHandlers(adminops.Options{
				CatalogStats:    scanner.OverviewStats,
				TranscodeStatus: transcodeSvc.Status,
				ConfigFields:    cfg.Fields,
				RecentErrors:    logger.RecentErrors,
			})
			return func(mux *http.ServeMux) {
					adminui.Register(mux)
					authHTTP.Register(mux)
					adminOps.Register(mux, authHTTP.RequireAdmin)
					scanner.Register(mux, authHTTP.RequireAdmin)
					uploads.Register(mux, authHTTP)
					memberCatalog.Register(mux, authHTTP.RequireAuth, authHTTP.RequireAdmin)
					original.Register(mux, original.Options{
						Catalog:        scanner,
						Transcoder:     transcodeSvc,
						RequireAuth:    authHTTP.RequireAuth,
						RevalidateAuth: authHTTP.RevalidateRequest,
					})
					transcodeSvc.RegisterAdmin(mux, authHTTP.RequireAdmin)
					playHistory.Register(mux, authHTTP.RequireAuth)
					favoriteLibrary.Register(mux, authHTTP.RequireAuth)
					playlists.Register(mux, authHTTP.RequireAuth, authHTTP.RequireMemberUpload)
				}, func() {
					transcodeSvc.Close()
					stopScan()
				}, nil
		},
	})
	if err != nil {
		os.Exit(1)
	}
}
