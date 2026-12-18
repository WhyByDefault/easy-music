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
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalog"
	"github.com/yongchangsong/easy-music/server/internal/streaming"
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

func separate(data, source string) bool {
	a, err := filepath.EvalSymlinks(data)
	if err != nil {
		return false
	}
	b, err := filepath.EvalSymlinks(source)
	if err != nil {
		return false
	}
	a, err = filepath.Abs(a)
	if err != nil {
		return false
	}
	b, err = filepath.Abs(b)
	return err == nil && !strings.HasPrefix(a+"/", b+"/") && !strings.HasPrefix(b+"/", a+"/") && a != "/" && b != "/"
}

func run() error {
	flags := flag.NewFlagSet("p0", flag.ContinueOnError)
	flags.SetOutput(io.Discard)
	data := flags.String("data", "", "隔离数据目录")
	store := flags.String("store", "", "实验库 new 或 open")
	relay := flags.Int("relay-port", 0, "隔离 AudioRelay 回环端口")
	legacy := flags.String("legacy", "", "模拟只读旧目录")
	sample := flags.Bool("sample", false, "启用合成原音实验")
	var audio streaming.Options
	flags.IntVar(&audio.Jobs, "jobs", 0, "并行转码数")
	flags.IntVar(&audio.Bytes, "cache-bytes", 8<<20, "容量")
	flags.StringVar(&audio.FFmpeg, "ffmpeg", "ffmpeg", "音频工具")
	flags.StringVar(&audio.Probe, "ffprobe", "ffprobe", "探测工具")
	flags.StringVar(&audio.Source, "source", "", "合成原音目录")
	flags.BoolVar(&audio.AAC, "aac", false, "AAC 原音")
	portText := flags.String("port", "8080", "本机端口")
	if err := flags.Parse(os.Args[1:]); err != nil {
		for _, name := range []string{"data", "port", "store"} {
			if strings.HasPrefix(err.Error(), "flag needs an argument: -"+name) {
				return fmt.Errorf("-%s 缺少值", name)
			}
		}
		return errors.New("未知参数或参数值无效")
	}
	if flags.NArg() != 0 {
		return errors.New("存在多余的位置参数")
	}
	port, err := strconv.Atoi(*portText)
	if err != nil {
		return errors.New("-port 须为十进制整数")
	}
	if port < 0 || port > 65535 {
		return errors.New("-port 超出范围 (0–65535)")
	}
	if *data == "" {
		return errors.New("必须指定 -data")
	}
	if *legacy != "" && !separate(*data, *legacy) {
		return errors.New("来源与数据目录须存在且相互独立")
	}
	if !writable(*data) {
		return errors.New("-data 目录不存在或不可写")
	}
	mux := http.NewServeMux()
	info := ServiceInfo{APIVersion: "v1", Version: "p0", Audio: *sample}
	if *sample {
		info.Transcode = new(audio.Jobs > 0)
	}
	if *store != "" {
		info.Relay = new(*relay != 0)
	}
	mux.HandleFunc("GET /v1/info", statusHandler(*data, info, false))
	mux.HandleFunc("GET /v1/health", statusHandler(*data, map[string]bool{"ready": true}, true))
	if *relay < 0 || *relay > 65535 || *relay != 0 && *store == "" {
		return errors.New("请检查 -relay-port 和 -store")
	}
	if *legacy != "" && *store == "" {
		return errors.New("-legacy 需要实验库")
	}
	if *store != "" {
		db, err := catalog.Open(*data, *store)
		if err != nil {
			return errors.New("实验库启动失败，请检查 -store、文件及版本")
		}
		defer db.Close()
		catalog.Register(mux, db, *data, *legacy, *relay)
	}
	if *sample {
		shutdown, err := streaming.Register(mux, *data, audio)
		if err != nil {
			return err
		}
		defer shutdown()
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	listener, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", port))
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

// 两个公开端点共用就绪探针。健康检查额外保留原有的 ready 字段。
func statusHandler(data string, result any, health bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		id := rand.Text()
		w.Header().Set("X-Request-Id", id)
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Type", "application/json")
		out := json.NewEncoder(w)
		if writable(data) {
			out.Encode(result)
			return
		}
		problem := Problem{Status: http.StatusServiceUnavailable, Code: "not_ready", Detail: "数据目录不可写", RequestID: id}
		w.WriteHeader(problem.Status)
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
