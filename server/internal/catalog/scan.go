package catalog

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path"
	"strings"
	"unicode/utf8"
)

type location struct {
	Path, Digest, Track, Lyrics, Title string
}

type report struct {
	Findings    []string `json:"findings,omitempty"`
	Files       int      `json:"files"`
	Unique      int      `json:"unique"`
	Duplicates  int      `json:"duplicates"`
	Parsed      int      `json:"parsed"`
	Unsupported int      `json:"unsupported"`
	Errors      int      `json:"errors"`
	Warning     string   `json:"warning"`
	Token       string   `json:"token"`
}

// 仅处理隔离样本。复制主音频压缩包计算指纹，另一路完整解码验证，忽略封面和标签。
func (a api) fingerprint(ctx context.Context, f *os.File) (string, error) {
	cmd := exec.CommandContext(ctx, a.ffmpeg, "-v", "error", "-xerror", "-protocol_whitelist", "pipe", "-i", "pipe:0", "-map", "0:a:0", "-c:a", "copy", "-f", "hash", "-hash", "sha256", "pipe:1", "-map", "0:a:0", "-f", "null", "-")
	cmd.Stdin = f
	b, err := cmd.Output()
	id, ok := strings.CutPrefix(strings.TrimSpace(string(b)), "SHA256=")
	empty := sha256.Sum256(nil)
	if err != nil || !ok || len(id) != 64 || id == hex.EncodeToString(empty[:]) {
		return "", errors.New("音频解析失败")
	}
	return id, nil
}

func (a api) readLocation(ctx context.Context, root *os.Root, name string, previous location) (location, bool, error) {
	item := location{Path: name, Title: strings.TrimSuffix(path.Base(name), path.Ext(name))}
	f, err := root.Open(name)
	if err != nil {
		return item, false, err
	}
	defer f.Close()
	h := sha256.New()
	if _, err = io.Copy(h, f); err != nil {
		return item, false, err
	}
	item.Digest = hex.EncodeToString(h.Sum(nil))
	parsed := item.Digest != previous.Digest
	if parsed {
		if _, err = f.Seek(0, 0); err != nil {
			return item, true, err
		}
		item.Track, err = a.fingerprint(ctx, f)
		if err != nil {
			return item, true, err
		}
	} else {
		item.Track = previous.Track
	}
	side := strings.TrimSuffix(name, path.Ext(name)) + ".lrc"
	info, err := root.Lstat(side)
	if errors.Is(err, os.ErrNotExist) || err == nil && info.Mode()&fs.ModeSymlink != 0 {
		return item, parsed, nil
	}
	if err != nil || !info.Mode().IsRegular() || info.Size() > 65536 {
		return item, parsed, invalid
	}
	b, err := root.ReadFile(side)
	if err != nil || !utf8.Valid(b) {
		return item, parsed, invalid
	}
	item.Lyrics = string(b)
	return item, parsed, nil
}

func (a api) inspect(ctx context.Context, dir string, old map[string]location) (report, []location, error) {
	stats := report{Warning: "旧版手工下架状态无法从文件恢复"}
	root, err := os.OpenRoot(dir)
	if err != nil {
		return stats, nil, err
	}
	defer root.Close()
	var files []location
	ids := map[string]bool{}
	err = fs.WalkDir(root.FS(), ".", func(name string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if name == "." || d.Type()&fs.ModeSymlink != 0 {
			return nil
		}
		if d.IsDir() {
			if (strings.HasPrefix(d.Name(), ".") && name != ".easymusic") ||
				(path.Dir(name) == ".easymusic" && d.Name() != "imports" && d.Name() != "uploads") {
				return fs.SkipDir
			}
			// 旧版根目录保留区按相对路径排除，普通专辑内允许同名目录。
			switch name {
			case "staging", "external-staging", "covers":
				return fs.SkipDir
			}
			return nil
		}
		if !d.Type().IsRegular() || path.Dir(name) == ".easymusic" {
			return nil
		}
		switch strings.ToLower(path.Ext(name)) {
		case ".mp3", ".m4a", ".flac", ".wav", ".aac":
		case ".lrc", ".jpg", ".png":
			return nil
		default:
			stats.Unsupported++
			stats.note("unsupported", name)
			return nil
		}
		stats.Files++
		item, parsed, e := a.readLocation(ctx, root, name, old[name])
		if parsed {
			stats.Parsed++
		}
		if e != nil {
			stats.Errors++
			stats.note("parse", name)
			return nil
		}
		if ids[item.Track] {
			stats.Duplicates++
			stats.note("duplicate", name)
		}
		ids[item.Track] = true
		files = append(files, item)
		return nil
	})
	stats.Unique = len(ids)
	return stats, files, err
}

// 仅给出相对路径的摘要，可用离线清单核对，不回传原始路径。
func (r *report) note(kind, name string) {
	if len(r.Findings) < 100 {
		sum := sha256.Sum256([]byte(name))
		r.Findings = append(r.Findings, kind+":"+hex.EncodeToString(sum[:]))
	}
}
