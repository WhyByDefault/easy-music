//go:build linux

package platform

import "syscall"

const (
	fsMagicNFS  uint64 = 0x6969
	fsMagicSMB  uint64 = 0x517B
	fsMagicSMB2 uint64 = 0xFE534D42
	fsMagicCIFS uint64 = 0xFF534D42
	fsMagicNCP  uint64 = 0x564C
	fsMagicAFS  uint64 = 0x5346414F
)

// checkLocalFS 在 Linux 上检测已知的网络文件系统魔数（NFS/SMB/SMB2/CIFS/NCP/AFS）。
// 对于通过 FUSE 或通用容器挂载隐藏底层介质的情况，由部署文档说明手工核验要求。
func checkLocalFS(dir string) error {
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		return &ConfigError{
			Code:    "data_dir_unwritable",
			Message: "无法读取持久化目录文件系统信息",
		}
	}
	switch uint64(st.Type) {
	case fsMagicNFS, fsMagicSMB, fsMagicSMB2, fsMagicCIFS, fsMagicNCP, fsMagicAFS:
		return &ConfigError{
			Code:    "network_fs_unsupported",
			Message: "数据库与数据目录禁止位于网络文件系统（如 NFS/SMB/CIFS）",
		}
	}
	return nil
}
