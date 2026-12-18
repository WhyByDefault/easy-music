# 部署规划与启动配置

[English](README.md) · [旧版音乐迁移](../docs/guides/migration.zh-CN.md) · [JSON 配置示例](config.example.json) · [环境变量示例](easymusic.env.example)

**本仓库尚未发布镜像或预编译程序。** 本文说明如何从源码启动服务、配置运行环境和隔离存储目录。交付计划见[路线图](../docs/product/roadmap.md)。

## 准备条件

| 需要准备 | 计划用途 |
| --- | --- |
| Linux amd64 或 arm64 主机（当前本地开发亦支持 macOS） | 一个纯 Go 进程（`CGO_ENABLED=0`）对外提供 API 和内嵌管理后台 |
| 本地持久化目录 | SQLite WAL、业务设置、上传、导入和受管元数据。数据库不可放 SMB 或 NFS |
| 只读音乐目录 | 本地收藏或已挂载的 NAS 共享目录，须与数据目录及备份目录相互隔离 |
| 独立可写空间 | 临时文件、有容量限制的转码缓存和备份位置 |
| FFmpeg 与 ffprobe | 计划随容器提供，裸机用户可放到 `PATH` 或通过配置显式指定路径 |

1 核 1 GB 基础运行目标尚未实测。P0 已在 2 核 2 GB Linux arm64 虚拟机完成 20 路 5 分钟单曲原音 WAV 隔离基线（零错误、零网络卡顿），但 1C/1G、多曲轮换、扫描/转码组合负载、原生 amd64 硬件与真实 NAS 仍未验证（见 [P0-12 结项复核](../docs/development/p0-decision.md)），当前不作生产容量承诺。

## 配置优先级与配置表

配置从高到低按 **环境变量 `EASYMUSIC_*` > JSON 配置文件（`-config` 或 `EASYMUSIC_CONFIG`） > 数据库持久化设置 > 内建默认值** 合并：

1. 首轮解析先确定监听地址、数据根目录、数据库路径、目录隔离边界及显式音频工具路径，**校验通过前不创建或修改数据库**。
2. 环境变量和配置文件中的值均为**部署锁定只读项**；未知参数、未知 JSON 字段、未知 `EASYMUSIC_*` 变量、无效端口、不可写目录或解析符号链接后互相重叠/嵌套的路径一律安全失败退出。
3. 敏感配置、原始路径、凭据和查询参数不会写入结构化诊断日志或 HTTP 错误响应。

| 环境变量 | JSON 键 | 库内设置键 | 默认值 | 锁定规则与说明 |
| --- | --- | --- | --- | --- |
| `EASYMUSIC_CONFIG`（或 `-config`） | — | — | 空 | 可选 JSON 配置文件路径；`-config` 优先于 `EASYMUSIC_CONFIG` |
| `EASYMUSIC_LISTEN_HOST` | `listenHost` | — | `127.0.0.1` | 部署锁定；合法 IP 或 `localhost` |
| `EASYMUSIC_PORT` | `port` | — | `8080` | 部署锁定；`0`–`65535`，`0` 表示系统分配临时端口 |
| `EASYMUSIC_DATA_DIR` | `dataDir` | — | **必填** | 部署锁定；须为已存在且可写的本地目录 |
| `EASYMUSIC_DB_PATH` | `dbPath` | — | `<dataDir>/easymusic.db` | 部署锁定；普通文件路径，父目录须为可写本地文件系统，拒绝符号链接 |
| `EASYMUSIC_ALLOWED_SOURCE_ROOTS` | `allowedSourceRoots` | — | `[]` | 部署锁定；环境变量在 Unix 下用 `:` 分隔，须存在且与数据/数据库/备份目录互不嵌套 |
| `EASYMUSIC_BACKUP_DIR` | `backupDir` | — | 空 | 部署锁定；若配置，须存在、可写且与数据/数据库/来源目录隔离 |
| `EASYMUSIC_CACHE_DIR` | `cacheDir` | — | `<dataDir>/cache` | 部署锁定；自定义外部路径时须存在、可写且不与来源/备份重叠 |
| `EASYMUSIC_TEMP_DIR` | `tempDir` | — | `<dataDir>/temp` | 部署锁定；自定义外部路径时须存在、可写且不与来源/备份/缓存重叠 |
| `EASYMUSIC_FFMPEG_PATH` | `ffmpegPath` | — | `ffmpeg` | 部署锁定；显式指定时启动阶段即通过 `LookPath` 核验可执行 |
| `EASYMUSIC_FFPROBE_PATH` | `ffprobePath` | — | `ffprobe` | 部署锁定；显式指定时启动阶段即通过 `LookPath` 核验可执行 |
| `EASYMUSIC_LOG_LEVEL` | `logLevel` | — | `info` | 部署锁定；`debug`、`info`、`warn`、`error` |
| `EASYMUSIC_SHUTDOWN_TIMEOUT_SECONDS` | `shutdownTimeoutSeconds` | — | `10` | 部署锁定；优雅退出收尾超时（`1`–`300` 秒） |
| `EASYMUSIC_BOOTSTRAP_TOKEN` | — | — | 空 | 部署锁定、敏感脱敏；仅环境变量注入的一次性初始化令牌（≥ 24 字符），严禁写入配置文件或日志 |
| `EASYMUSIC_BOOTSTRAP_TOKEN_FILE` | `bootstrapTokenFile` | — | 空 | 部署锁定、敏感脱敏；仅所有者可读（如 `0600`）的初始化令牌文件路径；与上项均未配置时，空库首次启动将在 `<dataDir>/bootstrap.token` 原子生成 `0600` 令牌并在初始化成功后删除 |
| `EASYMUSIC_COOKIE_SECURE` | `cookieSecure` | — | `auto` | 部署锁定；`auto`（TLS 时启用）、`always`（HTTPS 反代后推荐显式开启）、`never` |
| `EASYMUSIC_TRANSCODE_ENABLED` | `transcodeEnabled` | `transcode.enabled` | `false` | 可变（env/file 设置时锁定）；布尔值 |
| `EASYMUSIC_TRANSCODE_MAX_JOBS` | `transcodeMaxJobs` | `transcode.max_jobs` | 按 `GOMAXPROCS` 动态默认（`1`–`4`） | 可变（env/file 设置时锁定）；配置范围 `0`–`8`，运行期有效并发不超过当前 CPU 配额 |
| `EASYMUSIC_TRANSCODE_CACHE_MAX_BYTES` | `transcodeCacheMaxBytes` | `transcode.cache_max_bytes` | `536870912`（512 MiB） | 可变（env/file 设置时锁定）；非负整数 |
| `EASYMUSIC_DEFAULT_QUALITY` | `defaultQuality` | `streaming.default_quality` | `original` | 可变（env/file 设置时锁定）；`original`、`256`、`128`、`64` |
| `EASYMUSIC_SCAN_MAX_CONCURRENCY` | `scanMaxConcurrency` | `scan.max_concurrency` | `2` | 可变（env/file 设置时锁定）；`1`–`8` |

## 本地文件系统核验边界

SQLite WAL 依赖同主机本地文件锁。服务启动时会自动拒绝已识别的网络文件系统：
- **Linux**：自动检测并拒绝 `NFS`、`SMB`/`SMB2`、`CIFS`、`NCP`、`AFS`。
- **macOS**：自动检测并拒绝 `nfs`、`smbfs`、`cifs`、`afpfs`、`webdav`、`ftp`。
- **无法自动判定的挂载**：经由 FUSE、容器卷驱动隐藏底层介质的网络盘，或非 Linux/macOS 平台，程序无法可靠识别。部署者须在上线前人工核对 `EASYMUSIC_DATA_DIR` 与 `EASYMUSIC_DB_PATH` 均挂载在宿主机本地存储上。

## 构建、首次就绪与重启命令

在仓库根目录执行纯 Go 构建并从空目录启动（示例使用隔离临时目录，不触碰真实数据）：

```sh
# 1. 纯 Go 构建（不依赖 C 编译器与 CGO）
(cd server && CGO_ENABLED=0 go build -trimpath -o bin/easymusic ./cmd/easymusic)

# 2. 从空目录首次启动（方式 A：环境变量）
DATA_DIR="$(mktemp -d)"
EASYMUSIC_DATA_DIR="$DATA_DIR" EASYMUSIC_PORT=8080 server/bin/easymusic

# 或使用配置文件启动（方式 B：复制 deploy/config.example.json 并替换真实目录）
# server/bin/easymusic -config /path/to/config.json
```

服务就绪后会在标准输出首行打印实际监听地址（如 `127.0.0.1:8080`），并在标准错误输出 JSON 结构化诊断日志。另开终端检查就绪与能力响应：

```sh
curl -i http://127.0.0.1:8080/v1/health
curl -i http://127.0.0.1:8080/v1/info
```

向进程发送 `Ctrl+C`（`SIGINT`）或 `SIGTERM` 将停止接收新请求、限时收尾并释放端口。保持相同 `DATA_DIR` 再次执行启动命令即可无损重启复用既有数据库（不会重建库结构，且会拒绝接管 P0 实验库、未知库或更高版本数据库）。

## 账号、备份与恢复说明

首次部署须凭部署者持有的一次性初始化令牌（`EASYMUSIC_BOOTSTRAP_TOKEN`、`EASYMUSIC_BOOTSTRAP_TOKEN_FILE` 或空库首次启动在 `<dataDir>/bootstrap.token` 自动生成的 `0600` 令牌）调用 `POST /v1/bootstrap/admin` 建立唯一初始管理员，成功后初始化通道永久锁定且自动生成的令牌文件会被删除。其后只允许管理员建号，无自由注册或邀请通道，密码统一使用 Argon2id 存储；HTTPS 反向代理部署建议显式设置 `EASYMUSIC_COOKIE_SECURE=always`。AudioRelay 可选（P1 阶段关闭全部外部能力）。设计上不需要独立数据库、官方账号或遥测服务。程序更新由部署者控制。

管理员可用 `/v1/admin/members` 建号和查看成员，按成员 ID 执行启停、重置密码和设备撤销。`/v1/auth/sessions` 提供本人设备管理，`POST /v1/auth/password` 校验当前密码，保留当前设备的原绝对到期时间并换发凭据。账号停用与密码重置会使目标账号在所有设备上退出，重新启用后须重新登录。接口与分页说明见[成员治理规格](../docs/specs/p1/s2-identity.md#p1-04-成员治理接口)。

默认备份包含数据库、业务配置、封面、歌词和元数据。完整备份再加受管上传和导入音频。只读来源和部署密钥另行保管。正式升级前会在隔离快照目录原子生成升级前快照并核验完整性；任何实际持久数据迁移或覆盖恢复前，须先列出影响与回滚步骤并经人工深审。

## 扫描只读曲库

设置 `EASYMUSIC_ALLOWED_SOURCE_ROOTS` 或 `allowedSourceRoots` 后，管理员可通过 [曲库 API](../api/openapi/README.md#正式曲库扫描) 登记来源。将挂载设置为只读，并在 `PATH` 提供支持可寻址文件描述符输入的 FFmpeg 与 ffprobe。使用固定的小文件作为可选挂载探针。扫描识别 FLAC、ALAC、MP3 和 AAC，读取同名 `.lrc`、`.png`、`.jpg`、`.jpeg` 配套文件。来源失联或空挂载时保留既有副本，请核实挂载后重试。

正式库 v3 增加来源、扫描任务、曲目、副本及封面表。升级前核对快照目录及剩余空间。回滚需停服并用升级前 v2 快照配对上一版程序，升级后的写入需另行保全。现有实例升级须先人工审核。

## 批量上传受管音频

管理员可通过[批量上传接口](../api/openapi/README.md#正式批量上传)提交音频并逐项查看结果。服务将文件保存在 `<dataDir>/uploads`。数据库不可放在该目录内，缓存、临时文件、备份位置和只读曲库须与它隔离。恢复完整备份时，将受管音频与对应的数据库快照一并还原。

已有受管副本暂不可用而返回 `item_unavailable` 时，先恢复对该副本的访问，再用原批次和条目标识重新提交失败项。

## 同源内嵌管理后台与正式库 v7 升级

- **内嵌管理后台入口**：管理后台静态资源在构建期随 `easymusic` 纯 Go 二进制内嵌，无需部署独立前端进程或加载外部 CDN。启动服务后直接访问同源路径 `/admin/`（`/admin` 返回 `307` 重定向至 `/admin/`）即可完成首次初始化、登录、成员治理、治理审计与本人设备管理。后台通过同源 `HttpOnly` 会话 Cookie（`em_session`、`em_refresh`）与双提交 `em_csrf` / `X-CSRF-Token` 通信，HTTPS 反向代理后须配置 `EASYMUSIC_COOKIE_SECURE=always` 并透传原始 `Host` 与协议头。
- **正式库 v6→v7（`007_play_events`）升级与回退**：v7 新增 `member_play_events` 与 `catalog_track_delist_windows` 两张表，并在升级事务中从既有 `catalog_track_overrides` 回填历史下架状态；升级后由 `catalogscan` 在下架/恢复写事务中显式维护窗口、`playhistory` 仅只读核验，不改动已有曲目、副本与身份记录。升级前会自动生成并校验 v6 原子快照（`0600`）。回退时须停服并另存当前 v7 数据库快照，使用旧版服务配对升级前 v6 快照（或在隔离核验后对停服库执行 `007_play_events.down.sql`）；升级后新增的播放事件与下架窗口不会出现在 v6 快照中。现有生产实例升级前须人工审核。
