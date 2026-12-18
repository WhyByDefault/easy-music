# ADR 0002 · SQLite WAL、显式 SQL 和驱动对照

**状态**　已采纳设计，正式驱动选型已由 [ADR 0008](0008-sqlite-driver.md) 确定为纯 Go 驱动 `modernc.org/sqlite`。参见[立项索引](../product/decisions.md) Q8、Q58–Q60、Q71。

## 背景

旧数据库承担模糊检索、跨请求锁、事务与去重。替换引擎必须保留对应可见行为，特别是并发写入和中断恢复。

## 决策

采用本机 SQLite WAL 和版本化迁移，通过 database/sql 与 sqlc 执行可审查的 SQL。连接、短事务和写入调度由服务端管理。P0 对比纯 Go 与 CGO 后再选唯一生产驱动。

## 代价与重评条件

不维护 PostgreSQL 兼容分支。需验证索引能力、跨架构构建、WAL 增长和备份。若目标机器出现不可接受的锁等待，先评估事务长度与并发额度。

[相关设计与验收依据](../specs/benchmark.md)
