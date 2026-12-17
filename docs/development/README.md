# 本地工程入口

使用 Git、Python 3.9+ 和 Go 1.26.12（模块最低 1.26.0）。在仓库根目录执行，允许本机回环连接。

```sh
./scripts/check.sh
```

脚本检查文档、任务依赖，运行 Go 静态检查、测试和构建，再在临时目录启动真实服务。CI 使用同一入口。新增文件也参与检查，交付前另查 `git status --short --untracked-files=all`。旧版对照只允许独立副本。

## V01 · 本机启动

按 ADR 0001 使用 Go 标准库 HTTP、信号处理及命令行解析，无需第三方框架。P0 仅用于隔离实验，勿连接真实曲库。单独构建和启动可执行以下命令。

```sh
(cd server && go build -trimpath -o bin/p0 ./cmd/p0)
server/bin/p0 -data "$(mktemp -d)" -port 8080
```

另开终端运行 `curl -i http://127.0.0.1:8080/v1/health`，预期见[健康契约](../../api/openapi/README.md)。用 Ctrl+C 或 SIGTERM 退出。必填 `-data` 指向现有可写目录，端口默认 8080，0 表示自动选取，标准输出首行给出实际回环地址。无效参数、不可写目录和端口占用会报错退出，不回显输入。

[启动测试](../../scripts/p0/test_bootstrap.py)从创建进程前计至首次成功健康响应。macOS 27 arm64、10 核 24 GiB、本地磁盘、Go 1.26.12、Python 3.15.2，空目录，GOMAXPROCS=2、GOMEMLIMIT=512MiB（软约束，无系统硬配额），未清文件缓存。8a817b3 的首轮原始记录如下。

```text
port=50885 ready_ms=493.332
port=50885 ready_ms=7.064
port=50885 ready_ms=5.632
```

首次用 -port 0，后两轮指定同一端口，模拟目录失联时 503，恢复后 200。仅为功能实验，Linux 双架构与正式负载另验。

8a817b3 本地干净克隆运行同一检查，三次分别为 5.007、4.703、4.147 ms。只读目录、端口占用、无效配置均按预期拒绝。审查后固定本轮二进制，补充分项参数错误、脱敏、响应头与布尔值断言，最终复验见 [#1](https://github.com/yongchangsong/easy-music/issues/1)。
