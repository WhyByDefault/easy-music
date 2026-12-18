//go:build !linux && !darwin

package catalogscan

import (
	"os"
	"time"
)

func audioChangeTime(info os.FileInfo) time.Time {
	return info.ModTime()
}
