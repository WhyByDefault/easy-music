//go:build darwin

package platform

import (
	"strings"
	"syscall"
)

// checkLocalFS 在 macOS 上检测已知的网络文件系统（SMB/NFS/AFP/WebDAV/FTP）。
// SQLite WAL 要求本地文件系统；无法自动判定的自定义挂载类型由部署检查清单说明。
func checkLocalFS(dir string) error {
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		return &ConfigError{
			Code:    "data_dir_unwritable",
			Message: "无法读取持久化目录文件系统信息",
		}
	}
	buf := make([]byte, 0, len(st.Fstypename))
	for _, b := range st.Fstypename {
		if b == 0 {
			break
		}
		buf = append(buf, byte(b))
	}
	fsType := strings.ToLower(string(buf))
	switch fsType {
	case "nfs", "smbfs", "cifs", "afpfs", "webdav", "ftp":
		return &ConfigError{
			Code:    "network_fs_unsupported",
			Message: "数据库与数据目录禁止位于网络文件系统（如 NFS/SMB/WebDAV）",
		}
	}
	return nil
}
