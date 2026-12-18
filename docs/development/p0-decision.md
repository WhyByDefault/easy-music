# V12 · P0 结项复核与进入 P1 决策报告

**依据**　[P0 规格 V12](../specs/p0.md) · [任务卡 P0-12](../../.scratch/p0/issues/12-decision.md) · [性能实验协议](../specs/benchmark.md) · [ADR 0008](../adr/0008-sqlite-driver.md)  
**评审基线**　主干提交 `5d170dc`（含 V01–V11 全部已关闭任务及 2026-12-18 复验记录）

## 结论摘要

1. **阶段裁决：有条件进入 P1（允许启动 P1 核心服务规格设计与实现）**。P0 整体不得宣称“全面无条件通过”，准确判定为 **核心可行性通过 / 性能参考值与多档环境未完整通过**。
2. **SQLite 正式驱动裁决**：条件充分，已通过 [ADR 0008](../adr/0008-sqlite-driver.md) 正式选定 **`modernc.org/sqlite`（纯 Go，`CGO_ENABLED=0`）** 作为唯一生产驱动；P1 正式服务端建立后不再维护 CGO 双驱动分支，同时保持标准 `database/sql` + `sqlc` 边界以便必要时回退重评。
3. **进入 P1 与后续验收的强制门禁**：
   - **性能口径调整待人工确认**：10 万条高频词（99,991 命中）深分页 P95 为 113–166 ms，超过 `benchmark.md` 中 100 ms 的初始参考值。本文提出将 100 ms 明确用于“常规浏览分页（键集/索引排序）”而将“高频全文搜索分页”纳入 300 ms 检索预算的调整建议，但在维护者明确确认或在 P1 实测达标前，**维持 100 ms 参考值不变，不私自放宽标准**。
   - **P1/P3 必须补齐的环境与负载复验**：将未测缺口明确拆分为两类——① 受限于 P0 一次性原型（`cmd/p0`）能力的场景（100 真实账号会话、20 路多曲轮换、真实多来源物理增量扫描并写重叠、磁盘缓存多曲并发转码），需进入 P1 正式服务后验证；② 已有脚本可跑但在 P0 主动推迟或缺少真机条件的必测/扩展环境（1C/1G 低配与 4C/4G 高配硬配额、10k/300k 检索基准、原生 `linux/amd64` 硬件基准、真实只读 NAS、Android 真机）。两类缺口均登记为 **P1/P3 强制复验门禁**；若维护者要求在 P1 编码前先补跑 1C/1G 与 300k 原型基线，可直接按现有脚本执行后再启动 P1。
   - **P5 发布前合规门禁**：正式分发前须补齐 `modernc.org/sqlite` 传递依赖声明清单，以及容器内静态 FFmpeg（GPLv3）的许可文本与源码提供义务复核。

---

## 一、V01–V11 逐项证据核对

下表核对前十一项验证的关票提交、2026-12-18 复验基线、运行环境、复现命令、结果、失败/超目标项及明确未验证范围。各票原始评论见对应 GitHub Issue。

| 场景与票号 | 关票提交 / 复验基线 | 验证环境与关键版本 | 核心复现入口 | 实际结果与判定 | 失败项与未验证范围 |
| --- | --- | --- | --- | --- | --- |
| V01 启动 · [#1](https://github.com/yongchangsong/easy-music/issues/1) | 实现 `8a817b3`，修复 `99a9e7d`；2026-12-18 复验 `6ce0898`+整改 / `5d170dc` | macOS 27 arm64（Go 1.26.12、Python 3.15.2，`GOMAXPROCS=2 GOMEMLIMIT=512MiB` 软约束）；CI `ubuntu-latest` x86_64 | `./scripts/local.sh ./scripts/check.sh`、`test_bootstrap.py`、`test_http.py` | **通过**。`8a817b3` 干净克隆就绪 4.15–5.01 ms（首轮首次冷启 493.33 ms），`99a9e7d` 终验 5.05–5.30 ms；目录失联 `200→503→200`、参数与目录隔离拒绝、404/405/HEAD 及脱敏日志通过 | 复验未重做干净克隆；双架构裸机与硬配额启动由 V02/V10/V11 承接 |
| V02 驱动 · [#2](https://github.com/yongchangsong/easy-music/issues/2) | 实现 `eb25f72`，修复 `2547f64`；2026-12-18 复测 `6ce0898`+整改 | Linux `arm64` 虚拟机与 `amd64` 模拟容器（2 CPU / 2 GiB，Go 1.26.12、GCC 14.2、sqlc 1.31.1、`modernc` SQLite 3.54.1、`mattn` SQLite 3.55.0）；macOS arm64；CI x86_64 | `./scripts/check.sh`、`sh scripts/checks/generated.sh`、双架构 `sh scripts/p0/linux-drivers.sh`、`evidence.py drivers` | **通过**。两架构×两驱动×三轮全部 0 错误；事务回滚、FTS5 更新、`VACUUM INTO` 快照恢复 999 条、`integrity_check=ok` 及 v5 sqlc 漂移检查通过 | `amd64` 基准为模拟运行，无原生 `amd64` 裸机；2026-12-18 arm64 CGO 首轮读 P95 波动至 2.091 ms（未隔离宿主干扰） |
| V03 并发恢复 · [#3](https://github.com/yongchangsong/easy-music/issues/3) | 实现 `9decf26`，修复 `ba4dab1`；2026-12-18 复验 `9b03f77` | macOS 27 arm64（pure 连续 30 轮 + CGO 回归）；CI `ubuntu-latest` x86_64 双驱动 `-race` | `./scripts/check.sh`、`sh scripts/checks/race.sh`、`test_history.py` | **通过**。单写者串行后 0 次 503 重试、扫描与读写重叠断言通过；`SIGKILL` 重启回放精确读回 3,200 曲与 300 事件，`integrity_check=ok`；新增删曲与写事件竞争通过 | 未模拟物理掉电（磁盘/控制器层 `fsync` 故障）；未单独测量 SQLite 内部锁等待耗时 |
| V04 检索 · [#4](https://github.com/yongchangsong/easy-music/issues/4) | 实现 `643d528`，修复 `17b2da5`，报告 `8916eab`；2026-12-18 复测 `590f7d0` | Linux arm64 虚拟机（2 CPU / 2 GiB，pure Go 1.26.12，10 万条合成元数据，种子 `20261218`）；双驱动小样本回归 | `sh scripts/p0/linux-search.sh`、`evidence.py search`、`test_search.py` | **通过（功能）/ 失败（高频深分页参考值）**。全量 1.80–1.88 s（增 55.85 MB），11 类共 3,300 次查询 100% 召回、0 误命中、P95 ≤ 2.585 ms；大候选模糊查询 P95 155–175 ms（≤ 300 ms） | **未达标**：高频词“冬夜”（99,991 命中）9 组分页有 7 组超 100 ms（中末页 112.8–165.6 ms）。**未测**：通用汉字自动注音/多音字、真实歌词分布、并发扫描下检索、CGO 10 万条长测 |
| V05 扫描 · [#5](https://github.com/yongchangsong/easy-music/issues/5) | 实现 `4cf8d7a`，修复 `59de741`（CI `50187820624`）；2026-12-18 复验 `6ce0898`+`9b03f77` | Linux arm64 断网容器（`easy-p0-lab:local`，FFmpeg 7.1.6；`test_scan` 10 项 + `test_import` 13 项共 23 项在 pure/CGO 均通过，另 10 项 `test_transcode` 不走 SQLite）；CI x86_64 | `PYTHONPATH=scripts/p0:scripts/media python3 -m unittest discover -s scripts/media -v`（见[工程入口](README.md#v05--模拟旧目录)） | **通过**。两份 FLAC + 同曲 MP3 归并为 2 个指纹身份，无变更增量解析 0 次；预览失败无 token；断挂、空目录、坏文件、取消均保留上次结果；手工下架优先；源文件 SHA-256 不变 | 未验证真实旧库副本、真实 SMB/NFS NAS 挂载及超大规模物理目录（单请求限时 10 秒）；空挂载与真空目录尚未区分、坏歌词导致整首入库失败（见第四节） |
| V06 原音 · [#6](https://github.com/yongchangsong/easy-music/issues/6) | 实现 `c8ed950`，修复 `7e5a3a2`；2026-12-18 复验 `68bcda6` | macOS 27 arm64（Go 1.26.12，30 秒 48 kHz 立体声 WAV 5,760,044 B，SHA-256 `c3d79352...`）；CI x86_64 `-race` | `./scripts/check.sh`、`test_audio.py` | **通过**。完整 GET、HEAD 无正文、单/开放/后缀/多段 206、超 8 段与零后缀 416、重叠超限回退 200、`If-Match` 412、`If-Range` 206 追加与 200 覆盖均逐字节一致且解码 1,440,000 PCM 帧；6 路并发首字节 0.35–1.82 ms | 未验证 NAS 挂载、硬件扬声器输出；持续 20 路由 V11 单独验证 |
| V07 转码 · [#7](https://github.com/yongchangsong/easy-music/issues/7) | 实现 `6b4cb94`，修复 `00bf0a0`；2026-12-18 三轮复测 `68bcda6`+`9b03f77` | Linux arm64 断网容器（Go 1.26.12，FFmpeg/ffprobe 7.1.6，软配额 `2 / 512MiB`，无硬配额）；CI x86_64 | `test_transcode.py`、`test_transcode.Transcode.test_sharing`（独立冷缓存三轮） | **通过**。64/128/256 kbps 产物全解码且整段包数匹配；同档 1% 容差直传（0 编码）；6 路冷请求 1 路取消、5 路完成与重播一致，每轮仅 1 次编码 + 1 次探测，V07 首字节 596.62–611.84 ms（2026-12-18 复测 596.62–602.45 ms）；LRU、清缓存、下架、失败重试通过 | VmHWM 5 ms 采样可能漏短峰；未测持续多曲并发转码与服务峰值同刻叠加、未测硬件输出 |
| V08 外部导入 · [#8](https://github.com/yongchangsong/easy-music/issues/8) | 实现 `3a6f113`，修复 `a295fc2`；2026-12-18 复验 `6ce0898`+`9b03f77` | Linux arm64 服务 + `amd64` 模拟 AudioRelay `b7657b5`（镜像摘要 `11034e0f...`，合成插件，断网隔离网络）；CI x86_64 模拟故障 | `./scripts/relay/check.sh`、`test_import.py` | **通过**。真实 AudioRelay 搜索、清单解析、异步任务、HTTP WAV 与可选 LRC、双角色、关闭扩展后纯文本匹配均通过；模拟过期、截断、超时、丢回执、跨成员复用、下架保护、暂存隔离均通过 | 商业音源 **不适用**（按设计仅使用合成插件）；未验证跨主机网络及正式账号体系 |
| V09 契约 · [#9](https://github.com/yongchangsong/easy-music/issues/9) | 实现 `be13b7e`，修复 `5a68da4`（CI `50231490735`）；整合 PR #13 `bf6c695` | macOS arm64、Node 22.23.4、TS 5.9.3、Kotlin 2.0.20、JDK 21.0.5、Android 15（API 35）模拟器、Chrome 159；CI x86_64 | `python3 scripts/contract/generate.py`、`./scripts/local.sh --contract --smoke`、`--android <serial>` | **通过**。单一 `api/openapi/v1.json` 生成 Go/TS/Kotlin 传输类型；Node 与 Android 模拟器、Chrome 159 同源实测 200/503/恢复及能力开关一致；破坏性字段删除、类型变更、漂移、非法错误头负例均被拦截 | 未验证 Android 真机与完整客户端应用；Chrome 同源验证未纳入 CI；当前生成器仅支持扁平对象 |
| V10 双架构分发 · [#10](https://github.com/yongchangsong/easy-music/issues/10) | 实现 `15f81d7`，修复 `79b2e2b`（CI `50258156564`） | macOS arm64、OrbStack、Docker 29.8.2、Go 1.26.12、Debian trixie-slim + `mwader/static-ffmpeg` 7.1.1、Chrome 159 | `sh scripts/p0/package.sh <arch> <dir>`、`python3 scripts/p0/check_package.py <arch>`、`preview.py` | **通过（受限环境）**。`amd64`（16.98 MB / 镜像 520.8 MB）与 `arm64`（16.11 MB / 镜像 472.3 MB）各两次编译摘要一致；断网单容器页面、WAV 逐字节、AAC 128k 解码、目录错误拒绝、重建回读、只读源不变均通过；Chrome 159 实测容器 503 恢复与双档播放通过 | 未测原生 `amd64` 物理机或独立 Linux 裸机；macOS 裸机通过容器包装器调用 FFmpeg 7.1.6，未测宿主原生安装音频工具；未测扬声器输出 |
| V11 Go 性能 · [#11](https://github.com/yongchangsong/easy-music/issues/11) | `067ad7f`–`5d170dc`（CI `50283524266`） | Linux arm64 虚拟机，Docker 硬配额 `--cpus 2 --memory 2g`（另 `GOMAXPROCS=2 GOMEMLIMIT=512MiB`），Go 1.26.12 pure，`easy-p0-lab:local`（FFmpeg 7.1.6） | `benchmark.py inputs/run/validate`、`bench_search.py`、`bench_scan.py`、`bench_build.py`、`evidence.py search` | **部分验证，不能判完整通过**。2C/2G 10 万条三轮持续负载 9 段证据经严格校验 0 错误、20 路 5 分钟 WAV 0 卡顿、RSS P95 空闲 11.7–11.9 / 常规 24.8–26.7 / 串流 23.5–23.7 MB；构建/扫描/转码三轮通过；Java 对照经用户确认改为 **不适用** | **未达标**：高频词中末页 P95 114.3–150.6 ms > 100 ms。**未测**：1C/1G、4C/4G、10k/300k 实测、100 独立成员、长短曲轮换、多碟、物理增量写入并写重叠、与持续播放/转码叠加的组合负载、前两轮 Range 跳转位置校验、原生 `amd64` 与 NAS |

---

## 二、V12 现场复核与启动至播放端到端抽查

2026-12-18 在主干 `5d170dc`（macOS 27 arm64，Go 1.26.12 `darwin/arm64`，sqlc 1.31.1，Python 3.15.2，Docker/OrbStack）执行全量工程检查、既定证据校验及端到端启动至播放抽查，结果按[验收记录格式](../agents/testing.md)登记如下。

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| 仓库全量工程检查 | `5d170dc`，macOS arm64，Go 1.26.12，sqlc 1.31.1 | 运行 `./scripts/local.sh ./scripts/check.sh`，校验文档、脚本、sqlc 漂移、契约、双驱动构建与全部回环测试 | 退出码 0：70 份文档一致、2 项 `scripts/checks` 通过、sqlc 漂移通过、9 项契约测试通过、`go mod verify`/`vet`/`test` 通过、40 项纯 Go（含 2 项 Linux `/proc` 预期跳过）及 11 项 CGO 测试通过 | 通过 |
| V11 既定证据完整性复核 | `5d170dc`，仓库内 `docs/development/evidence/` | 运行 `python3 scripts/p0/benchmark.py validate docs/development/evidence/v11-load.jsonl` 与 `python3 scripts/p0/evidence.py search docs/development/evidence/v11-search.jsonl` | 两条命令均退出码 0，确认三轮持续负载 9 段采样与三轮 10 万条检索原始记录无缺轮、无缺页、无错误计数偏差 | 通过 |
| 跨端契约静态与 Node 样例复核 | `5d170dc`，Node 22.23.4、TS 5.9.3、JDK 21.0.5、Kotlin 2.0.20 | 运行 `./scripts/local.sh --contract --smoke`，校验 TS 严格编译、Kotlin JAR 编译与 Node 样例真实回环请求及负例拒绝 | 退出码 0：200/503/恢复、必填缺失/类型错误/非法字段/追踪号与状态码不一致全部按预期通过或拒绝（宿主无原生 FFmpeg，转码开启场景按设计仅验证 HTTP 回放） | 通过 |
| 最小服务启动至原音播放完整路径抽查 | `5d170dc`，macOS arm64，独立 `mktemp -d`，`CGO_ENABLED=0 go build -trimpath` | 构建纯 Go 最小服务（16,254,914 B，SHA-256 `d5d23099135a3694036f321f14315e7ad59e96ab7b01fc914819bc4f502c9349`），以 `-port 0 -data <tmp> -source <tmp> -store new -sample` 启动，依次验证 `/v1/health`、`/v1/info`、`/`、匿名 401、`HEAD`、`GET` 全量 WAV 解码、两段 `Range`+`If-Range` 续传与 `SIGTERM` 干净退出 | 退出码 0：就绪 `267.507 ms`（含 5.76 MB WAV 启动哈希）、`info` 返回 `audio=true/transcode=false/relay=false`、匿名 401 写入脱敏 JSON 日志、全量与续传重组 SHA-256 均为 `c3d79352f17ba1fa3e028926196c5f772fb648060d04322ba89bf618bb42e056`、解码 1,440,000 双声道 48 kHz 16 位 PCM 帧、`SIGTERM` 退出码 0、源文件摘要未变 | 通过 |
| Linux arm64 单容器离线播放与重建恢复抽查 | `5d170dc` + 本地镜像 `easy-music-p0:v10-arm64`（`c85b617a46a3`） | 运行 `python3 scripts/p0/check_package.py arm64`，验证断网单容器内嵌页、原音逐字节、AAC 128k 解码、目录拒绝、容器重建回读与只读源保护 | 退出码 0：输出 `arm64 c3d79352f17ba1fa3e028926196c5f772fb648060d04322ba89bf618bb42e056 487291` 及 `arm64 通过`，容器重建后曲目可回读且源摘要不变 | 通过 |

---

## 三、性能目标、实测差距与预算建议

对照[性能实验协议](../specs/benchmark.md)的六项初始目标，逐项核对 2C/2G Linux arm64 实测结果与未覆盖边界：

| 指标 | 初始目标 | P0 实测结果（默认 2C/2G Linux arm64 pure，跨条件项单独注明） | 差距判定 | P1 正式预算与处置建议 |
| --- | --- | --- | --- | --- |
| 服务进程 RSS | 空闲 ≤ 50 MB；常规 ≤ 150 MB（1 MB = 10⁶ B） | `v11-load.jsonl` 服务进程 P95 / 峰值：空闲 `11.72–11.90` / `11.72–11.90 MB`，常规 `24.82–26.70` / `25.05–26.81 MB`，20 路原音 `23.48–23.75` / `23.48–24.02 MB`；容器峰值 `125.01–228.76 MB`（含压测客户端与页缓存）；单路 FFmpeg 独立 VmHWM：V11 2C/2G 为 `53,740–53,764 KiB`（约 `52.48–52.50 MiB` / `55.03–55.05 MB`），V07 无硬配额为 `54,732–55,108 KiB`（约 `53.45–53.82 MiB` / `56.05–56.43 MB`） | **纯服务达标（余裕充裕）**；容器整体叠加峰值未隔离测 | **保留原预算**（空闲 ≤ 50 MB、常规 ≤ 150 MB）。P1 将负载客户端移出服务容器配额，单独补充“服务 + 并发 FFmpeg”同刻总峰值监测与 1C/1G 压测 |
| 冷启动 | ≤ 3 秒 | `v11-load.jsonl`（2C/2G Linux arm64 pure）：空库 `17.68–37.11 ms`，10 万条预填充库重启 `10.80–30.79 ms`；V02（2C/2G Linux pure）：arm64 `11.66–12.83 ms`、amd64 模拟 `87.16–88.84 ms`；另注 macOS arm64：V01 干净克隆 `4.15–5.01 ms`（首轮首次 `493.33 ms`），V12 抽查含 5.76 MB WAV 摘要 `267.51 ms` | **达标** | **保留 ≤ 3 秒预算**。P1 须保证曲库首次全量扫描与升级迁移异步或单列计时，不阻塞启动就绪 |
| 常用搜索（10 万条） | P95 ≤ 300 ms | V11 独立长连接 11 类固定查询 P95 `0.089–0.470 ms`（V04 初轮 `0.091–0.393 ms`，V04 复测单轮高值 `2.585 ms`）；99,991–99,994 大候选模糊检索 P95 `148.42–166.73 ms`（V04 复测 `155.22–175.17 ms`）；V11 常规持续负载（1 路原音 + 短连接）拼音 P95 `6.38–8.65 ms` | **合成样本达标**；真实自动注音与歌词分布未测 | **保留 ≤ 300 ms 预算**。P1 正式实现必须对模糊检索增加候选数量上限与查询超时保护，防止极端宽泛输入耗尽 CPU |
| 常规分页（10 万条） | P95 ≤ 100 ms | 普通曲库 ID 分页（V02/V03 小样本）`0.11–0.32 ms`；**高频词“冬夜”（99,991 命中）独立长连接首页 `87.32–98.27 ms`（V04 复测 1 次异常 `134.03 ms`），中页 `112.79–119.04 ms`，末页 `139.53–165.55 ms`；V11 常规持续负载（1 路原音 + 短连接）中页分页 P95 `166.45–177.04 ms`** | **实测未达标（高频 FTS 深分页超标）** | **暂维持 100 ms 参考值，待维护者明确确认以下方案之一**：① 拆分口径——将“常规曲库/歌单浏览分页”保持 ≤ 100 ms（采用游标/键集分页），将“高频全文搜索深分页”纳入 ≤ 300 ms 搜索预算并采用游标分页与近似/延迟计数；② 若坚持全文搜索深分页 ≤ 100 ms，则列为 P1-S4 阻塞指标，禁止使用 `OFFSET` 全量重排 |
| 原音播放 | 20 路（2C/2G，持续 ≥ 5 分钟） | `v11-load.jsonl` 20 路 300 秒固定 1,536 kbps WAV 零错误、零网络卡顿，首字节 P95 `4.36–4.82 ms` | **单曲纯串流达标**；多曲轮换、前两轮跳转校验与组合负载未覆盖 | **保留 20 路目标**。P1 正式服务实现多曲串流后，须在 20 路长短曲轮换 + 物理增量扫描 + 并发写入的真实组合负载下复测 |
| 并发转码 | 6 路冷缓存只启动 1 次 FFmpeg | `v11-transcode.txt`（2C/2G）三轮均 1 次编码 + 1 次探测（5 路完成 + 1 路主动取消），首字节 `600.40–612.71 ms`（V07 无硬配额复测 `596.62–602.45 ms`），产物字节一致 | **单曲去重达标**；持续并发多曲未测 | **保留去重目标**。P1 增加磁盘缓存与每实例并发槽位配置（默认上限按 CPU 配额约束） |
| 异常退出恢复 | 已提交数据不损坏 | V03 30 轮 `SIGKILL` 精确恢复 3,200 曲 + 300 事件，V11 3 轮恢复通过，`integrity_check=ok` | **进程强杀达标**；物理掉电未测 | **保留零损坏目标**。P1 保持 `synchronous=FULL` 与原子硬链接备份策略 |

### 环境与规模矩阵缺口（带入 P1/P3 最小复验清单）

| 缺口项 | 当前状态 | 归属阶段 | 最小复验条件 |
| --- | --- | --- | --- |
| 1 核 / 1 GB 与 4 核 / 4 GB 硬配额 | 未测（仅 2C/2G） | P1 末期 / P3 | 在正式 `easymusic` 服务上用 `--cpus 1 --memory 1g` 与 `--cpus 4 --memory 4g` 复跑持续负载与并发转码，回读 cgroup 配额 |
| 10,000 与 300,000 元数据规模 | 仅生成输入清单，未跑查询与持续负载 | P1-S4 / P3 | 在正式搜索与浏览表上补跑 30 万条检索、浏览分页与索引体积测量 |
| 真实组合负载与 100 独立成员 | 串流、扫描、转码分别测量；V11 扫描仅 6–7 文件且未证明与事件并写重叠 | P1 末期 / P3 | 100 真实账号会话下，20 路多曲原音轮换 + 物理目录增量新增/修改扫描 + 播放事件并发写入 + 并发转码同刻运行 ≥ 5 分钟，验证重叠时段、锁等待与整体峰值 |
| 原生 `linux/amd64` 硬件与真实 NAS | `amd64` 仅在 CI 跑功能/竞态、在 arm64 宿主模拟跑基准与容器；未测 SMB/NFS 挂载 | P3 / P5 | 在真实 `x86_64` Linux 主机运行单容器与基准套件；在只读 SMB/NFS 挂载目录验证扫描、断挂恢复与持续播放 |
| Android 真机与真实旧库副本 | 仅 API 35 模拟器契约样例与合成音频 | P2 / P3 | P2 补齐 Android 真机后台/离线/播放验证；P3 用获准的旧格式音频副本做迁移对照 |

---

## 四、P0 遗留八项架构与工程专题评审

逐项评审[工程入口](README.md)挂账给 P0-12 的八个关键设计问题，并明确 P1 实现约束：

1. **空挂载与真实空来源的区分**  
   - **现状**：`server/internal/catalog/legacy.go`（第 99 行）在非预览请求中将 `len(files) == 0` 一律视为 `503 unavailable`。该策略能防误删，但无法区分“NAS 掉挂载导致挂载点退化为空目录”与“管理员确实移空了目录”。  
   - **P1 方案**：为每个来源持久化记录文件系统标识（挂载设备 `dev` / 根 `ino`）及可选探针标记；扫描发现设备号突变或目录突变为 0 文件时进入 `source_degraded` / `empty_suspected` 保护态而不自动下架，仅在管理员核实并显式确认后才允许将真实空来源的曲目标记缺失。

2. **坏歌词降级**  
   - **现状**：`server/internal/catalog/scan.go`（第 75–81 行）在同名 `.lrc` 超过 64 KiB、非普通文件或非合法 UTF-8 时返回错误，触发 `stats.Errors++` 并拒绝整个音频入库，甚至导致整次扫描返回 503。  
   - **P1 方案**：伴生 `.lrc` 校验失败必须**降级为单字段告警**（记入扫描报告的 `lyrics_warning` 计数与脱敏告警列表），不影响有效音频文件入库与播放，也不阻断同批其余文件。

3. **检索成本**  
   - **现状**：`server/internal/catalog/search.go` 将每个 Unicode 字符拆成 36 进制 FTS5 词元，10 万条占 ~55.8 MB；普通查询先 `COUNT(*)` 再 `CASE` 排序 + `OFFSET`，导致 99,991 命中的高频词中末页达 113–166 ms；模糊查询（第 175–195 行）在 Go 侧流式全扫所有候选并计算 `oneEdit`，大候选下达 148–175 ms；且拼音依赖外部输入分音节标注，未实现通用汉字自动注音与多音字处理。  
   - **P1 方案**：① 接入可控的中文自动注音与常用多音字策略（落盘到独立检索投影表）；② 常规浏览接口（曲目/艺人/专辑/歌单）改用键集/游标分页，彻底消除大 `OFFSET`；③ 全文检索分页改用游标或限制精确总计数（例如超过阈值返回“≥ N”或分离计数请求），并对模糊检索施加候选上限（如 5,000）与上下文超时，避免高命中零结果扫描拖慢服务。

4. **歌单过滤后分页**  
   - **现状**：`server/internal/catalog/availability.go`（第 78–109 行）按 `position` 流式扫描歌单直至凑齐 `limit` 条可见项（需跳过前 `offset` 条可见项及沿途所有不可用项），并对每个 `!local && managed` 条目调用 `os.Lstat` 校验受管音频是否存在。歌单较长或深分页时仍会退化为 $O(\text{offset}+\text{limit})$ 级磁盘 `stat` 调用，且无法返回稳定总数。  
   - **P1 方案**：按[产品需求 R05](../product/requirements.md)与[架构边界](../architecture/server.md)，受管文件与来源副本的可用性由曲库扫描/入库/下架流程持久化为曲目状态，播放时再做文件存在性复核；歌单列表保留已下架/缺失项的不可用标记供用户查看或手动清理，分页完全下推 SQL（按 `(playlist_id, position)` 索引范围扫描），不再在分页热路径逐条 `stat` 磁盘。

5. **曲库与导入任务及历史的职责划分**  
   - **现状**：`server/internal/catalog` 当前同时承载了曲目、检索、旧目录扫描、外部导入编排、实验歌单以及挂接 `history` 路由，违背[服务端边界](../architecture/server.md)的模块隔离原则。  
   - **P1 方案**：严格按 `docs/architecture/server.md` 拆分为独立内部包：`platform`、`auth`/`member`、`catalog`/`metadata`、`streaming`、`library`/`playlist`、`history`、`importer`、`task`。导入器仅在事务外完成外部拉取与校验，通过曲库公开的“接收校验后文件”操作入库，禁止跨模块直接改写曲库表。

6. **跨模块只读投影和事务协调**  
   - **现状**：写串行通道 `writer` 私有定义在 `catalog.api` 中；`history.Record` 在 SQL 中直接 `JOIN tracks` 跨模块读表，删曲与写事件的互斥完全依赖共用同一 `catalog` 锁通道，模块拆分后会断裂。  
   - **P1 方案**：由 `platform` 统一提供 SQLite 连接池、只读事务入口与单写者写事务协调器（支持取消、排队耗时统计与回压）；跨模块读取通过显式只读投影接口或稳定视图暴露，正式曲目不采用物理删除（采用下架状态 + 受管文件独立回收流程），从根源消除外键/删曲竞态。

7. **sqlc 生成模型归属**  
   - **现状**：`server/sqlc.yaml` 让 `catalog` 与 `history` 共享全部 5 份建表 SQL 并各自生成 `queries/`，且 `catalog/http.go` 直接将 `queries.Track` 用作 HTTP JSON 编解码载体，导致存储结构与传输契约耦合。  
   - **P1 方案**：每个拥有数据表的模块维护自有迁移片段和内部 `queries` 包（只对本模块可见）；严格三层分离——sqlc 结构体仅作存储映射，手写 Go 领域类型承载业务规则，OpenAPI 生成类型承载 HTTP 传输，三者禁止混用。

8. **生产诊断**  
   - **现状**：`server/internal/httpapi/response.go` 仅向 stderr 输出 `{requestId, status, code}` 三字段 JSON，缺少时间戳、日志级别、路由模板、耗时、慢查询/写入排队指标、后台任务终态摘要及启动/探针失败原因分类。  
   - **P1 方案**：在 `platform` 建立基于标准库 `log/slog` 的结构化脱敏日志与受限管理诊断接口，记录时间、级别、`requestId`、路由模板、状态码、业务码、延迟及后台任务摘要；保持 P0 已验证的硬性红线——绝不记录凭据、Authorization 头、宿主机私有路径、用户搜索词或私人歌单/播放明细。

---

## 五、P0 原型处置清单（保留 / 隔离 / 淘汰）

按[P0 规格](../specs/p0.md)要求，所有实验代码与脚本在进入 P1 时明确分类，**模拟身份、样本开关与实验入口严禁进入生产构建**。

| 处置类别 | 模块或文件路径 | 具体决定与演进条件 |
| --- | --- | --- |
| **保留并演进**（复用设计或改造进入 P1） | `api/openapi/`、`scripts/contract/` | 保留契约先行、破坏性变更拦截与跨端生成校验流程；P1 扩展生成器支持嵌套对象、鉴权、数组与分页（或按复杂度评审是否引入锁定版本的成熟 OpenAPI 工具） |
| **保留并演进** | `scripts/check.sh`、`scripts/check_docs.py`、`scripts/checks/` | 保留文档一致性、sqlc 漂移、竞态检查与主干 CI 门禁，随 P1 正式模块持续扩展 |
| **保留并演进** | `server/internal/httpapi/` | 保留请求追踪号、统一错误响应与防缓存约定；P1 升级为 `platform` 结构化脱敏日志与 HTTP 基础设施 |
| **保留并演进** | `server/internal/streaming/` 中的 Range 与转码合并机制 | 复用 8 段/总量保护、`ETag`/`If-Range`、单飞合并转码、完整包数校验、1% 同档容差直传与清缓存隔离逻辑；P1 脱离单样本硬编码，接入真实曲库权限与磁盘 LRU 缓存 |
| **保留并演进** | `server/internal/catalog/store.go`（WAL/单写者/快照）与 `scan.go`（`os.OpenRoot` + FFmpeg 指纹） | 抽出数据库连接、单写者协调与 `VACUUM INTO` 原子快照至 `platform`；抽出指纹计算与只读根目录遍历至 `catalog`，并修复坏歌词降级与空挂载识别 |
| **保留并演进** | `server/internal/history/events.go` | 复用按成员+事件 ID 批量幂等写入与 409 载荷冲突检测逻辑；P1 补充下架时间窗与统计聚合 |
| **保留并演进** | `server/internal/importer/relay.go` | 复用 AudioRelay v1 隔离客户端、路径白名单与任务号恢复逻辑；随 P3 外部能力接入，补充可配置地址与插件就绪探测 |
| **隔离保留**（仅作回归与基准基线，不进生产包） | `scripts/p0/`、`scripts/media/`、`scripts/relay/`、`docs/development/evidence/` | 保留为可复现的基准、合成媒体与 AudioRelay 联调夹具模板；`docs/development/evidence/` 作为 P0 历史基线只读留存 |
| **隔离保留** | `admin/contract/sample.ts`、`android/contract/Sample.kt` | 保留至 P1 管理端与 P2 Android 正式契约测试接管后再移除 |
| **淘汰**（P1 正式服务建立后清理，禁止进生产） | `server/cmd/p0/`（含 `preview.html`、`config.go`、`routes.go`、`wire.go`） | 含 `X-P0-Member` 模拟身份、单样本 `-sample`、硬编码回环监听与实验路由，P1 新建 `server/cmd/easymusic` 后淘汰 |
| **淘汰** | `server/internal/catalog/cgo.go` 与 `github.com/mattn/go-sqlite3` 依赖 | 依据 [ADR 0008](../adr/0008-sqlite-driver.md)，P1 正式服务仅保留纯 Go 驱动，淘汰双驱动条件编译 |
| **淘汰** | `server/internal/{catalog,history}/sql/001..005` 实验表结构（`001`/`003`/`004`/`005` 在 `catalog/sql/`，`002` 在 `history/sql/`）与 `catalog/{http,legacy,availability,imports,search}.go` 耦合实验入口 | P1 建立正式业务 Schema 与版本化迁移基线，不迁移或升级 P0 实验库；仅在重构拆模块后复用其中已证实算法模式（见上表） |
| **淘汰** | `scripts/p0/Dockerfile` 实验试听镜像定义 | P1/P5 另建正式 `deploy/` 容器镜像，并在分发前完成静态 FFmpeg 许可与源码义务核查 |

---

## 六、P1 首批规格蓝图与主要风险

对照[路线图](../product/roadmap.md)的 P1 最小演示目标（从空数据目录建管理员、导入合成音乐、成员检索与拖动播放、管理员试听），规划首批 6 份可并行/递进拆票的 P1 规格：

| 序号 | 规格主题 | 核心交付范围 | 对应需求与决策 | 前置依赖 |
| --- | --- | --- | --- | --- |
| P1-S1 | 平台基座与生产存储 | `cmd/easymusic`、`EASYMUSIC_*` 配置层级、纯 Go SQLite（ADR 0008）、单写者事务协调、正式迁移框架、结构化脱敏诊断、`/v1/health` 与 `/v1/info` | ADR 0001/0002/0008、R09 | 无 |
| P1-S2 | 身份、成员与隐私边界 | 首次管理员初始化（仅一次）、管理员用户管理（建号/禁用/改密）、设备会话签发与撤销、两角色鉴权中间件、管理端禁止读取个人私密数据 | ADR 0005、R01 | P1-S1 |
| P1-S3 | 多来源曲库扫描与生命周期 | 多只读来源管理、空挂载与真空目录区分、主音频流指纹归并、完整元数据（多艺人/专辑/多碟/流派/封面/歌词）与坏歌词降级、手工下架/恢复、可取消持久化扫描任务 | ADR 0003、R02、R03 | P1-S1、P1-S2 |
| P1-S4 | 正式浏览分页与中文/拼音检索 | 曲目/艺人/专辑/流派/文件夹键集分页（≤ 100 ms）；接入真实曲库与权限的中文/自动注音拼音/首字母/歌词检索，解决高频深分页与模糊查询候选上限 | R03、V04 结论 | P1-S3 |
| P1-S5 | 多曲原音串流与磁盘转码缓存 | 真实曲目权限与下架校验、原音 Range/续传、AAC 64/128/256 单飞转码、磁盘 LRU 缓存与容量回收、并发槽位配置与管理员清缓存 | ADR 0007、R04 | P1-S2、P1-S3 |
| P1-S6 | 契约扩展与基础管理员后台 | 扩展 OpenAPI v1 契约及 Go/TS/Kotlin 生成检查；按 [管理后台设计](../../admin/DESIGN.md)交付内嵌 Web 后台（初始化、用户、来源扫描、曲库治理、试听与诊断） | ADR 0004、R09 | P1-S2–P1-S5 |

### P1 主要风险与缓解措施

| 风险 | 影响 | 缓解措施 |
| --- | --- | --- |
| 高频全文搜索深分页与自动注音开销叠加 | 10 万/30 万曲库下检索或分页延迟超标、索引体积膨胀 | P1-S4 强制拆分浏览分页（键集分页）与全文搜索分页；搜索采用游标分页与模糊候选上限；上线前以 10 万/30 万合成库实测复验 |
| 真实多格式音频标签与坏文件多样性 | 扫描卡顿、内存飙升或误将有效音频判错 | 沿用事务外校验与有界并发；落实坏歌词降级与单文件解析超时；P3 引入获准旧库样本做回归 |
| 磁盘转码缓存与并发读取清理竞争 | 清缓存或 LRU 淘汰误删正在读取的产物导致播放中断 | 沿用 Unix 文件句柄/引用计数保护与原子发布，验证在读清空与重启孤儿临时文件清理 |
| P0 原型与 P1 正式代码长期混居 | 模拟身份或实验路由误流入生产构建 | P1 启用独立入口 `cmd/easymusic` 与独立迁移基线；在 CI 检查生产二进制不引入 `cmd/p0` 或模拟身份头逻辑 |
| FFmpeg GPLv3 静态构建分发合规风险 | P5 发布容器时触发开源许可违约 | P1 阶段保持仅本地/内部测试不公开分发镜像；P5 发布前按 [THIRD_PARTY.md](../../THIRD_PARTY.md) 完成构建开关、许可声明与源码提供方案核验 |

---

## 七、最终进入 P1 结论与待确认事项

- **结论**：**有条件进入 P1**。P0 核心技术路线（Go 单服务、纯 Go SQLite WAL + 单写者串行、FTS5 检索、只读扫描与指纹去重、原音 Range + 单飞 AAC 转码、独立 AudioRelay 隔离交接、OpenAPI 跨端契约、Linux 双架构单容器）均已获得可复现的实测证据支撑，无核心正确性或真实交接阻塞项；可正式结束 P0 探索并启动 P1-S1 至 P1-S6 规格拆解。
- **必测环境与未达标边界说明（禁止误读）**：P0 **未达到**全面无条件通过。高频词深分页超过 100 ms 参考值，且部分必测/扩展环境尚未实测——其中受限于原型能力的多曲轮换、100 真实成员与物理扫描组合负载须在 P1 正式服务补测；已有脚本但主动推迟的 1C/1G 低配、4C/4G 高配与 30 万条基准，以及缺少真机条件的原生 `linux/amd64` 硬件、真实只读 NAS 与 Android 真机，均按第三节清单带入 P1/P2/P3 作为强制门禁（未补验前不得作为容量或平台支持承诺）。选择有条件进入 P1 而非在 P0 暂停的理由是：2C/2G 下服务 RSS 仅 ~25–27 MB（远低于 150 MB 预算）且 `ubuntu-latest` x86_64 CI 已验证全量功能与竞态，主要剩余风险在 P1 正式架构（分页与多曲/多来源扫描）而非 P0 技术路线本身。
- **需维护者确认的事项**：
  1. 复核 [ADR 0008](../adr/0008-sqlite-driver.md) 所列重评条件与双驱动淘汰时机（P1 建立正式 `easymusic` 服务后移除 CGO 分支）。
  2. 确认分页性能口径：是将 100 ms 预算明确界定为“常规浏览分页”并将高频全文搜索分页归入 300 ms 检索预算，还是要求 P1-S4 在全文搜索深分页上也实现 ≤ 100 ms（确认前维持原 100 ms 参考值不变）。
  3. 确认是否接受将 1C/1G 低配与 30 万条检索压测带入 P1 正式服务验收（而非在 P1 编码前先于 P0 原型补跑）。
