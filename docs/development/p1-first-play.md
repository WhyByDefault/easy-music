# P1-14 · 首播与正式构建切换

[#27](https://github.com/yongchangsong/easy-music/issues/27) · [V21、V22](../specs/p1.md) · [P0 去留清单](p0-decision.md#五p0-原型处置清单保留--隔离--淘汰)

## 正式回归

有 FFmpeg 和 ffprobe 的环境可直接运行工程检查。macOS 缺少音频工具时，使用本地 Linux 镜像补跑，合成媒体套件要求零跳过。竞态检查需要系统 C 编译器，发布二进制使用纯 Go SQLite。

```sh
./scripts/local.sh ./scripts/check.sh
./scripts/local.sh sh scripts/checks/race.sh
./scripts/local.sh --media
./scripts/local.sh --contract --smoke
# 使用 adb devices 中的本机模拟器序列号
./scripts/local.sh --contract --android emulator-5586
```

首播专项用 `./scripts/local.sh --media test_first_play`。该用例在临时空库中走真实 HTTP 请求，使用合成 FLAC，校验完整的 206 续传、三个 AAC 档位解码、撤销后拒绝、下架与恢复、重启及脱敏。Go 样例通过 HTTP 读取正式进程的能力说明与权限拒绝。TypeScript 和 Kotlin 样例另读正式服务的 200、401、404、405、503 与恢复响应，并用夹具复验兼容性负例。管理页验收使用临时数据和合成音频，在 `/admin/` 初始化、创建成员、登记扫描、上传并观察逐项结果，再打开曲目详情试听和切档。

浏览器复验使用以下合成样本和同一启动实例。完成页面操作后，用刚创建的成员从正式 API 检索 `BrowserScan`。通过 `GET /v1/audio/{id}` 请求 Range，再用 `If-Range` 续传原音，并切换三个 AAC 档。用 `POST /v1/history/events` 提交播放事件，用 `DELETE /v1/auth/sessions/{id}` 撤销另一设备并检查已缓存的档位。管理员下架和恢复后，保留原数据目录重启，回读账号、曲目、扫描、上传批次和本人事件。

```sh
fixture_root=$(mktemp -d)
mkdir "$fixture_root/data" "$fixture_root/music"
ffmpeg -v error -f lavfi -i sine=frequency=520:duration=12 -c:a flac "$fixture_root/music/BrowserScan.flac"
cp "$fixture_root/music/BrowserScan.flac" "$fixture_root/BrowserCopy.flac"
EASYMUSIC_DATA_DIR="$fixture_root/data" EASYMUSIC_ALLOWED_SOURCE_ROOTS="$fixture_root/music" \
  EASYMUSIC_TRANSCODE_ENABLED=true server/bin/easymusic
```

在 `/admin/` 使用临时数据目录的初始化令牌建号。来源填写 `$fixture_root/music`。批量上传 `BrowserCopy.flac`，预期复用已扫描曲目。实际创建另一首曲目的上传场景由首播自动化覆盖。

## P0 隔离复验

切换前基线为 `404d05bb301b7e0897684b819f6f860f3bae8908`。其完整工作树含旧版程序、原有断言、生成器、旧库与两种驱动。现有 [P0 证据](evidence/)继续对应各自的原始提交。为历史程序提供单独检出和全新的实验数据目录，正式服务拒绝接管 P0 库。

```sh
# 在当前仓库根目录执行，保留独立检出供后续实验。
git worktree add --detach tmp/p0-reference 404d05bb301b7e0897684b819f6f860f3bae8908
cd tmp/p0-reference
# PATH 提供 Go 1.26.12、sqlc v1.31.1、C 编译器和 Python 3。
./scripts/check.sh
sh scripts/checks/race.sh
# 在 PATH 另提供 FFmpeg 和 ffprobe。
P0_BINARY=server/bin/p0 PYTHONPATH=scripts/p0 python3 -m unittest discover -s scripts/media -v
# Node/Kotlin 兼容样例也在历史检出运行，工具版本见该检出的工程入口。
./scripts/local.sh --contract --smoke
```

| P0 测试入口 | 正式替代与仍在隔离检出保留的覆盖 |
| --- | --- |
| `test_bootstrap.py` | 正式 `test_bootstrap.py` 覆盖空目录、配置拒绝、就绪与重启。单样本启动及实验参数保留原回归。 |
| `test_http.py` | 正式平台 HTTP 测试及 `test_bootstrap.py` 覆盖错误码、HEAD、防缓存、追踪和脱敏。模拟成员与实验数据接口沿用原回归。 |
| `test_info.py` 和历史契约 `verify_p0_compat` | 正式样例覆盖能力、503、恢复和权限拒绝。历史跨端样例保留原音开启、转码关闭与开启、AudioRelay 开启三个组合，缺少音频工具时转码开启使用原 HTTP 回放。 |
| `test_drivers.py` | 正式 platform Go 测试覆盖纯 Go SQLite、快照、事务与库版本保护。双驱动、P0 CRUD 和 FTS 对照保留原回归。 |
| `test_history.py` | 正式 `test_events.py` 覆盖成员隔离、冲突、并发和强杀重放；历史删曲竞态与旧接口保留原回归。 |
| `test_search.py` | 正式 `test_member_catalog.py` 覆盖中文、拼音、歌词、模糊查询、分页与状态变化；旧检索评分与十万条样本保留原回归。 |
| `test_audio.py` | 正式 `test_original.py`、原音 Go 测试和 `test_first_play.py` 覆盖真实音频范围、逐字节续传、权限和试听；历史样本页保留原回归。 |
| `test_benchmark.py` | 原测试和 Linux 资源采样保留在隔离检出。正式服务组合负载由 P1-15 验收。 |
| `test_evidence.py` | 原三轮证据校验器保留；正式工程检查继续运行脚本清理回归。 |
| `scripts/media/test_scan.py` | 正式 `test_catalog.py` 覆盖来源边界、增量、坏歌词、空挂载、取消、重启和身份；旧预览 token 与旧目录语义保留原回归。 |
| `scripts/media/test_transcode.py` | 正式 `test_transcode.py`、转码 Go 测试和 `test_first_play.py` 覆盖同档直传、六路共享、产物校验、失败和缓存治理；P0 内存缓存和单样本断言保留原回归。 |
| `TestImportQueueDeadline` | P0 导入入队超时断言保留在隔离检出，执行 `go -C server test ./internal/catalog -run '^TestImportQueueDeadline$' -v`。 |
| `scripts/media/test_import.py` | 整套留在隔离检出，包括上游故障、恢复、暂存与歌单追加。真实 AudioRelay 合成联调见历史工程入口的 V08。 |
| P0 双架构镜像及长期基准 | 在隔离检出使用旧 `scripts/p0/package.sh`、`check_package.py` 与 [实验协议](../specs/benchmark.md)。 |

当前工程检查以 `server/cmd/easymusic` 为唯一服务入口。契约和 sqlc 检查仅生成正式模块；Go 模块图、二进制依赖、正式路由及内嵌资产检查覆盖退役边界。P0 实验脚本入口按上文在固定检出中运行。

## 验收记录

| 场景 | 环境与操作 | 实际与证据 | 判定 |
| --- | --- | --- | --- |
| 首播、撤销、下架及重启 | Linux arm64 断网容器、Go 1.26.12、FFmpeg 7.1.6，空数据目录 | 成员找到扫描和上传产生的两个 ID。Range 与原文件逐字节相符，三个 AAC 档通过解码。撤销设备请求已缓存档位返回 401，正常设备仍可读。下架后搜索无结果、四档返回 410，恢复使用同一 ID；重启读回账号、扫描、上传和成员事件。 | 通过 |
| 内嵌后台与试听 | macOS arm64、Chrome 159 独立会话，内嵌页使用系统字体栈，回环连接 Linux arm64 服务。桌面 1280px、触屏 375px | 页面首次设定管理员、创建成员、扫描、上传复用。原音播放并跳转至 6 秒，切到 AAC 128 后播放并跳转至 4 秒；两种视口已留脱敏截图，375px 无横向溢出。同一实例完成成员 API、下架恢复和重启回读；重启后页面再次可试听。未测播放中的浏览器断网恢复和物理扬声器。 | 通过 |
| 跨端实测 | 本机 Go 1.26.12、Node 22.23.4、TypeScript 5.9.3、Kotlin 2.0.20、JDK 21、Android API 35 模拟器 | Go 样例读到能力 200 与匿名检索 401。Node 和 Kotlin 还读取真实 404、405、目录失联 503 与恢复 200，并拒绝非法响应夹具。后台 TypeScript 检查和 23 项单元测试通过。 | 通过 |
| 干净检出与生成校验 | 复核提交 `fd1a496`，Linux arm64 断网容器，Go 1.26.12、sqlc v1.31.1、FFmpeg 7.1.6 | `./scripts/check.sh` 通过文档、sqlc、三端生成漂移、Go vet/test/build 和 53 项 HTTP 回归，零跳过。实际产物含 `modernc.org/sqlite`，构建记录为 `CGO_ENABLED=0`、`vcs.modified=false`。 | 通过 |
| 竞态复验 | 同一干净检出与断网镜像，GCC 14 | `sh scripts/checks/race.sh` 的 Go 竞态测试和 53 项 HTTP 回归全部通过，零跳过。HTTP 套件耗时 410.095 秒。 | 通过 |
| 历史媒体和契约回归 | 切换前固定版本，Linux arm64 断网容器和 macOS | 原扫描、转码和模拟 AudioRelay 故障的 33 项全部通过。P0 导入队列超时及历史跨端能力样例通过，转码开启使用原回放分支。真实 AudioRelay 联调沿用 V08 历史证据。 | 通过 |

## 只读安全与日志审计

- 复核范围覆盖 Go 服务、OpenAPI、管理端源码与嵌入资源、Android 契约样例、脚本、CI、部署配置及 Git 历史的敏感文件名。检查了账号和设备的权限包装、Cookie 写操作的同源和 CSRF 校验、上传及只读来源的路径边界、FFmpeg 子进程的独立参数与环境、SQL 参数绑定、用户界面文本渲染与日志白名单。
- 运行证据覆盖匿名调用、普通成员访问管理接口、跨站 Cookie 写拒绝、撤销后的热缓存访问及下架。管理员读到的本人事件为空，成员列表和治理审计未出现合成事件标记。采集的拒绝日志可按追踪号关联，只记录路由模板、状态及业务码。首播测试核对账号、密码、凭据、事件标记、路径和检索词均未写入日志。现有启动、鉴权、上传和转码回归补验异常日志与子进程环境。
- 本轮只读审计未发现此次切换引入的高危或严重问题。部署侧使用的真实代理、TLS、外部音源和设备安全存储未部署实测。生产域名的 HTTPS 与 Secure Cookie 仍按[部署说明](../../deploy/README.zh-CN.md)执行。
