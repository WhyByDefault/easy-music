# ADR 0008 · 选用纯 Go SQLite 驱动（modernc.org/sqlite）

**状态**　已采纳（P0-12 正式选型结论，细化 [ADR 0002](0002-sqlite.md) 的驱动选型待决项）。依据见 [V02 驱动对照](../development/drivers.md)、[V04 检索记录](../development/search.md)、[V10 双架构打包](../development/package.md)、[V11 性能记录](../development/benchmark.md)与 [P0-12 结项复核](../development/p0-decision.md)。

## 背景

[ADR 0002](0002-sqlite.md) 确定了本机 SQLite WAL、版本化迁移、显式 SQL 与 sqlc 路线，但将“纯 Go（`modernc.org/sqlite`）还是 CGO（`mattn/go-sqlite3`）”留待 P0 实测后裁决。若长期保留双驱动条件编译，会增加构建矩阵、连接参数差异（`_pragma=` 与 `_` 查询键）及安全补丁维护成本，因此 P1 正式服务端需要选定唯一生产驱动。

## 对比证据

以下汇总 P0 在同一套 SQL 迁移（v5）、sqlc 生成查询、连接上限（6）、WAL、`synchronous=FULL`、`busy_timeout=5000` 和外键约束下的实测对比。

| 维度 | 纯 Go：`modernc.org/sqlite v1.64.0` | CGO：`github.com/mattn/go-sqlite3 v1.14.55` | 结论偏向 |
| --- | --- | --- | --- |
| 内置 SQLite 版本 | 3.54.1（C-to-Go 转译） | 3.55.0（C 源码合并） | 均支持 WAL、FTS5、`VACUUM INTO`、`json_each` |
| 构建与跨架构分发 | `CGO_ENABLED=0`，无 C 编译器与目标平台 libc 依赖；V10 已验证 Linux `amd64`/`arm64` 可复现交叉构建（两次编译 SHA-256 完全一致） | 需 `CGO_ENABLED=1`、GCC 及 `-tags sqlite_cgo,sqlite_fts5`；跨架构发布需各自原生构建机或交叉 C 工具链 | **纯 Go 优势明显** |
| 许可证与合规 | BSD-3-Clause，与 Apache-2.0 兼容；含 `modernc.org/libc` 等传递依赖，发布前收齐声明 | MIT，与 Apache-2.0 兼容；内置公有领域 SQLite C 源码 | 持平（均兼容） |
| 二进制与内存资源 | V02 产物约 14.97 MB（arm64）/ 15.73 MB（amd64）；V10 产物约 16.11 / 16.98 MB；V02 RSS 比 CGO 高约 0.8–1.1 MiB；V11 十万条 2C/2G 持续负载空闲 RSS P95 11.7–11.9 MB，常规 24.8–26.7 MB，20 路串流 23.5–23.7 MB（远低于 50/150 MB 目标） | V02 产物小约 2.0 MB（arm64 12.92 MB / amd64 13.75 MB）；V02 RSS 略低约 1 MiB；未在 V11 十万条持续负载单独跑长测 | 产物差约 2 MB 对单服务及 472–521 MB 容器可忽略；纯 Go 内存余裕充足 |
| FTS5 检索与分页 | V02/V04/V11 完整通过；V11 10 万条 11 类低命中 P95 0.089–0.470 ms（V04 初轮 0.091–0.393 ms，V04 复测单轮高值 2.585 ms）；大候选模糊检索 P95 148–175 ms；高频词深分页 P95 113–166 ms（根因为 `COUNT(*)` + `CASE` 排序 + `OFFSET`，属查询与分页设计问题） | V02 及 V04 小样本、可见性变更、重启与快照恢复全部通过；未在 10 万条基准单独复测 | 正确性一致；高频深分页瓶颈不在驱动层 |
| 并发写入、竞态与恢复 | V03 单写者串行下 30 轮并发读写 + 模拟扫描 + `SIGKILL` 精确恢复 3,200 曲与 300 事件，0 次 503 重试，`integrity_check=ok`；V02 `VACUUM INTO` 快照恢复 999 条逐项一致；V05/V08 走 SQLite 的 23 项扫描与导入回归（另 10 项转码回归不走 SQLite）通过；GitHub Actions `ubuntu-latest`（x86_64）常规与 `-race` 检查通过 | V02、V03、V04、V05/V08 全部 23 项扫描与导入回归及 `ubuntu-latest` `-race` 全部通过；V02 1,000 条单批写入比纯 Go 快约 0.7–1.0 ms（arm64 3.3–4.1 ms vs 4.0–4.7 ms；amd64 模拟 13.4–16.2 ms vs 17.2–23.1 ms） | 正确性一致；1k 批量写 ~1 ms 差距在文件 I/O、FFmpeg 与网络开销前可忽略 |

## 决策

1. **选定 `modernc.org/sqlite` 作为 EasyMusic P1 及后续版本的唯一生产 SQLite 驱动**，保持 `CGO_ENABLED=0` 构建路径，满足 [ADR 0001](0001-deployment.md) 的跨架构单文件与单容器低维护交付目标。
2. **保持驱动无关的数据访问边界**：所有正式业务继续通过标准库 `database/sql`、`sqlc` 及标准 SQLite SQL / FTS5 / `VACUUM INTO` 编写，仅在 `platform` 模块的数据库打开入口封装驱动名称与连接参数，避免在业务层引入驱动私有 API。
3. **移除双驱动维护负担**：P0 期间暂保留双驱动检查以维持既有实验可复现；进入 P1 建立正式 `easymusic` 服务与迁移基线后，正式构建只依赖 `modernc.org/sqlite`，在淘汰 P0 原型时移除 `cgo.go` 与 `github.com/mattn/go-sqlite3` 依赖。

## 已知缺口与重评条件

本决策基于充分的跨架构构建、正确性、并发恢复与 2C/2G 十万条持续负载证据作出，但明确保留以下未验证边界：

- 尚未在原生 `linux/amd64` 裸机硬件运行 10 万/30 万条长期性能基准（仅在 `ubuntu-latest` x86_64 CI 验证功能与 `-race`，在 arm64 宿主模拟运行了 V02/V10 amd64 容器）。
- 尚未验证物理掉电（存储控制器与 `fsync` 层）恢复，仅验证了进程 `SIGKILL`。
- 尚未在 CGO 驱动上复跑 10 万条检索与持续负载长测。

出现以下任一条件时，应触发重评并评估切回 `mattn/go-sqlite3` 或其他驱动：

1. P1/P3 在原生 `linux/amd64` 或 1C/1G、30 万曲库真实负载下，经性能剖析证实纯 Go 驱动本身（而非 SQL 查询、索引或事务粒度）造成不可接受的 CPU 占用或写入延迟。
2. `modernc.org/sqlite` 出现长期未修复的上游 SQLite 严重缺陷、安全漏洞或目标平台 ABI 兼容问题。
3. 未来明确引入仅 C 扩展才能提供的 SQLite 能力（例如原生 C 分词器）且纯 Go 方案无法满足。

[第三方材料清单](../../THIRD_PARTY.md) · [P0-12 结项复核](../development/p0-decision.md)
