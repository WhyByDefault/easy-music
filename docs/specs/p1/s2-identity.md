# P1-S2 · 身份与隐私

[阶段规格与验收](../p1.md) · [直接前置与任务卡](../../tasks/p1/README.md) · [需求](../../product/requirements.md)

## 首次使用与授权

[ADR 0005](../../adr/0005-privacy.md) 只定义两种角色。初始化资格与管理员创建同事务提交，竞争只允许一个成功，重启、停用和用户数变化均不得重新开放。首次设置需要验证部署者身份。建议用部署者注入的一次性凭据，成功后失效。具体交付方式、会话期限和密码方案在 P1-03 实施前深审，未经确认不得开放初始化写入。

| 主体 | 允许范围 | 必验拒绝 |
| --- | --- | --- |
| 未登录 | 就绪、服务说明、登录与必要静态资源，未初始化时可进入受控设置 | 无凭据访问成员数据返回 401，注册和邀请接口不存在 |
| 普通用户 | 自己的密码、设备、会话和事件，已上架曲库与音频 | 管理操作返回 403，不能操作其他成员的设备或代报事件 |
| 管理员 | 具有成员权限，可管理用户设备、曲库、任务、音频设置和脱敏诊断 | 管理接口不返回他人私密歌单、收藏、历史、实时播放、偏好和搜索记录 |

所有新业务入口默认拒绝。授权由服务端根据有效会话及资源归属判定，能力开关不能授予权限。成员标识从会话取得。按 ID、批量、计数、导出与缓存读取执行同一边界。无自由注册、邀请码或独立外部导入权限。

## 会话和成员生命周期

P1-03 交付登录、续期和当前会话退出，P1-04 负责账号状态变化、本人改密、设备列表和跨设备撤销。P1-14 在完整服务上复验已撤销会话无法读取缓存音频。

- 登录失败统一提示并限速。只存加盐的密码派生值。凭据不进入 URL、公开配置、诊断和前端构建产物。明确浏览器与原生端如何传递、续期和撤销凭据，验证跨站写入被拒及退出后不可复用。
- 成员可查本人设备、退出当前设备、撤销另一设备和修改密码。失效或已撤销的凭据无法续期。会话列表禁止返回原始凭据。
- 管理员创建、禁用、启用、重置密码和撤销会话。禁用、重置后旧会话及续期凭据均失效，重新启用须重新登录。并发操作须保留可用管理员。本人改密后的会话策略与 P1-03 一并审定。
- 审计只呈现必要的运维动作、结果和追踪号。管理用户列表限用户名、昵称、状态、角色、最近登录和必要设备信息。以两个成员和一个管理员交叉回读，覆盖越权、撤销后重放及服务重启。

### P1-03 已审定安全策略（#16）

- **初始化凭据交付**：支持 `EASYMUSIC_BOOTSTRAP_TOKEN` 与权限不宽于 `0600`（拒绝 `0700` 与组/其他权限位）的 `EASYMUSIC_BOOTSTRAP_TOKEN_FILE` 注入；均未提供且尚未初始化时，空库首次启动在 `<dataDir>/bootstrap.token` 原子写入 `0600` 高熵一次性令牌，绝不打印到日志或响应。首次初始化成功后删除残留的自动生成令牌文件并永久锁定 `system_state`。
- **密码存储与新增依赖评估**：引入 Go 官方扩展库 `golang.org/x/crypto`（`v0.62.0`，BSD-3-Clause 许可，纯 Go 无 CGO，维护成本低；替代方案为 Go 标准库 `crypto/pbkdf2`，放弃原因是 PBKDF2 非内存困难、抗离线 GPU 破解能力弱于 Argon2id）。默认 Argon2id 参数为 `m=64 MiB`、`t=3`、`p=1`、`salt=16 B`、`key=32 B`，带并发槽位限流与恒定成本防枚举伪校验，标准 PHC 字符串格式落库。
- **会话传输与期限**：采用服务端有状态 256-bit 随机不透明令牌，库内仅存 SHA-256 哈希。同源 Web 后台使用 `em_session`（`HttpOnly; SameSite=Lax; Path=/v1`）、`em_refresh`（`HttpOnly; SameSite=Strict; Path=/v1/auth`）及供前端读取写入 `X-CSRF-Token` 头的非 `HttpOnly` 辅助 Cookie `em_csrf`（`SameSite=Lax; Path=/`，不含独立鉴权能力），并受 `EASYMUSIC_COOKIE_SECURE`（`auto`/`always`/`never`）控制；原生与 API 客户端使用 `Authorization: Bearer` 与请求体续期。Access 30 分钟、Refresh 30 天滑动窗口、90 天绝对上限、单用户活跃上限 20 个（超限单条 SQL 批量淘汰最旧会话）；续期实行一次性轮换，检测到旧续期令牌重放即吊销整条设备会话链。
- **改密与治理失效（供 P1-04 对齐）**：管理员禁用或重置密码吊销目标用户全部设备会话并递增 `auth_version`；成员本人主动改密撤销除当前设备外的全部其他设备会话，并立即轮换当前设备令牌。
- **跨站保护与限流**：Cookie 写请求强制校 `Sec-Fetch-Site`、必带且协议+主机严格同源的 `Origin`/`Referer`、`Content-Type: application/json` 与会话绑定 `X-CSRF-Token`；统一输出 `Cache-Control: no-store`、`X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer`。初始化（5 次/15 分/IP）、登录（20 次/15 分/IP、5 次连续失败/IP+账号自末次失败起严格冷却 15 分、15 次/账号跨 IP）与续期（60 次/15 分/IP）使用有界内存限流并返回 `429` 与必需响应头 `Retry-After`，默认仅采信 `RemoteAddr`。

## P1-04 成员治理接口

| 操作 | 接口 |
| --- | --- |
| 管理员建号与分页查看 | `POST /v1/admin/members`、`GET /v1/admin/members` |
| 管理员启停与重置密码 | `PATCH /v1/admin/members/{memberId}/status`、`POST /v1/admin/members/{memberId}/password` |
| 管理员查看及撤销指定成员设备 | `GET /v1/admin/members/{memberId}/sessions`、`DELETE /v1/admin/members/{memberId}/sessions/{sessionId}` |
| 本人查看及撤销设备 | `GET /v1/auth/sessions`、`DELETE /v1/auth/sessions/{sessionId}` |
| 本人改密 | `POST /v1/auth/password` |
| 管理员分页查看治理审计 | `GET /v1/admin/audit` |

- 建号须提交 `username`、`password` 和 `role`，`displayName` 缺省时使用规范化后的用户名。重复名返回 `409 username_conflict`。停用最后一位启用的管理员返回 `409 last_active_admin`。启停提交目标 `status`，重置提交新 `password`。
- 列表默认每页 20 条，最多 100 条。将上页的 `nextCursor` 原样作为下页的 `cursor`，保留原资源路径。设备列表只包含仍可续期的会话，越权设备标识和不存在的设备标识均返回 `404`。治理审计只返回动作、结果、业务码、时间和追踪号。
- 本人提交 `currentPassword` 和 `newPassword`。改密复用带并发槽位的 Argon2id，每位成员在 15 分钟内最多提交 5 次改密请求。成功时当前设备获得新会话 ID 与新凭据，沿用原绝对到期时间。客户端须替换本地会话数据。原设备会话链的旧续期凭据均已失效。
- Cookie 写操作沿用同源与 CSRF 校验，撤销设备的 `DELETE` 请求也须发送 `Content-Type: application/json`。撤销当前 Cookie 会话、管理员停用本人或重置本人密码时，响应会清除对应 Cookie。

## 验收入口

- [P1-03 · 仅允许部署者初始化一次并登录](../../../.scratch/p1/issues/03-bootstrap-admin.md)
- [P1-04 · 管理成员、密码和设备会话](../../../.scratch/p1/issues/04-members.md)
