package auth

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

const (
	minBootstrapTokenLength = 24
	bootstrapTokenFileName  = "bootstrap.token"
)

// BootstrapTokenSource 标识一次性初始化令牌的来源，仅用于脱敏诊断，不含任何凭据明文。
type BootstrapTokenSource string

const (
	BootstrapSourceNone     BootstrapTokenSource = "none"
	BootstrapSourceEnv      BootstrapTokenSource = "env"
	BootstrapSourceFile     BootstrapTokenSource = "file"
	BootstrapSourceAutoFile BootstrapTokenSource = "auto_file"
)

type bootstrapTokenState struct {
	mu           sync.RWMutex
	active       bool
	tokenHash    [32]byte
	source       BootstrapTokenSource
	autoFilePath string
}

func newBootstrapTokenState(initialized bool, dataDir, envToken, envTokenFile string) (*bootstrapTokenState, error) {
	state := &bootstrapTokenState{source: BootstrapSourceNone}
	autoPath := ""
	if dataDir != "" {
		autoPath = filepath.Join(dataDir, bootstrapTokenFileName)
	}

	// 已完成初始化：永久关闭令牌通道，并清理残留的自动生成令牌文件。
	if initialized {
		if autoPath != "" {
			_ = os.Remove(autoPath)
		}
		return state, nil
	}

	// 1. 优先读取环境变量直接注入的一次性令牌
	if strings.TrimSpace(envToken) != "" {
		tok := strings.TrimSpace(envToken)
		if len(tok) < minBootstrapTokenLength {
			return nil, &platform.ConfigError{
				Code:    "invalid_bootstrap_token",
				Message: "初始化令牌长度不足，至少需要 24 个字符",
			}
		}
		state.active = true
		state.tokenHash = sha256.Sum256([]byte(tok))
		state.source = BootstrapSourceEnv
		state.autoFilePath = autoPath
		return state, nil
	}

	// 2. 其次读取部署者指定的令牌文件
	if strings.TrimSpace(envTokenFile) != "" {
		tok, err := readStrictTokenFile(strings.TrimSpace(envTokenFile))
		if err != nil {
			return nil, err
		}
		state.active = true
		state.tokenHash = sha256.Sum256([]byte(tok))
		state.source = BootstrapSourceFile
		// 若部署者文件并非自动生成的 <dataDir>/bootstrap.token，仍记住自动文件路径以便成功后清理残留自动文件。
		absEnvFile, err1 := filepath.Abs(strings.TrimSpace(envTokenFile))
		absAuto, err2 := filepath.Abs(autoPath)
		if autoPath != "" && (err1 != nil || err2 != nil || absEnvFile != absAuto) {
			state.autoFilePath = autoPath
		}
		return state, nil
	}

	// 3. 兜底：在 dataDir 复用或原子生成 0600 一次性 bootstrap.token（绝不打印到日志）
	if autoPath == "" {
		return nil, &platform.ConfigError{
			Code:    "missing_data_dir",
			Message: "缺少持久化数据目录，无法管理初始化令牌",
		}
	}
	tok, err := loadOrCreateAutoBootstrapToken(autoPath)
	if err != nil {
		return nil, err
	}
	state.active = true
	state.tokenHash = sha256.Sum256([]byte(tok))
	state.source = BootstrapSourceAutoFile
	state.autoFilePath = autoPath
	return state, nil
}

func readStrictTokenFile(path string) (string, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法读取初始化令牌文件",
		}
	}
	if !info.Mode().IsRegular() {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_invalid",
			Message: "初始化令牌文件必须为普通文件",
		}
	}
	if info.Size() > 4096 {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_invalid",
			Message: "初始化令牌文件体积异常，已拒绝读取",
		}
	}
	// Unix 平台拒绝任何宽于 0600 的权限位（含所有者执行位与组/其他用户权限）。
	if runtime.GOOS != "windows" && info.Mode().Perm()&^0o600 != 0 {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_insecure_permissions",
			Message: "初始化令牌文件权限过于宽松，须限制为不宽于 0600",
		}
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法读取初始化令牌文件",
		}
	}
	tok := strings.TrimSpace(string(data))
	if len(tok) < minBootstrapTokenLength {
		return "", &platform.ConfigError{
			Code:    "invalid_bootstrap_token",
			Message: "初始化令牌文件内容长度不足，至少需要 24 个字符",
		}
	}
	return tok, nil
}

func loadOrCreateAutoBootstrapToken(path string) (string, error) {
	if _, err := os.Lstat(path); err == nil {
		return readStrictTokenFile(path)
	} else if !errors.Is(err, os.ErrNotExist) {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法检查自动初始化令牌文件状态",
		}
	}

	token, err := generateOpaqueToken(32)
	if err != nil {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法生成高熵初始化令牌",
		}
	}

	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".bootstrap-token-*")
	if err != nil {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法创建临时初始化令牌文件",
		}
	}
	tmpPath := tmp.Name()
	cleanupTmp := true
	defer func() {
		if cleanupTmp {
			_ = os.Remove(tmpPath)
		}
	}()

	if err := tmp.Chmod(0o600); err != nil {
		_ = tmp.Close()
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法设置初始化令牌文件权限",
		}
	}
	if _, err := tmp.WriteString(token + "\n"); err != nil {
		_ = tmp.Close()
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法写入初始化令牌文件",
		}
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法落盘初始化令牌文件",
		}
	}
	if err := tmp.Close(); err != nil {
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法关闭初始化令牌文件",
		}
	}
	if err := os.Link(tmpPath, path); err != nil {
		if errors.Is(err, os.ErrExist) {
			return readStrictTokenFile(path)
		}
		return "", &platform.ConfigError{
			Code:    "bootstrap_token_unreadable",
			Message: "无法原子发布初始化令牌文件",
		}
	}
	_ = os.Remove(tmpPath)
	cleanupTmp = false
	return token, nil
}

func (b *bootstrapTokenState) Verify(candidate string) bool {
	b.mu.RLock()
	defer b.mu.RUnlock()
	if !b.active {
		return false
	}
	candHash := sha256.Sum256([]byte(strings.TrimSpace(candidate)))
	return subtle.ConstantTimeCompare(candHash[:], b.tokenHash[:]) == 1
}

func (b *bootstrapTokenState) Consume() {
	b.mu.Lock()
	b.active = false
	for i := range b.tokenHash {
		b.tokenHash[i] = 0
	}
	autoPath := b.autoFilePath
	b.autoFilePath = ""
	b.mu.Unlock()

	if autoPath != "" {
		_ = os.Remove(autoPath)
	}
}

func (b *bootstrapTokenState) Source() BootstrapTokenSource {
	b.mu.RLock()
	defer b.mu.RUnlock()
	return b.source
}

func generateOpaqueToken(numBytes int) (string, error) {
	buf := make([]byte, numBytes)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return base64.RawURLEncoding.EncodeToString(buf), nil
}

func hashTokenHex(raw string) string {
	sum := sha256.Sum256([]byte(raw))
	return hex.EncodeToString(sum[:])
}
