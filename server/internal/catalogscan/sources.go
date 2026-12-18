package catalogscan

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	_ "embed"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"syscall"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/003_catalog.up.sql
var catalogUp string

//go:embed sql/003_catalog.down.sql
var catalogDown string

func ScanMigration() platform.Migration {
	return platform.Migration{Version: 3, Module: "catalog", Name: "003_catalog", UpSQL: catalogUp, DownSQL: catalogDown}
}

//go:embed sql/004_availability.up.sql
var availabilityUp string

//go:embed sql/004_availability.down.sql
var availabilityDown string

func AvailabilityMigration() platform.Migration {
	return platform.Migration{Version: 4, Module: "catalog", Name: "004_availability", UpSQL: availabilityUp, DownSQL: availabilityDown}
}

var (
	errSource = errors.New("扫描来源无法核实")
	errBusy   = errors.New("来源或任务状态冲突")
)

type scanSource struct {
	id, path, identity, probe, probeDigest string
}

func readSource(ctx context.Context, tx *sql.Tx, id string) (scanSource, error) {
	row, err := queries.New(tx).ReadScanSource(ctx, id)
	return scanSource{id: row.ID, path: row.Path, identity: row.Identity, probe: row.Probe, probeDigest: row.ProbeDigest}, err
}

func inside(base, name string) bool {
	rel, err := filepath.Rel(base, name)
	return err == nil && (rel == "." || fs.ValidPath(filepath.ToSlash(rel)))
}

func reserved(name string) bool {
	switch name {
	case "staging", "external-staging", "cache", "temp", "backup", "backups", "covers":
		return true
	}
	return strings.HasPrefix(name, ".")
}

// 每次领取和提交均从部署允许目录重新打开。根目录被替换、重绑定或指向链接时拒绝。
func (c *Scanner) openSource(name string) (*os.Root, string, error) {
	if !filepath.IsAbs(name) || filepath.Clean(name) != name || len(name) > 4096 {
		return nil, "", errSource
	}
	canonical, err := filepath.EvalSymlinks(name)
	if err != nil || canonical != name {
		return nil, "", errSource
	}
	for _, other := range c.managed {
		if other != "" && (inside(other, name) || inside(name, other)) {
			return nil, "", errSource
		}
	}
	for dir := name; dir != filepath.Dir(dir); dir = filepath.Dir(dir) {
		component := filepath.Base(dir)
		if component == ".easymusic" || !strings.HasPrefix(component, ".") && reserved(component) {
			return nil, "", errSource
		}
	}
	for _, allowed := range c.config.AllowedSourceRoots {
		if reserved(filepath.Base(allowed)) || !inside(allowed, name) {
			continue
		}
		rel, err := filepath.Rel(allowed, name)
		if err != nil {
			return nil, "", errSource
		}
		for _, component := range strings.Split(rel, string(os.PathSeparator)) {
			if component != "." && reserved(component) {
				return nil, "", errSource
			}
		}
		base, err := os.OpenRoot(allowed)
		if err != nil {
			return nil, "", errSource
		}
		root, err := base.OpenRoot(rel)
		base.Close()
		if err != nil {
			return nil, "", errSource
		}
		info, err := root.Stat(".")
		current, e := os.Lstat(name)
		if err == nil && e == nil && current.IsDir() && os.SameFile(info, current) {
			stat := info.Sys().(*syscall.Stat_t)
			return root, fmt.Sprintf("%d:%d", stat.Dev, stat.Ino), nil
		}
		root.Close()
	}
	return nil, "", errSource
}

func openRegular(root *os.Root, name string) (*os.File, os.FileInfo, error) {
	before, err := root.Lstat(name)
	if err != nil {
		return nil, nil, err
	}
	if !before.Mode().IsRegular() {
		return nil, nil, errSource
	}
	// 避免文件在 Lstat 后被换成 FIFO 时阻塞工作线程。
	file, err := root.OpenFile(name, os.O_RDONLY|syscall.O_NONBLOCK|syscall.O_NOFOLLOW, 0)
	if err != nil {
		return nil, nil, err
	}
	opened, err := file.Stat()
	if err != nil || !opened.Mode().IsRegular() || !os.SameFile(before, opened) {
		file.Close()
		return nil, nil, errSource
	}
	return file, opened, nil
}

func readBounded(root *os.Root, name string, max int64) ([]byte, error) {
	f, info, err := openRegular(root, name)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if info.Size() > max {
		return nil, errSource
	}
	data, err := io.ReadAll(io.LimitReader(f, max+1))
	if err != nil || int64(len(data)) > max || !unchanged(root, name, info) {
		return nil, errSource
	}
	return data, nil
}

func unchanged(root *os.Root, name string, before os.FileInfo) bool {
	after, err := root.Lstat(name)
	return err == nil && os.SameFile(before, after) && before.Size() == after.Size() && before.ModTime().Equal(after.ModTime())
}

func (s scanSource) checkProbe(root *os.Root) (string, error) {
	if s.probe == "" {
		return "", nil
	}
	data, err := readBounded(root, s.probe, 65536)
	if err != nil {
		return "", errSource
	}
	return digestBytes(data), nil
}

func digestBytes(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

func (c *Scanner) createSource(ctx context.Context, path string, probe *string) (scanJob, error) {
	src := scanSource{id: rand.Text(), path: path}
	if probe != nil {
		src.probe = *probe
		if len(src.probe) > 1024 || src.probe == "." || strings.Contains(src.probe, "\\") || !fs.ValidPath(src.probe) {
			return scanJob{}, errSource
		}
	}
	root, identity, err := c.openSource(src.path)
	if err != nil {
		return scanJob{}, err
	}
	defer root.Close()
	src.identity = identity
	src.probeDigest, err = src.checkProbe(root)
	if err != nil {
		return scanJob{}, err
	}
	job := newScan(src.id, "full")
	err = c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := queries.New(tx).ListSourceIdentities(ctx)
		if err != nil {
			return err
		}
		for _, row := range rows {
			if inside(row.Path, src.path) || inside(src.path, row.Path) || row.Identity == src.identity {
				return errBusy
			}
		}
		if err = queries.New(tx).CreateScanSource(ctx, queries.CreateScanSourceParams{
			ID: src.id, Path: src.path, Identity: src.identity, Probe: src.probe, ProbeDigest: src.probeDigest,
		}); err != nil {
			return err
		}
		return insertScan(ctx, tx, job)
	})
	return job, err
}
