package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/yongchangsong/easy-music/server/internal/streaming"
)

type config struct {
	data, store, legacy string
	port, relayPort     int
	sample              bool
	audio               streaming.Options
}

func (c *config) parse(args []string) error {
	flags := flag.NewFlagSet("p0", flag.ContinueOnError)
	flags.SetOutput(io.Discard)
	flags.StringVar(&c.data, "data", "", "隔离数据目录")
	flags.StringVar(&c.store, "store", "", "实验库 new 或 open")
	flags.IntVar(&c.relayPort, "relay-port", 0, "隔离 AudioRelay 回环端口")
	flags.StringVar(&c.legacy, "legacy", "", "模拟只读旧目录")
	flags.BoolVar(&c.sample, "sample", false, "启用合成原音实验")
	audio := &c.audio
	flags.IntVar(&audio.Jobs, "jobs", 0, "并行转码数")
	flags.IntVar(&audio.Bytes, "cache-bytes", 8<<20, "容量")
	flags.StringVar(&audio.FFmpeg, "ffmpeg", "", "音频工具")
	flags.StringVar(&audio.Probe, "ffprobe", "ffprobe", "探测工具")
	flags.StringVar(&audio.Source, "source", "", "合成原音目录")
	flags.BoolVar(&audio.AAC, "aac", false, "AAC 原音")
	portText := flags.String("port", "8080", "本机端口")
	if err := checkValues(flags, args); err != nil {
		return err
	}
	if err := flags.Parse(args); err != nil {
		return errors.New("未知参数或参数值无效")
	}
	if flags.NArg() != 0 {
		return errors.New("存在多余的位置参数")
	}
	var err error
	c.port, err = strconv.Atoi(*portText)
	if err != nil {
		return errors.New("-port 须为十进制整数")
	}
	if c.port < 0 || c.port > 65535 {
		return errors.New("-port 超出范围 (0–65535)")
	}
	if err := audio.ValidateLimits(); err != nil {
		return err
	}
	if c.data == "" {
		return errors.New("必须指定 -data")
	}
	if c.store != "" && c.store != "new" && c.store != "open" {
		return errors.New("-store 须为 new 或 open")
	}
	if c.relayPort < 0 || c.relayPort > 65535 || c.relayPort != 0 && c.store == "" {
		return errors.New("请检查 -relay-port 和 -store")
	}
	if c.legacy != "" && c.store == "" {
		return errors.New("-legacy 需要实验库")
	}
	// 默认工具仍可在首次计算指纹时从 PATH 查找，纯文本匹配不依赖本机安装。
	if audio.FFmpeg == "" {
		audio.FFmpeg = "ffmpeg"
	} else if c.legacy != "" || c.relayPort != 0 {
		if _, err := exec.LookPath(audio.FFmpeg); err != nil {
			return errors.New("-ffmpeg 指定的工具不可用")
		}
	}
	c.data, err = directory(c.data)
	if err != nil {
		return errors.New("-data 目录不存在或不可写")
	}
	if c.legacy != "" {
		c.legacy, err = directory(c.legacy)
		if err != nil || !separate(c.data, c.legacy) {
			return errors.New("-legacy 与 -data 须为相互独立的目录")
		}
	}
	if audio.Source != "" {
		audio.Source, err = directory(audio.Source)
		if err != nil || !separate(c.data, audio.Source) {
			return errors.New("-source 与 -data 须为相互独立的目录")
		}
	}
	return nil
}

// Go 的 flag 会把下一个选项当作字符串值。只用已注册的参数名诊断，避免输出原始输入。
func checkValues(flags *flag.FlagSet, args []string) error {
	for len(args) > 0 {
		arg := args[0]
		args = args[1:]
		arg, ok := strings.CutPrefix(arg, "-")
		if !ok {
			break
		}
		name, value, inline := strings.Cut(strings.TrimPrefix(arg, "-"), "=")
		f := flags.Lookup(name)
		if f == nil {
			break
		}
		if b, ok := f.Value.(interface{ IsBoolFlag() bool }); ok && b.IsBoolFlag() {
			continue
		}
		if !inline && len(args) > 0 {
			value = args[0]
			args = args[1:]
			if strings.HasPrefix(value, "-") && len(value) > 1 && (value[1] < '0' || value[1] > '9') {
				value = ""
			}
		}
		if value == "" {
			return fmt.Errorf("-%s 缺少值", f.Name)
		}
	}
	return nil
}

// 先解析链接再取绝对路径，确保后续读写使用校验时的真实目录。
func directory(path string) (string, error) {
	resolved, err := filepath.EvalSymlinks(path)
	if err != nil {
		return "", err
	}
	info, err := os.Stat(resolved)
	if err != nil || !info.IsDir() {
		return "", errors.New("目录无效")
	}
	return filepath.Abs(resolved)
}

// 按目录身份比较祖先，兼容不区分大小写的文件系统。
func separate(data, source string) bool {
	return outside(data, source) && outside(source, data)
}

func outside(path, parent string) bool {
	root, err := os.Stat(parent)
	if err != nil {
		return false
	}
	for {
		info, err := os.Stat(path)
		if err != nil || os.SameFile(root, info) {
			return false
		}
		next := filepath.Dir(path)
		if next == path {
			return true
		}
		path = next
	}
}
