# P1-16 · P1 结项裁决

**裁决：维护者接受已知偏差，P1 结项，批准进入 P2 准备阶段。** 功能候选基线为 `0b35b28`，包含转码排队取消和 V20 快速切档修复，以及容器全量补验。维护者明确接受现有风险、停止长时间测试并要求结束 P1。V23 保留 0/3 完整轮次、空闲 RSS 超标及一次内部写失败未归因的原判定。远端 CI 未运行，按本次结项决定作为阶段门禁例外记录。相关成果目前保存在本地提交，远端代码同步状态另行核对。

[任务 #29](https://github.com/yongchangsong/easy-music/issues/29) · [V24 退出条件](../specs/p1.md#further-notes--执行和退出) · [已回填的迁移矩阵](../product/feature-matrix.md) · [阶段路线图](../product/roadmap.md)

## 证据索引

每行的提交均包含在最终基线。环境简写为 **本机**（macOS arm64）、**容器**（断网 Linux arm64，FFmpeg/ffprobe 7.1.6）、**设备样例**（Android 15 API 35 模拟器）。历史工具版本与完整命令见对应证据链接。通过项限表中实测范围，最终基线复跑结果另列在下节。

前 15 张任务卡均未找到对应的远端 `check.yml` 运行证据。#19、#20–#22 对应的 [PR #30](https://github.com/yongchangsong/easy-music/pull/30) 和 [PR #31](https://github.com/yongchangsong/easy-music/pull/31) 无检查记录。复核时 `check.yml` 为 `disabled_manually`，基线 SHA 无 Actions 运行记录。历史自动检查通过的提交早于 P1 实现。#19 仍开放，合并和验收依据见 PR #30。#28 已关闭，性能判定以原始采样为准。见 [Actions 记录](https://github.com/yongchangsong/easy-music/actions/workflows/check.yml)。

| 验收与历史提交 | 环境、入口、实际结果和留证 | 判定 |
| --- | --- | --- |
| V01 · #14 · `e2f5a7f` | 本机，`test_bootstrap.py`。空库、就绪 200→503→200、配置优先级、优雅退出与同端口重启通过。 [任务记录](https://github.com/yongchangsong/easy-music/issues/14#issuecomment-7841133141) | 通过 |
| V02 · #14 · `e2f5a7f` | 本机隔离 SQLite，`go test -race ./internal/platform`、`test_bootstrap.py`。纯 Go 驱动、取消与回压、升级前快照、拒写 P0/高版本库、强杀后 200 条已提交记录及完整性通过。 [工程记录](README.md#p1-01--正式服务启动与存储恢复) | 通过 |
| V03 · #15 · `fbf8b99` | 本机及设备样例，`./scripts/local.sh --contract --android <serial>` 与契约单测。三端生成和兼容负例通过，Node 与 Kotlin 42 组实测比对一致，复杂分页和批量使用隔离夹具。 [任务记录](https://github.com/yongchangsong/easy-music/issues/15#issuecomment-7842306334) | 通过 |
| V04 · #16 · `33e9d05` | 本机，`test_auth.py` 和认证竞态检查。并发初始化仅一次成功，重启后拒绝重放，无注册或邀请接口，脱敏扫描通过。 [任务记录](https://github.com/yongchangsong/easy-music/issues/16#issuecomment-7843435069) | 通过 |
| V05 · #17 · `c857f27` | 本机，`test_members.py`。建号、分页、角色拒绝、停用、重置令旧会话失效，最后管理员保护通过。 [任务记录](https://github.com/yongchangsong/easy-music/issues/17#issuecomment-7844080718) | 通过 |
| V06 · #17 · `c857f27` | 同一环境和入口，Cookie 与 Bearer 改密、续期与撤销竞争、退出、重启后失效通过。 [工程记录](README.md#p1-04--管理成员密码和设备会话) | 通过 |
| V07 · #18 · `fcaf218` | 容器，`./scripts/local.sh --media test_catalog` 及竞态版。多来源副本、全量增量一致、改名改标签保留 ID、取消与强杀续跑通过。 [任务记录](https://github.com/yongchangsong/easy-music/issues/18#issuecomment-7845214338) | 通过 |
| V08 · #18 · `fcaf218` | 同一环境和入口，多艺人、碟序、封面回读、逐字歌词与坏歌词降级通过。 [工程记录](README.md#p1-05--扫描多来源曲库并提取元数据) | 通过 |
| V09 · #19 · `bb9b811`、`965a502`，合并 `015c2f2` | 本机及容器，`test_catalog.py` 9 项竞态版通过。断挂与坏文件保留原关联，确认缺失和手工下架分别裁决，过期确认被拒绝，恢复复用原 ID。 [PR 验收](https://github.com/yongchangsong/easy-music/pull/30) | 通过 |
| V10 · #20 · `061eeea`，合并 `b5ac57c` | 容器，`./scripts/local.sh --media test_uploads`。混合批次逐项回读，失败后原批次重试，暂存及发布时强杀后无半成品，原文件保护通过。 [任务记录](https://github.com/yongchangsong/easy-music/issues/20#issuecomment-7847275972) | 通过 |
| V11 · #21 · `061eeea`，合并 `b5ac57c` | 容器，`test_member_catalog.py`、`bench_member_catalog.py`。五类浏览首中末页无漏重，隐藏曲目、封面与关联资源受保护。 [复现和采样](member-search.md#整改复验) | 通过 |
| V12 · #21 · `061eeea`，合并 `b5ac57c` | 容器与 2 核 / 2 GiB 限额，沿用 V11 入口。拼音、歌词、多词、模糊上限和深分页通过。520 首三轮 1,800 次计时请求无误，超时后正常查询可用。 [任务记录](https://github.com/yongchangsong/easy-music/issues/21#issuecomment-7847276153) | 通过 |
| V13 · #22 · `061eeea`，合并 `b5ac57c` | 容器，`./scripts/local.sh --media test_original`。HEAD、范围、越界、条件续传、多副本切换与中断诊断通过，慢读 21,476,543 字节摘要一致。 [任务记录](https://github.com/yongchangsong/easy-music/issues/22#issuecomment-7847274933) | 通过 |
| V14 · #23 · `d11a90b` | 本机及容器，`go test -race ./internal/streaming/...`、`./scripts/local.sh --media test_transcode`。历史三档解码、同档六路共享、失败重试通过。结项基线复现取消后误报队列繁忙，后续修复已复验。 [任务记录](https://github.com/yongchangsong/easy-music/issues/23#issuecomment-7849141873) | 通过（排队名额回收已复验） |
| V15 · #23 · `d11a90b` | 同一环境和入口，重启复用、LRU、超大单项、清理代际与已打开读取保护通过。 [工程记录](README.md#p1-10--并发共享-aac-转码与磁盘缓存) | 通过 |
| V16 · #24 · `d11a90b` | 本机，`test_events.py`、`go test -race ./internal/playhistory/...`。本人事件分页、重复去重、冲突整批回滚、下架窗及强杀后已提交事件一致通过。 [任务记录](https://github.com/yongchangsong/easy-music/issues/24#issuecomment-7849143147) | 通过 |
| V17 · #25 · `d11a90b`，补证 `fd1a496` | 本机，`npm --prefix admin run typecheck`、`npm --prefix admin test`、`test_admin_ui.py`。内嵌离线资源与权限清屏回归通过，V21 Chrome 补证空库页面初始化、登录和建号。#25 在桌面 1280×800 和手机视口 375×812 验证错令牌、错密、刷新、中英文、Tab 顺序和长文本换行。最终基线复跑了 API 和管理端测试。 [任务记录](https://github.com/yongchangsong/easy-music/issues/25#issuecomment-7849144789) · [浏览器记录](p1-first-play.md#验收记录) | 通过（历史浏览器与最终基线自动回归） |
| V18 · #25 · `d11a90b`，补证 `fd1a496`、`cd0ebcc` | 桌面建号，手机视口重置、停用、重新启用与撤销设备。第二浏览器回读旧会话 401、新登录 200。并发读取时被撤销设备 200→401，保留设备继续 200，随后改密回读通过。普通成员进入后台被拒，成员列表无私人字段。[历史记录](https://github.com/yongchangsong/easy-music/issues/25#issuecomment-7849144789) · [本轮浏览器复验](#浏览器复验) | 通过 |
| V19 · #26 · `404d05b`，补证 `fd1a496`、`cd0ebcc` | 两来源登记、全量与增量、离页续看、取消重试、失联提示、旧空目录确认 409 均实测。原批次暂时失联项恢复为重复复用，已成功项回执一致。桌面与手机视口实测下架恢复，回读原 ID。[历史记录](https://github.com/yongchangsong/easy-music/issues/26#issuecomment-7857816304) · [本轮浏览器复验](#浏览器复验) | 通过 |
| V20 · #26 · `404d05b`，补证 `fd1a496`、`cd0ebcc` | 拼音、歌词、实际 AAC、触控拖动、503 后重试、诊断追踪、转码配置与在读清缓存通过。详情慢响应期间立即选择 AAC 128 与正常重试已修复复验，页面档位、播放请求和响应一致。[本轮浏览器复验](#浏览器复验) | 通过（快速切档已修复复验） |
| V21 · #27 · `fd1a496`，记录 `533e655` | 容器、Chrome 159 与设备样例，`./scripts/local.sh --media test_first_play` 与同库内嵌页面操作。空库收录、续传、三档解码、撤销、下架恢复和重启回读通过。 [命令及记录](p1-first-play.md#正式回归) · [任务记录](https://github.com/yongchangsong/easy-music/issues/27#issuecomment-7858677124) | 通过 |
| V22 · #27 · `fd1a496`，记录 `533e655` | 容器干净检出，`./scripts/check.sh` 与 `sh scripts/checks/race.sh` 各有 53 项 HTTP、零跳过的历史记录。纯 Go SQLite，P0 在 `404d05b` 隔离检出，历史媒体测试 33 项通过。 [构建和历史对照](p1-first-play.md#p0-隔离复验) | 通过（正式产物与历史隔离） |
| V23 · #28 · `f1a7102`，记录 `2f975e5` | 断网容器、2 核 / 2 GiB 硬配额，`./scripts/p1/bench-load.sh tmp/v23-run`。正式执行退出 137，完整轮次 0。短测完成重叠与强杀回读，首轮空闲 RSS 超预算。 [协议、命令与原始证据索引](p1-load.md) | 未验证（三轮）；空闲 RSS 失败 |

## 最终基线复跑

在干净检出使用 Go 1.26.12、sqlc v1.31.1、Python 3.13.5、FFmpeg/ffprobe 7.1.6 和本地 `easy-p0-lab:local` Linux arm64 镜像。只在回环、隔离 SQLite、虚构账号和合成音频上操作。宿主机管理端和跨端契约复验使用 Node 22.23.4、TypeScript 5.9.3、JDK 21、Kotlin 2.0.20 和 API 35 模拟器。原始命令输出和退出码留在本地忽略目录 `tmp/p1-29/`。

| 场景与预期 | 复现入口 | 实际与日志 |
| --- | --- | --- |
| 从空库收录、续传和四档可用性一致 | `./scripts/local.sh --media test_first_play` | 1 项通过、零跳过。读到两个独立曲目 ID，206 两段拼接与源文件一致，三个 AAC 档可解码。第二设备被撤销后命中热缓存仍返回 401，手工下架时四档均返回 410；恢复使用同一 ID。重启读回账号、曲目、扫描、上传批次和本人事件。见 `first-play.log`。 |
| 越权与拒绝边界 | `./scripts/check.sh` 中的 `test_auth.py`、`test_members.py`、`test_admin_ui.py` 及首播专项 | 并发唯一初始化、重启拒绝重放、普通成员管理域 403、Cookie 同源与 CSRF 拒绝、旧凭据失效，以及管理员本人事件回读为空均通过。见 `linux-check.log`。 |
| 文件保护和已提交数据一致性 | `./scripts/check.sh` 中的 `test_bootstrap.py`、`test_catalog.py`、`test_uploads.py`、`test_original.py`、`test_events.py` | P0/高版本库拒写、空挂载保留、扫描续跑、上传暂存与发布中断、原音截断后重试、事件强杀后逐项回读和重放均通过。见 `linux-check.log`。 |
| 契约生成和实际响应 | `./scripts/local.sh --contract --android emulator-5586` | Node 和 Android 样例对齐 Go 服务能力、匿名检索 401、404/405、503 和恢复响应，以及复杂夹具的分页、批量和媒体响应。见 `contract-android-5586.log`。 |
| 管理端独立校验 | `npm --prefix admin run typecheck`、`npm --prefix admin test` | Node 22.23.4 下类型检查通过，23 项单测通过。使用默认 Node 20 的初次单测失败，按工程入口切到 Node 22 后复验通过。见 `admin.log`。 |
| 全量入口与转码队列 | `./scripts/check.sh`，另运行 `go -C server test -count=40 ./internal/streaming/transcode -run '^TestConcurrencyLimitBoundedWaitingAndCancelReleasesSlot$'` | 全量首轮在该用例失败。复跑全量入口退出 0，53 项正式 HTTP 回归通过、零跳过，构建记录为 `CGO_ENABLED=0`、`vcs.modified=false`。转码包单项重复 40 次有 25 次报 `job4 failed: 转码队列繁忙`。取消响应可以先于后台任务移除排队项，新曲目此时可能仍被拒绝。见 `linux-check-first.log`、`transcode-queue.log`、[服务实现](../../server/internal/streaming/transcode/service.go)。 |

### V14 · 排队取消修复复验

本次修复基于本地 `0d8aefa`。结项基线的 25/40 失败记录保留在上表。修复后，仍在排队的任务由最后一个等待者在返回取消前释放排队名额。已经获授的编码槽位由工作协程归还。还有等待者时，共享任务继续执行。参见[音频交付资源控制](../architecture/streaming.md#资源控制)。

在断网 Linux arm64 容器，以 Go 1.26.12、FFmpeg/ffprobe 7.1.6 复验。输出保存在本地 `tmp/p1-29-queue/special-race-http.log` 和 `tmp/p1-29-queue/check.log`。V23 长测沿用已有记录，裁决仍为暂停补验。

- `go -C server test -count=40 ./internal/streaming/transcode -run '^TestConcurrencyLimitBoundedWaitingAndCancelReleasesSlot$'` 重复 40 次全部通过。
- `go -C server test -race -count=1 ./internal/streaming/...` 的原音和转码包均通过。
- 使用 `go build -race` 构建正式服务并运行 `python3 -m unittest -v test_transcode test_first_play`，6 项真实 HTTP 回归通过，零跳过。覆盖六路同档共享、独立取消、跨曲排队、缓存清理和首播重启。
- `./scripts/check.sh` 通过，53 项正式 HTTP 回归零跳过。

### 只读脱敏复核

按 [#27 的审计范围](p1-first-play.md#只读安全与日志审计)复核正式路由组的角色保护、本人事件隔离、路径与文件描述符、媒体进程环境、管理端 Cookie/CSRF 与静态资源安全头、部署示例、凭据忽略规则及 Git 历史的敏感文件名。管理端浏览器存储使用语言和扫描任务标识。Android 仓内当前是契约样例，安全凭据存储由后续应用验收。真实 TLS 和反向代理归入部署环境补验。

对比 `fd1a496` 至最终基线，生产日志新增关机时的单写者计数与等待时长，字段为数值。[日志实现](../../server/internal/platform/logger.go)保留路由模板、固定业务码和追踪号。首播及鉴权回归在隔离日志、响应和适用的库文件中检查合成凭据、账号、查询词、路径、个人事件标记，泄漏命中为零。首播拒绝响应的 HTTP 状态和追踪号与正文一致。

## 浏览器复验

基线 `cd0ebcc025f1343d127a471ec4fb54a774e15dab`。使用 Chrome 159.0.8154.108 无头独立会话、桌面 1280×800 和触控手机视口 375×812，多个独立 Cookie 上下文模拟第二设备。以本机回环连接 Linux arm64 容器内的正式纯 Go 服务（Go 1.26.12、FFmpeg/ffprobe 7.1.6），使用隔离 SQLite、虚构账号和合成 FLAC/LRC。浏览器操作真实页面，本人状态、密码变更和媒体字节另经同源 HTTP 回读。

- **V18 通过。** 桌面建号，手机视口重置密码、取消停用、确认停用及重新启用。第二浏览器旧密码和旧会话返回 401，新密码登录返回 200。两设备同时读取本人接口时，撤销目标设备看到 200→401，另一设备持续返回 200。该设备随后改密并验证新旧密码。普通成员访问后台诊断返回 403，页面进入拒绝状态。 [撤销截图](evidence/p1-v18-v20-browser/v18-concurrent-revoke.png)
- **V19 通过。** 两个只读来源从页面登记并全量扫描。增量任务离页后返回同一任务，取消后重试完成。模拟探针失联，再恢复探针并暂移合成音频，产生疑似空目录。打开确认框后恢复文件，确认返回 409，原副本仍在。混合上传显示重复和无效音频的逐项结果。另将合成受管副本暂移，从原批次恢复失败项为重复复用，已成功项回执一致。桌面和手机视口均验证下架确认与恢复，桌面回读下架后搜索隐藏、音频 410、恢复沿用原 ID。 [过期确认截图](evidence/p1-v18-v20-browser/v19-empty-confirm-stale.png) · [同批重试截图](evidence/p1-v18-v20-browser/v19-transient-upload-recovered.png)
- **V20 主流程通过。** 桌面按拼音、手机视口按歌词找到同一曲目。音频响应为 206、`X-Quality: aac_128`，触控拖动至 13.56 秒。来源文件暂时失联时页面显示不可播，503 的追踪号与诊断及服务日志一致，恢复文件后通过页面重试成功。概览显示采样时间、异常来源、转码已开启、配置与有效上限 1/1、缓存占用和部署锁定。桌面取消清理后条目数不变，确认清理后归零。手机视口的限速音频请求跨清理继续读完 8,758,880 字节，SHA-256 与清理前一致。 [触控拖动截图](evidence/p1-v18-v20-browser/v20-mobile-native-seek.png) · [概览截图](evidence/p1-v18-v20-browser/v20-desktop-diagnostics.png) · [追踪截图](evidence/p1-v18-v20-browser/v20-matched-trace.png)
- **V20 快速切档失败。** 给曲目可用性和副本详情响应增加约 700 ms 延迟。打开详情后立即选 AAC 128，待详情返回，按钮仍高亮 AAC 128，播放器却请求并展示原音。重新点选 AAC 128 后恢复一致。此问题随后已修复并复验。 [档位不一致截图](evidence/p1-v18-v20-browser/v20-early-quality-mismatch.png)

[结构化证据与截图摘要](evidence/p1-v18-v20-browser/observations.json)仅保留合成场景数据、必要状态码和可关联的追踪号。服务日志扫描测试账号、口令标记、凭据头标记、测试路径和查询词，命中为零。`./scripts/check.sh` 通过，53 项 HTTP 回归零跳过。V23 长测本轮未重跑。

## 性能偏差

| 项目 | 已有采样 | 处置 |
| --- | --- | --- |
| 空闲 RSS | 第一轮 60 样本，P95 **82.776 MB**、峰值 82.907 MB。目标 50 MB，P95 多 32.776 MB。 | 服务端维护者在相同空闲窗口、配额、预填库及采样方式下定位并复测。预算变化交维护者确认。 |
| 启动、浏览与查询 | 第一轮空库/预填库 164.752/120.532 ms。浏览首、中、末页 P95 为 0.781/0.309/0.290 ms，高频全文为 1.246/1.171/1.063 ms。 | 首轮这些分项达到参考值。随三轮补验复采。 |
| 常规 RSS、20 路和组合负载 | 正式运行在首轮单路阶段中止，0/3 轮。短测 20 路共同稳定区间 27.42 秒，同刻服务与 FFmpeg RSS 采样峰值 336.486 MB。组合进程有一次内部写失败，聚合计数无法归因，已确认事件强杀后全部读回。 | 性能负责人补足协议时长，保留错误、锁等待、WAL、资源和逐项回读。进一步区分写失败的来源。 |

[正式采样与短时功能记录](p1-load.md#本次执行)保留原结果和命令。复核读取了原始正式与短测目录的退出码（137、0）及证据文件。完整三轮预计至少 48 分钟，前一轮由维护者要求停止。此次沿用该执行安排。

## 未验证环境

| 环境 | 后续承接 |
| --- | --- |
| 远端 `ubuntu-latest` 正式检查与竞态任务 | P1 阶段维护者在授权后对最终 `main` SHA 触发工作流，在对应的干净检出运行 `python3 scripts/checks/gate.py` 确认通过，并记录运行链接。 |
| 真机浏览器、真实 HTTPS 反向代理与 Secure Cookie | Web 管理端与部署维护者验证真机和代理会话。手机证据为 Chrome 触屏视口，第二设备为隔离浏览器上下文。 |
| Android 真机、媒体后台/锁屏、设备凭据存储和断网恢复 | P2 Android 负责人在应用存在后执行。当前 API 35 记录覆盖 Kotlin 读取器。 |
| 真实 NAS、物理掉电、原生 Linux amd64、实际云主机、生产库或获准的旧库副本 | 部署与数据维护者依 P3/P5 环境安排验证实际 I/O、代理和冷恢复。2 核 / 2 GiB 容器是本阶段有硬配额的模拟环境。数据迁移与旧服务切换另走人工审核。 |
| AudioRelay 生产或跨主机链路、1 核 / 1 GB、4 核 / 4 GB、十万和三十万首 | 按 P3 替代和后续容量验收执行。P0 合成联调及本阶段库规模保留各自证据。 |

## Android 交接样例

交接基线使用 [OpenAPI v1](../../api/openapi/v1.json)、[兼容性底线](../../api/openapi/v1.baseline.json)、[Kotlin 生成类型](../../android/contract/Wire.kt)和[客户端边界](../architecture/clients.md)。用虚构账号和独立合成曲库。宿主机在回环启动正式二进制，按照[首播步骤](p1-first-play.md#正式回归)初始化、建两个普通成员并收录长短样本。API 35 模拟器指向宿主机 `10.0.2.2`，设备环境记录系统、构建 SHA 和网络条件。建立一个成员的「手机」「平板」两个会话，再为另一成员建立第三个会话。样例的类型消费入口是 [Sample.kt](../../android/contract/Sample.kt)。

1. **能力与错误。** 读取 `GET /v1/health` 和 `GET /v1/info`。以 `apiVersion` 和能力启用入口，缺失可选能力按关闭处理，允许新增字段。失败响应核对 HTTP 状态、业务 `code`、`detail` 及与 `X-Request-Id` 一致的追踪号。
2. **身份与设备。** `POST /v1/auth/login` 用 `transport: "bearer"` 和各自 `deviceName` 登录。以 `GET /v1/auth/me` 与 `GET /v1/auth/sessions` 核对身份和会话。`POST /v1/auth/refresh` 成功后原子保存旋转后的凭据，用 `DELETE /v1/auth/sessions/{sessionId}` 撤销平板。预期平板原音与热缓存请求均 401，手机仍可访问。切换成员后核对屏幕和本地数据归属，记录权限失效和重连表现。字段、方法与错误响应见 [OpenAPI v1](../../api/openapi/v1.json)。
3. **找曲与播放。** 用 `GET /v1/catalog/search` 及 `GET /v1/catalog/tracks` 获取曲目 ID 和不透明游标。收到 `stale_cursor` 从第一页重读。对 `GET /v1/audio/{id}` 先读 `Range: bytes=0-511`，再用 `Range: bytes=512-` 加原强 `ETag` 的 `If-Range`。校验 206 的范围和总长再追加。收到完整 200 覆盖旧片段。收到 503 保留片段等待重试。按实际 `X-Quality` 展示档位。下架时处理 410，恢复后核对同一 ID。见 [串流契约](../../api/openapi/README.md#正式音频读取与转码)。
4. **本人事件。** `POST /v1/history/events` 用固定 `eventId`、曲目 ID 和 ISO 8601 UTC 的 `playedAt` 提交，模拟丢回执后原样重放。应返回去重结果，异载荷 409 时整批回滚。通过 `GET /v1/history/events` 回读本人记录，另一成员查询应无该事件。服务端接收能力已验，设备端有效播放判定、离线队列和按账号隔离由 P2/P3 验收。见 [事件契约](../../api/openapi/README.md#正式播放事件)。

## 最小复验与责任

1. **Web 管理端负责人**保留 V20 快速切档回归，后续变更继续核对慢响应期间选档和正常试听重试。
2. **性能负责人和阶段维护者**在含排队修复的候选提交上确认长测窗口，按 [V23](p1-load.md#复现)完成三轮及原始采样，复核 50 MB 空闲 P95 偏差与内部写失败。保留准则版本、原始样本、退出码、命中和错误、叠加完成数及强杀回读。
3. **阶段维护者**在最终候选 SHA 对照本表和迁移矩阵复验，运行常规、竞态、契约及获授权的远端检查。证据齐备后重做 V24 裁决。**Android 负责人**在确认进入 P2 后接手上述设备样例，着重核对账号隔离、播放恢复与离线归属。

### V20 快速切档修复复验

默认原音探测在打开详情时立即启动。详情返回仅更新治理信息，用户随后选择 AAC 时取消旧探测。真实 Linux arm64 服务与 Chrome 159 复验，详情延迟约 700 ms 时立即选择 AAC 128，页面选中档位、播放器请求及响应 `X-Quality` 均为 `aac_128`。去掉延迟后正常试听重试同样通过。[脱敏证据](evidence/p1-v18-v20-browser/quality-fix.json)与[截图](evidence/p1-v18-v20-browser/v20-quality-fixed.png)已保存。新增 CDP 回归入口为 `scripts/p1/browser_quality_regression.mjs`，由已登录真实隔离服务的页面适配器调用。

类型检查、管理端测试与构建通过。根目录 `./scripts/check.sh` 经项目本地工具入口执行通过，53 项 HTTP 中本机媒体工具缺失跳过 27 项。真实容器媒体播放专项单独通过。V23 长测本轮未重跑。

### 容器全量与竞态补验

基线 `3d2d26ac7307517e5efbd81ac40b399e23887680`，另含本轮原音日志断言等待修正。在断网 Linux arm64 容器运行根目录 `./scripts/check.sh` 与 `sh scripts/checks/race.sh`。Go 1.26.12、Python 3.13.5、FFmpeg/ffprobe 7.1.6。常规检查及 Go 竞态检查通过，两轮 HTTP 各 53 项、零跳过、退出码均为 0，测试清单完全一致，本机跳过的 27 项媒体回归已补齐。V23 长测未重跑，远端 CI 和正式长测缺口继续保留。

首次竞态全量有一项原音日志断言错误。响应体已读完时，请求完成日志尚未落盘，按追踪号索引触发 `KeyError`。测试现最多等待 5 秒，要求三个请求日志全部出现，保留中断码、失败码和恢复成功断言。原音竞态专项及修正后的两轮全量均通过。Python 测试仍产生连接未关闭的 `ResourceWarning`，未导致失败。原始日志仅存本地忽略目录，入库证据保留测试名称、数量、耗时、退出码与日志摘要，移除路径、端口和请求追踪号。[脱敏结果与完整用例清单](evidence/p1-v18-v20-browser/container-regression.json)

## 维护者最终结项决定

维护者在本次会话明确接受现有偏差，要求停止长时间测试、结束 P1、关闭阶段 Issue 并准备 P2。此决定取代此前暂停补验的阶段裁决。V01–V22 现有证据保留，V23 未验证及失败状态保留，V24 按维护者接受风险结项。根目录常规检查和竞态检查各 53 项 HTTP 通过、零跳过，见上述容器补验。

P2 承接以下事项，资源风险在后续性能或发布验收时重新评估，安排以维护者授权为准。

- 空闲 RSS P95 82.776 MB，高于 50 MB 参考目标。
- 正式三轮组合负载未完成，持续 20 路与组合资源指标缺完整证据。
- 短时组合进程一次内部写失败尚未归因，现有已确认事件强杀回读通过。
- 最终候选提交缺远端 CI 通过记录，物理设备与生产部署环境沿用分期验收。
- Python 回归存在未导致失败的连接 `ResourceWarning`。

P2 先完成 Android 迁移规格和任务拆解，再实施多服务器与账号、队列、歌词、个人资产与离线。以 OpenAPI v1、生成 Kotlin 类型和本报告设备样例为交接入口，验收重点为账号数据隔离、凭据轮换、后台/锁屏播放、断网冷启动与已下载音乐播放。P2 里程碑与任务尚未建立。
