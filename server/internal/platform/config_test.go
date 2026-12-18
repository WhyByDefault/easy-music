package platform

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestConfigPrecedenceAndLocking(t *testing.T) {
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	musicDir := filepath.Join(root, "music")
	backupDir := filepath.Join(root, "backup")
	for _, dir := range []string{dataDir, musicDir, backupDir} {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
	}

	cfgPath := filepath.Join(root, "config.json")
	cfgJSON := map[string]any{
		"listenHost":             "127.0.0.1",
		"port":                   9090,
		"dataDir":                dataDir,
		"allowedSourceRoots":     []string{musicDir},
		"backupDir":              backupDir,
		"transcodeEnabled":       true,
		"transcodeMaxJobs":       2,
		"transcodeCacheMaxBytes": 1024,
		"defaultQuality":         "256",
	}
	raw, err := json.Marshal(cfgJSON)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(cfgPath, raw, 0o600); err != nil {
		t.Fatal(err)
	}

	loader, err := LoadBootstrap(LoadOptions{
		Args: []string{"-config", cfgPath},
		Environ: []string{
			"EASYMUSIC_PORT=18080",
			"EASYMUSIC_TRANSCODE_MAX_JOBS=3",
		},
	})
	if err != nil {
		t.Fatalf("LoadBootstrap failed: %v", err)
	}

	// DB 试图覆盖部署锁定项（file/env）与非锁定项（scan.max_concurrency）
	cfg, err := loader.Resolve(map[string]string{
		"transcode.enabled":         "false", // 被 file 锁定，不应生效
		"transcode.max_jobs":        "1",     // 被 env 锁定，不应生效
		"streaming.default_quality": "64",    // 被 file 锁定，不应生效
		"scan.max_concurrency":      "4",     // 未锁定，DB 生效
	})
	if err != nil {
		t.Fatalf("Resolve failed: %v", err)
	}

	// 优先级：env > file > db > default
	if cfg.Bootstrap.Port != 18080 {
		t.Fatalf("port = %d, want 18080 (env overrides file)", cfg.Bootstrap.Port)
	}
	if cfg.Runtime.TranscodeMaxJobs != 3 {
		t.Fatalf("transcodeMaxJobs = %d, want 3 (env overrides file and db)", cfg.Runtime.TranscodeMaxJobs)
	}
	if !cfg.Runtime.TranscodeEnabled {
		t.Fatalf("transcodeEnabled = false, want true (file overrides db)")
	}
	if cfg.Runtime.DefaultQuality != "256" {
		t.Fatalf("defaultQuality = %q, want 256 (file overrides db)", cfg.Runtime.DefaultQuality)
	}
	if cfg.Runtime.ScanMaxConcurrency != 4 {
		t.Fatalf("scanMaxConcurrency = %d, want 4 (db overrides default)", cfg.Runtime.ScanMaxConcurrency)
	}

	// 核对来源与锁定状态
	fields := make(map[string]ConfigField)
	for _, f := range cfg.Fields() {
		fields[f.Key] = f
	}
	checkField := func(key string, source ConfigSource, locked bool) {
		t.Helper()
		f, ok := fields[key]
		if !ok {
			t.Fatalf("missing field %q", key)
		}
		if f.Source != source || f.Locked != locked {
			t.Fatalf("field %q = (source=%s, locked=%v), want (source=%s, locked=%v)", key, f.Source, f.Locked, source, locked)
		}
	}
	checkField("port", SourceEnv, true)
	checkField("dataDir", SourceFile, true)
	checkField("transcode.max_jobs", SourceEnv, true)
	checkField("transcode.enabled", SourceFile, true)
	checkField("scan.max_concurrency", SourceDB, false)
	checkField("logLevel", SourceDefault, true)

	if !cfg.IsLocked("transcode.max_jobs") || !cfg.IsLocked("transcode.enabled") || !cfg.IsLocked("port") {
		t.Fatal("expected env/file/deployment keys to be locked")
	}
	if cfg.IsLocked("scan.max_concurrency") {
		t.Fatal("expected db-sourced mutable key not to be locked")
	}
}

func TestConfigRejectsUnknownInvalidOverlappingAndNetworkFS(t *testing.T) {
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	childDir := filepath.Join(dataDir, "child")
	if err := os.MkdirAll(childDir, 0o755); err != nil {
		t.Fatal(err)
	}
	alias := filepath.Join(root, "alias-to-child")
	if err := os.Symlink(childDir, alias); err != nil {
		t.Fatal(err)
	}
	secret := "super-secret-credential-999"

	assertSanitizedErr := func(t *testing.T, err error, wantCode string) {
		t.Helper()
		if err == nil {
			t.Fatalf("expected error with code %q, got nil", wantCode)
		}
		var ce *ConfigError
		if !errors.As(err, &ce) {
			t.Fatalf("expected *ConfigError, got %T: %v", err, err)
		}
		if ce.Code != wantCode {
			t.Fatalf("code = %q, want %q (err=%v)", ce.Code, wantCode, err)
		}
		if strings.Contains(err.Error(), root) || strings.Contains(err.Error(), secret) {
			t.Fatalf("error leaked raw path or secret: %q", err.Error())
		}
	}

	t.Run("unknown env var", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_UNKNOWN_KEY=" + secret,
			},
		})
		assertSanitizedErr(t, err, "unknown_config")
	})

	t.Run("unknown json key", func(t *testing.T) {
		cfgPath := filepath.Join(root, "unknown.json")
		if err := os.WriteFile(cfgPath, []byte(`{"dataDir":"`+dataDir+`","secretField":"`+secret+`"}`), 0o600); err != nil {
			t.Fatal(err)
		}
		_, err := LoadBootstrap(LoadOptions{Args: []string{"-config", cfgPath}})
		assertSanitizedErr(t, err, "unknown_config")
	})

	t.Run("invalid port without echoing secret", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_PORT=" + secret,
			},
		})
		assertSanitizedErr(t, err, "invalid_port")
	})

	t.Run("out of range port", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_PORT=70000",
			},
		})
		assertSanitizedErr(t, err, "invalid_port")
	})

	t.Run("source overlaps data via symlink", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_ALLOWED_SOURCE_ROOTS=" + alias,
			},
		})
		assertSanitizedErr(t, err, "path_overlap")
	})

	t.Run("backup overlaps data", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_BACKUP_DIR=" + childDir,
			},
		})
		assertSanitizedErr(t, err, "path_overlap")
	})

	t.Run("network filesystem rejected for db/data", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{"EASYMUSIC_DATA_DIR=" + dataDir},
			CheckFS: func(dir string) error {
				return &ConfigError{Code: "network_fs_unsupported", Message: "数据库与数据目录禁止位于网络文件系统"}
			},
		})
		assertSanitizedErr(t, err, "network_fs_unsupported")
	})

	t.Run("unwritable data dir", func(t *testing.T) {
		if os.Geteuid() == 0 {
			t.Skip("root 可绕过目录只读权限")
		}
		roDir := filepath.Join(root, "readonly")
		if err := os.MkdirAll(roDir, 0o500); err != nil {
			t.Fatal(err)
		}
		defer os.Chmod(roDir, 0o700)
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{"EASYMUSIC_DATA_DIR=" + roDir},
		})
		assertSanitizedErr(t, err, "data_dir_unwritable")
	})

	t.Run("missing explicit audio tool", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_FFMPEG_PATH=" + filepath.Join(root, secret),
			},
		})
		assertSanitizedErr(t, err, "invalid_audio_tool")
	})

	t.Run("single custom tempDir overlapping default cacheDir", func(t *testing.T) {
		defaultCache := filepath.Join(dataDir, "cache")
		if err := os.MkdirAll(defaultCache, 0o755); err != nil {
			t.Fatal(err)
		}
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_TEMP_DIR=" + defaultCache,
			},
		})
		assertSanitizedErr(t, err, "path_overlap")
	})

	t.Run("dbPath inside default cacheDir rejected", func(t *testing.T) {
		defaultCache := filepath.Join(dataDir, "cache")
		if err := os.MkdirAll(defaultCache, 0o755); err != nil {
			t.Fatal(err)
		}
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_DB_PATH=" + filepath.Join(defaultCache, "easymusic.db"),
			},
		})
		assertSanitizedErr(t, err, "path_overlap")
	})

	t.Run("empty logLevel rejected", func(t *testing.T) {
		_, err := LoadBootstrap(LoadOptions{
			Environ: []string{
				"EASYMUSIC_DATA_DIR=" + dataDir,
				"EASYMUSIC_LOG_LEVEL=",
			},
		})
		assertSanitizedErr(t, err, "invalid_config_value")
	})

	t.Run("empty optional path keeps default source and default audio name allows missing binary", func(t *testing.T) {
		cfgPath := filepath.Join(root, "defaults.json")
		body := `{"dataDir":"` + dataDir + `","cacheDir":"","tempDir":"","ffmpegPath":"ffmpeg","ffprobePath":"ffprobe"}`
		if err := os.WriteFile(cfgPath, []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
		loader, err := LoadBootstrap(LoadOptions{
			Args: []string{"-config", cfgPath},
			LookPath: func(string) (string, error) {
				return "", errors.New("tool not installed")
			},
		})
		if err != nil {
			t.Fatalf("LoadBootstrap failed: %v", err)
		}
		cfg, err := loader.Resolve(nil)
		if err != nil {
			t.Fatalf("Resolve failed: %v", err)
		}
		for _, f := range cfg.Fields() {
			if (f.Key == "cacheDir" || f.Key == "tempDir") && f.Source != SourceDefault {
				t.Fatalf("field %s source = %s, want default", f.Key, f.Source)
			}
		}
	})
}

func TestConfigFieldRedactsSensitiveValues(t *testing.T) {
	field := NewConfigField("example.secret", "raw-secret-token", SourceEnv, true, true)
	if field.Value != RedactedValue {
		t.Fatalf("sensitive field value = %v, want %q", field.Value, RedactedValue)
	}
	raw, err := json.Marshal(field)
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(raw), "raw-secret-token") {
		t.Fatalf("marshaled field leaked sensitive value: %s", raw)
	}
}

func TestAuthBootstrapAndCookieConfigRedactionAndValidation(t *testing.T) {
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	if err := os.MkdirAll(dataDir, 0o755); err != nil {
		t.Fatal(err)
	}

	const secretToken = "super-secret-bootstrap-token-99999999"
	const secretPath = "/tmp/private-bootstrap-token-file-999"

	loader, err := LoadBootstrap(LoadOptions{
		Environ: []string{
			"EASYMUSIC_DATA_DIR=" + dataDir,
			"EASYMUSIC_BOOTSTRAP_TOKEN=" + secretToken,
			"EASYMUSIC_BOOTSTRAP_TOKEN_FILE=" + secretPath,
			"EASYMUSIC_COOKIE_SECURE=always",
		},
	})
	if err != nil {
		t.Fatalf("LoadBootstrap 失败: %v", err)
	}
	cfg, err := loader.Resolve(nil)
	if err != nil {
		t.Fatalf("Resolve 失败: %v", err)
	}
	if cfg.Bootstrap.CookieSecure != "always" {
		t.Fatalf("CookieSecure = %q, want always", cfg.Bootstrap.CookieSecure)
	}
	encoded, err := json.Marshal(cfg.Fields())
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(encoded), secretToken) || strings.Contains(string(encoded), secretPath) {
		t.Fatalf("Fields 脱敏视图泄露敏感配置: %s", encoded)
	}

	// JSON 配置文件不得包含明文 bootstrapToken
	badJSON := filepath.Join(root, "bad-bootstrap.json")
	if err := os.WriteFile(badJSON, []byte(`{"dataDir":"`+dataDir+`","bootstrapToken":"`+secretToken+`"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	_, err = LoadBootstrap(LoadOptions{Args: []string{"-config", badJSON}})
	if err == nil || strings.Contains(err.Error(), secretToken) {
		t.Fatalf("JSON 中的明文 bootstrapToken 应被拒绝且不回显，实际 %v", err)
	}

	// 非法 cookieSecure 值应被拒绝
	_, err = LoadBootstrap(LoadOptions{
		Environ: []string{
			"EASYMUSIC_DATA_DIR=" + dataDir,
			"EASYMUSIC_COOKIE_SECURE=invalid-mode",
		},
	})
	if err == nil {
		t.Fatalf("非法 EASYMUSIC_COOKIE_SECURE 应被拒绝")
	}
}

func TestLoggerStructuredAllowlistJSON(t *testing.T) {
	var buf bytes.Buffer
	logger, err := NewLogger(&buf, "info")
	if err != nil {
		t.Fatalf("NewLogger failed: %v", err)
	}

	logger.HTTPRequest("REQ123", "GET /v1/health", 503, "not_ready", 1250*time.Microsecond)
	logger.StartupFailed("invalid_port", "监听端口超出范围（0–65535）")

	lines := strings.Split(strings.TrimSpace(buf.String()), "\n")
	if len(lines) != 2 {
		t.Fatalf("got %d log lines, want 2: %s", len(lines), buf.String())
	}

	var first map[string]any
	if err := json.Unmarshal([]byte(lines[0]), &first); err != nil {
		t.Fatalf("invalid json log: %v", err)
	}
	for _, key := range []string{"time", "level", "msg", "requestId", "route", "status", "code", "latencyMs"} {
		if _, ok := first[key]; !ok {
			t.Fatalf("missing key %q in log %v", key, first)
		}
	}
	if first["requestId"] != "REQ123" || first["route"] != "GET /v1/health" || first["code"] != "not_ready" {
		t.Fatalf("unexpected log fields: %v", first)
	}
}
