# V02 · 两种 SQLite 驱动

按 [ADR 0002](../adr/0002-sqlite.md) 对照[两个候选](../../THIRD_PARTY.md)。在 server 下运行 `sqlc generate`（1.31.1）并用 `git diff --exit-code -- internal/catalog/queries` 核对。CRUD 采用生成查询，FTS5、诊断和 VACUUM INTO 采用显式 SQL。服务使用 6 个连接上限、WAL、FULL、5 秒忙等待、外键检查和相同的触发器索引。仅在隔离目录用 `-store new` 显式新建，不升级旧库。快照恢复到新目录，禁止覆盖已有文件。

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
