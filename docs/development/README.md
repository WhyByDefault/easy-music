# 本地工程入口

使用 Git、Python 3.9+、C 编译器和 Go 1.26.12（模块最低 1.26.0）。在仓库根目录执行，允许本机回环连接。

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

## V06 · 原音直传

首轮实现 c8ed950 的 [#6](https://github.com/yongchangsong/easy-music/issues/6) 实验使用与 V01 相同的本机环境和软配额。运行 `./scripts/check.sh`，或构建后运行 `GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p test_audio.py -v`。脚本传入 `-sample -port 0 -data <临时目录>`，按[接口约定](../../api/openapi/README.md)模拟身份和下架。无生产鉴权，禁止使用真实音频。

[合成与续传示例](../../scripts/p0/test_audio.py)生成单个 30 秒、48 kHz、双声道 16 位 PCM WAV，5,760,044 字节，文件 SHA-256 为 `c3d79352f17ba1fa3e028926196c5f772fb648060d04322ba89bf618bb42e056`。从原文件定位读取，不调用转码进程。完整 GET、HEAD、普通、开放、后缀和多段请求通过。读到 123,457 字节主动断开，使用原 ETag 续传得 206，旧 ETag 得 200，分别追加与覆盖后逐字节一致。修复零长度后缀与超过 8 段时误返 206，复验均为 416。未授权、未知、文件失联和已下架分别为 401、404、503、410。

本机回环 6 客户端同时发起完整 GET，首字节时间含建连，每轮第一个客户端收到 1 字节后主动断开，其余 5 个完成且摘要一致，非预期中断 0。首轮随全套检查，后两轮单跑 test_concurrent。原始毫秒值如下。

```text
1.095 1.302 1.571 1.174 1.823 1.477
0.836 0.353 0.745 0.626 0.547 0.475
0.601 0.417 0.896 0.526 0.740 0.577
```

缓存未清，计时不含启动阶段生成摘要的成本。未验证 NAS、持续播放和 20 路标准配额，结果不能用于容量承诺。

审查复验覆盖原始 HEAD 响应头后零字节、符号链接拒绝和 If-Match 不匹配的 412 JSON 错误。完整下载与两次恢复结果均由 wave 解析并读出 1,440,000 个双声道 PCM 帧。使用 Go 构建依赖清单核对未引入 os/exec，未验证硬件音频输出。

## V02 · 驱动对照

[实验记录和复现步骤](drivers.md) · [隔离接口](../../api/openapi/storage.md)。首次检查需要下载已锁定的 Go 模块，缓存齐全后可离线运行。驱动仅用于实验，正式选择留给 P0-12。
