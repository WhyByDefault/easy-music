package platform

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"path/filepath"
	"runtime"
	"strconv"
	"time"
)

// RunOptions 提供正式服务启动时的模块迁移与 HTTP 路由装配钩子。
type RunOptions struct {
	Args                  []string
	Environ               []string
	Stdout                io.Writer
	Stderr                io.Writer
	Version               string
	Audio                 bool
	Transcode             bool
	Favorites             bool
	Playlists             bool
	PlaylistSubscriptions bool
	PlaylistCopy          bool
	Migrations            []Migration
	Setup                 func(ctx context.Context, cfg *Config, store *Store, logger *Logger) (register func(mux *http.ServeMux), cleanup func(), err error)
}

// Run 执行仅含平台基座的正式 EasyMusic 服务生命周期。
func Run(ctx context.Context, args []string, environ []string, stdout, stderr io.Writer, version string) error {
	return RunWithOptions(ctx, RunOptions{
		Args:    args,
		Environ: environ,
		Stdout:  stdout,
		Stderr:  stderr,
		Version: version,
	})
}

// RunWithOptions 执行完整 EasyMusic 服务的生命周期：
// 首轮配置与边界校验 -> 纯 Go SQLite 存储校验与迁移 -> 二阶段配置合并 -> 业务模块装配 -> 监听就绪 -> 限时优雅退出。
func RunWithOptions(ctx context.Context, opts RunOptions) error {
	startTime := time.Now()
	stdout := opts.Stdout
	if stdout == nil {
		stdout = io.Discard
	}
	stderr := opts.Stderr
	if stderr == nil {
		stderr = io.Discard
	}

	bootLogger, _ := NewLogger(stderr, "info")

	fail := func(err error) error {
		code, detail := FormatSanitizedError(err)
		bootLogger.StartupFailed(code, detail)
		return err
	}

	// 1. 首轮配置与存储隔离边界解析（校验失败不建库、不写数据目录）
	loader, err := LoadBootstrap(LoadOptions{
		Args:    opts.Args,
		Environ: opts.Environ,
	})
	if err != nil {
		return fail(err)
	}

	logger, err := NewLogger(stderr, loader.Bootstrap.LogLevel)
	if err != nil {
		return fail(err)
	}
	bootLogger = logger

	// 2. 打开或创建正式纯 Go SQLite 存储，核验标识、版本与连接参数
	openCtx, cancelOpen := context.WithTimeout(ctx, 30*time.Second)
	defer cancelOpen()
	store, err := OpenStore(openCtx, StoreOptions{
		Path:       loader.Bootstrap.DBPath,
		Migrations: opts.Migrations,
		Logger:     logger,
	})
	if err != nil {
		return fail(err)
	}

	closeStore := func(timeout time.Duration) {
		cctx, cancel := context.WithTimeout(context.Background(), timeout)
		defer cancel()
		_ = store.Close(cctx)
	}

	// 3. 第二阶段合并库内可变运行配置并初始化稳定实例标识
	instanceID, err := store.EnsureInstanceID(openCtx)
	if err != nil {
		closeStore(5 * time.Second)
		return fail(&StoreError{Code: "store_write_failed", Message: "初始化实例标识失败", cause: err})
	}
	dbSettings, err := store.Settings(openCtx)
	if err != nil {
		closeStore(5 * time.Second)
		return fail(&StoreError{Code: "store_read_failed", Message: "读取持久化配置失败", cause: err})
	}
	cfg, err := loader.Resolve(dbSettings)
	if err != nil {
		closeStore(5 * time.Second)
		return fail(err)
	}

	// 4. 装配已启用的业务模块（在监听对外端口前完成校验，失败安全退出）
	var (
		registerRoutes func(mux *http.ServeMux)
		moduleCleanup  func()
	)
	if opts.Setup != nil {
		registerRoutes, moduleCleanup, err = opts.Setup(openCtx, cfg, store, logger)
		if err != nil {
			closeStore(5 * time.Second)
			return fail(err)
		}
	}
	runCleanup := func() {
		if moduleCleanup != nil {
			moduleCleanup()
		}
	}

	// 5. 绑定监听地址，端口占用或权限不足时安全退出
	listenAddr := net.JoinHostPort(cfg.Bootstrap.ListenHost, strconv.Itoa(cfg.Bootstrap.Port))
	listener, err := net.Listen("tcp", listenAddr)
	if err != nil {
		runCleanup()
		closeStore(5 * time.Second)
		return fail(&RuntimeError{Code: "listen_failed", Message: "监听失败，请检查监听地址与端口是否已占用或无权限"})
	}

	// 入口装配决定原音与转码能力；外部能力在 P1 阶段保持关闭。
	transcodeReady := opts.Transcode &&
		EffectiveTranscodeMaxJobs(cfg.Runtime.TranscodeEnabled, cfg.Runtime.TranscodeMaxJobs, runtime.GOMAXPROCS(0)) > 0
	handler := NewHTTPHandler(HTTPOptions{
		DataDir: cfg.Bootstrap.DataDir,
		DBDir:   filepath.Dir(cfg.Bootstrap.DBPath),
		Store:   store,
		Logger:  logger,
		Capabilities: Capabilities{
			Version:               opts.Version,
			Audio:                 opts.Audio,
			Transcode:             transcodeReady,
			Relay:                 false,
			InstanceID:            instanceID,
			Favorites:             opts.Favorites,
			Playlists:             opts.Playlists,
			PlaylistSubscriptions: opts.PlaylistSubscriptions,
			PlaylistCopy:          opts.PlaylistCopy,
		},
		Register: registerRoutes,
	})

	srv := &http.Server{
		Handler:           handler,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       30 * time.Second,
	}

	serveErr := make(chan error, 1)
	go func() {
		err := srv.Serve(listener)
		if err != nil && !errors.Is(err, http.ErrServerClosed) {
			serveErr <- err
			return
		}
		serveErr <- nil
	}()

	tcpAddr, _ := listener.Addr().(*net.TCPAddr)
	boundPort := cfg.Bootstrap.Port
	if tcpAddr != nil {
		boundPort = tcpAddr.Port
	}
	logger.ServerReady(boundPort, store.SchemaVersion(), time.Since(startTime), store.MigrationDuration())
	_, _ = fmt.Fprintln(stdout, listener.Addr().String())

	select {
	case err := <-serveErr:
		runCleanup()
		closeStore(cfg.Bootstrap.ShutdownTimeout)
		if err != nil {
			logger.ServerShutdown("serve_error", 0)
			return &RuntimeError{Code: "serve_error", Message: "HTTP 服务异常退出"}
		}
		return nil
	case <-ctx.Done():
		shutdownStart := time.Now()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), cfg.Bootstrap.ShutdownTimeout)
		defer cancel()

		httpErr := srv.Shutdown(shutdownCtx)
		if httpErr != nil {
			_ = srv.Close()
		}
		runCleanup()
		storeCtx := shutdownCtx
		var cancelStore context.CancelFunc
		if storeCtx.Err() != nil {
			storeCtx, cancelStore = context.WithTimeout(context.Background(), time.Second)
			defer cancelStore()
		}
		storeErr := store.Close(storeCtx)
		logger.WriterSummary(store.Metrics())
		if httpErr != nil || storeErr != nil {
			logger.ServerShutdown("shutdown_timeout", time.Since(shutdownStart))
			return &RuntimeError{Code: "shutdown_timeout", Message: "服务优雅退出超时"}
		}
		logger.ServerShutdown("ok", time.Since(shutdownStart))
		return nil
	}
}
