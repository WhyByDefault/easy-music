# V11 · 同等负载对照入口与本机证据

本票依据 [#11](https://github.com/yongchangsong/easy-music/issues/11)、[V11](../specs/p0.md) 和[性能实验协议](../specs/benchmark.md)。本次交付 Go 实验入口、三轮证据和对照缺口，**尚不能判断 Java → Go 的改善幅度，V11 不作完整通过结论**。P0-12 仍需独立评审。

## 对象和环境

服务源码为 `79b2e2b`；本票仅增加实验脚本和记录，未改变服务逻辑。生成器版本 `v11-1`，随机种子 `20261218`。运行 Linux arm64、Go 1.26.12 pure 驱动，`CGO_ENABLED=0`、`-trimpath`，Python 3.13.5、FFmpeg 7.1.6。使用已有离线实验镜像 `easy-p0-lab:local`（本地镜像 ID `sha256:29d8ccd343d7516d7b65c025170e8ff5a70cef4ad579bf8d7fcbd97302948f1a`），不下载或安装新依赖。

宿主为 macOS 27.0 arm64、Apple M4（Mac16,10）、10 核、24 GiB；Linux 为 OrbStack 同架构虚拟机、本地容器临时文件系统。硬配额为 Docker `--cpus 2 --memory 2g`，即 2 CPU / 2,147,483,648 字节；另设 `GOMAXPROCS=2 GOMEMLIMIT=512MiB`。硬配额不代表独占物理核。宿主已有其他服务，第一轮常规负载与本机完整工程检查有短时重叠；未隔离调度、清操作系统文件缓存或模拟 NAS。网络仅容器内回环，关闭外网。不得把本轮结果写成真实低配 VPS、NAS 或原生 amd64 成绩。

用户指出旧版部署在阿里云 VPS；现有运维记录将其标为生产环境，未提供隔离的 `5d0f954` 源码、测试库及等价负载适配器。本机发现的另一工作区也不能解析该基线。未对生产端执行请求、复制数据库、压测或更改配置。旧 Java 服务、数据库和网关的资源、构建、启动、检索与串流均为**未验证**，不能以零值或其他硬件的数据填入差值。

## 数据与覆盖

| 环境 | 1,000 元数据 | 10,000 元数据 | 100,000 元数据 | 300,000 元数据 |
| --- | --- | --- | --- | --- |
| 1 核 / 1 GB | 仅生成输入 | 仅生成输入 | 未测 | 仅生成输入 |
| 2 核 / 2 GiB | 短时入口回归 | 仅生成输入 | 三轮检索、持续负载 | 仅生成输入 |
| 4 核 / 4 GB | 仅生成输入 | 仅生成输入 | 未测 | 仅生成输入 |

“仅生成输入”不表示在该配额启动服务。四档输入共享同一生成器，可用 `benchmark.py inputs` 生成实际行数与摘要。包含中文同名、拉丁文、混合文本、多艺人、专辑、原创时间戳歌词及排除样本；复用 [V04 查询集](../../scripts/p0/test_search.py) 的完整允许 ID 和顺序，其他 ID 均禁止。P0 搜索投影没有多碟字段，未覆盖多碟语义。

[输入清单](evidence/v11-inputs.jsonl) 的 `physicalFiles=0`：元数据不算物理音频。持续负载与检索的十万条输入字段相同，JSON 属性顺序不同，摘要分别为 `5657547a7e8153f529fba35085309f9fc34e804038d25775b8e75f7fe0b50a71`、`ca6941dd3c2281f04ce90f04f489b4d3fe33949ce4b1cfa3dd49c7781842f6eb`。

[物理扫描入口](../../scripts/p0/bench_scan.py) 独立生成 7 个音频候选和 1 个同名 LRC：短 WAV、长 WAV、无损 FLAC、FLAC 复制、有损 AAC、AAC 重封装和损坏 FLAC。预期 4 个不同主音频指纹、2 份重复、1 个错误。逐文件记录字节、摘要、时长、声道和编码。扫描前后比对所有源文件摘要，未使用用户音频。它只验证小样本扫描，不能外推十万首物理扫描成本。

持续负载使用固定 30 秒、48 kHz、双声道、16 位 WAV（1,536 kbps）。P0 入口只暴露这一首样本，支持 Range；未覆盖长短曲轮换。20 个独立 HTTP 连接读取音频，每 48,000 字节按 0.25 秒节奏消费，流内逐段比对源字节，每至多 15 秒断开后从新位置跳转续读。各客户端实际运行至少 300 秒；不是快速并发下载。卡顿是“读取一段耗时超过媒体时长再加 250 ms”的网络代理指标，未运行播放器解码器，不能等同终端听感。

## 复现

从仓库根目录运行。准备项目已有工具与离线镜像，Linux 须允许读取 `/proc` 与 cgroup v2 的 `memory.current`、`memory.max`、`cpu.max`。可用 `--start-round 3 --rounds 1` 在新库补跑中断轮次，保留前两轮并丢弃原先不完整的第三轮；合并后仍需完整校验。补跑第三轮开始时与构建、转码、工程检查有短时重叠。原始媒体和实验数据库始终在新建临时目录，退出清理；标准输出、错误和退出码由调用方保留在忽略目录。命令失败或中断即不采信缺失证据。

```sh
mkdir -p tmp/benchmark11
./scripts/local.sh env GOOS=linux GOARCH=arm64 CGO_ENABLED=0 GOPROXY=off \
  go -C server build -trimpath -o ../tmp/benchmark11/p0 ./cmd/p0
python3 scripts/p0/benchmark.py inputs > tmp/benchmark11/inputs.jsonl
```

以下命令每次只选一个实验，顺序运行，避免互相争抢配额。正式持续负载默认三轮，每轮空库启动后空闲 60 秒、填充十万条并重启、常规 300 秒、20 路纯串流 300 秒，总计约 33 分钟。常规负载为单路原音及每秒一次交替拼音检索、中页分页，JSON 列表保留每次时延，P95 取升序第 `ceil(0.95 × N)` 项。只使用 P0 模拟成员，未覆盖 100 名独立成员。

```sh
docker run --rm --pull never --network none --cpus 2 --memory 2g --platform linux/arm64 \
  -v "$PWD/scripts:/work/scripts:ro" -v "$PWD/tmp/benchmark11/p0:/work/p0:ro" \
  -w /work -e P0_BINARY=/work/p0 -e PYTHONPATH=scripts/p0:scripts/media \
  -e GOMAXPROCS=2 -e GOMEMLIMIT=512MiB easy-p0-lab:local \
  python3 -u scripts/p0/benchmark.py run > tmp/benchmark11/load.jsonl 2> tmp/benchmark11/load.stderr
python3 scripts/p0/benchmark.py validate tmp/benchmark11/load.jsonl
```

换成 `python3 -u scripts/p0/bench_search.py` 运行三轮检索，输出交给 `python3 scripts/p0/evidence.py search <文件>`。换成 `python3 -u scripts/p0/bench_scan.py` 运行三轮物理扫描及并写后异常退出恢复。换成 `python3 -m unittest test_transcode.Transcode.test_sharing -v` 验证真实 FFmpeg 进程数及六路请求复用；各轮必须重新启动命令，重复三次，分别保存输出。该用例有一路主动取消，其余五路与重播校验一致，故不能报告六路全部成功。

构建测量另需现有 Go 模块缓存，以空编译缓存测三轮（操作系统文件缓存不清除）。单测加 `-count=1` 不复用测试结果。模块缓存只读挂载，构建产物不写源码目录。

```sh
docker run --rm --pull never --network none --cpus 2 --memory 2g --platform linux/arm64 \
  -v "$PWD/server:/work/server:ro" -v "$PWD/scripts:/work/scripts:ro" \
  -v "$PWD/tmp/modules:/modules:ro" -e GOMODCACHE=/modules -e GOPROXY=off \
  -e GOMAXPROCS=2 -e GOMEMLIMIT=512MiB -w /work easy-p0-lab:local \
  python3 -u scripts/p0/bench_build.py > tmp/benchmark11/build.jsonl 2> tmp/benchmark11/build.stderr
```

短时入口回归使用 `benchmark.py run --seconds 1 --idle-seconds 1 --rounds 1 --rows 1000`；`validate` 应拒绝该输出。Linux 中运行 `python3 -m unittest test_benchmark -v` 验证命令行为，macOS 跳过真实 `/proc` 采样项，其余校验照常运行。RSS 仅统计 Go 服务；每秒采样一次，短峰可能漏采。容器内存包含实验 Python 客户端和文件缓存，不能当作纯服务内存或部署整体占用；后者需把负载客户端移到部署配额之外再测。CPU 秒、磁盘读写是服务进程的阶段首末采样差；磁盘为 Linux 实际 I/O，热缓存可为零。

校验器仅确认标准环境持续负载证据完整，不能据此宣告整张 V11 或 Java 对照通过，也不把性能超目标当作功能错误隐去。

## 本轮结果

十万条检索的[完整三轮输出](evidence/v11-search.jsonl)已经通过 `evidence.py search` 校验。每轮各类预热 10 次，再计时 100 次；含首、中、末页及三组候选规模。三轮索引耗时 1.912 / 1.854 / 1.816 秒，各增加 55,849,624 字节。单条增量更新耗时 10.877 / 13.514 / 4.650 ms，文件长度变化均为 0，回读确认新词生效、旧词消失。11 类固定查询无漏召回、误命中、错误和排序偏差，单类单轮最高 P95 为 0.470 ms。

| 指标（ms） | 第一轮 | 第二轮 | 第三轮 | 对照目标 |
| --- | ---: | ---: | ---: | --- |
| 冬夜首页 | 97.354 | 90.083 | 98.274 | 均 ≤ 100 |
| 冬夜中页 | 115.658 | 115.114 | 114.344 | 均超 100 |
| 冬夜末页 | 150.634 | 143.844 | 145.965 | 均超 100 |
| 近似零结果（99,991 候选） | 148.422 | 149.103 | 153.840 | 均 ≤ 300 |
| 近似高命中（99,994 候选） | 166.725 | 162.408 | 161.732 | 均 ≤ 300 |

独立检索实验复用长连接；常规持续负载每次新建连接，端到端时延包含建连。两组条件不同，不能用差值直接估计并发原音的独立开销。

本轮深分页仍未达标，保留 100 ms 参考值。不能以低命中查询速度替代高频词排名、计数及深分页成本，也不能用本轮与历史轮的差值推断独立优化效果。

持续负载首两轮完整且无错误，第三轮仅空闲记录，实验容器退出时未留下完整结束证据；校验命令拒绝该输出，本次持续负载判为未完成。物理扫描发现损坏文件会阻止确认，入口已调整为先验证损坏预览，再从本次临时样本移除损坏文件重新预览入库。转码三次共享用例已通过；构建测量与第三轮持续负载正在补跑，最终结果以随附证据为准。

## 未验证项和最小复验

- Java 对照：提供可解析 `5d0f954` 的只读源码或固定镜像、启动说明及隔离合成测试库；在同一隔离主机部署独立数据库和网关，固定版本、配额总和和索引。核对行为等价、固定输入 ID 后，按 Java/Go、Go/Java、Java/Go 交替运行三轮，逐项统计组件和整体内存、CPU、磁盘、延迟及失败率。旧版没有的歌词、拼音等能力标不适用，不能算空结果更快。
- 低配和高配：在独占或说明干扰的 1/1、4/4 环境运行同一命令并回读硬配额；四档输入除十万条外都需补完整测量。硬配额允许模拟，NAS 和原生 amd64 则需真实条件。
- 完整组合负载：当前分别测常规与二十路原音，小样本物理增量扫描与事件并写另测；还需在持续播放中叠加物理增量扫描和写入，固定 100 名成员及更长曲库。扫描不能替换为元数据批量写入。
- 内存压力、转码组件：持续原音阶段不运行 FFmpeg；转码峰值独立采样，不能和服务峰值直接相加冒充同一时刻的整体峰值。超出能力范围的曲目轮换、多碟和真实终端卡顿另立复验条件。
