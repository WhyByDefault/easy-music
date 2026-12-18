// Package transcode 提供并发去重的正式 AAC 转码调度、磁盘 LRU 缓存与管理员状态/清理端点。
package transcode

// Quality 表示正式音频交付支持的音质档位。
type Quality string

const (
	QualityOriginal Quality = "original"
	QualityAAC256   Quality = "aac_256"
	QualityAAC128   Quality = "aac_128"
	QualityAAC64    Quality = "aac_64"
)

const (
	// DefaultProfileVersion 标识默认 AAC 转码参数组合，用于缓存去重与参数变更隔离。
	DefaultProfileVersion = "v1:mp4:aac:faststart"
	// DefaultCleanupScope 说明清理动作仅作用于派生转码缓存目录。
	DefaultCleanupScope = "仅清理派生转码缓存目录，不触碰只读来源或受管上传文件"
)

// SupportedQualities 返回契约支持的全部音质档位（按降序排列）。
func SupportedQualities() []string {
	return []string{
		string(QualityOriginal),
		string(QualityAAC256),
		string(QualityAAC128),
		string(QualityAAC64),
	}
}

// ParseQuality 校验并解析音质参数；空字符串视为默认原音 original。
func ParseQuality(raw string) (Quality, bool) {
	switch raw {
	case "", string(QualityOriginal):
		return QualityOriginal, true
	case string(QualityAAC256):
		return QualityAAC256, true
	case string(QualityAAC128):
		return QualityAAC128, true
	case string(QualityAAC64):
		return QualityAAC64, true
	default:
		return "", false
	}
}

// BitrateKbps 返回转码目标码率（kbps）；原音返回 0。
func (q Quality) BitrateKbps() int {
	switch q {
	case QualityAAC256:
		return 256
	case QualityAAC128:
		return 128
	case QualityAAC64:
		return 64
	default:
		return 0
	}
}

// BitrateBps 返回转码目标码率（bps）；原音返回 0。
func (q Quality) BitrateBps() int64 {
	return int64(q.BitrateKbps()) * 1000
}

// WithinPassthroughTolerance 判断兼容 AAC 首音频流实测码率是否不超过目标码率的 101%（整数精确边界）。
func (q Quality) WithinPassthroughTolerance(bitrateBps int64) bool {
	target := q.BitrateBps()
	if target <= 0 || bitrateBps <= 0 {
		return false
	}
	return bitrateBps*100 <= target*101
}
