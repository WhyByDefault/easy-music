package auth

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"strconv"
	"strings"

	"golang.org/x/crypto/argon2"
)

// Argon2Params 控制 Argon2id 密码派生参数。
// 生产默认值针对 1C/1G–2C/2G 家庭主机平衡抗离线破解与内存占用。
type Argon2Params struct {
	MemoryKiB uint32
	Time      uint32
	Threads   uint8
	SaltLen   uint32
	KeyLen    uint32
}

// DefaultArgon2Params 返回经审定的生产默认 Argon2id 参数（64 MiB、3 次迭代、单线程）。
func DefaultArgon2Params() Argon2Params {
	return Argon2Params{
		MemoryKiB: 64 * 1024,
		Time:      3,
		Threads:   1,
		SaltLen:   16,
		KeyLen:    32,
	}
}

func (p Argon2Params) withDefaults() Argon2Params {
	def := DefaultArgon2Params()
	if p.MemoryKiB == 0 {
		p.MemoryKiB = def.MemoryKiB
	}
	if p.Time == 0 {
		p.Time = def.Time
	}
	if p.Threads == 0 {
		p.Threads = def.Threads
	}
	if p.SaltLen == 0 {
		p.SaltLen = def.SaltLen
	}
	if p.KeyLen == 0 {
		p.KeyLen = def.KeyLen
	}
	return p
}

// passwordHasher 封装 Argon2id 派生与并发槽位限制，防止并发登录压垮小主机内存。
type passwordHasher struct {
	params Argon2Params
	sem    chan struct{}
	dummy  string
}

func newPasswordHasher(params Argon2Params, maxConcurrent int) (*passwordHasher, error) {
	p := params.withDefaults()
	if maxConcurrent <= 0 {
		maxConcurrent = 2
	}
	h := &passwordHasher{
		params: p,
		sem:    make(chan struct{}, maxConcurrent),
	}
	dummy, err := h.Hash(context.Background(), "easymusic-dummy-password-for-constant-timing")
	if err != nil {
		return nil, err
	}
	h.dummy = dummy
	return h, nil
}

func (h *passwordHasher) acquire(ctx context.Context) error {
	select {
	case h.sem <- struct{}{}:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func (h *passwordHasher) release() {
	<-h.sem
}

// Hash 生成标准 PHC 字符串格式的 Argon2id 密码摘要。
func (h *passwordHasher) Hash(ctx context.Context, password string) (string, error) {
	if err := h.acquire(ctx); err != nil {
		return "", err
	}
	defer h.release()

	salt := make([]byte, h.params.SaltLen)
	if _, err := rand.Read(salt); err != nil {
		return "", err
	}
	key := argon2.IDKey([]byte(password), salt, h.params.Time, h.params.MemoryKiB, h.params.Threads, h.params.KeyLen)
	b64Salt := base64.RawStdEncoding.EncodeToString(salt)
	b64Key := base64.RawStdEncoding.EncodeToString(key)
	return fmt.Sprintf(
		"$argon2id$v=%d$m=%d,t=%d,p=%d$%s$%s",
		argon2.Version,
		h.params.MemoryKiB,
		h.params.Time,
		h.params.Threads,
		b64Salt,
		b64Key,
	), nil
}

// Verify 以常量时间比对明文密码与 PHC 格式的 Argon2id 摘要。
func (h *passwordHasher) Verify(ctx context.Context, password, encoded string) (bool, error) {
	mem, iterations, threads, salt, wantKey, err := parseArgon2PHC(encoded)
	if err != nil {
		return false, err
	}
	if err := h.acquire(ctx); err != nil {
		return false, err
	}
	defer h.release()

	gotKey := argon2.IDKey([]byte(password), salt, iterations, mem, threads, uint32(len(wantKey)))
	return subtle.ConstantTimeCompare(gotKey, wantKey) == 1, nil
}

// VerifyDummy 对不存在的账号执行等成本伪校验，抑制用户名枚举的时序侧信道。
func (h *passwordHasher) VerifyDummy(ctx context.Context, password string) {
	_, _ = h.Verify(ctx, password, h.dummy)
}

func parseArgon2PHC(encoded string) (mem uint32, iterations uint32, threads uint8, salt, key []byte, err error) {
	parts := strings.Split(encoded, "$")
	if len(parts) != 6 || parts[0] != "" || parts[1] != "argon2id" {
		return 0, 0, 0, nil, nil, errors.New("不支持的密码哈希格式")
	}
	var ver int
	if _, err := fmt.Sscanf(parts[2], "v=%d", &ver); err != nil || ver != argon2.Version {
		return 0, 0, 0, nil, nil, errors.New("不支持的 Argon2 版本")
	}

	var (
		parsedM, parsedT, parsedP uint64
		seenM, seenT, seenP       bool
	)
	for _, kv := range strings.Split(parts[3], ",") {
		k, v, ok := strings.Cut(kv, "=")
		if !ok {
			return 0, 0, 0, nil, nil, errors.New("无效的 Argon2 参数")
		}
		n, parseErr := strconv.ParseUint(v, 10, 32)
		if parseErr != nil || n == 0 {
			return 0, 0, 0, nil, nil, errors.New("无效的 Argon2 数值参数")
		}
		switch k {
		case "m":
			parsedM, seenM = n, true
		case "t":
			parsedT, seenT = n, true
		case "p":
			if n > 255 {
				return 0, 0, 0, nil, nil, errors.New("无效的 Argon2 并发参数")
			}
			parsedP, seenP = n, true
		default:
			return 0, 0, 0, nil, nil, errors.New("未知的 Argon2 参数")
		}
	}
	if !seenM || !seenT || !seenP {
		return 0, 0, 0, nil, nil, errors.New("缺少必需的 Argon2 参数")
	}
	salt, err = base64.RawStdEncoding.DecodeString(parts[4])
	if err != nil || len(salt) == 0 {
		return 0, 0, 0, nil, nil, errors.New("无效的 Argon2 盐值")
	}
	key, err = base64.RawStdEncoding.DecodeString(parts[5])
	if err != nil || len(key) == 0 {
		return 0, 0, 0, nil, nil, errors.New("无效的 Argon2 密钥摘要")
	}
	return uint32(parsedM), uint32(parsedT), uint8(parsedP), salt, key, nil
}
