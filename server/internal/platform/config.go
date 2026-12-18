package platform

import (
	"bytes"
	"encoding/json"
	"errors"
	"flag"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// ConfigSource 标识配置项最终生效的来源，优先级为 env > file > db > default。
type ConfigSource string

const (
	SourceDefault ConfigSource = "default"
	SourceDB      ConfigSource = "db"
	SourceFile    ConfigSource = "file"
	SourceEnv     ConfigSource = "env"
)

// RedactedValue 为敏感配置在有效配置视图中的统一脱敏占位值。
const RedactedValue = "[REDACTED]"

// 后台持久化设置的数据库键名。
const (
	SettingTranscodeEnabled       = "transcode.enabled"
	SettingTranscodeMaxJobs       = "transcode.max_jobs"
	SettingTranscodeCacheMaxBytes = "transcode.cache_max_bytes"
	SettingDefaultQuality         = "streaming.default_quality"
	SettingScanMaxConcurrency     = "scan.max_concurrency"
)

// ConfigError 表示经脱敏的配置或启动环境错误，绝不回显原始值、路径或凭据。
type ConfigError struct {
	Code    string
	Message string
}

func (e *ConfigError) Error() string {
	return e.Message
}

func (e *ConfigError) SanitizedCode() string {
	return e.Code
}

func (e *ConfigError) SanitizedMessage() string {
	return e.Message
}

// ConfigField 描述单个配置项的当前值、来源、是否由部署锁定及是否敏感。
type ConfigField struct {
	Key       string       `json:"key"`
	Value     any          `json:"value"`
	Source    ConfigSource `json:"source"`
	Locked    bool         `json:"locked"`
	Sensitive bool         `json:"sensitive"`
}

// NewConfigField 构造配置元数据视图；敏感字段一律以 RedactedValue 替代原值。
func NewConfigField(key string, value any, source ConfigSource, locked, sensitive bool) ConfigField {
	if sensitive {
		value = RedactedValue
	}
	return ConfigField{
		Key:       key,
		Value:     value,
		Source:    source,
		Locked:    locked,
		Sensitive: sensitive,
	}
}

// BootstrapConfig 为首轮解析确定的部署级配置（只读锁定，不允许被库内设置覆盖）。
type BootstrapConfig struct {
	ConfigPath         string
	ListenHost         string
	Port               int
	DataDir            string
	DBPath             string
	AllowedSourceRoots []string
	BackupDir          string
	CacheDir           string
	TempDir            string
	FFmpegPath         string
	FFprobePath        string
	LogLevel           string
	ShutdownTimeout    time.Duration
}

// RuntimeConfig 为可由后台持久化调整的业务运行配置，仍受 env 与 file 锁定覆盖。
type RuntimeConfig struct {
	TranscodeEnabled       bool
	TranscodeMaxJobs       int
	TranscodeCacheMaxBytes int64
	DefaultQuality         string
	ScanMaxConcurrency     int
}

// Config 汇总两阶段解析后的完整配置与来源元数据。
type Config struct {
	Bootstrap BootstrapConfig
	Runtime   RuntimeConfig
	fields    []ConfigField
	locked    map[string]bool
}

// Fields 返回脱敏后的配置来源与锁定视图副本。
func (c *Config) Fields() []ConfigField {
	out := make([]ConfigField, len(c.fields))
	copy(out, c.fields)
	return out
}

// IsLocked 返回指定配置键是否已被部署环境或配置文件锁定为只读。
func (c *Config) IsLocked(key string) bool {
	if c == nil || c.locked == nil {
		return true
	}
	locked, exists := c.locked[key]
	if !exists {
		return true
	}
	return locked
}

// LoadOptions 为配置加载入口的可注入依赖，便于单元测试隔离环境与文件系统判定。
type LoadOptions struct {
	Args     []string
	Environ  []string
	CheckFS  func(dir string) error
	LookPath func(file string) (string, error)
}

// BootstrapLoader 持有第一阶段校验通过的部署配置及来自 env/file 的第二阶段覆盖项。
type BootstrapLoader struct {
	Bootstrap BootstrapConfig
	sources   map[string]ConfigSource

	envRuntime  rawRuntime
	fileRuntime rawRuntime
}

type rawRuntime struct {
	transcodeEnabled       *bool
	transcodeMaxJobs       *int
	transcodeCacheMaxBytes *int64
	defaultQuality         *string
	scanMaxConcurrency     *int
}

type fileConfig struct {
	ListenHost             *string   `json:"listenHost"`
	Port                   *int      `json:"port"`
	DataDir                *string   `json:"dataDir"`
	DBPath                 *string   `json:"dbPath"`
	AllowedSourceRoots     *[]string `json:"allowedSourceRoots"`
	BackupDir              *string   `json:"backupDir"`
	CacheDir               *string   `json:"cacheDir"`
	TempDir                *string   `json:"tempDir"`
	FFmpegPath             *string   `json:"ffmpegPath"`
	FFprobePath            *string   `json:"ffprobePath"`
	LogLevel               *string   `json:"logLevel"`
	ShutdownTimeoutSeconds *int      `json:"shutdownTimeoutSeconds"`

	TranscodeEnabled       *bool   `json:"transcodeEnabled"`
	TranscodeMaxJobs       *int    `json:"transcodeMaxJobs"`
	TranscodeCacheMaxBytes *int64  `json:"transcodeCacheMaxBytes"`
	DefaultQuality         *string `json:"defaultQuality"`
	ScanMaxConcurrency     *int    `json:"scanMaxConcurrency"`
}

var knownEnvKeys = map[string]bool{
	"EASYMUSIC_CONFIG":                    true,
	"EASYMUSIC_LISTEN_HOST":               true,
	"EASYMUSIC_PORT":                      true,
	"EASYMUSIC_DATA_DIR":                  true,
	"EASYMUSIC_DB_PATH":                   true,
	"EASYMUSIC_ALLOWED_SOURCE_ROOTS":      true,
	"EASYMUSIC_BACKUP_DIR":                true,
	"EASYMUSIC_CACHE_DIR":                 true,
	"EASYMUSIC_TEMP_DIR":                  true,
	"EASYMUSIC_FFMPEG_PATH":               true,
	"EASYMUSIC_FFPROBE_PATH":              true,
	"EASYMUSIC_LOG_LEVEL":                 true,
	"EASYMUSIC_SHUTDOWN_TIMEOUT_SECONDS":  true,
	"EASYMUSIC_TRANSCODE_ENABLED":         true,
	"EASYMUSIC_TRANSCODE_MAX_JOBS":        true,
	"EASYMUSIC_TRANSCODE_CACHE_MAX_BYTES": true,
	"EASYMUSIC_DEFAULT_QUALITY":           true,
	"EASYMUSIC_SCAN_MAX_CONCURRENCY":      true,
}

var mutableSettingKeys = map[string]bool{
	SettingTranscodeEnabled:       true,
	SettingTranscodeMaxJobs:       true,
	SettingTranscodeCacheMaxBytes: true,
	SettingDefaultQuality:         true,
	SettingScanMaxConcurrency:     true,
}

// IsMutableSettingKey 判断键名是否属于允许后台持久化的可变运行配置。
func IsMutableSettingKey(key string) bool {
	return mutableSettingKeys[key]
}

// ValidateSettingValue 校验单个后台可变配置键及其字符串表示值。
func ValidateSettingValue(key, raw string) error {
	switch key {
	case SettingTranscodeEnabled:
		_, err := parseBoolStrict(raw)
		return err
	case SettingTranscodeMaxJobs:
		v, err := parseIntStrict(raw, "invalid_config_value", "转码并发上限须为 0–8 的整数")
		if err != nil {
			return err
		}
		if v < 0 || v > 8 {
			return &ConfigError{Code: "invalid_config_value", Message: "转码并发上限须为 0–8 的整数"}
		}
		return nil
	case SettingTranscodeCacheMaxBytes:
		v, err := parseInt64Strict(raw, "invalid_config_value", "转码缓存上限须为非负整数")
		if err != nil {
			return err
		}
		if v < 0 {
			return &ConfigError{Code: "invalid_config_value", Message: "转码缓存上限须为非负整数"}
		}
		return nil
	case SettingDefaultQuality:
		return validateQuality(raw)
	case SettingScanMaxConcurrency:
		v, err := parseIntStrict(raw, "invalid_config_value", "扫描并发数须为 1–8 的整数")
		if err != nil {
			return err
		}
		if v < 1 || v > 8 {
			return &ConfigError{Code: "invalid_config_value", Message: "扫描并发数须为 1–8 的整数"}
		}
		return nil
	default:
		return &ConfigError{Code: "unknown_config", Message: "存在未知配置项"}
	}
}

// LoadBootstrap 执行第一阶段配置解析与存储边界校验（不打开或创建数据库）。
func LoadBootstrap(opts LoadOptions) (*BootstrapLoader, error) {
	checkFS := opts.CheckFS
	if checkFS == nil {
		checkFS = checkLocalFS
	}
	lookPath := opts.LookPath
	if lookPath == nil {
		lookPath = exec.LookPath
	}

	cliConfigPath, err := parseCLIFlags(opts.Args)
	if err != nil {
		return nil, err
	}

	envList := opts.Environ
	if envList == nil {
		envList = os.Environ()
	}
	envMap, err := parseEnvMap(envList)
	if err != nil {
		return nil, err
	}

	configPath := cliConfigPath
	if configPath == "" {
		if v, ok := envMap["EASYMUSIC_CONFIG"]; ok {
			if strings.TrimSpace(v) == "" {
				return nil, &ConfigError{Code: "invalid_config_value", Message: "配置文件路径不能为空"}
			}
			configPath = v
		}
	}

	var fc fileConfig
	if configPath != "" {
		fc, err = loadJSONConfig(configPath)
		if err != nil {
			return nil, err
		}
	}

	loader := &BootstrapLoader{
		sources: make(map[string]ConfigSource),
		Bootstrap: BootstrapConfig{
			ConfigPath:      configPath,
			ListenHost:      "127.0.0.1",
			Port:            8080,
			FFmpegPath:      "ffmpeg",
			FFprobePath:     "ffprobe",
			LogLevel:        "info",
			ShutdownTimeout: 10 * time.Second,
		},
	}

	// ListenHost
	loader.sources["listenHost"] = SourceDefault
	if fc.ListenHost != nil {
		loader.Bootstrap.ListenHost = strings.TrimSpace(*fc.ListenHost)
		loader.sources["listenHost"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_LISTEN_HOST"]; ok {
		loader.Bootstrap.ListenHost = strings.TrimSpace(v)
		loader.sources["listenHost"] = SourceEnv
	}
	if err := validateListenHost(loader.Bootstrap.ListenHost); err != nil {
		return nil, err
	}

	// Port
	loader.sources["port"] = SourceDefault
	if fc.Port != nil {
		loader.Bootstrap.Port = *fc.Port
		loader.sources["port"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_PORT"]; ok {
		p, err := parseIntStrict(v, "invalid_port", "监听端口须为 0–65535 的十进制整数")
		if err != nil {
			return nil, err
		}
		loader.Bootstrap.Port = p
		loader.sources["port"] = SourceEnv
	}
	if loader.Bootstrap.Port < 0 || loader.Bootstrap.Port > 65535 {
		return nil, &ConfigError{Code: "invalid_port", Message: "监听端口超出范围（0–65535）"}
	}

	// DataDir
	var rawDataDir string
	loader.sources["dataDir"] = SourceDefault
	if fc.DataDir != nil {
		rawDataDir = strings.TrimSpace(*fc.DataDir)
		loader.sources["dataDir"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_DATA_DIR"]; ok {
		rawDataDir = strings.TrimSpace(v)
		loader.sources["dataDir"] = SourceEnv
	}
	if rawDataDir == "" {
		return nil, &ConfigError{Code: "missing_data_dir", Message: "必须配置持久化数据目录"}
	}
	dataDir, err := resolveExistingDir(rawDataDir)
	if err != nil {
		return nil, &ConfigError{Code: "data_dir_unwritable", Message: "持久化数据目录不存在或不可访问"}
	}
	if err := checkFS(dataDir); err != nil {
		return nil, err
	}
	if !isDirWritable(dataDir) {
		return nil, &ConfigError{Code: "data_dir_unwritable", Message: "持久化数据目录不可写"}
	}
	loader.Bootstrap.DataDir = dataDir

	// DBPath
	var rawDBPath string
	loader.sources["dbPath"] = SourceDefault
	if fc.DBPath != nil {
		rawDBPath = strings.TrimSpace(*fc.DBPath)
		loader.sources["dbPath"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_DB_PATH"]; ok {
		rawDBPath = strings.TrimSpace(v)
		loader.sources["dbPath"] = SourceEnv
	}
	var dbDir string
	if rawDBPath == "" {
		dbDir = dataDir
		loader.Bootstrap.DBPath = filepath.Join(dataDir, "easymusic.db")
	} else {
		parent, dbPath, err := resolveDBPath(rawDBPath)
		if err != nil {
			return nil, err
		}
		if err := checkFS(parent); err != nil {
			return nil, err
		}
		if !isDirWritable(parent) {
			return nil, &ConfigError{Code: "data_dir_unwritable", Message: "数据库所在目录不可写"}
		}
		dbDir = parent
		loader.Bootstrap.DBPath = dbPath
	}

	// AllowedSourceRoots
	var rawSources []string
	loader.sources["allowedSourceRoots"] = SourceDefault
	if fc.AllowedSourceRoots != nil {
		rawSources = append([]string(nil), (*fc.AllowedSourceRoots)...)
		loader.sources["allowedSourceRoots"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_ALLOWED_SOURCE_ROOTS"]; ok {
		if strings.TrimSpace(v) == "" {
			rawSources = nil
		} else {
			parts := filepath.SplitList(v)
			rawSources = make([]string, 0, len(parts))
			for _, part := range parts {
				trimmed := strings.TrimSpace(part)
				if trimmed == "" {
					return nil, &ConfigError{Code: "invalid_config_value", Message: "只读来源目录列表中存在空路径"}
				}
				rawSources = append(rawSources, trimmed)
			}
		}
		loader.sources["allowedSourceRoots"] = SourceEnv
	}
	resolvedSources := make([]string, 0, len(rawSources))
	for _, s := range rawSources {
		if strings.TrimSpace(s) == "" {
			return nil, &ConfigError{Code: "invalid_config_value", Message: "只读来源目录列表中存在空路径"}
		}
		resolved, err := resolveExistingDir(s)
		if err != nil {
			return nil, &ConfigError{Code: "invalid_source_dir", Message: "只读来源目录不存在或不是目录"}
		}
		resolvedSources = append(resolvedSources, resolved)
	}
	loader.Bootstrap.AllowedSourceRoots = resolvedSources

	// BackupDir
	var rawBackupDir string
	loader.sources["backupDir"] = SourceDefault
	if fc.BackupDir != nil {
		rawBackupDir = strings.TrimSpace(*fc.BackupDir)
		loader.sources["backupDir"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_BACKUP_DIR"]; ok {
		rawBackupDir = strings.TrimSpace(v)
		loader.sources["backupDir"] = SourceEnv
	}
	if rawBackupDir != "" {
		backupDir, err := resolveExistingDir(rawBackupDir)
		if err != nil {
			return nil, &ConfigError{Code: "invalid_backup_dir", Message: "备份目录不存在或不是目录"}
		}
		if !isDirWritable(backupDir) {
			return nil, &ConfigError{Code: "invalid_backup_dir", Message: "备份目录不可写"}
		}
		loader.Bootstrap.BackupDir = backupDir
	}

	// CacheDir & TempDir
	customCache, err := resolveOptionalSubdir(fc.CacheDir, envMap, "EASYMUSIC_CACHE_DIR", filepath.Join(dataDir, "cache"), "cacheDir", loader.sources)
	if err != nil {
		return nil, err
	}
	loader.Bootstrap.CacheDir = customCache.path

	customTemp, err := resolveOptionalSubdir(fc.TempDir, envMap, "EASYMUSIC_TEMP_DIR", filepath.Join(dataDir, "temp"), "tempDir", loader.sources)
	if err != nil {
		return nil, err
	}
	loader.Bootstrap.TempDir = customTemp.path

	// 校验目录隔离（符号链接解析后不得重合或互相包含）
	if err := validateDirectoryIsolation(dataDir, dbDir, resolvedSources, loader.Bootstrap.BackupDir, customCache, customTemp); err != nil {
		return nil, err
	}

	// Audio tool paths
	loader.sources["ffmpegPath"] = SourceDefault
	if fc.FFmpegPath != nil {
		v := strings.TrimSpace(*fc.FFmpegPath)
		if v == "" {
			return nil, &ConfigError{Code: "invalid_audio_tool", Message: "FFmpeg 路径不能为空"}
		}
		loader.Bootstrap.FFmpegPath = v
		loader.sources["ffmpegPath"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_FFMPEG_PATH"]; ok {
		v = strings.TrimSpace(v)
		if v == "" {
			return nil, &ConfigError{Code: "invalid_audio_tool", Message: "FFmpeg 路径不能为空"}
		}
		loader.Bootstrap.FFmpegPath = v
		loader.sources["ffmpegPath"] = SourceEnv
	}
	if loader.sources["ffmpegPath"] != SourceDefault {
		if _, err := lookPath(loader.Bootstrap.FFmpegPath); err != nil {
			return nil, &ConfigError{Code: "invalid_audio_tool", Message: "显式指定的 FFmpeg 工具不可用"}
		}
	}

	loader.sources["ffprobePath"] = SourceDefault
	if fc.FFprobePath != nil {
		v := strings.TrimSpace(*fc.FFprobePath)
		if v == "" {
			return nil, &ConfigError{Code: "invalid_audio_tool", Message: "ffprobe 路径不能为空"}
		}
		loader.Bootstrap.FFprobePath = v
		loader.sources["ffprobePath"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_FFPROBE_PATH"]; ok {
		v = strings.TrimSpace(v)
		if v == "" {
			return nil, &ConfigError{Code: "invalid_audio_tool", Message: "ffprobe 路径不能为空"}
		}
		loader.Bootstrap.FFprobePath = v
		loader.sources["ffprobePath"] = SourceEnv
	}
	if loader.sources["ffprobePath"] != SourceDefault {
		if _, err := lookPath(loader.Bootstrap.FFprobePath); err != nil {
			return nil, &ConfigError{Code: "invalid_audio_tool", Message: "显式指定的 ffprobe 工具不可用"}
		}
	}

	// LogLevel
	loader.sources["logLevel"] = SourceDefault
	if fc.LogLevel != nil {
		loader.Bootstrap.LogLevel = strings.ToLower(strings.TrimSpace(*fc.LogLevel))
		loader.sources["logLevel"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_LOG_LEVEL"]; ok {
		loader.Bootstrap.LogLevel = strings.ToLower(strings.TrimSpace(v))
		loader.sources["logLevel"] = SourceEnv
	}
	if _, err := parseLogLevel(loader.Bootstrap.LogLevel); err != nil {
		return nil, err
	}

	// ShutdownTimeout
	shutdownSec := 10
	loader.sources["shutdownTimeoutSeconds"] = SourceDefault
	if fc.ShutdownTimeoutSeconds != nil {
		shutdownSec = *fc.ShutdownTimeoutSeconds
		loader.sources["shutdownTimeoutSeconds"] = SourceFile
	}
	if v, ok := envMap["EASYMUSIC_SHUTDOWN_TIMEOUT_SECONDS"]; ok {
		parsed, err := parseIntStrict(v, "invalid_config_value", "关闭超时须为 1–300 的整数秒")
		if err != nil {
			return nil, err
		}
		shutdownSec = parsed
		loader.sources["shutdownTimeoutSeconds"] = SourceEnv
	}
	if shutdownSec < 1 || shutdownSec > 300 {
		return nil, &ConfigError{Code: "invalid_config_value", Message: "关闭超时须为 1–300 的整数秒"}
	}
	loader.Bootstrap.ShutdownTimeout = time.Duration(shutdownSec) * time.Second

	// 预先校验来自 file 和 env 的第二阶段运行配置，确保非法配置在打开数据库前即失败。
	loader.fileRuntime = rawRuntime{
		transcodeEnabled:       fc.TranscodeEnabled,
		transcodeMaxJobs:       fc.TranscodeMaxJobs,
		transcodeCacheMaxBytes: fc.TranscodeCacheMaxBytes,
		defaultQuality:         fc.DefaultQuality,
		scanMaxConcurrency:     fc.ScanMaxConcurrency,
	}
	if err := validateRawRuntime(loader.fileRuntime); err != nil {
		return nil, err
	}
	loader.envRuntime, err = parseEnvRuntime(envMap)
	if err != nil {
		return nil, err
	}
	if err := validateRawRuntime(loader.envRuntime); err != nil {
		return nil, err
	}

	return loader, nil
}

// Resolve 执行第二阶段配置合并：按 env > file > db > default 确定可变业务设置与锁定状态。
func (l *BootstrapLoader) Resolve(dbSettings map[string]string) (*Config, error) {
	cfg := &Config{
		Bootstrap: l.Bootstrap,
		Runtime: RuntimeConfig{
			TranscodeEnabled:       false,
			TranscodeMaxJobs:       1,
			TranscodeCacheMaxBytes: 512 << 20,
			DefaultQuality:         "original",
			ScanMaxConcurrency:     2,
		},
		locked: make(map[string]bool),
	}

	// 解析 DB 中的可变配置（未知键或非法值拒绝，部署级键即使误写入 DB 也绝不生效）
	dbParsed := rawRuntime{}
	for key, val := range dbSettings {
		if !IsMutableSettingKey(key) {
			return nil, &ConfigError{Code: "unknown_config", Message: "数据库包含未知或受限的配置键"}
		}
		if err := ValidateSettingValue(key, val); err != nil {
			return nil, err
		}
		switch key {
		case SettingTranscodeEnabled:
			b, _ := parseBoolStrict(val)
			dbParsed.transcodeEnabled = &b
		case SettingTranscodeMaxJobs:
			n, _ := parseIntStrict(val, "invalid_config_value", "")
			dbParsed.transcodeMaxJobs = &n
		case SettingTranscodeCacheMaxBytes:
			n, _ := parseInt64Strict(val, "invalid_config_value", "")
			dbParsed.transcodeCacheMaxBytes = &n
		case SettingDefaultQuality:
			q := strings.TrimSpace(val)
			dbParsed.defaultQuality = &q
		case SettingScanMaxConcurrency:
			n, _ := parseIntStrict(val, "invalid_config_value", "")
			dbParsed.scanMaxConcurrency = &n
		}
	}

	// 合并优先级：env > file > db > default
	srcTranscodeEnabled := resolveBool(&cfg.Runtime.TranscodeEnabled, dbParsed.transcodeEnabled, l.fileRuntime.transcodeEnabled, l.envRuntime.transcodeEnabled)
	srcTranscodeMaxJobs := resolveInt(&cfg.Runtime.TranscodeMaxJobs, dbParsed.transcodeMaxJobs, l.fileRuntime.transcodeMaxJobs, l.envRuntime.transcodeMaxJobs)
	srcTranscodeCacheMaxBytes := resolveInt64(&cfg.Runtime.TranscodeCacheMaxBytes, dbParsed.transcodeCacheMaxBytes, l.fileRuntime.transcodeCacheMaxBytes, l.envRuntime.transcodeCacheMaxBytes)
	srcDefaultQuality := resolveString(&cfg.Runtime.DefaultQuality, dbParsed.defaultQuality, l.fileRuntime.defaultQuality, l.envRuntime.defaultQuality)
	srcScanMaxConcurrency := resolveInt(&cfg.Runtime.ScanMaxConcurrency, dbParsed.scanMaxConcurrency, l.fileRuntime.scanMaxConcurrency, l.envRuntime.scanMaxConcurrency)

	// 构建来源与锁定元数据
	addDeploymentField := func(key string, value any, sensitive bool) {
		src := l.sources[key]
		if src == "" {
			src = SourceDefault
		}
		cfg.locked[key] = true
		cfg.fields = append(cfg.fields, NewConfigField(key, value, src, true, sensitive))
	}
	addRuntimeField := func(key string, value any, src ConfigSource) {
		locked := src == SourceEnv || src == SourceFile
		cfg.locked[key] = locked
		cfg.fields = append(cfg.fields, NewConfigField(key, value, src, locked, false))
	}

	addDeploymentField("listenHost", cfg.Bootstrap.ListenHost, false)
	addDeploymentField("port", cfg.Bootstrap.Port, false)
	addDeploymentField("dataDir", cfg.Bootstrap.DataDir, true)
	addDeploymentField("dbPath", cfg.Bootstrap.DBPath, true)
	addDeploymentField("allowedSourceRoots", len(cfg.Bootstrap.AllowedSourceRoots), false)
	addDeploymentField("backupDir", cfg.Bootstrap.BackupDir != "", false)
	addDeploymentField("cacheDir", cfg.Bootstrap.CacheDir, true)
	addDeploymentField("tempDir", cfg.Bootstrap.TempDir, true)
	addDeploymentField("ffmpegPath", cfg.Bootstrap.FFmpegPath, true)
	addDeploymentField("ffprobePath", cfg.Bootstrap.FFprobePath, true)
	addDeploymentField("logLevel", cfg.Bootstrap.LogLevel, false)
	addDeploymentField("shutdownTimeoutSeconds", int(cfg.Bootstrap.ShutdownTimeout/time.Second), false)

	addRuntimeField(SettingTranscodeEnabled, cfg.Runtime.TranscodeEnabled, srcTranscodeEnabled)
	addRuntimeField(SettingTranscodeMaxJobs, cfg.Runtime.TranscodeMaxJobs, srcTranscodeMaxJobs)
	addRuntimeField(SettingTranscodeCacheMaxBytes, cfg.Runtime.TranscodeCacheMaxBytes, srcTranscodeCacheMaxBytes)
	addRuntimeField(SettingDefaultQuality, cfg.Runtime.DefaultQuality, srcDefaultQuality)
	addRuntimeField(SettingScanMaxConcurrency, cfg.Runtime.ScanMaxConcurrency, srcScanMaxConcurrency)

	return cfg, nil
}

func resolveBool(target *bool, dbVal, fileVal, envVal *bool) ConfigSource {
	src := SourceDefault
	if dbVal != nil {
		*target = *dbVal
		src = SourceDB
	}
	if fileVal != nil {
		*target = *fileVal
		src = SourceFile
	}
	if envVal != nil {
		*target = *envVal
		src = SourceEnv
	}
	return src
}

func resolveInt(target *int, dbVal, fileVal, envVal *int) ConfigSource {
	src := SourceDefault
	if dbVal != nil {
		*target = *dbVal
		src = SourceDB
	}
	if fileVal != nil {
		*target = *fileVal
		src = SourceFile
	}
	if envVal != nil {
		*target = *envVal
		src = SourceEnv
	}
	return src
}

func resolveInt64(target *int64, dbVal, fileVal, envVal *int64) ConfigSource {
	src := SourceDefault
	if dbVal != nil {
		*target = *dbVal
		src = SourceDB
	}
	if fileVal != nil {
		*target = *fileVal
		src = SourceFile
	}
	if envVal != nil {
		*target = *envVal
		src = SourceEnv
	}
	return src
}

func resolveString(target *string, dbVal, fileVal, envVal *string) ConfigSource {
	src := SourceDefault
	if dbVal != nil {
		*target = *dbVal
		src = SourceDB
	}
	if fileVal != nil {
		*target = *fileVal
		src = SourceFile
	}
	if envVal != nil {
		*target = *envVal
		src = SourceEnv
	}
	return src
}

func parseCLIFlags(args []string) (string, error) {
	fs := flag.NewFlagSet("easymusic", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	var cfgPath string
	fs.StringVar(&cfgPath, "config", "", "配置文件路径")

	// 预先检查缺少值的情况，避免 flag 把下一个选项误读为值。
	for i := 0; i < len(args); i++ {
		arg := args[i]
		if !strings.HasPrefix(arg, "-") {
			return "", &ConfigError{Code: "invalid_flag", Message: "存在不支持的位置参数"}
		}
		trimmed := strings.TrimPrefix(strings.TrimPrefix(arg, "-"), "-")
		name, val, hasEq := strings.Cut(trimmed, "=")
		if name != "config" {
			return "", &ConfigError{Code: "unknown_config", Message: "存在未知启动参数"}
		}
		if hasEq {
			if strings.TrimSpace(val) == "" {
				return "", &ConfigError{Code: "invalid_flag", Message: "-config 缺少路径值"}
			}
			continue
		}
		if i+1 >= len(args) || strings.TrimSpace(args[i+1]) == "" || strings.HasPrefix(args[i+1], "-") {
			return "", &ConfigError{Code: "invalid_flag", Message: "-config 缺少路径值"}
		}
		i++
	}

	if err := fs.Parse(args); err != nil {
		return "", &ConfigError{Code: "unknown_config", Message: "启动参数无效"}
	}
	if fs.NArg() != 0 {
		return "", &ConfigError{Code: "invalid_flag", Message: "存在不支持的位置参数"}
	}
	return strings.TrimSpace(cfgPath), nil
}

func parseEnvMap(environ []string) (map[string]string, error) {
	out := make(map[string]string)
	for _, entry := range environ {
		k, v, ok := strings.Cut(entry, "=")
		if !ok || !strings.HasPrefix(k, "EASYMUSIC_") {
			continue
		}
		if !knownEnvKeys[k] {
			return nil, &ConfigError{Code: "unknown_config", Message: "存在未知的 EASYMUSIC_* 环境变量"}
		}
		out[k] = v
	}
	return out, nil
}

func loadJSONConfig(path string) (fileConfig, error) {
	var fc fileConfig
	data, err := os.ReadFile(path)
	if err != nil {
		return fc, &ConfigError{Code: "config_file_unreadable", Message: "无法读取配置文件"}
	}
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&fc); err != nil {
		if strings.Contains(err.Error(), "unknown field") {
			return fc, &ConfigError{Code: "unknown_config", Message: "配置文件包含未知字段"}
		}
		return fc, &ConfigError{Code: "invalid_config_value", Message: "配置文件格式或字段类型无效"}
	}
	// 拒绝尾随多余 JSON 内容
	var trailing any
	if err := dec.Decode(&trailing); !errors.Is(err, io.EOF) {
		return fc, &ConfigError{Code: "invalid_config_value", Message: "配置文件包含多余内容"}
	}
	return fc, nil
}

func parseEnvRuntime(envMap map[string]string) (rawRuntime, error) {
	var r rawRuntime
	if v, ok := envMap["EASYMUSIC_TRANSCODE_ENABLED"]; ok {
		b, err := parseBoolStrict(v)
		if err != nil {
			return r, err
		}
		r.transcodeEnabled = &b
	}
	if v, ok := envMap["EASYMUSIC_TRANSCODE_MAX_JOBS"]; ok {
		n, err := parseIntStrict(v, "invalid_config_value", "转码并发上限须为 0–8 的整数")
		if err != nil {
			return r, err
		}
		r.transcodeMaxJobs = &n
	}
	if v, ok := envMap["EASYMUSIC_TRANSCODE_CACHE_MAX_BYTES"]; ok {
		n, err := parseInt64Strict(v, "invalid_config_value", "转码缓存上限须为非负整数")
		if err != nil {
			return r, err
		}
		r.transcodeCacheMaxBytes = &n
	}
	if v, ok := envMap["EASYMUSIC_DEFAULT_QUALITY"]; ok {
		q := strings.TrimSpace(v)
		r.defaultQuality = &q
	}
	if v, ok := envMap["EASYMUSIC_SCAN_MAX_CONCURRENCY"]; ok {
		n, err := parseIntStrict(v, "invalid_config_value", "扫描并发数须为 1–8 的整数")
		if err != nil {
			return r, err
		}
		r.scanMaxConcurrency = &n
	}
	return r, nil
}

func validateRawRuntime(r rawRuntime) error {
	if r.transcodeMaxJobs != nil && (*r.transcodeMaxJobs < 0 || *r.transcodeMaxJobs > 8) {
		return &ConfigError{Code: "invalid_config_value", Message: "转码并发上限须为 0–8 的整数"}
	}
	if r.transcodeCacheMaxBytes != nil && *r.transcodeCacheMaxBytes < 0 {
		return &ConfigError{Code: "invalid_config_value", Message: "转码缓存上限须为非负整数"}
	}
	if r.defaultQuality != nil {
		if err := validateQuality(*r.defaultQuality); err != nil {
			return err
		}
	}
	if r.scanMaxConcurrency != nil && (*r.scanMaxConcurrency < 1 || *r.scanMaxConcurrency > 8) {
		return &ConfigError{Code: "invalid_config_value", Message: "扫描并发数须为 1–8 的整数"}
	}
	return nil
}

func validateListenHost(host string) error {
	if host == "" {
		return &ConfigError{Code: "invalid_config_value", Message: "监听地址不能为空"}
	}
	if strings.ContainsAny(host, " \t\r\n/") {
		return &ConfigError{Code: "invalid_config_value", Message: "监听地址格式无效"}
	}
	if ip := net.ParseIP(host); ip != nil {
		return nil
	}
	if host == "localhost" {
		return nil
	}
	return &ConfigError{Code: "invalid_config_value", Message: "监听地址须为合法 IP 或 localhost"}
}

func validateQuality(q string) error {
	switch strings.TrimSpace(q) {
	case "original", "256", "128", "64":
		return nil
	default:
		return &ConfigError{Code: "invalid_config_value", Message: "默认音质仅支持 original、256、128、64"}
	}
}

func parseBoolStrict(raw string) (bool, error) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "true", "1":
		return true, nil
	case "false", "0":
		return false, nil
	default:
		return false, &ConfigError{Code: "invalid_config_value", Message: "布尔配置值无效"}
	}
}

func parseIntStrict(raw, code, msg string) (int, error) {
	v, err := strconv.Atoi(strings.TrimSpace(raw))
	if err != nil {
		return 0, &ConfigError{Code: code, Message: msg}
	}
	return v, nil
}

func parseInt64Strict(raw, code, msg string) (int64, error) {
	v, err := strconv.ParseInt(strings.TrimSpace(raw), 10, 64)
	if err != nil {
		return 0, &ConfigError{Code: code, Message: msg}
	}
	return v, nil
}

type optionalSubdir struct {
	path   string
	custom bool
}

func resolveOptionalSubdir(fileVal *string, envMap map[string]string, envKey, defaultPath, fieldKey string, sources map[string]ConfigSource) (optionalSubdir, error) {
	var raw string
	sources[fieldKey] = SourceDefault
	if fileVal != nil {
		raw = strings.TrimSpace(*fileVal)
		sources[fieldKey] = SourceFile
	}
	if v, ok := envMap[envKey]; ok {
		raw = strings.TrimSpace(v)
		sources[fieldKey] = SourceEnv
	}
	if raw == "" {
		return optionalSubdir{path: defaultPath, custom: false}, nil
	}
	resolved, err := resolveExistingDir(raw)
	if err != nil || !isDirWritable(resolved) {
		return optionalSubdir{}, &ConfigError{Code: "data_dir_unwritable", Message: "自定义缓存或临时目录不存在或不可写"}
	}
	return optionalSubdir{path: resolved, custom: true}, nil
}

func resolveDBPath(raw string) (parentDir string, fullPath string, err error) {
	cleaned := filepath.Clean(raw)
	base := filepath.Base(cleaned)
	if base == "" || base == "." || base == string(filepath.Separator) {
		return "", "", &ConfigError{Code: "invalid_config_value", Message: "数据库路径必须指向文件"}
	}
	parent, err := resolveExistingDir(filepath.Dir(cleaned))
	if err != nil {
		return "", "", &ConfigError{Code: "data_dir_unwritable", Message: "数据库所在目录不存在或不可访问"}
	}
	target := filepath.Join(parent, base)
	if info, err := os.Lstat(target); err == nil {
		if info.Mode()&os.ModeSymlink != 0 || info.IsDir() {
			return "", "", &ConfigError{Code: "invalid_config_value", Message: "数据库路径不能指向符号链接或目录"}
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return "", "", &ConfigError{Code: "data_dir_unwritable", Message: "无法检查数据库路径"}
	}
	return parent, target, nil
}

func resolveExistingDir(path string) (string, error) {
	resolved, err := filepath.EvalSymlinks(path)
	if err != nil {
		return "", err
	}
	info, err := os.Stat(resolved)
	if err != nil || !info.IsDir() {
		return "", errors.New("not a directory")
	}
	return filepath.Abs(resolved)
}

// isDirWritable 通过创建并移除隐藏探针验证目录实时可写性。
func isDirWritable(dir string) bool {
	f, err := os.CreateTemp(dir, ".easymusic-probe-*")
	if err != nil {
		return false
	}
	name := f.Name()
	closeErr := f.Close()
	removeErr := os.Remove(name)
	return closeErr == nil && removeErr == nil
}

func validateDirectoryIsolation(dataDir, dbDir string, sources []string, backupDir string, cache, temp optionalSubdir) error {
	// 1. 数据目录/数据库目录与所有只读来源必须严格隔离
	for i, src := range sources {
		if !dirsSeparate(dataDir, src) || !dirsSeparate(dbDir, src) {
			return &ConfigError{Code: "path_overlap", Message: "只读来源目录不能与数据或数据库目录重合或嵌套"}
		}
		for j := i + 1; j < len(sources); j++ {
			if !dirsSeparate(src, sources[j]) {
				return &ConfigError{Code: "path_overlap", Message: "多个只读来源目录之间不能重合或嵌套"}
			}
		}
	}

	// 2. 备份目录与数据目录、数据库目录、只读来源必须严格隔离
	if backupDir != "" {
		if !dirsSeparate(dataDir, backupDir) || !dirsSeparate(dbDir, backupDir) {
			return &ConfigError{Code: "path_overlap", Message: "备份目录不能与数据或数据库目录重合或嵌套"}
		}
		for _, src := range sources {
			if !dirsSeparate(backupDir, src) {
				return &ConfigError{Code: "path_overlap", Message: "备份目录不能与只读来源目录重合或嵌套"}
			}
		}
	}

	// 3. 自定义缓存/临时目录与只读来源、备份目录、数据根祖先及彼此间必须隔离
	checkAux := func(aux optionalSubdir) error {
		if !aux.custom {
			return nil
		}
		for _, src := range sources {
			if !dirsSeparate(aux.path, src) {
				return &ConfigError{Code: "path_overlap", Message: "缓存或临时目录不能与只读来源目录重合或嵌套"}
			}
		}
		if backupDir != "" && !dirsSeparate(aux.path, backupDir) {
			return &ConfigError{Code: "path_overlap", Message: "缓存或临时目录不能与备份目录重合或嵌套"}
		}
		// 允许自定义目录位于 dataDir 内部子目录，但禁止与 dataDir/dbDir 相同或成为其祖先。
		if !dirOutsideOrChildOf(dataDir, aux.path) || !dirOutsideOrChildOf(dbDir, aux.path) {
			return &ConfigError{Code: "path_overlap", Message: "缓存或临时目录不能与数据或数据库目录重合或包含它们"}
		}
		return nil
	}
	if err := checkAux(cache); err != nil {
		return err
	}
	if err := checkAux(temp); err != nil {
		return err
	}
	if cache.custom && temp.custom && !dirsSeparate(cache.path, temp.path) {
		return &ConfigError{Code: "path_overlap", Message: "缓存目录与临时目录不能重合或嵌套"}
	}
	return nil
}

// dirsSeparate 返回两个已解析目录是否互不包含且不为同一目录（按文件系统身份比较）。
func dirsSeparate(a, b string) bool {
	return dirOutside(a, b) && dirOutside(b, a)
}

// dirOutside 判断 target 是否完全位于 parent 之外（不相同且不是其后代）。
func dirOutside(target, parent string) bool {
	parentInfo, err := os.Stat(parent)
	if err != nil {
		return false
	}
	cur := target
	for {
		info, err := os.Stat(cur)
		if err != nil || os.SameFile(parentInfo, info) {
			return false
		}
		next := filepath.Dir(cur)
		if next == cur {
			return true
		}
		cur = next
	}
}

// dirOutsideOrChildOf 要求 candidate 不是 base 本身，也不是 base 的祖先目录。
func dirOutsideOrChildOf(base, candidate string) bool {
	return dirOutside(base, candidate)
}
