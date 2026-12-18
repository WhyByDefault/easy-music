package catalogscan

import (
	"os"
	"syscall"
)

func audioChangeTime(info os.FileInfo) syscall.Timespec {
	return info.Sys().(*syscall.Stat_t).Ctimespec
}
