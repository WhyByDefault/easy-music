# Go 服务端

按[模块边界](../docs/architecture/server.md)确定职责。改持久化时查[存储](../docs/architecture/storage.md)，改播放链路时查[流媒体](../docs/architecture/streaming.md)，改 API 时先核对[契约](../api/openapi/README.md)。

- 模块名为 `github.com/yongchangsong/easy-music/server`。Go 版本、启动入口及逐项验证见[工程说明](../docs/development/README.md)。
- 入口只做传输与基础校验，业务操作负责归属、状态和幂等。除刻意公开的最小入口外默认要求有效身份。
- SQL 与版本迁移可独立审读。显式事务、批量读写、UTC 时间和稳定分页。禁止自动改表，禁止把慢速外部调用放入写事务。
- 优先用隔离真实数据库、合成媒体和端到端请求验证，可见结果优先于内部执行路径。请求日志保留关联标识并移除凭据和私人数据。
