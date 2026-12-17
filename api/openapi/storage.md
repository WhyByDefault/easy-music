# P0 曲库实验 v1

仅启用隔离实验版本，使用本地临时目录和虚构身份。除健康请求外须带 `X-P0-Member: demo`，缺失或无效返回 401。该约定只用于本机实验，不具备生产鉴权能力。下列路径均以 `/v1` 开头。成功返回 200 JSON，失败遵循[统一错误约定](README.md)，业务错误只展示 detail。

| 方法与路径 | 输入与结果 |
| --- | --- |
| POST /tracks | 1–1000 项数组，每项为 `{"id":1,"title":"初雪"}`。ID 为正整数，标题为非空白的 1–200 字符。原子新增，返回 `{"written":1}`。重复 ID 返回 409 并整批回滚 |
| PUT /tracks/{id} | `{"title":"夏雨"}` 替换标题并更新索引，返回该曲目。未知 ID 返回 404 |
| DELETE /tracks/{id} | 仅删除实验元数据和索引，返回 `{"deleted":true}`。未知 ID 返回 404 |
| GET /tracks | 可选 offset（默认 0）、limit（默认 20，上限 100）和 term（单个全文词，按字面量匹配）。按 ID 升序返回 `{"items":[{"id":1,"title":"初雪"}]}`，无匹配返回空数组 |
| POST /snapshot | 用一致性快照在数据目录产生固定名称 snapshot.db，不接受路径，已存在返回 409。返回 `{"saved":true}`。恢复只在新空目录放入该快照并改名为 p0.db 后启动，禁止覆盖运行库 |
| GET /storage | 返回 engine（SQLite 版本）、journal（wal）、synchronous（2）、busyMs（5000）和 integrity（ok）。供驱动探针核验 |

字段类型、分页或范围无效返回 400。503 表示存储暂不可用。该实验的物理删除仅针对合成数据，正式曲库采用下架语义。
