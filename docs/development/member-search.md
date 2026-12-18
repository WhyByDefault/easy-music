# P1-08 · 曲库浏览与检索验收

[用户说明](../guides/browse-search.zh-CN.md) · [成员 HTTP 契约](../../api/openapi/README.md#成员浏览与检索) · [固定词表与 HTTP 用例](../../scripts/p1/test_member_catalog.py)

## 投影与升级影响

上线前应在复制的曲库上核对升级快照及首次索引耗时。正式库从 v5 升到 v6，增加可重建的 FTS5、曲目、分组及待处理投影。升级保留曲目、来源、文件、账户、上传回执及管理员下架状态。失败时沿用平台迁移事务和升级前快照恢复。下行 SQL 只移除派生表和触发器，正式数据库迁移和回退必须先按项目规则审核。

曲库副本和手工状态的写事务同时登记待处理曲目及其变更标记。浏览和检索在同一 SQLite 快照核对待处理队列、索引版本和读结果。投影每批最多处理 128 首，在写事务外准备标签词元、注音和分组，提交时只发布标记仍一致的曲目。失败或并发更新留下的工作可在下次查询或重建时续用。来源可用状态从扫描已持久化的裁决读取。浏览与搜索过滤当前无关联副本或手工下架曲目后才计数、排序和分页。封面只有存在可见曲目引用时才能读取。

FTS5 以字符短语匹配中文和连写拼音，保留字段边界。检索按字段精确度和稳定曲目 ID 键集翻页。模糊候选采用单次编辑仍保留的两个文字片段之一召回，按投影行序截取 512 项后核验文本，连写拼音可核验单字错误的片段。换词或曲库投影更新后从首页重新查。搜索最长 100 个字符、8 个词，模糊仅支持至少 4 字符的单词。FTS 与模糊核验共用 250 ms 时限。带投影等待的搜索使用 4 秒取消期限，外部写锁等待可能延至 SQLite 的忙等待上限，逾期返回 `search_timeout`。浏览读取使用 5 秒等待期限。在高频扫描或大规模重建期间，等待读模型追平可能触发暂不可用。达到候选上限后，超过的近似候选可能未纳入结果。

## 注音来源

普通话字读音取自 Unicode 17.0.0 的 [Unihan 发布包](https://www.unicode.org/Public/17.0.0/ucd/Unihan.zip) 和 [kMandarin 属性说明](https://www.unicode.org/reports/tr38/tr38-39.html#kMandarin)。取首读音，去除声调组合记号，把带分音符的 `ü` 转为 `v`，随后按码点排序。仓库自维护常用多音词，采最长匹配后再回落单字读音。原包不入库，内嵌表只保留 44,348 条普通话注音。其版权归 Unicode, Inc.，按 [Unicode License V3](../../server/internal/catalogscan/unihan/LICENSE.txt) 分发。

| 文件 | SHA-256 |
| --- | --- |
| Unicode 17.0.0 `Unihan.zip` | `f7a48b2b545acfaa77b2d607ae28747404ce02baefee16396c5d2d7a8ef34b5e` |
| `kMandarin.txt` | `b90d167f76bfff77df49d7d884e924828cfec42656804463c05fe4c41f850aa1` |

```sh
curl -fsSLO https://www.unicode.org/Public/17.0.0/ucd/Unihan.zip
shasum -a 256 Unihan.zip
python3 scripts/p1/extract_mandarin.py Unihan.zip server/internal/catalogscan/unihan/kMandarin.txt
shasum -a 256 server/internal/catalogscan/unihan/kMandarin.txt
```

修改音表或多音词规则后需在隔离副本调用重建，核对固定样本的命中、禁止命中及顺序。

## 复现

在根目录构建正式服务，在具备 FFmpeg 和 ffprobe 的环境运行回归。测试使用独立 SQLite、虚构账号和可再生 FLAC，并联验上传、成员搜索、原音范围读取与手工下架。

```sh
./scripts/local.sh sh -c 'cd server && CGO_ENABLED=0 go build -o bin/easymusic ./cmd/easymusic'
EASYMUSIC_BINARY=server/bin/easymusic python3 -m unittest discover -s scripts/p1 -p test_member_catalog.py -v
```

520 首性能样本通过正式扫描和正式会话准备。每轮校对全部分页后，在首、中、末页分别预热 10 次和计时 100 次。HTTP 响应解析计入延迟。P95 取升序第 95 项。近似高候选、查询超时、取消和故障恢复单独报告。原始输出使用 JSONL，便于复核分位数。

```sh
./scripts/local.sh sh -c 'cd server && GOOS=linux GOARCH=arm64 CGO_ENABLED=0 go build -o bin/easymusic-linux ./cmd/easymusic'
docker run --rm --network none --cpus 2 --memory 2g --platform linux/arm64 \
  -v "$PWD:/work:ro" -w /work -e EASYMUSIC_BINARY=server/bin/easymusic-linux \
  -e GOMAXPROCS=2 -e GOMEMLIMIT=512MiB easy-p0-lab:local \
  python3 scripts/p1/bench_member_catalog.py
```

520 首合成曲目的数据规模独立于 P1-15 组合负载验收。真实 NAS、长歌词的生产分布及 10 万首以上曲库另行验证。

## 实测结果

独立功能分支基线为 `d1def54`。三轮使用 Linux arm64 虚拟机、Go 1.26.12 pure、FFmpeg 7.1.6、Python 3.13.5。容器硬配额回读为 `cpu.max=200000 100000` 和 `memory.max=2147483648`。服务使用 `GOMAXPROCS=2` 和 `GOMEMLIMIT=512MiB`。520 首样本的标题由 `冬夜 Winter 0000` 递增至 `冬夜 Winter 0519`，音频频率为 440–959 Hz。各轮用新隔离库，`冬夜` 命中全部 520 首。证据对应 Linux 二进制 SHA-256 `88b155ddd495fb3b661fa7772c40df3a1f6bff184ffc2588f4b3277563575895`。

| 场景 | 首页 P95（ms） | 中页 P95（ms） | 末页 P95（ms） |
| --- | --- | --- | --- |
| V11 浏览 | 0.335 / 0.646 / 0.338 | 0.314 / 0.378 / 0.250 | 0.362 / 4.014 / 0.266 |
| V12 全文 | 0.688 / 2.266 / 0.680 | 0.622 / 0.836 / 0.656 | 0.596 / 0.645 / 0.594 |

三轮合计 1,800 次计时请求，全部页按预期顺序返回，零错误。300 次宽泛近似查询均报告截断，实际核验上限为 512 条，零误命中，三轮 P95 为 2.218 / 1.517 / 2.112 ms。三轮取消重建请求后完整回读 520 首。模拟重建中途写入失败的响应为 503，隔离服务重启后完整回读 519 首，期间走正式下架接口隐藏的 1 首不会重新出现。[完整原始样本](evidence/p1-v11-v12-benchmark.jsonl)

96 首密集重复歌词的超时探针三轮耗时为 106.227 / 96.953 / 94.595 ms。单列压力探针把重复歌词扩大至 384 首，实际于 253.055 ms 返回 HTTP 503 `search_timeout`，下一次正常查询成功。另一条密集模糊查询尚未返回时断开连接，后续查询完整回读应命中的 519 首。用同一 Docker 命令增加 `-e EASYMUSIC_BENCH_LYRIC_TRACKS=384 -e EASYMUSIC_BENCH_ROUNDS=1` 复现。[超时原始样本](evidence/p1-v12-timeout.jsonl)

| 验收项 | 证据 | 判定 |
| --- | --- | --- |
| V11 · 成员浏览及权限切换 | 五类分页及关联、同名合唱和多碟顺序、伪造及跨作用域游标、封面与歌词、来源失联及重扫、手工下架和恢复，均在 Linux 上使用正式 HTTP | 通过 |
| V12 · 冻结词表及变更 | 中文、全拼和首字母、多词、歌词、模糊、精确优先、空结果及禁止命中；扫描歌词替换和重建，不记录搜索词 | 通过 |
| 已有库升级与回退 | 隔离 SQLite 从 v5 升到 v6，核对已有曲目登记为待索引，升级前快照和下行脚本均保留上传回执、元数据、曲目 ID 与下架状态 | 通过 |
| 通用回归 | macOS arm64 根目录 `./scripts/check.sh` 退出 0。缺少原生 FFmpeg 的场景在离线 Linux 容器分别执行 9 个曲库用例和 3 个成员浏览及检索用例 | 通过 |
| V10–V13 · 上传到成员原音 | 集成分支在离线 Linux arm64、Go 1.26.12、FFmpeg 7.1.6 的正式服务中上传 FLAC。成员按拼音找到同一曲目 ID，206 响应的字节、`Content-Range` 和强 `ETag` 均与源文件一致。下架后，搜索和文件夹不再显示该曲，详情返回 404，原音返回 410。重启后批次回执与下架结果一致 | 通过 |

## 整改复验

在 `ee66bf7` 的实现上复跑三轮，每轮 520 首，硬配额和采样方案同上。浏览首、中、末页 P95 为 0.235–0.666 ms，全文检索为 0.559–0.851 ms。合计 1,800 次计时请求零错误，分页无漏重。300 次模糊候选超限均返回截断提示。三轮均通过取消检索、取消重建和重建写失败后的重启恢复。隔离库持有写锁时搜索返回 `503 search_timeout`。写锁解除后再次查询，已下架曲目保持隐藏。拼音模糊新增单字符错误的片段测试。重新从官方归档导出，与仓内注音表逐字节一致。[整改后三轮原始样本](evidence/p1-v11-v12-reviewed.jsonl)

384 首重复长歌词压力探针在 252.102 ms 返回 `503 search_timeout`，随后正常查询成功。整改后二进制 SHA-256 为 `5aa63166af9c7283f28539ff83d4b97a2e45317e808b63c2df367bfe48113d7e`。持续写入下的大库追赶和生产组合负载留 V23 实测。[整改后超时样本](evidence/p1-v12-reviewed-timeout.jsonl)
