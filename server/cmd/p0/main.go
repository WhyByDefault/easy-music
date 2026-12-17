// 本机验证入口。只对隔离目录运行，禁止作为生产服务发布。
package main

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"
)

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
	flags := flag.NewFlagSet("p0", flag.ContinueOnError)
	flags.SetOutput(io.Discard)
	data := flags.String("data", "", "隔离数据目录")
	port := flags.Int("port", 8080, "本机端口")
	if flags.Parse(os.Args[1:]) != nil || flags.NArg() != 0 || *port < 0 || *port > 65535 {
		return errors.New("配置错误，请检查 -data 和 -port (0–65535)")
	}
	if *data == "" {
		return errors.New("必须指定 -data")
	}
	if !writable(*data) {
		return errors.New("-data 目录不存在或不可写")
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /v1/health", func(w http.ResponseWriter, r *http.Request) {
		id := rand.Text()
		w.Header().Set("X-Request-Id", id)
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Type", "application/json")
		if !writable(*data) {
			w.WriteHeader(http.StatusServiceUnavailable)
			json.NewEncoder(w).Encode(map[string]any{"ready": false, "status": 503, "code": "not_ready", "detail": "数据目录不可写", "requestId": id})
			return
		}
		json.NewEncoder(w).Encode(map[string]bool{"ready": true})
	})
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	listener, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", *port))
	if err != nil {
		return errors.New("监听失败，请检查 -port 是否已占用或无权限")
	}
	srv := &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 30 * time.Second}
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
