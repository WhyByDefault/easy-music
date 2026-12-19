# 本地工程入口

使用 Git、Python 3.9+、sqlc v1.31.1 和 Go 1.26.12（模块最低 1.26.0）。在仓库根目录执行，允许本机回环连接。

若已有项目本地工具 `tmp/tools/go/bin/go` 和 `tmp/tools/sqlc`，用下面的入口运行完整检查。它仅为本次执行设置工具路径和项目缓存，无需修改全局 PATH。

```sh
./scripts/local.sh ./scripts/check.sh
```

本地入口在基础检查通过后，按本地 origin/main 的共同祖先到工作区的变化选择 Android 专项（含已暂存、未暂存、未跟踪文件）。没有 origin/main 时对比 HEAD。改动共享 Wrapper 或分派脚本时两个专项都会运行。任一专项失败则返回非零。无须连接设备，不调用远端 CI。若已同步主干或需要复验，直接指定专项。

```sh
./scripts/local.sh --android
./scripts/local.sh --prototype
```

两条命令分别对正式工程和 M0-H 原型运行 Debug 构建与 Lint。原型额外编译并运行 [QueueCheck](../../prototypes/m0-h/checks/QueueCheck.kt)，覆盖 04:00 边界、非法编号及损坏快照。沿用 JDK 21、Android SDK 35、Gradle 8.11.1 Wrapper 及已有缓存，Gradle 任务使用 --offline。首次使用须先备齐 Wrapper 发行包与依赖。与契约模拟器命令 `--contract --android 序列号` 分开使用。

若所需版本已在 PATH 中，可直接运行下列基础检查（不自动分派 Android 专项）。

```sh
./scripts/check.sh
```

脚本检查文档链接、P0 任务依赖与生成文件，运行 Go 静态检查、测试和构建，并对正式服务执行回环测试。CI 使用同一入口，并提供 FFmpeg 与 ffprobe。竞态检查另需 C 编译器。历史实验回归见 [P0 隔离复验](p1-first-play.md#p0-隔离复验)。[P1 任务依赖](../tasks/p1/README.md)按[任务跟踪规则](../agents/issue-tracker.md)在 GitHub 核对。新增文件也参与检查，交付前另查 `git status --short --untracked-files=all`。性能实验只使用隔离合成数据。

## 本地媒体验收

[首播验收和 P0 测试覆盖对照](p1-first-play.md)记录正式构建切换后的复现步骤。

宿主机没有 FFmpeg 时，用现有本地实验镜像运行正式服务的扫描、上传、成员检索和原音回归。入口根据镜像架构交叉构建 Linux 服务，在断网容器里使用合成媒体、临时 SQLite 和容器内回环端口。[本地媒体验收脚本](../../scripts/p1/check-media.sh)

```sh
# 跑完整媒体验收
./scripts/local.sh --media

# 按 unittest 模块、测试类或方法补验
./scripts/local.sh --media test_uploads test_original
```

需要已缓存 Go 模块和一个含 Python 3.11+、FFmpeg、ffprobe 的本地 Linux arm64 或 amd64 镜像。默认复用 `easy-p0-lab:local`，可用 `LAB_IMAGE` 指定同类镜像。执行时打印用例明细、实际执行数和跳过数。镜像或工具缺失、零用例、跳过或测试失败均返回非零。保留完整标准输出、标准错误和退出码作为验收证据。

## V24 · P1 结项裁决

[裁决报告与 Android 交接](p1-decision.md)汇总 V01–V23 的证据、最终基线复跑与补验责任。当前裁决为暂停补验。

## V23 · 正式账号组合负载

[运行方式及实测记录](p1-load.md)涵盖正式构建的三轮分项、并发叠加与中断恢复。

## P1-01 · 正式服务启动与存储恢复

正式服务端入口位于 `server/cmd/easymusic`，由 `server/internal/platform` 承载两阶段配置解析（`EASYMUSIC_*` > JSON 配置文件 > 数据库持久化设置 > 默认值）、纯 Go SQLite 连接池与有界可取消单写者队列（[ADR 0008](../adr/0008-sqlite-driver.md)，独立应用标识 `1162691650`）、版本化迁移与升级前原子快照，以及结构化 JSON 脱敏诊断日志。完整配置表、目录隔离规则与双语示例见[部署说明](../../deploy/README.zh-CN.md)与 [Deployment Guide](../../deploy/README.md)。

```sh
# 纯 Go 构建（不含 CGO 与 P0 实验入口）
(cd server && CGO_ENABLED=0 go build -trimpath -o bin/easymusic ./cmd/easymusic)

# 首次从空目录启动并检查就绪与能力响应
DATA_DIR="$(mktemp -d)"
EASYMUSIC_DATA_DIR="$DATA_DIR" EASYMUSIC_PORT=8080 server/bin/easymusic
# 另开终端核对：curl -i http://127.0.0.1:8080/v1/health && curl -i http://127.0.0.1:8080/v1/info

# Ctrl+C / SIGTERM 优雅退出后，复用同一 DATA_DIR 重启
EASYMUSIC_DATA_DIR="$DATA_DIR" EASYMUSIC_PORT=8080 server/bin/easymusic

# 专项单测、竞态与端到端回归（均已接入 ./scripts/check.sh 与 scripts/checks/race.sh）
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=1 go test -v -race ./internal/platform'
./scripts/local.sh sh -c 'EASYMUSIC_BINARY=server/bin/easymusic GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p1 -v'
```

### P1-01 实测记录（V01、V02）

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V01 · 空目录启动、200→503→200、配置优先级与脱敏 | `codex/p1-specs`（`#14`），macOS arm64、Go 1.26.12、sqlc v1.31.1、Python 3.15.2，`GOMAXPROCS=2 GOMEMLIMIT=512MiB` | 纯 Go 构建 `server/bin/easymusic`；从空目录就绪，验证 `/v1/health` 与 `/v1/info` 的 200→503→200、追踪号、禁止缓存、HEAD 无正文、无 P0 实验路由、冲突配置优先级与安全失败、示例配置启动、优雅退出与同端口重启、stderr 全量脱敏 | `test_bootstrap.py` 5 项全部通过（含 `deploy/config.example.json` 直启）；首次就绪 6.7 ms、重启 5.6 ms（`-race` 下 32.3 / 27.8 ms）；虚构路径、凭据、请求头与查询参数在日志及响应中均为 0 泄漏 | 通过 |
| V02 · 纯 Go 库、连接参数、并发队列与故障恢复 | 同上（另验 `GOOS=linux GOARCH=amd64/arm64 CGO_ENABLED=0` 交叉构建） | `go list -deps` 不含 `mattn/go-sqlite3` 与 `cmd/p0`；逐连接核验 WAL/FULL/外键/5000 ms；核验回退脚本；P0 与高版本库（含未 checkpoint WAL）字节不变；并发读与短写交错记录等待/回压/取消，回滚无部分写；模拟升级失败与 `SIGKILL` 恢复 | `go test -v -race ./internal/platform` 全部通过；并发实测 `committed=5 failed=1 cancelled=1 backpressured=28 totalWaitMs=9.419 maxWaitMs=7.391`；升级失败前生成 `0600` 原子快照且可由 v1 回读，`SIGKILL` 重启精确回读 200 条已提交记录且 `integrity_check=ok` | 通过 |
| 未覆盖边界 | 物理掉电、真实 SMB/NFS 挂载、原生 Linux `amd64`/`arm64` 裸机与远程 CI | 隔离本地验证之外的生产环境与底层硬件故障 | 本机以可注入文件系统检查覆盖网络文件系统拒绝分支，未做物理掉电、真实 NAS 挂载与远程 CI 实跑；后续在对应阶段与主干 CI 补验 | 未验证 |

## P1-02 · 三端校验正式接口契约

正式契约以 [api/openapi/v1.json](../../api/openapi/v1.json) 为唯一定义、[api/openapi/v1.baseline.json](../../api/openapi/v1.baseline.json) 为兼容底线，由 [scripts/contract/generate.py](../../scripts/contract/generate.py) 生成 [server/internal/contract/wire.go](../../server/internal/contract/wire.go)、[admin/contract/wire.ts](../../admin/contract/wire.ts)、[android/contract/Wire.kt](../../android/contract/Wire.kt)。`server/internal/platform` 直接使用 `server/internal/contract` 生成类型。复杂结构（嵌套对象、二维数组、鉴权、游标分页、逐项与原子批量、二进制媒体及 `HEAD`/`204` 响应头）放在隔离夹具 [scripts/contract/fixtures/complex_v1.json](../../scripts/contract/fixtures/complex_v1.json)，仅在临时目录生成和编译，不进入正式构建。

```sh
# 修改契约后重建三端传输类型，并校验无漂移与向下兼容
./scripts/local.sh python3 scripts/contract/generate.py --write
./scripts/local.sh python3 scripts/contract/generate.py

# 运行生成、结构校验、破坏性变更负例、漂移及 Go 夹具编译回环测试（已纳入 ./scripts/check.sh）
./scripts/local.sh python3 -m unittest discover -s scripts/contract -v

# 仅静态校验 TypeScript 5.9.3 与 Kotlin 2.0.20（含正式契约与隔离复杂夹具）
./scripts/local.sh --contract

# 构建正式服务后执行 Go/TS/Kotlin 编译 + Node.js 跨端冒烟（含正式 easymusic 与复杂夹具）
./scripts/local.sh ./scripts/check.sh
./scripts/local.sh --contract --smoke

# 连接本机 Android 15 模拟器（如 emulator-5554）同步实测 dalvikvm 与 Node.js 双端消费
./scripts/local.sh --contract --android emulator-5554
```

### P1-02 实测记录（V03）

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V03 · 扩展生成、兼容负例与产物漂移 | `main`（`#15`），macOS arm64、Python 3.15.2、Go 1.26.12、sqlc v1.31.1 | 验证正式契约与复杂夹具（嵌套对象、二维数组、鉴权、可选字段、枚举、ISO UTC、游标、逐项/原子批量、二进制、响应头）；运行删字段、改类型/维度/格式、增必填项、收紧鉴权、新增必填参数、删响应头、状态码变化、非法结构与四目标漂移负例，并编译执行 Go 夹具回环测试 | `scripts/contract` 19 项单元测试全部通过；`go test ./internal/contract ./internal/platform` 与临时目录 Go 复杂夹具编译及往返测试全部通过 | 通过 |
| V03 · 三端编译与正式服务 / 夹具实测 | 同上，另含 Node.js 22.23.4、TypeScript 5.9.3、OpenJDK 21.0.5、Kotlin 2.0.20、D8、Android 15（API 35 `echo_api35`）模拟器 | `tsc --strict` 与 `kotlinc` 编译正式契约与复杂夹具；在 Node.js（`127.0.0.1`）与 Android 15 模拟器（`10.0.2.2`）实测正式 `server/bin/easymusic` 的 `/v1/health`、`/v1/info`、200→503→200、404/405、缺失可选能力视为关闭、旧读者忽略新增可选字段、`Problem.errors` 及状态码/空业务码/追踪号/防缓存头不一致负例，并验证复杂夹具分页、非法日历日期、真实 `multipart/form-data` 批量上传、原子事件 409 冲突与二进制 200/HEAD/206/416/204 | `./scripts/local.sh --contract --android emulator-5554` 退出码 0，Node.js 与 Android 15 模拟器 42 组正负例输出逐项一致，结束后清理设备与宿主机临时产物并关闭模拟器 | 通过 |
| 未覆盖边界 | 真实 Android 物理设备、带原生 FFmpeg 宿主的 P0 转码开关实跑与远程 CI | 真机网络栈、宿主音频工具及 GitHub Actions `ubuntu-latest` 实跑 | 本机以 Android 15 模拟器（API 35）覆盖 Kotlin/dalvikvm 运行时；宿主无原生 FFmpeg，P0 历史转码开关仅验 HTTP 回放；远程 CI 未运行 | 未验证 |

## P1-03 · 唯一初始化与身份认证

正式服务在 `server/internal/auth` 实现首次管理员初始化锁定（数据库版本由 `1` 升级至 `2`，含 `002_auth.{up,down}.sql` 与升级前 `0600` 原子快照）、部署者一次性初始化凭据（`EASYMUSIC_BOOTSTRAP_TOKEN`、`EASYMUSIC_BOOTSTRAP_TOKEN_FILE` 或空库自动生成 `0600` 的 `<dataDir>/bootstrap.token` 并在初始化成功后删除）、Argon2id（新增纯 Go 依赖 `golang.org/x/crypto v0.62.0`，BSD-3-Clause，较标准库 `crypto/pbkdf2` 具备内存困难抗离线破解优势，维护成本低；默认 `m=64 MiB`、`t=3`、`p=1`）密码存储、双通道有状态不透明会话（浏览器 `HttpOnly` Cookie + `em_csrf` 辅助 Cookie 与原生端 `Authorization: Bearer`）、一次性续期令牌轮换与重放吊销、同源（协议+主机）与会话绑定 `X-CSRF-Token` 防护、有界内存限流（`429` + 必需 `Retry-After`）及管理域默认拒绝。完整策略见 [P1-S2 身份与隐私](../specs/p1/s2-identity.md) 与 [部署说明](../../deploy/README.zh-CN.md)。

```sh
# 认证领域、HTTP 防护与 v1 -> v2 迁移快照/回退竞态单测
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=1 go test -v -race ./internal/auth ./internal/platform ./internal/contract'

# 构建纯 Go 正式服务并执行 P1-03 / V04 端到端回归（含并发建号、重启重放与零明文泄漏扫描）
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=0 go build -trimpath -o bin/easymusic ./cmd/easymusic'
./scripts/local.sh sh -c 'EASYMUSIC_BINARY=server/bin/easymusic GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p1 -p test_auth.py -v'

# 全量常规检查、跨端契约冒烟与全量竞态检查
./scripts/local.sh ./scripts/check.sh
./scripts/local.sh --contract --smoke
./scripts/local.sh sh scripts/checks/race.sh
```

### P1-03 实测记录（V04）

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V04 · 一次性初始化、并发单赢与重启重放拒绝 | `main`（`#16`），macOS arm64、Go 1.26.12、sqlc v1.31.1、Python 3.15.2，`GOMAXPROCS=2 GOMEMLIMIT=512MiB` | 空目录自动生成 `0600` `bootstrap.token`（不写日志）；拒绝弱令牌、`0644`/`0700` 宽松令牌文件与超长文件；4 路/8 路并发合法初始化仅 1 个 `201`，其余 `409 already_initialized`；成功后删除残留 `bootstrap.token`；带原环境变量重启重放返回 `409`；无注册、邀请与 `X-P0-Member` 模拟通道 | `go test -v -race ./internal/auth`（含 v1→v2 快照与 `002_auth.down.sql` 回退、20 会话上限与亚秒时间戳排序）及 `scripts/p1/test_auth.py` 全部通过；`go list -deps ./cmd/easymusic` 含 `golang.org/x/crypto/argon2` 且不含 `mattn/go-sqlite3` | 通过 |
| V04 · 双通道会话、CSRF、限流、默认拒绝与零明文泄密 | 同上，另含 Node.js 22.23.4、TypeScript 5.9.3、OpenJDK 21.0.5、Kotlin 2.0.20 | 验证 Cookie（`HttpOnly`、`SameSite`、`cookieSecure=auto/always/never`、无正文令牌回显）与 Bearer 登录；跨站/跨协议/缺失 `Origin` 与缺失/错误 `X-CSRF-Token` 返回 `403`，非 JSON `Content-Type` 返回 `400`；Access 30m 过期、Refresh 30d/90d 轮换、临近上限 `MaxAge` 截断与旧 Refresh 重放吊销；退出 `204` 后访问与续期及重启后均返回 `401`；四维度限流（初始化 5/IP、登录 20/IP、5 次失败后严格 15m 冷却/IP+账号、15/账号跨 IP、续期 60/IP）均返回 `429` + `Retry-After`；`/v1/admin` 无尾斜杠与子路径未登录 `401`、成员 `403`、已认证管理员错方法 `405`；扫描 stderr、响应与 SQLite/WAL 零明文秘密 | `./scripts/local.sh ./scripts/check.sh`、`./scripts/local.sh --contract --smoke` 与 `./scripts/local.sh sh scripts/checks/race.sh` 全部退出码 0；SQLite `password_hash` 为 `$argon2id$v=19$m=65536,t=3,p=1$...`，日志与库文件明文密码/令牌泄漏为 0 | 通过 |
| 全仓只读安全与日志脱敏复核 | 同上，按 `security-audit` 清单与 Standards/Spec 双轴审查复核 | 检查鉴权默认拒绝、RBAC、CSRF、限流、Cookie 属性、SQL 事务一致性、时间字典序、脱敏日志与 `.gitignore` | 双轴复核发现的 12 项边界缺陷（时间字典序、事务错误处理、强同源与 `Content-Type`、`/v1/admin` 重定向、严格冷却、`0700` 权限、契约长度对齐等）均已修复并补齐回归测试，无遗留 Critical/High 风险 | 通过 |
| 未覆盖边界 | 真实 HTTPS 反向代理与真实浏览器 Cookie 交互、Android 模拟器消费新增认证接口、远程 CI | 真实 TLS 终止与浏览器/原生客户端联调、GitHub Actions `ubuntu-latest` 实跑 | `cookieSecure=always/never` 与 Cookie 属性通过 Go HTTP 单元测试核验；真实浏览器端到端将在 P1-12 管理后台接通，原生端将在 P2 接入；远程 CI 未运行 | 未验证 |

## P1-04 · 管理成员、密码和设备会话

[成员治理接口与失效规则](../specs/p1/s2-identity.md#p1-04-成员治理接口)复用 v2 身份库。正式服务的 V05、V06 用合成账号与临时数据库验证。

```sh
./scripts/local.sh ./scripts/check.sh
./scripts/local.sh --contract
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=1 go test -race ./internal/auth ./internal/platform ./internal/contract && CGO_ENABLED=1 go build -race -o bin/easymusic-member-race ./cmd/easymusic'
GORACE=halt_on_error=1 EASYMUSIC_BINARY=server/bin/easymusic-member-race GOMAXPROCS=2 GOMEMLIMIT=512MiB ./scripts/local.sh python3 -m unittest discover -s scripts/p1 -p test_members.py -v
```

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V05 · 成员治理 | #17，macOS arm64、Go 1.26.12、sqlc 1.31.1 | 管理员建号、分页、禁用、启用、重置，普通成员无权调用管理接口 | 正式服务回读核对重复名、最小成员资料和脱敏审计。并发停用只成功一次，另一请求返回 `409 last_active_admin`。重置后仅新密码可登录 | 通过 |
| V06 · 会话与改密 | 同上，真实回环 HTTP 与可控时钟测试 | 多设备访问、续期、到期、退出、撤销，验证改密后凭据轮换和重启后失效 | 正式服务回读核对 Cookie 和 Bearer 改密、跨成员撤销拒绝、撤销与续期竞争、重启后旧凭据拒绝和诊断脱敏。改密后重启仍可用新凭据，原设备标识仍可用于撤销。Go HTTP 测试验证到期设备移出列表 | 通过 |
| 三端契约 | 同上，Node.js 22.23.4、TypeScript 5.9.3、Kotlin 2.0.20、JDK 21.0.5 | 生成 Go、TypeScript、Kotlin 传输类型并编译，核对契约漂移和兼容性 | 全量检查和三端静态校验通过。常规检查中的两项 P0 Linux 资源采样在 macOS 依条件跳过 | 通过 |
| 安全与诊断复核 | 仓库源码、部署示例及正式服务 HTTP 回归 | 核对路由鉴权、资源归属、写事务复核、CSRF、日志和管理投影 | 只读复核覆盖正式入口与 P0 隔离边界、生成的客户端传输层和部署配置。V05、V06 专项及 Go 竞态检查通过 | 通过 |
| 部署与界面 | HTTPS 反向代理、浏览器管理界面、Android 应用 | 在实际部署和界面上验证会话管理 | 本票覆盖服务端 API 和三端类型，界面与完整服务分别归入 P1-12、P1-14 和 P2 | 未验证 |

## P1-05 · 扫描多来源曲库并提取元数据

[扫描接口](../../api/openapi/README.md#正式曲库扫描)由正式扫描模块实现。源文件仅通过只读描述符传给媒体工具。首次登记提交全扫，后续扫描独立保存任务和检查点。增量按源文件摘要跳过音频解析，每次重新检查配套歌词和封面。中断时以当前来源及已保存候选的摘要为依据继续，无法核对时保留上次已发布的曲库。

通过[本地媒体验收](#本地媒体验收)执行正式服务的扫描回归，另跑 Go 竞态检查。

```sh
./scripts/local.sh --media test_catalog
./scripts/local.sh sh -c 'cd server && go test -race ./internal/catalogscan'
```

| 场景 | 实测环境 | 证据 | 判定 |
| --- | --- | --- | --- |
| V07 · 多来源扫描 | Linux arm64、FFmpeg 7.1.6、Go 1.26.12 | 四种音频、同名异曲、跨来源副本、改标签、移动、同路径换曲、音频摘要不变、探针和链接隔离。验证同源互斥、取消、强杀与检查点续跑，对照全量和增量的副本清单 | 通过 |
| V08 · 元数据 | 同上 | 艺人、专辑署名、碟序和曲序、内嵌封面、双语逐字时间戳。大小写配套文件更新后音频解析次数为零。坏歌词回落，超过 100 项时可分页找到坏音频，重启回读封面 | 通过 |
| 数据库升级与回退 | macOS arm64，隔离 v2 SQLite 库 | 迁移至 v3 后保留持久化设置，以升级前快照回读 v2 设置 | 通过 |
| 实际部署 | 真实 NAS、现有生产数据库、组合负载、远程 CI | 使用隔离目录模拟挂载故障。真实 NAS 的内核 I/O 阻塞与整馆发布写入等待留待部署和 V23 验证 | 未验证 |

## P1-07 · 批量上传并逐项恢复失败

[批量上传接口](../../api/openapi/README.md#正式批量上传)使用正式管理员会话，上传片段受批次和条目标识约束。首次提交即固定清单，客户端保留批次标识即可在重启后按原顺序回读和重试失败项。

```sh
./scripts/local.sh --media test_uploads
./scripts/local.sh sh -c 'cd server && go test -race ./internal/catalogscan ./internal/auth ./internal/platform'
```

测试从空隔离目录启动正式服务。发布故障测试用实际音频探测包装器与隔离库写锁控制强杀窗口。

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V10 · 混合结果和请求限制 | #20 基于 `d1def54`，Linux arm64，Go 1.26.12、Python 3.13.5、FFmpeg 7.1.6 | 同批提交新曲、已扫描曲、伪装音频、超限文件、越界名称与不支持的格式；以未登录、成员、管理员和 Cookie 会话分别访问 | 成功和失败逐项回读。匿名 401、普通成员 403、Cookie 写请求缺同源或 CSRF 403。8 项与 64 MiB 正文限制返回 413，分块超限时无可见曲目、无残留文件，探测超时返回逐项失败。FLAC、ALAC、MP3 与 AAC 均验证了落盘字节和元数据 | 通过 |
| V10 · 暂存中断、发布中断与丢回执 | 同上 | 分别在写入暂存时、文件发布后且数据库提交前发 SIGKILL。丢弃已提交请求的回执，从正式 API 回读后只重试失败项 | 两处重启均清理未入账文件并报告 `failed/interrupted`。已入账文件和曲目 ID 保持，同一批次成功项回放只返回原回执。跨批同指纹复用一个受管副本 | 通过 |
| V10 · 曲库身份和目录保护 | 同上 | 将原已下架的扫描曲目重新上传，核对原文件摘要、受管清单和目录访问 | 指纹复用原 ID，保留手工下架，原来源文件及目录摘要未变。受管目录不进入扫描管理，目录链接与自定义缓存、临时、备份、数据库重叠配置均被拒绝 | 通过 |
| V10 · 已入账副本故障的逐项恢复 | #20 整改基于 `4b817e7`，同上 | 移走隔离环境中的已入账 FLAC，搭配另一首合成新曲提交。同指纹失败项在副本字节损坏和原件恢复时分别重试 | 基线返回整批 503。整改后 POST 和 GET 均返回同指纹条目的 `failed/item_unavailable` 和新曲的 `created`。副本恢复后仅重试失败项，返回原曲 ID 及 `duplicate`，原成功回执和两份入账文件逐字节一致 | 通过 |
| V10 · 单项摘要超时 | 同上 | 在隔离目录单次注入 64 GiB 稀疏文件，分别模拟上传完成前的暂存对象和已入账的同指纹副本，并在同一请求后排一首正常 FLAC | 两次逐项返回 `failed/processing_timeout`，两首正常项分别入账，GET 的整批回执一致。失败暂存文件已清理，原受管副本和原成功回执仍在 | 通过 |
| 数据库升级与回退 | macOS arm64，Go 1.26.12 | 在隔离环境升级 v4，打开升级前快照并试运行回退 SQL | v5 和 v4 快照均保留原下架记录；回退 SQL 执行后原表仍可读。目录、临时 SQLite 和合成凭据均未进入日志，媒体工具未继承合成部署变量 | 通过 |
| 真实部署 | 真实数据库、物理掉电及浏览器界面 | 对真实持久数据与部署介质另行验收，浏览器入口归入 P1-13 | 本轮使用隔离库、真实 HTTP 和进程强杀 | 未验证 |

## P1-08 · 曲库浏览与检索

[契约、注音来源、合成媒体回归和性能复现](member-search.md)覆盖 V11、V12。

V10–V13 交付前按 `security-audit` 只读核对仓库鉴权与 P0 隔离、三端生成契约、部署示例、仓库凭据排除和结构化日志。隔离 HTTP 回归核对管理员上传的角色及 Cookie 同源和 CSRF、成员检索及原音的会话边界、下架后的封面和原音拒绝、媒体子进程环境隔离，以及搜索词、原始文件名和宿主路径的脱敏。

## P1-09 · 原音范围读取与续传

[正式音频读取与转码](../../api/openapi/README.md#正式音频读取与转码)在真实账号、隔离 SQLite 与合成媒体上验收。改动前，匿名请求得到未注册路由的 404。改动后，正式入口按会话返回 401，并且在 `/v1/info` 公布原音能力。

```sh
./scripts/local.sh --media test_original
```

在本地断网 Linux arm64 容器运行，使用正式纯 Go 服务与 FFmpeg 合成音频。完整输入与预期字节由回归脚本生成。本机 macOS 运行了账号入口及全仓检查，缺少 FFmpeg 的媒体用例由容器补验。

| 场景 | 实际与证据 | 判定 |
| --- | --- | --- |
| V13 · 多曲范围读取 | FLAC、MP3 两曲完整字节及解码通过。HEAD 无正文，开放、后缀、边缘、单段、多段和八段逐字节一致。重叠总量超出文件时回到 200，越界与无效范围返回 416 并报告总长。条件 304、412、200、206 和追踪号逐项核对 | 通过 |
| V13 · 副本切换 | 同一 ALAC 指纹登记 M4A 和 MP4 副本。两个容器采用不同标签、文件结构和相同 mtime。原来源失联后旧 If-Range 得到完整 200，覆盖后可解码。新 ETag 续传重组可解码。无扫描提交的等长字节改写得到 503。播放过程无额外 FFmpeg 或 ffprobe 调用 | 通过 |
| V13 · 账号与可用性 | 匿名及旧模拟头拒绝，禁用后旧会话立即失效，重新启用后须重新登录。成员 Bearer 和管理员 Cookie 均按同一曲目状态拒绝暂时失联、未核实文件、已确认缺失和手工下架，恢复后沿用同一 ID。失败响应和日志无临时路径及会话凭据 | 通过 |
| V13 · 持续慢读 | 限速接收 21,476,543 字节，持续约 35 秒，校验接收内容 SHA-256 与原文件一致 | 通过 |
| V13 · 过期验证值与范围语法 | 基线 `4b817e7` 在过期 `If-Range` 搭配无效范围时返回 416。断网 Linux arm64 整改复验完整字节，过期值配无效或超八段范围均返回 200。匹配值配相同范围返回 416，`If-Match` 失败仍返回 412 | 通过 |
| V13 · 已发送 206 后截断 | 限小接收缓冲区，在收到 206 和部分字节后改写隔离的 FLAC，客户端读到提前结束。基线请求日志只有 206。整改后原请求号对应 206 与 `audio_stream_interrupted`，文件未恢复时的新请求返回 503 `audio_unavailable`，恢复原内容后同范围重试与原字节一致 | 通过 |

同一个 21,476,543 字节合成文件连续 7 次请求两字节范围，热文件端到端耗时为 21.99、12.78、9.54、10.13、9.51、11.06、9.32 ms，中位数 10.13 ms，复测中位数 9.26 ms。每次请求都包含完整容器摘要计算。此测量为单机回环、单路、热文件，冷存储、真实 NAS 和 V23 组合负载待验。

## P1-10 · 并发共享 AAC 转码与磁盘缓存

[正式音频读取与转码](../../api/openapi/README.md#正式音频读取与转码)与[正式转码状态与缓存清理](../../api/openapi/README.md#正式转码状态与缓存清理)由 `server/internal/streaming/transcode` 与 `server/internal/streaming/original` 实现。受控 FFmpeg/ffprobe 子进程经 `/dev/fd/3` 读取核准只读源文件并隔离环境变量；兼容 AAC（`audio/mp4` 首流且实测码率 ≤ 目标 101%）零编码直传；派生磁盘 LRU 缓存落盘于 `<cacheDir>/transcode`（`0700`/`0600`），支持重启复用、参数版本签名失效、代际清理与等待后权限/可用性/源摘要复核。

```sh
# 转码与原音包竞态单测（覆盖 1% 容差直传、6 路共享、队列上限、LRU、元数据加固、ClearCache 竞态与等待复核）
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=1 go test -v -race -count=1 ./internal/streaming/...'

# 断网 Linux arm64 容器内运行真实 FFmpeg/ffprobe 合成媒体端到端回归（V14、V15 与 V13）
./scripts/local.sh --media test_transcode test_original
```

### P1-10 实测记录（V14、V15）

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V14 · 档位、兼容直传、并发去重、队列与失败隔离 | `codex/p1-23-25`（`#23`），macOS arm64 + 断网 Linux arm64 容器（Go 1.26.12、FFmpeg 7.1.6、Python 3.13.5） | 验证 `aac_256`/`aac_128`/`aac_64` 可解码及 Range/HEAD/ETag；验证 `audio/mp4` 兼容 AAC 1% 容差零编码直传与关闭转码返回 `409 transcode_disabled`；6 路冷请求取消 1 路仅单次编码且其余 5 路字节一致；超时、坏输出清理临时文件并可重试；等待期间曲目下架（`410`）、会话失效（`401`）、源摘要变更（`503 audio_unavailable`）及客户端取消不污染 `transcode_failed` | `go test -v -race ./internal/streaming/...` 与 `./scripts/local.sh --media test_transcode test_original` 全部通过；并发 `ClearCache` 与 `Acquire`/`publish` 竞态压测 `-race` 零竞态、无幽灵条目 | 通过 |
| V15 · 磁盘 LRU、重启复用、篡改/超限拒收与代际清缓存 | 同上 | 验证 `<cacheDir>/transcode`（`0700`/`0600`）重启复用与 `ProfileVersion` 变更自动失效；验证 LRU 按上限淘汰、超上限单项仅交付不落盘、篡改/符号链接/超 16 KiB 元数据拒绝命中并重建；验证 `DELETE /v1/admin/transcode/cache` 返回 `204`、已打开读取无损完成、清理前在途任务不回填且只读源文件丝毫未动 | `TestDiskCachePersistenceTamperProfileMismatchLRUAndOversized`、`TestClearCachePreservesOpenReaderAndBlocksInflightBackfill`、`TestMetaFileRejectsSymlinkAndOversized` 及容器 `test_transcode` 全部通过 | 通过 |
| 未覆盖边界 | 真实物理设备/真机播放、真实 NAS 挂载、V23 组合负载与远程 CI | 多曲轮换叠加扫描/并发转码的长时资源峰值与生产介质 | 本轮以断网容器与合成媒体验证功能与并发正确性；组合负载与外部环境留待 V23 与后续阶段 | 未验证 |

## P1-11 · 成员幂等播放事件与下架时间窗

[正式播放事件接口](../../api/openapi/README.md#正式播放事件)由 `server/internal/playhistory` 实现（正式库 v6→v7 迁移 `007_play_events`，不挂跨模块触发器；`catalogscan` 在 `delist`/`restore` 写事务内显式维护 `catalog_track_delist_windows`，`playhistory` 仅只读查询）。支持单批 1–100 条原子写入、按成员隔离的 `eventId` 幂等去重、载荷冲突整批回滚（`409 event_conflict`）、严格 ISO 8601 UTC（`Z` 或 `+00:00` 归一化）与多轮下架历史时间窗精确核验。

```sh
# 播放事件与曲库下架窗口单测及竞态检验（含 v6->v7 迁移回填、快照与 down.sql 回退）
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=1 go test -v -race -count=1 ./internal/playhistory/... ./internal/catalogscan/...'

# 正式服务回环端到端回归（V16，已纳入 ./scripts/check.sh）
./scripts/local.sh sh -c 'EASYMUSIC_BINARY=server/bin/easymusic PYTHONPATH=scripts/p1 python3 -m unittest scripts/p1/test_events.py -v'
```

### P1-11 实测记录（V16）

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V16 · 幂等写入、冲突回滚、下架窗口与成员隔离回读 | `codex/p1-23-25`（`#24`），macOS arm64、Go 1.26.12、sqlc v1.31.1、Python 3.15.2 | 验证 1–100 条批次原子性、重复提交与 `+00:00`/`Z` 等价归一化去重、同 `eventId` 异载荷 `409 event_conflict` 及未知曲目 `400 unknown_track` 整批回滚；验证多轮下架/恢复时间窗（下架前与边界允许补报、窗口内新事件 `409 track_delisted` 整批回滚、已入账事件重放幂等）；验证跨成员完全隔离与键集游标分页倒序无漏重、重启后持久一致 | `go test -v -race ./internal/playhistory/... ./internal/catalogscan/...`、`scripts/checks/generated.sh` 与 `scripts/p1/test_events.py` 全部通过；`sqlite_master` 确认零跨模块触发器 | 通过 |
| V16 · v6→v7 迁移回填与回退 | 同上，隔离临时 SQLite 库 | v6 含在架下架、已恢复、二次下架残留三类记录，升级 v7 后生成 `0600` v6 快照、准确回填历史窗口，执行 `007_play_events.down.sql` 后 v6 表数据完整 | `TestPlayHistoryMigrationUpgradeBackfillSnapshotAndDown` 通过 | 通过 |
| 未覆盖边界 | 客户端 30 秒 / 50% 有效播放触发、真实生产数据库升级与 V23 并发叠加、远程 CI | 原生客户端埋点与长时叠加写入压力 | 本票仅交付服务端最小写入与本人回读接口；客户端触发与统计归入 P2/P3，组合写入叠加留待 V23 | 未验证 |

## P1-12 · 内嵌管理后台与账号治理

管理后台源码位于 `admin/`（React 19 + TypeScript 5.9 + Vite 8 + Tailwind CSS v4，零外链 CDN，消费生成的 [admin/contract/wire.ts](../../admin/contract/wire.ts)），确定性构建产物内嵌于 `server/internal/adminui/dist/` 并随纯 Go 正式服务挂载于 `/admin/`（`/admin` 307 跳转 `/admin/`，严格 CSP 与 `Cache-Control: no-store`）。

```sh
# 管理后台类型检查、单元测试与内嵌静态资源构建（Node.js 22.23.4）
PATH="${FNM_DIR:-$HOME/.local/share/fnm}/node-versions/v22.23.4/installation/bin:$PATH" npm --prefix admin run typecheck
PATH="${FNM_DIR:-$HOME/.local/share/fnm}/node-versions/v22.23.4/installation/bin:$PATH" npm --prefix admin test
PATH="${FNM_DIR:-$HOME/.local/share/fnm}/node-versions/v22.23.4/installation/bin:$PATH" npm --prefix admin run build

# 内嵌静态服务、认证同源加固与全仓常规/契约检查
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=1 go test -v -race -count=1 ./internal/adminui/... ./internal/auth/...'
./scripts/local.sh ./scripts/check.sh
./scripts/local.sh --contract --smoke
```

### P1-12 实测记录（V17、V18）

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| V17 · 内嵌资源离线加载、首次初始化、登录与续期退出 | `codex/p1-23-25`（`#25`），macOS arm64、Go 1.26.12、Node.js 22.23.4、TypeScript 5.9.3 | 验证 `/admin` 307→`/admin/`、离线构建产物内嵌与严格 CSP/安全头；验证初始化守卫、Cookie/CSRF 双提交、Access 过期单飞续期（单请求取消不中断共享续期）、过期后点击退出先续期再吊销服务端会话、启动遇 `403 csrf_rejected` 安全回落登录页 | `npm --prefix admin run typecheck/test/build`（23 项单测）、`go test -v -race ./internal/adminui/... ./internal/auth/...` 与 `./scripts/local.sh --contract --smoke` 全部通过 | 通过 |
| V18 · 成员治理、权限清屏、分页保持与窄屏交互 | 同上 | 验证角色拒绝页与 401/403/退出立即清空受保护内存状态、第 2+ 页成员启停就地刷新不丢分页与抽屉、语言切换不重置分页、筛选无命中保留「加载更多」、引用计数滚锁与设计规范触控高度；核验同源头拒绝 `userinfo` 及 `Origin` 携带路径/查询/片段 | `sessionStore.test.ts`、`api.test.ts`、`TestHTTPSameOriginRejectsUserinfoAndOriginPathQueryFragment` 与 `scripts/p1/test_admin_ui.py` 全部通过 | 通过 |
| 未覆盖边界 | 真实 HTTPS 反向代理、物理移动设备真机浏览器、曲库/转码管理页（P1-13）与远程 CI | 真实 TLS 终止、真机触控与后续曲库治理界面 | 曲库扫描/上传/下架/转码管理页归入 P1-13（V19、V20）；真实反代与远程 CI 待后续阶段补验 | 未验证 |

## P0 历史记录 · 2026-12-18 本地复验

以下 P0 命令和路径均以 [P0 隔离检出](p1-first-play.md#p0-隔离复验)为工作目录与基线。

以下为 [P0 技术验证](../specs/p0.md)的复验记录与复现步骤，场景编号仅在 P0 内有效。阶段结论见 [P0-12 结项复核](p0-decision.md)。

本次以 `6ce0898` 加未提交的 AAC、HTTP 和工程检查整改为准。V05、V08 的首轮本仓执行 SHA 未核实，历史实现分别见 `4cf8d7a`、`59de741` 和 `3a6f113`、`a295fc2`。V09 的历史记录对应 `be13b7e`、`5a68da4`，跨端入口在 `a094e1b` 纳入仓库。下表均为本轮实测，旧版数据保留在相应章节。

- 服务端源码摘要为 `d17cf498bf7dc4c831940343327aab047ebdbe5e35e6f3cc5d47bfd1865d9263`。在根目录用 `git ls-files --cached --others --exclude-standard server | LC_ALL=C sort | xargs shasum -a 256 | shasum -a 256` 核对，包含未跟踪源码。
- V05、V07、V08 的 Linux arm64 纯 Go 服务 SHA-256 为 `b1cb588b5df8273b739532afe39e1efe765698b5521a72ece1450f0724f70a88`。V09 的 macOS arm64 服务为 `0214a91e0a3a5fa091a87d2c4ac5e7ce216540d32a756e8a081fd7b03d7a5a7e`。构建使用 Go 1.26.12。本地常规和竞态入口见文末，专项命令见各节。
- 常规检查运行文档、脚本、生成漂移、Go 静态检查、双驱动构建及回环测试。媒体、真实交接、跨端消费、竞态和 Linux 基准单独运行。所有持久化测试只使用新建临时库或其隔离副本。

| 场景 | 本轮证据 | 判定 |
| --- | --- | --- |
| V01 启动 | [启动](../../scripts/p0/test_bootstrap.py)、[路由](../../scripts/p0/test_http.py)及就绪恢复通过，未重做干净克隆实验 | 通过（本机回归） |
| V02 驱动 | [两架构、两驱动、三轮](drivers.md)及 sqlc 生成检查通过 | 通过 |
| V03 历史 | [并发回放与重启](../../scripts/p0/test_history.py)通过，新增删除与事件写入竞争，核对互斥结果、重启回读和外键 | 通过 |
| V04 检索 | [十万条检索](search.md)结果与排序通过，高频词九组分页 P95 有七组超过 100 ms | 通过（功能） / 失败（分页参考值） |
| V05 扫描 | [重扫与取消](../../scripts/media/test_scan.py)保留源文件、身份与有效副本，旧标题失效 | 通过 |
| V06 原音 | [范围与续传](../../scripts/p0/test_audio.py)逐字节一致，重叠超限回到完整响应 | 通过 |
| V07 转码 | [媒体回归](../../scripts/media/test_transcode.py)及三轮独立冷缓存实测，见下表 | 通过 |
| V08 交接 | [真实交接](../../scripts/relay/real.py)和[模拟故障](../../scripts/media/test_import.py)分别通过 | 通过 |
| V09 契约 | [兼容性负例](../../scripts/contract/test_compatibility.py)、[工具检查](../../scripts/contract/test_tools.py)、[两端样例](../../scripts/contract/smoke.py)通过 | 通过 |
| V10 | [双架构打包与试听](package.md) | 见专项记录 |
| V11 | [Go 性能实验入口与证据](benchmark.md)，超目标指标与环境缺口单列 | 部分验证，不能判完整通过 |
| V12 | [P0-12 结项复核与决策](p0-decision.md) · [ADR 0008](../adr/0008-sqlite-driver.md) | 通过（批准有条件进入 P1；维护者已确认分页预算口径与 P1 初期 2C/2G、1,000–2,000 首基线，其余扩展环境缺口单列） |

真实旧库、NAS、Android 真机、原生 amd64 硬件基准和本次改动的远程 CI 未验证。商业音源不适用，本阶段只使用合成插件。空挂载与真实空来源的区分、坏歌词降级、检索成本、歌单过滤后分页、曲库与导入任务及历史的职责划分、跨模块只读投影和事务协调、生成模型归属及生产诊断八项专题已在 [P0-12 结项复核](p0-decision.md)完成评审并形成 P1 约束。

## V01 · 本机启动

按 ADR 0001 使用 Go 标准库 HTTP、信号处理及命令行解析，无需第三方框架。P0 仅用于隔离实验，勿连接真实曲库。单独构建和启动可执行以下命令。

```sh
(cd server && go build -trimpath -o bin/p0 ./cmd/p0)
server/bin/p0 -data "$(mktemp -d)" -port 8080
```

另开终端运行 `curl -i http://127.0.0.1:8080/v1/health`，预期见[健康契约](../../api/openapi/README.md)。用 Ctrl+C 或 SIGTERM 退出。必填 `-data` 指向现有可写目录，端口默认 8080，0 表示自动选取，标准输出首行给出实际回环地址。无效参数、不可写目录和端口占用会报错退出，不回显输入。

[路由回归](../../scripts/p0/test_http.py)覆盖未注册路径、错误方法、Allow 与 HEAD。请求失败时按响应头 `X-Request-Id` 关联标准错误的 JSON 行，仅记录 `requestId`、`status` 和 `code`。参数错误、模拟交接失败和来源失联的脱敏检查见[导入测试](../../scripts/media/test_import.py)。

启动时先校验参数和目录，再检查启用的样本与所需工具，随后才执行可写探针、打开或新建实验库、生成服务说明并监听。需值参数可用 `-参数 值` 或 `-参数=值`。缺值或空值会提示参数名，路径以短横线开头时用等号形式。即使未启用 `-sample`，也要求 `-jobs` 为 0–3、`-cache-bytes` 非负。

显式指定的 `-source` 和 `-legacy` 必须存在，解析符号链接后分别与 `-data` 比较，拒绝同目录及双向嵌套。省略 `-source` 时仍从数据目录读取合成样本。`-store new` 要求空目录，与 `-sample` 合用时请把样本放在独立目录，例如在两个同级目录中准备空的 `data` 和含 `original.wav` 的 `samples`，运行 `server/bin/p0 -data data -store new -sample -source samples -port 0`。样本检查失败后可修正配置再用原空目录重试。

[启动测试](../../scripts/p0/test_bootstrap.py)从创建进程前计至首次成功健康响应。macOS 27 arm64、10 核 24 GiB、本地磁盘、Go 1.26.12、Python 3.15.2，空目录，GOMAXPROCS=2、GOMEMLIMIT=512MiB（软约束，无系统硬配额），未清文件缓存。8a817b3 的首轮原始记录如下。

```text
port=50885 ready_ms=493.332
port=50885 ready_ms=7.064
port=50885 ready_ms=5.632
```

首次用 -port 0，后两轮指定同一端口，模拟目录失联时 503，恢复后 200。仅为功能实验，Linux 双架构与正式负载另验。

8a817b3 本地干净克隆运行同一检查，三次分别为 5.007、4.703、4.147 ms。只读目录、端口占用、无效配置均按预期拒绝。审查后固定本轮二进制，补充分项参数错误、脱敏、响应头与布尔值断言，最终复验见 [#1](https://github.com/yongchangsong/easy-music/issues/1)。

## V06 · 原音直传

首轮实现 c8ed950 的 [#6](https://github.com/yongchangsong/easy-music/issues/6) 实验使用与 V01 相同的本机环境和软配额。运行 `./scripts/check.sh`，或构建后运行 `GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p test_audio.py -v`。脚本传入 `-sample -port 0 -data <临时目录>`，按[接口约定](../../api/openapi/README.md)模拟身份和下架。无生产鉴权，禁止使用真实音频。

[合成与续传示例](../../scripts/p0/test_audio.py)生成单个 30 秒、48 kHz、双声道 16 位 PCM WAV，5,760,044 字节，文件 SHA-256 为 `c3d79352f17ba1fa3e028926196c5f772fb648060d04322ba89bf618bb42e056`。从原文件定位读取，不调用转码进程。完整 GET、HEAD、普通、开放、后缀和多段请求通过。读到 123,457 字节主动断开，使用原 ETag 续传得 206，旧 ETag 得 200，分别追加与覆盖后逐字节一致。修复零长度后缀与超过 8 段时误返 206，复验均为 416。未授权、未知、文件失联和已下架分别为 401、404、503、410。

后续回归逐段核对 WAV 和 AAC 的 MIME、范围与字节。重叠请求 `Range: bytes=0-,0-0` 比原文件多读一个字节，服务忽略范围并返回完整 200。

本机回环 6 客户端同时发起完整 GET，首字节时间含建连，每轮第一个客户端收到 1 字节后主动断开，其余 5 个完成且摘要一致，非预期中断 0。首轮随全套检查，后两轮单跑 test_concurrent。原始毫秒值如下。

```text
1.095 1.302 1.571 1.174 1.823 1.477
0.836 0.353 0.745 0.626 0.547 0.475
0.601 0.417 0.896 0.526 0.740 0.577
```

缓存未清，计时不含启动阶段生成摘要的成本。未验证 NAS、持续播放和 20 路标准配额，结果不能用于容量承诺。

审查复验覆盖原始 HEAD 响应头后零字节、符号链接拒绝和 If-Match 不匹配的 412 JSON 错误。完整下载与两次恢复结果均由 wave 解析并读出 1,440,000 个双声道 PCM 帧。V06 早期原音实验（扫描和转码接入前）的构建依赖中没有 `os/exec`。现有服务用它执行指纹校验、探测与编码，原音直传请求仍不启动编码进程。未验证硬件音频输出。

## V02 · 驱动对照

[实验记录和复现步骤](drivers.md) · [隔离接口](../../api/openapi/storage.md)。首次检查需要下载已锁定的 Go 模块，缓存齐全后可离线运行。正式生产驱动已由 [ADR 0008](../adr/0008-sqlite-driver.md) 选定纯 Go 方案，P0 实验入口暂保留双驱动检查以维持历史复现。

## V03 · 并发与中断

运行 `./scripts/check.sh` 或构建后运行 `GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p test_history.py -v`。默认 pure，指定 `P0_BINARY=server/bin/p0-cgo` 对照。[事件契约](../../api/openapi/storage.md) · [并发计划](../../scripts/p0/test_history.py)。仅在新临时库执行。该轮历史基线为版本 2，不自动迁移版本 1。

按 V01 本机条件，种子 20261218，预置 200 首。同一批事件经 6 线程重复提交 12 次，按成员去重，不同载荷 409，无效 ID 或未知曲目整批回滚，互不串号。每阶段用独立长连接并发循环读取前 10 页共 100 次，每页 20 首，同时提交 100 个单事件。第二阶段增加 20 批、每批 100 首的模拟扫描。计时含 HTTP 和等待。下表为 pure 前三轮，单位毫秒，WAL 为中断请求发送前字节数。

| 轮次 | 无扫描读 / 写 P95 | 扫描读 / 写 P95 | WAL | 就绪 | 重启至全量核对与完整性检查 |
| --- | --- | --- | ---: | ---: | ---: |
| 1 | 0.161 / 0.247 | 0.137 / 0.513 | 2575032 | 6.128 | 11.354 |
| 2 | 0.147 / 0.254 | 0.152 / 0.518 | 2575032 | 6.323 | 11.576 |
| 3 | 0.155 / 0.254 | 0.153 / 0.528 | 2575032 | 6.189 | 11.525 |

收到 2,200 首及 200 事件回执，再发送未读回执的 1,000 首和 100 事件，立即 SIGKILL 子进程。重启后逐项比对，未确认批允许整体存在或整体缺失，按 ID 对账后补齐曲目，重放未确认及部分已确认事件。最终精确读回 3,200 首和 300 条历史，完整性 ok。该实验未模拟物理掉电。

首次复现扫描写入 SQLITE_BUSY（503），改为单实例短写串行、分页并行。压力复跑第 27 轮遇到本机短连接端口耗尽，改用长连接后连续 30 轮通过。扫描写入错误 0，读和事件 503 重试 0（最多两次，退避 10/20 ms，不含 SQLite 内部忙等待次数）。CGO 同一全套检查通过。

9decf26 审查后增加提交已可见但未读回执的独立中断、双成员快照恢复和扫描重叠断言。再跑 30 轮通过。前三轮首末扫描批次回执之间，分别完成 95/19、95/19、96/20 次分页/事件。无扫描和扫描阶段 WAL 分别增长 824000 和 1676840 字节，累计排队耗时依次为 0.014/6.944、0.015/6.508、0.013/6.721 ms。SQLite 内部锁等待时间未单独测量。

## V04 · 中文、拼音与歌词检索

[复现步骤和 10 万条实验](search.md) · [检索契约](../../api/openapi/storage.md)。当时使用 v3 新建隔离库，不迁移旧版实验数据。日常检查用小样本同时验证纯 Go 和 CGO。

## V05 · 模拟旧目录

[接口](../../api/openapi/README.md)和[回归](../../scripts/media/test_scan.py)仅供临时单来源。当时新建 v4 实验库，旧实验库不执行迁移。构建后在 PATH 提供 FFmpeg，运行 `PYTHONPATH=scripts/p0 python3 -m unittest discover -s scripts/media -v`。本组在 Linux arm64、Go 1.26.12、FFmpeg 7.1.6 上实测。3 份单声道 1 秒样本（两份 FLAC、一份 MP3）得到两个身份，首次解析 3 次，无变更增量 0 次。增量仍读文件摘要和同名 LRC。预览失败不发确认凭据，断挂、空目录、坏文件和取消均保留上次结果。每轮核对相对路径与 SHA-256。未验证真实旧库、网络挂载及大型目录，单请求限时 10 秒。

本轮复验在仓库根目录使用已缓存模块及包含 Python 3、FFmpeg 和 ffprobe 的本地实验镜像。指定一个未占用的输出路径，V08 联调沿用该路径作为 P0_BINARY。

```sh
./scripts/local.sh env GOOS=linux GOARCH=arm64 CGO_ENABLED=0 GOPROXY=off \
  go -C server build -o ../tmp/p0-media-arm64 ./cmd/p0
docker run --rm --pull never --network none -w /work \
  -v "$PWD/scripts:/work/scripts:ro" -v "$PWD/tmp/p0-media-arm64:/work/p0:ro" \
  -e P0_BINARY=/work/p0 -e PYTHONPATH=scripts/p0:scripts/media \
  -e GOMAXPROCS=2 -e GOMEMLIMIT=512MiB easy-p0-lab:local \
  python3 -m unittest discover -s scripts/media -v
```

纯 Go 版 33 项通过，另在相同镜像内使用 `CGO_ENABLED=1` 和 `-tags sqlite_cgo,sqlite_fts5` 构建，运行 `python3 -m unittest test_scan test_import -v`，23 项通过。暂存隔离、扫描取消、编码期间清空和下架、跨成员复用五项另重复三轮，均通过。

## V07 · 同档复用

沿用 V05 Linux 环境及命令，[测试](../../scripts/media/test_transcode.py)通过包装器记录实际 exec 进程号。启动用 `-sample -jobs 1`，并发数可设 0–3，默认 0 禁用。`-aac` 读取 original.m4a。默认从 PATH 查找 ffmpeg 和 ffprobe。`-ffmpeg` 同时指定旧目录扫描、外部导入指纹校验和转码用的工具，`-ffprobe` 指定探测工具。开启扫描或外部导入时会预检显式指定的 FFmpeg，使用默认值时按需查找。启用样本转码会在启动时检查 FFmpeg 并探测样本。仅限 5 分钟内的合成输入。默认内存 LRU 8 MiB，`-cache-bytes` 可调整，单件超限只交付本次等待者。校验完成后才响应，重启不复用缓存。

同档直传复验使用 V06 的 30 秒方波。Linux arm64、FFmpeg 7.1.6 下，64、128、256 kbps 的首条音频流实测分别为 64,259、128,136、240,666 bps。最大正偏差约 0.40%，采用 1% 单侧余量，与产物测试的 ±20% 码率断言分开。三档在 `-jobs 0` 和 `-jobs 1` 下均直接返回源字节，编码次数为零。另用受控的源探测码率覆盖精确边界，超过上限 1 bps 时分别返回 409 和实际降档产物。清缓存成功时从连接直接核对 204 无正文、追踪号和禁止缓存头。

V06 的 30 秒 WAV 与三档 AAC 全部解码，时长偏差在 0.1 秒内。低码率兼容 AAC 按原始字节直传。六路冷请求 128 kbps，单路取消，其余五路和重播一致，每轮只启动一次编码。失败重试、下架、LRU 和在读清空通过。Go 1.26.12，FFmpeg 7.1.6，GOMAXPROCS=2、GOMEMLIMIT=512MiB，无硬配额，未清文件缓存。每 5 ms 读取 Linux VmHWM，短峰可能漏采。以下为三轮进程峰值与首字节时间，含回环建连，不含设备播放延迟。

| Go KiB | FFmpeg KiB | 五路首字节 ms |
| ---: | ---: | --- |
| 9332 | 54920 | 605.00、604.76、604.86、604.69、604.96 |
| 8724 | 54972 | 611.76、611.49、611.84、611.38、611.42 |
| 8840 | 55108 | 599.56、599.37、599.54、599.77、599.96 |

上表为 6b4cb94 初版，复测用 `GOMAXPROCS=2 GOMEMLIMIT=512MiB PYTHONPATH=scripts/p0:scripts/media python3 -m unittest test_transcode.Transcode.test_sharing`。审查后增加六路全部成功、截断文件重试、等待期间下架及普通 M4A 降档。自 `00bf0a0` 起校验整段包数。2026-12-18 用本轮 Linux 二进制在断网容器中连续执行上述命令三次，每次新进程和空转码缓存，沿用相同输入、软约束与 5 ms 采样间隔。

| 轮次 | Go KiB | FFmpeg KiB | ffprobe KiB | 五路首字节 ms |
| ---: | ---: | ---: | ---: | --- |
| 1 | 10064 | 54876 | 44352 | 602.25、602.45、602.34、602.10、602.00 |
| 2 | 10928 | 54856 | 30312 | 596.62、596.81、597.09、596.92、596.80 |
| 3 | 10140 | 54732 | 41348 | 596.76、596.80、596.96、597.34、597.06 |

每轮同时发起六路，编码开始后一路取消，其余五路与重播字节一致。每轮共一次编码、一次产物探测。首字节含产物校验，不含服务启动时的源文件探测。ffprobe 列仅采样产物进程，其生命周期短，采样值可能低于真实峰值。未同机交替运行旧版，不能用两表差值推算包数校验的独立开销。

## V08 · 外部导入

当前新建 v5 隔离库，不升级旧实验数据。默认关闭，`-relay-port` 仅限同一回环内的隔离服务。端口省略或设为 0 时只提供本地匹配。端口非零时，程序入口读取 `AUDIORELAY_API_KEY` 并传给 AudioRelay 客户端。音频子进程不继承该变量。每次选一项，按成员、标题和候选键记录任务，按指纹去重，每位成员一张实验歌单。仅精确匹配合成标题，音频上限 16 MiB、UTF-8 歌词上限 64 KiB。失败后以原选择重试，过期需重选。

- 真实联调通过。Linux arm64 服务与 amd64 模拟运行的 AudioRelay b7657b5 共用隔离网络。使用[合成插件](../../scripts/relay/synthetic.py)，不接第三方源。准备本地含 Python 3 和 FFmpeg 7.1.6 的实验镜像，构建 Linux 服务后执行 `LAB_IMAGE=easy-p0-lab:local P0_BINARY=tmp/p0-media-arm64 RELAY_IMAGE=ghcr.io/yongchangsong/audiorelay@sha256:11034e0ff70943cfc9766f60f437292bc5ba9fd40191076e68e3c88d0e773b58 ./scripts/relay/check.sh`。镜像须已在本地。两种角色、搜索、清单解析、异步任务、HTTP WAV 和有无 LRC、重启关闭扩展后的文本匹配及歌单顺序通过。
- 模拟故障通过。沿用 V05 测试命令，[回归](../../scripts/media/test_import.py)覆盖候选过期、文件截断、持续运行超时、丢回执、模拟上游丢失任务、服务重启后跨成员复用、指纹不符、重复追加和下架保护。用[受控工具](../../scripts/media/tool_gate.py)暂停下一次指纹校验或编码，确认暂存期间扫描隔离、失败清理、清缓存与下架。未验证外部商业音源、跨主机网络及生产账号。

## V09 · 服务能力契约

以 [v1.json](../../api/openapi/v1.json) 为唯一生成输入。仓内 [Python 生成器](../../scripts/contract/generate.py)仅处理本接口的扁平对象和字符串、整数、布尔字段。P0 Go 生成物（`server/cmd/p0/wire.go`）、[TypeScript](../../admin/contract/wire.ts) 和 [Kotlin](../../android/contract/Wire.kt) 传输类型及客户端读取函数随代码提交，禁止手改。服务端的能力计算、客户端降级、错误提示和各端领域模型保持手写。

从仓库根目录运行。仅修改契约后需要第一行。生成与检查均核对状态码集合、响应引用、v1 历史字段及必填性。响应模式只能直接引用对应对象，不能在引用旁添加约束。新增字段只能可选，名称须以小写英文字母开头，仅含英文字母和数字，避开 Kotlin 硬关键字和 JavaScript 对象原型成员。破坏性改动应另立版本，不能重写旧版本基线来放行。

```sh
python3 scripts/contract/generate.py --write
python3 scripts/contract/generate.py
./scripts/check.sh
```

检查入口会比较生成物，在隔离副本中删除必填字段、更改类型、新增可选字段、制造生成物漂移，再构建并实测 Go 服务。CI 随后运行与本地相同的跨端检查。静态检查无需服务或设备，HTTP 验证使用前面构建的 `server/bin/p0`。

```sh
./scripts/local.sh --contract
./scripts/local.sh --contract --smoke
./scripts/local.sh --contract --android emulator-5584
```

- 默认严格检查 [TypeScript](../../admin/contract/sample.ts) 并编译 [Kotlin](../../android/contract/Sample.kt) 到临时 JAR。加 `--smoke` 后再运行 Node.js 样例。加 `--android` 时编译临时 DEX 并运行两端样例，用 `adb devices` 中的本机模拟器序列号替换示例。
- 入口只选用已有工具。Node.js 使用 22.18 以上的 22.x 或 24+，优先 PATH，再查 fnm 与 CI 缓存。TypeScript 使用 5.9.3，可将该版本发行包解到 `tmp/tools/typescript`（含 `bin/tsc`），或在 PATH 提供 tsc。优先项目目录，版本不符直接失败。CI 先查 RUNNER_TEMP 和 RUNNER_TOOL_CACHE 中的 `typescript-5.9.3.tgz`，缺失或校验失败再下载。所有归档在解压前核对固定 SHA-256。临时 runner 不保证跨任务缓存。
- 要求 java、javac 均为 JDK 21，显式 JAVA_HOME 优先。SDK 依次读取 ANDROID_HOME、ANDROID_SDK_ROOT，未指定时查 macOS 的 Library/Android/sdk 或 Linux 的 Android/Sdk、Android/sdk 及常见系统路径。显式路径无效或缺 Platform 35 时退出。
- Kotlin 接受 2.0.20 起的 2.x 稳定版，复现版本为 2.0.20。可显式指定 KOTLIN_LIB 为 Gradle 8.11.1 发行包的 lib 目录，未指定时优先 PATH 的 kotlinc，再查本地 Gradle 8.11.1 缓存。模拟器验证另需 SDK platform-tools 和 build-tools/35.0.1。
- 只复查 TypeScript 时可运行 `tsc --strict --target es2022 --module esnext --moduleResolution bundler --allowImportingTsExtensions --noEmit admin/contract/*.ts`。

实测 macOS arm64、Python 3.15.2、Go 1.26.12、Node.js 22.23.4、TypeScript 5.9.3、Kotlin 2.0.20、OpenJDK 21.0.13.1（新入口复验用 21.0.5）、D8 8.6.2-dev、ADB 37.0.3 和 Android 15（API 35）模拟器。脚本编译临时 DEX，通过 dalvikvm 和 Android 自带的 org.json 从 10.0.2.2 访问宿主机回环端口，结束后清理设备上的样例。两端核对缺省能力、503 not_ready、恢复、原音、转码和导入开关。用真实响应修改字段后经 HTTP 回放，确认两端忽略未知字段，拒绝缺失必填字段、字段类型错误、非法可选字段、状态码或追踪号不一致的错误响应。服务端回归在 200、503、恢复三个阶段核对追踪与防缓存头。输出顺序为 API 版本、程序版本、原音、转码、导入，失败时输出状态和业务码。

PATH 同时有 ffmpeg 和 ffprobe 时，样例启动 `-sample -jobs 1` 的 Go 服务验证转码开关。CI 在跨端检查前准备这两个工具。本轮本地用离线容器提供音频工具，两端直接读到 `transcode=true`，实际编码另由媒体套件验证。缺少工具时脚本明确提示该场景只做 HTTP 回放。

历史 V09 另用隔离的无界面 Chrome 159.0.8154.108 验证同源读取。使用上述 tsc 命令，将 `--allowImportingTsExtensions --noEmit` 换为 `--rewriteRelativeImportExtensions --outDir tmp/web`。在临时静态页中以模块方式导入 `sample.js` 的 `sample`，将同源 `/v1/info` 转发到 Go 回环端口并保留追踪头。临时移走隔离数据目录后再恢复，`await sample("/v1/info")` 的结果依次为 `v1 p0 false false false`、`503 not_ready`、`v1 p0 false false false`。这项手工验证未纳入 CI。未覆盖 Android 真机和完整应用。

## 正式构建的本地检查环境

已有 Go、sqlc 可放在项目 tmp/tools/go/bin 和 tmp/tools 或使用 PATH。执行 `./scripts/local.sh` 检查工具并创建项目缓存，再用 `./scripts/local.sh ./scripts/check.sh` 和 `./scripts/local.sh sh scripts/checks/race.sh` 分别运行常规与竞态检查。脚本不安装工具。[生成检查](../../scripts/checks/generated.sh)核对各模块上行 SQL 清单（P1 `001`–`007`），在临时副本对照 `platform`、`auth`、`catalogscan` 与 `playhistory` 四个生成目录，失败时在 server 运行 sqlc generate 并审读差异。

P0 隔离检出中的曲库查询历史记录包括来源绑定、扫描批量关联、手工下架、导入任务登记与复用、歌词补全和追加歌单。两模块共享建表输入，仅生成各自用到的模型。FTS、逐行读取及可用性聚合仍使用显式 SQL。隔离副本移除 003 或分别修改两个模块的生成文件均被拒绝，未修改 v5 结构和迁移脚本。

[驱动](../../scripts/p0/linux-drivers.sh)和[检索](../../scripts/p0/linux-search.sh)基准退出时输出已有采样并清理本次临时目录。调用方需在目录外保留标准输出、标准错误和退出码，仅完整三轮且退出码为 0 时采信。[清理回归](../../scripts/checks/test_benchmark_cleanup.py)在 macOS 和 Linux 模拟正常结束、构建失败、测量失败和 TERM 中断，原有文件均保留。强制断电或 SIGKILL 无法触发退出清理。
