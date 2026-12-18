# V02 · 两种 SQLite 驱动

按 [ADR 0002](../adr/0002-sqlite.md) 对照[两个候选](../../THIRD_PARTY.md)。在 server 下运行 `sqlc generate`（1.31.1）并用 `git status --short -- internal/catalog/queries internal/history/queries` 核对。CRUD 采用生成查询，FTS5、诊断和 VACUUM INTO 采用显式 SQL。服务使用 6 个连接上限、WAL、FULL、5 秒忙等待、外键检查和相同的触发器索引。仅在隔离目录用 `-store new` 显式新建，不升级旧库。快照恢复到新目录，禁止覆盖已有文件。

## 复现

运行根目录 `./scripts/check.sh`，或在 Linux 下用 `sh scripts/p0/linux-drivers.sh`。双架构复现使用以下命令，预先拉取对应架构的镜像并缓存模块。

```sh
(cd server && go mod download)
for arch in arm64 amd64; do
  docker run --rm --network none --cpus 2 --memory 2g --platform linux/$arch \
    -v "$PWD/server:/work/server:ro" -v "$PWD/scripts:/work/scripts:ro" \
    -v "$(go env GOMODCACHE):/modules:ro" -e GOMODCACHE=/modules -e GOPROXY=off \
    -w /work golang:1.26.12 sh scripts/p0/linux-drivers.sh
done
```

每组用种子 20261218 生成 1,000 条元数据。先核对新增、稳定分页、更新、删除、批次冲突回滚、旧词消失、新词命中、快照独立性及恢复后全部 999 条和查询结果。性能阶段每轮新库，单次 HTTP 批量写入，预热 10 页后轮读 100 页，每页 100 条，P95 取第 95 个顺序统计量。读写含编码、回环和解析。RSS 为回读后 /proc 采样，非峰值。镜像内 Go 1.26.12、GCC 14.2、Python 3.13.5，容器本地临时文件，未清缓存，2 CPU、2 GiB，GOMAXPROCS=2、GOMEMLIMIT=512MiB。arm64 为同架构 Linux 虚拟机，amd64 为模拟运行，均在目标环境构建，未交叉编译。

## 实测

eb25f72，两架构共四组构建及验收全部通过。纯 Go 携带 SQLite 3.54.1，CGO 携带 3.55.0。每轮预期的 WAL、同步级别 2、忙等待 5000 ms 和完整性 ok 均符合。以实际运行顺序记录，每组共三轮。

| Linux 架构 | 候选 | 文件字节 | RSS KiB | 启动 ms | 写入 ms | 读中位 ms | 读 P95 ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| arm64 | pure | 14973135 | 15084 | 11.661 | 4.521 | 0.109 | 0.122 |
| arm64 | cgo | 12919920 | 14156 | 13.194 | 3.548 | 0.104 | 0.123 |
| arm64 | cgo | 12919920 | 14000 | 12.288 | 4.147 | 0.095 | 0.108 |
| arm64 | pure | 14973135 | 15016 | 12.829 | 4.279 | 0.102 | 0.118 |
| arm64 | pure | 14973135 | 14848 | 12.748 | 4.585 | 0.108 | 0.124 |
| arm64 | cgo | 12919920 | 14100 | 12.571 | 3.521 | 0.096 | 0.117 |
| amd64 | pure | 15726711 | 56380 | 87.156 | 23.065 | 0.173 | 0.196 |
| amd64 | cgo | 13750136 | 55232 | 83.504 | 14.474 | 0.176 | 0.242 |
| amd64 | cgo | 13750136 | 55332 | 95.475 | 16.207 | 0.178 | 0.265 |
| amd64 | pure | 15726711 | 56112 | 88.838 | 18.992 | 0.180 | 0.250 |
| amd64 | pure | 15726711 | 56360 | 87.763 | 18.086 | 0.184 | 0.212 |
| amd64 | cgo | 13750136 | 55272 | 81.750 | 14.932 | 0.161 | 0.191 |

生成输入 JSON SHA-256 为 `64d1e88bc5eecfd888ee988071cf38921f035145f6d62887e94ce3237cd1e43a`。每组 300 次计时读，错误 0。逐请求耗时由脚本输出。两种驱动满足本轮行为要求。后续实验默认 pure，免 C 工具链，保留 cgo 作为对照，其二进制在两平台均更小。引擎版本、模拟开销与文件缓存都会影响比较，不能据此断言驱动性能优劣。尚未测原生 amd64 硬件与持续负载，P0-12 决定正式驱动。

审查后补验空目录要求、匿名健康请求和无身份拒绝，失败轮输出错误类型与超时计数并保留非零退出。并发及异常中止恢复另见 P0-03。
