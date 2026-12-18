package auth_test

import (
	"context"
	"database/sql"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

type fakeClock struct {
	mu  sync.Mutex
	now time.Time
}

func newFakeClock(t time.Time) *fakeClock {
	return &fakeClock{now: t.UTC()}
}

func (c *fakeClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *fakeClock) Advance(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now = c.now.Add(d)
}

func openTestStore(t *testing.T, dir string) *platform.Store {
	t.Helper()
	store, err := platform.OpenStore(context.Background(), platform.StoreOptions{
		Path:       filepath.Join(dir, "easymusic.db"),
		Migrations: auth.Migrations(),
	})
	if err != nil {
		t.Fatalf("打开测试存储失败: %v", err)
	}
	t.Cleanup(func() {
		_ = store.Close(context.Background())
	})
	return store
}

func fastTestArgon2() auth.Argon2Params {
	return auth.Argon2Params{
		MemoryKiB: 8 * 1024,
		Time:      1,
		Threads:   1,
		SaltLen:   16,
		KeyLen:    32,
	}
}

func TestBootstrapAutoTokenConcurrentSingleWinnerAndRestartReplayRejected(t *testing.T) {
	dir := t.TempDir()
	clock := newFakeClock(time.Date(2026, 12, 18, 12, 0, 0, 0, time.UTC))
	store := openTestStore(t, dir)

	svc, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:        store,
		DataDir:      dir,
		Now:          clock.Now,
		Argon2Params: fastTestArgon2(),
	})
	if err != nil {
		t.Fatalf("初始化 auth.Service 失败: %v", err)
	}

	// 1. 首次启动未初始化，应自动生成 0600 的 bootstrap.token
	initialized, err := svc.BootstrapStatus(context.Background())
	if err != nil {
		t.Fatalf("查询初始化状态失败: %v", err)
	}
	if initialized {
		t.Fatalf("空库不应已初始化")
	}

	tokenPath := filepath.Join(dir, "bootstrap.token")
	info, err := os.Stat(tokenPath)
	if err != nil {
		t.Fatalf("应自动生成 bootstrap.token: %v", err)
	}
	if perm := info.Mode().Perm(); perm != 0o600 {
		t.Fatalf("bootstrap.token 权限应为 0600，实际 %04o", perm)
	}
	rawTokenBytes, err := os.ReadFile(tokenPath)
	if err != nil {
		t.Fatalf("读取 bootstrap.token 失败: %v", err)
	}
	setupToken := strings.TrimSpace(string(rawTokenBytes))
	if len(setupToken) < 32 {
		t.Fatalf("自动生成令牌熵不足: len=%d", len(setupToken))
	}

	// 2. 错误令牌被拒绝，且状态保持未初始化
	_, err = svc.BootstrapAdmin(context.Background(), auth.BootstrapInput{
		SetupToken: "wrong-token-that-is-long-enough-1234",
		Username:   "owner",
		Password:   "StrongPass!2026",
		Transport:  auth.TransportBearer,
		RequestID:  "req-bad-token",
	})
	var authErr *auth.Error
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeInvalidBootstrapToken {
		t.Fatalf("错误令牌应返回 %s，实际 %v", auth.CodeInvalidBootstrapToken, err)
	}

	// 3. 并发合法初始化请求仅一个成功，其余全部返回 already_initialized
	const workers = 8
	var (
		wg        sync.WaitGroup
		succeeded atomic.Int32
		conflicts atomic.Int32
		winner    *auth.IssuedSession
		winnerMu  sync.Mutex
	)
	start := make(chan struct{})
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			<-start
			issued, callErr := svc.BootstrapAdmin(context.Background(), auth.BootstrapInput{
				SetupToken: setupToken,
				Username:   "Owner",
				Password:   "StrongPass!2026",
				Transport:  auth.TransportBearer,
				DeviceName: "InitCLI",
				RequestID:  "req-concurrent",
			})
			if callErr == nil {
				succeeded.Add(1)
				winnerMu.Lock()
				winner = issued
				winnerMu.Unlock()
				return
			}
			var ae *auth.Error
			if errors.As(callErr, &ae) && ae.Code == auth.CodeAlreadyInitialized {
				conflicts.Add(1)
				return
			}
			t.Errorf("worker %d 收到非预期错误: %v", idx, callErr)
		}(i)
	}
	close(start)
	wg.Wait()

	if succeeded.Load() != 1 || conflicts.Load() != workers-1 {
		t.Fatalf("并发初始化应仅 1 个成功、%d 个冲突，实际成功=%d 冲突=%d", workers-1, succeeded.Load(), conflicts.Load())
	}
	if winner == nil || winner.User.Role != auth.RoleAdmin || winner.User.Username != "owner" {
		t.Fatalf("首个管理员信息异常: %+v", winner)
	}

	// 4. 成功后自动生成的 bootstrap.token 必须被删除
	if _, err := os.Stat(tokenPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("初始化成功后应删除 bootstrap.token，实际 err=%v", err)
	}

	// 5. 模拟重启：关闭并重新打开存储与 Service，即使再次提供环境变量令牌也必须永久拒绝
	if err := store.Close(context.Background()); err != nil {
		t.Fatalf("关闭存储失败: %v", err)
	}
	store2 := openTestStore(t, dir)
	svc2, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:          store2,
		DataDir:        dir,
		BootstrapToken: setupToken,
		Now:            clock.Now,
		Argon2Params:   fastTestArgon2(),
	})
	if err != nil {
		t.Fatalf("重启后初始化 Service 失败: %v", err)
	}
	initAfter, err := svc2.BootstrapStatus(context.Background())
	if err != nil || !initAfter {
		t.Fatalf("重启后应保持已初始化状态: init=%v err=%v", initAfter, err)
	}
	if _, err := os.Stat(tokenPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("已初始化重启后不得重新生成 bootstrap.token")
	}
	_, err = svc2.BootstrapAdmin(context.Background(), auth.BootstrapInput{
		SetupToken: setupToken,
		Username:   "attacker",
		Password:   "StrongPass!2026",
		Transport:  auth.TransportBearer,
		RequestID:  "req-replay-after-restart",
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeAlreadyInitialized {
		t.Fatalf("重启后重放初始化应返回 %s，实际 %v", auth.CodeAlreadyInitialized, err)
	}

	// 6. 核验数据库内无明文密码与明文会话令牌
	rawDB, err := os.ReadFile(filepath.Join(dir, "easymusic.db"))
	if err != nil {
		t.Fatalf("读取数据库文件失败: %v", err)
	}
	for _, secret := range []string{"StrongPass!2026", setupToken, winner.AccessToken, winner.RefreshToken} {
		if secret != "" && strings.Contains(string(rawDB), secret) {
			t.Fatalf("数据库文件泄露明文秘密")
		}
	}
	// 确认密码采用 Argon2id PHC 格式存储
	var storedHash string
	err = store2.ReadTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		return tx.QueryRowContext(ctx, "SELECT password_hash FROM users WHERE username = 'owner'").Scan(&storedHash)
	})
	if err != nil {
		t.Fatalf("查询密码哈希失败: %v", err)
	}
	if !strings.HasPrefix(storedHash, "$argon2id$v=19$") {
		t.Fatalf("密码未按 Argon2id PHC 格式存储: %q", storedHash)
	}
}

func TestBootstrapTokenFilePermissionsAndValidation(t *testing.T) {
	dir := t.TempDir()
	store := openTestStore(t, dir)

	// 过短的环境变量令牌应安全拒绝
	if _, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:          store,
		DataDir:        dir,
		BootstrapToken: "too-short-token",
		Argon2Params:   fastTestArgon2(),
	}); err == nil {
		t.Fatalf("过短的环境变量令牌应被拒绝")
	}

	// 权限过宽的令牌文件（0644 与 0700）均应被拒绝
	looseFile := filepath.Join(dir, "loose.token")
	if err := os.WriteFile(looseFile, []byte("very-secure-bootstrap-token-0123456789\n"), 0o644); err != nil {
		t.Fatalf("写入测试令牌文件失败: %v", err)
	}
	if _, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:              store,
		DataDir:            dir,
		BootstrapTokenFile: looseFile,
		Argon2Params:       fastTestArgon2(),
	}); err == nil {
		t.Fatalf("0644 宽松权限的令牌文件应被拒绝")
	}
	if err := os.Chmod(looseFile, 0o700); err != nil {
		t.Fatalf("修改权限失败: %v", err)
	}
	if _, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:              store,
		DataDir:            dir,
		BootstrapTokenFile: looseFile,
		Argon2Params:       fastTestArgon2(),
	}); err == nil {
		t.Fatalf("0700 含执行位的令牌文件应被拒绝")
	}

	// 收紧至 0600 后应可加载并完成初始化，且不删除部署者自有文件；但应清理同目录残留的自动 bootstrap.token
	autoResidual := filepath.Join(dir, "bootstrap.token")
	if err := os.WriteFile(autoResidual, []byte("stale-auto-generated-bootstrap-token-012345\n"), 0o600); err != nil {
		t.Fatalf("写入模拟残留文件失败: %v", err)
	}
	if err := os.Chmod(looseFile, 0o600); err != nil {
		t.Fatalf("修改权限失败: %v", err)
	}
	svc, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:              store,
		DataDir:            dir,
		BootstrapTokenFile: looseFile,
		Argon2Params:       fastTestArgon2(),
	})
	if err != nil {
		t.Fatalf("0600 令牌文件应可加载: %v", err)
	}
	if svc.BootstrapTokenSource() != auth.BootstrapSourceFile {
		t.Fatalf("期望来源 %s，实际 %s", auth.BootstrapSourceFile, svc.BootstrapTokenSource())
	}
	_, err = svc.BootstrapAdmin(context.Background(), auth.BootstrapInput{
		SetupToken: "very-secure-bootstrap-token-0123456789",
		Username:   "admin_one",
		Password:   "DeployerSecret!99",
		Transport:  auth.TransportCookie,
		RequestID:  "req-file-token",
	})
	if err != nil {
		t.Fatalf("使用部署者文件令牌初始化失败: %v", err)
	}
	if _, err := os.Stat(looseFile); err != nil {
		t.Fatalf("不应删除部署者显式提供的令牌文件: %v", err)
	}
	if _, err := os.Stat(autoResidual); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("经文件/环境变量通道初始化后也应清理残留的自动 bootstrap.token，实际 err=%v", err)
	}
}

func TestValidationMatchesContractAndSessionLimitEvictsOldestWithSubsecondOrdering(t *testing.T) {
	dir := t.TempDir()
	// 故意从整秒开始，随后以 500ms 递增，验证固定宽度时间戳避免 SQLite 字典序反转。
	clock := newFakeClock(time.Date(2026, 12, 18, 12, 0, 0, 0, time.UTC))
	store := openTestStore(t, dir)
	const envToken = "deployer-validation-and-limit-token-2026"
	svc, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:             store,
		DataDir:           dir,
		BootstrapToken:    envToken,
		Now:               clock.Now,
		Argon2Params:      fastTestArgon2(),
		MaxActiveSessions: 20,
	})
	if err != nil {
		t.Fatalf("初始化 Service 失败: %v", err)
	}

	var authErr *auth.Error
	// 1. 短于 16 字符的 setupToken、4 个汉字（12 字节但仅 4 字符）密码、显式空 displayName/deviceName 均返回 400
	_, err = svc.BootstrapAdmin(context.Background(), auth.BootstrapInput{
		SetupToken:     "short-token",
		Username:       "owner",
		Password:       "密码测试",
		DisplayName:    "",
		DisplayNameSet: true,
		DeviceName:     "   ",
		DeviceNameSet:  true,
		Transport:      auth.TransportBearer,
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeValidationError || len(authErr.Fields) != 4 {
		t.Fatalf("契约字段校验应返回 4 项错误，实际 err=%v fields=%+v", err, authErr)
	}

	// 2. 合法初始化后连续创建 21 个会话（跨整秒与 500ms 混合），第 1 个与第 2 个最旧会话被批量淘汰，最新 20 个存活
	first, err := svc.BootstrapAdmin(context.Background(), auth.BootstrapInput{
		SetupToken: envToken,
		Username:   "owner",
		Password:   "ValidPassword!2026",
		Transport:  auth.TransportBearer,
		RequestID:  "req-0",
	})
	if err != nil {
		t.Fatalf("初始化失败: %v", err)
	}
	sessions := []*auth.IssuedSession{first}
	for i := 1; i <= 20; i++ {
		clock.Advance(500 * time.Millisecond)
		s, err := svc.Login(context.Background(), auth.LoginInput{
			Username:  "owner",
			Password:  "ValidPassword!2026",
			Transport: auth.TransportBearer,
			RequestID: "req-login",
		})
		if err != nil {
			t.Fatalf("第 %d 次登录失败: %v", i, err)
		}
		sessions = append(sessions, s)
	}
	// 总计 21 个会话，上限 20 -> 最旧的 sessions[0] 应被淘汰，sessions[1..20] 全部有效
	if _, err := svc.AuthenticateAccess(context.Background(), sessions[0].AccessToken, auth.TransportBearer); err == nil {
		t.Fatalf("超出 20 个活跃上限后最旧会话应被淘汰")
	}
	for i := 1; i < len(sessions); i++ {
		if _, err := svc.AuthenticateAccess(context.Background(), sessions[i].AccessToken, auth.TransportBearer); err != nil {
			t.Fatalf("第 %d 个保留会话不应被误淘汰: %v", i, err)
		}
	}

	// 3. 短于 16 字符的 Bearer refreshToken 返回 400 validation_error
	_, err = svc.Refresh(context.Background(), auth.RefreshInput{
		RefreshToken: "too-short-ref",
		Transport:    auth.TransportBearer,
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeValidationError {
		t.Fatalf("过短 refreshToken 应返回 400 validation_error，实际 %v", err)
	}
}

func TestLoginAuthenticateRefreshRotationReplayRevocationAndLogout(t *testing.T) {
	dir := t.TempDir()
	clock := newFakeClock(time.Date(2026, 12, 18, 12, 0, 0, 0, time.UTC))
	store := openTestStore(t, dir)

	const envToken = "deployer-injected-setup-token-2026-abcde"
	svc, err := auth.NewService(context.Background(), auth.ServiceOptions{
		Store:          store,
		DataDir:        dir,
		BootstrapToken: envToken,
		Now:            clock.Now,
		Argon2Params:   fastTestArgon2(),
		AccessTTL:      30 * time.Minute,
		RefreshTTL:     30 * 24 * time.Hour,
		AbsoluteTTL:    90 * 24 * time.Hour,
	})
	if err != nil {
		t.Fatalf("初始化 Service 失败: %v", err)
	}

	_, err = svc.BootstrapAdmin(context.Background(), auth.BootstrapInput{
		SetupToken: envToken,
		Username:   "admin",
		Password:   "AdminPassword!2026",
		Transport:  auth.TransportCookie,
		RequestID:  "req-init",
	})
	if err != nil {
		t.Fatalf("初始化管理员失败: %v", err)
	}

	// 1. 不存在用户与错误密码返回完全一致的错误码
	var authErr *auth.Error
	_, err = svc.Login(context.Background(), auth.LoginInput{
		Username:  "ghost_user",
		Password:  "AdminPassword!2026",
		Transport: auth.TransportBearer,
		RequestID: "req-ghost",
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeInvalidCredentials {
		t.Fatalf("未知用户应返回 %s，实际 %v", auth.CodeInvalidCredentials, err)
	}
	_, err = svc.Login(context.Background(), auth.LoginInput{
		Username:  "admin",
		Password:  "WrongPassword!2026",
		Transport: auth.TransportBearer,
		RequestID: "req-wrong-pw",
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeInvalidCredentials {
		t.Fatalf("密码错误应返回 %s，实际 %v", auth.CodeInvalidCredentials, err)
	}

	// 2. 正常登录（Bearer 通道）并验证访问鉴权
	sess1, err := svc.Login(context.Background(), auth.LoginInput{
		Username:   "ADMIN",
		Password:   "AdminPassword!2026",
		Transport:  auth.TransportBearer,
		DeviceName: "AndroidPhone",
		RequestID:  "req-login-1",
	})
	if err != nil {
		t.Fatalf("管理员登录失败: %v", err)
	}
	if sess1.AccessToken == "" || sess1.RefreshToken == "" || sess1.CSRFToken != "" {
		t.Fatalf("Bearer 会话凭据形态异常")
	}
	authed, err := svc.AuthenticateAccess(context.Background(), sess1.AccessToken, auth.TransportBearer)
	if err != nil {
		t.Fatalf("有效访问令牌鉴权失败: %v", err)
	}
	if authed.User.Username != "admin" || authed.Session.ID != sess1.Session.ID {
		t.Fatalf("鉴权结果异常: %+v", authed)
	}
	// 通道错配（Bearer 令牌冒充 Cookie 通道）必须拒绝
	if _, err := svc.AuthenticateAccess(context.Background(), sess1.AccessToken, auth.TransportCookie); err == nil {
		t.Fatalf("跨通道混用令牌必须被拒绝")
	}

	// 3. 推进超过 30 分钟：Access 过期，通过 Refresh 轮换续期成功
	clock.Advance(31 * time.Minute)
	_, err = svc.AuthenticateAccess(context.Background(), sess1.AccessToken, auth.TransportBearer)
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeSessionExpired {
		t.Fatalf("过期访问令牌应返回 %s，实际 %v", auth.CodeSessionExpired, err)
	}

	rotated, err := svc.Refresh(context.Background(), auth.RefreshInput{
		RefreshToken: sess1.RefreshToken,
		Transport:    auth.TransportBearer,
		RequestID:    "req-refresh-1",
	})
	if err != nil {
		t.Fatalf("续期失败: %v", err)
	}
	if rotated.Session.ID != sess1.Session.ID {
		t.Fatalf("轮换应保持同一会话 ID")
	}
	if rotated.AccessToken == sess1.AccessToken || rotated.RefreshToken == sess1.RefreshToken {
		t.Fatalf("续期必须轮换新的 access 与 refresh 令牌")
	}
	if _, err := svc.AuthenticateAccess(context.Background(), rotated.AccessToken, auth.TransportBearer); err != nil {
		t.Fatalf("轮换后的新访问令牌应有效: %v", err)
	}

	// 4. 重放已轮换的旧 Refresh Token：立即吊销整条设备会话链
	_, err = svc.Refresh(context.Background(), auth.RefreshInput{
		RefreshToken: sess1.RefreshToken,
		Transport:    auth.TransportBearer,
		RequestID:    "req-refresh-replay",
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeSessionRevoked {
		t.Fatalf("重放旧续期令牌应返回 %s，实际 %v", auth.CodeSessionRevoked, err)
	}
	if _, err := svc.AuthenticateAccess(context.Background(), rotated.AccessToken, auth.TransportBearer); err == nil {
		t.Fatalf("重放检测到后，该设备当前有效 access token 也应立即失效")
	}
	if _, err := svc.Refresh(context.Background(), auth.RefreshInput{
		RefreshToken: rotated.RefreshToken,
		Transport:    auth.TransportBearer,
		RequestID:    "req-refresh-after-revoke",
	}); err == nil {
		t.Fatalf("被吊销会话的新 refresh token 也必须失效")
	}

	// 5. Cookie 会话验证 CSRF 校验、主动退出与重启后仍拒绝访问和续期
	cookieSess, err := svc.Login(context.Background(), auth.LoginInput{
		Username:  "admin",
		Password:  "AdminPassword!2026",
		Transport: auth.TransportCookie,
		RequestID: "req-login-cookie",
	})
	if err != nil {
		t.Fatalf("Cookie 登录失败: %v", err)
	}
	if cookieSess.CSRFToken == "" {
		t.Fatalf("Cookie 会话必须生成 CSRF Token")
	}
	cookieAuthed, err := svc.AuthenticateAccess(context.Background(), cookieSess.AccessToken, auth.TransportCookie)
	if err != nil {
		t.Fatalf("Cookie 访问鉴权失败: %v", err)
	}
	if err := svc.VerifyCSRF(cookieAuthed, "wrong-csrf-token"); err == nil {
		t.Fatalf("错误 CSRF 令牌应被拒绝")
	}
	if err := svc.VerifyCSRF(cookieAuthed, cookieSess.CSRFToken); err != nil {
		t.Fatalf("正确 CSRF 令牌校验失败: %v", err)
	}
	if err := svc.Logout(context.Background(), cookieAuthed.Session.ID, cookieAuthed.User.ID, "req-logout"); err != nil {
		t.Fatalf("退出登录失败: %v", err)
	}
	if _, err := svc.AuthenticateAccess(context.Background(), cookieSess.AccessToken, auth.TransportCookie); err == nil {
		t.Fatalf("退出后访问令牌应失效")
	}
	if _, err := svc.Refresh(context.Background(), auth.RefreshInput{
		RefreshToken: cookieSess.RefreshToken,
		Transport:    auth.TransportCookie,
		RequestID:    "req-refresh-after-logout",
	}); err == nil {
		t.Fatalf("退出后续期应失效")
	}

	// 6. 绝对上限 90 天过期后不可再续期
	longSess, err := svc.Login(context.Background(), auth.LoginInput{
		Username:  "admin",
		Password:  "AdminPassword!2026",
		Transport: auth.TransportBearer,
		RequestID: "req-login-long",
	})
	if err != nil {
		t.Fatalf("登录失败: %v", err)
	}
	curRefresh := longSess.RefreshToken
	for step := 0; step < 3; step++ {
		clock.Advance(25 * 24 * time.Hour)
		next, err := svc.Refresh(context.Background(), auth.RefreshInput{
			RefreshToken: curRefresh,
			Transport:    auth.TransportBearer,
			RequestID:    "req-roll",
		})
		if err != nil {
			t.Fatalf("第 %d 次窗口内续期不应失败: %v", step+1, err)
		}
		curRefresh = next.RefreshToken
	}
	// 累计推进至 95 天，超过 90 天绝对上限
	clock.Advance(20 * 24 * time.Hour)
	_, err = svc.Refresh(context.Background(), auth.RefreshInput{
		RefreshToken: curRefresh,
		Transport:    auth.TransportBearer,
		RequestID:    "req-past-absolute",
	})
	if !errors.As(err, &authErr) || authErr.Code != auth.CodeSessionExpired {
		t.Fatalf("超过 90 天绝对上限应返回 %s，实际 %v", auth.CodeSessionExpired, err)
	}

	// 7. 管理汇总查询
	summary, err := svc.AdminStatus(context.Background())
	if err != nil {
		t.Fatalf("查询管理汇总失败: %v", err)
	}
	if !summary.Initialized || summary.ActiveUsers != 1 || summary.ActiveAdmins != 1 {
		t.Fatalf("管理汇总不符预期: %+v", summary)
	}
}

func TestMigrationV1ToV2SnapshotAndDownRollback(t *testing.T) {
	dir := t.TempDir()
	dbPath := filepath.Join(dir, "easymusic.db")

	// 1. 先按 P1-01 v1 基线建库并写入一条持久化配置
	v1Store, err := platform.OpenStore(context.Background(), platform.StoreOptions{
		Path:       dbPath,
		Migrations: platform.DefaultMigrations(),
	})
	if err != nil {
		t.Fatalf("打开 v1 库失败: %v", err)
	}
	if v1Store.SchemaVersion() != 1 {
		t.Fatalf("期望 v1 版本 1，实际 %d", v1Store.SchemaVersion())
	}
	if err := v1Store.UpsertSetting(context.Background(), platform.SettingScanMaxConcurrency, "4", nil); err != nil {
		t.Fatalf("写入 v1 设置失败: %v", err)
	}
	if err := v1Store.Close(context.Background()); err != nil {
		t.Fatalf("关闭 v1 库失败: %v", err)
	}

	// 2. 用 v2（含 auth）打开，应自动生成 0600 升级前快照并平滑升至 v2 且保留原配置
	v2Store, err := platform.OpenStore(context.Background(), platform.StoreOptions{
		Path:       dbPath,
		Migrations: auth.Migrations(),
	})
	if err != nil {
		t.Fatalf("升级至 v2 失败: %v", err)
	}
	if v2Store.SchemaVersion() != 2 {
		t.Fatalf("期望升级后版本 2，实际 %d", v2Store.SchemaVersion())
	}
	snapPath := v2Store.LastPreUpgradeSnapshot()
	if snapPath == "" {
		t.Fatalf("v1 -> v2 升级前必须生成原子快照")
	}
	snapInfo, err := os.Stat(snapPath)
	if err != nil || snapInfo.Mode().Perm() != 0o600 {
		t.Fatalf("升级前快照权限应为 0600: err=%v info=%v", err, snapInfo)
	}
	settings, err := v2Store.Settings(context.Background())
	if err != nil || settings[platform.SettingScanMaxConcurrency] != "4" {
		t.Fatalf("升级后既有配置丢失: %+v err=%v", settings, err)
	}

	// 3. 验证 002_auth.down.sql 可干净回退至 v1，且能被 v1Store 重新打开读取原配置
	migs := auth.Migrations()
	downSQL := migs[len(migs)-1].DownSQL
	if err := v2Store.WriteTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		_, execErr := tx.ExecContext(ctx, downSQL)
		return execErr
	}); err != nil {
		t.Fatalf("执行 002_auth.down.sql 失败: %v", err)
	}
	if err := v2Store.Close(context.Background()); err != nil {
		t.Fatalf("关闭 v2 库失败: %v", err)
	}

	reopenedV1, err := platform.OpenStore(context.Background(), platform.StoreOptions{
		Path:       dbPath,
		Migrations: platform.DefaultMigrations(),
	})
	if err != nil {
		t.Fatalf("回退后以 v1 打开失败: %v", err)
	}
	defer reopenedV1.Close(context.Background())
	if reopenedV1.SchemaVersion() != 1 {
		t.Fatalf("回退后版本应为 1，实际 %d", reopenedV1.SchemaVersion())
	}
	afterSettings, err := reopenedV1.Settings(context.Background())
	if err != nil || afterSettings[platform.SettingScanMaxConcurrency] != "4" {
		t.Fatalf("回退后原平台配置受损: %+v err=%v", afterSettings, err)
	}
}

