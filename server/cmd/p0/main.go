// 本机验证入口。只对隔离目录运行，禁止作为生产服务发布。
package main

import (
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalog"
	"github.com/yongchangsong/easy-music/server/internal/httpapi"
	"github.com/yongchangsong/easy-music/server/internal/importer"
	"github.com/yongchangsong/easy-music/server/internal/streaming"
)

//go:embed preview.html
var preview []byte

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func writable(dir string) bool {
	f, err := os.CreateTemp(dir, ".probe-")
	if err != nil {
		return false
	}
	err = f.Close()
	return os.Remove(f.Name()) == nil && err == nil
}

func run() error {
	var c config
	if err := c.parse(os.Args[1:]); err != nil {
		return err
	}
	relay := importer.Relay{Port: c.relayPort}
	if relay.Port != 0 {
		relay.Key = os.Getenv("AUDIORELAY_API_KEY")
	}
	// 仅本进程的上游客户端需要凭据，音频工具不应继承它。
	if err := os.Unsetenv("AUDIORELAY_API_KEY"); err != nil {
		return errors.New("无法隔离外部服务凭据")
	}
	// 先读取样本、检查所需工具。失败时不写探针、不创建实验库。
	mux := http.NewServeMux()
	if c.sample {
		shutdown, err := streaming.Register(mux, c.data, c.audio)
		if err != nil {
			return err
		}
		defer shutdown()
		mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
			httpapi.Begin(w)
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.Write(preview)
		})
	}
	if !writable(c.data) {
		return errors.New("-data 目录不存在或不可写")
	}
	if c.store != "" {
		db, err := catalog.Open(c.data, c.store)
		if err != nil {
			return errors.New("实验库启动失败，请检查 -store、文件及版本")
		}
		defer db.Close()
		catalog.Register(mux, db, catalog.Options{
			DataDir: c.data, LegacyDir: c.legacy, FFmpeg: c.audio.FFmpeg, Relay: relay,
		})
	}
	info := ServiceInfo{APIVersion: "v1", Version: "p0", Audio: c.sample}
	if c.sample {
		info.Transcode = new(c.audio.Jobs > 0)
	}
	if c.store != "" {
		info.Relay = new(c.relayPort != 0)
	}
	mux.HandleFunc("GET /v1/info", statusHandler(c.data, info, false))
	mux.HandleFunc("GET /v1/health", statusHandler(c.data, map[string]bool{"ready": true}, true))

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	listener, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", c.port))
	if err != nil {
		return errors.New("监听失败，请检查 -port 是否已占用或无权限")
	}
	srv := &http.Server{Handler: routes(mux), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 30 * time.Second}
	done := make(chan error, 1)
	go func() { done <- srv.Serve(listener) }()
	fmt.Println(listener.Addr())
	select {
	case <-done:
		return errors.New("HTTP 服务异常退出")
	case <-ctx.Done():
		deadline, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if srv.Shutdown(deadline) != nil {
			return errors.New("服务退出超时")
		}
		return nil
	}
}

// 两个公开端点共用就绪探针。健康检查额外保留原有的 ready 字段。
func statusHandler(data string, result any, health bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		id := httpapi.Begin(w)
		w.Header().Set("Content-Type", "application/json")
		out := json.NewEncoder(w)
		if writable(data) {
			out.Encode(result)
			return
		}
		problem := Problem{Status: http.StatusServiceUnavailable, Code: "not_ready", Detail: "数据目录不可写", RequestID: id}
		httpapi.WriteErrorHeader(w, problem.Status, problem.Code)
		if health {
			out.Encode(struct {
				Problem
				Ready bool `json:"ready"`
			}{Problem: problem})
			return
		}
		out.Encode(problem)
	}
}
