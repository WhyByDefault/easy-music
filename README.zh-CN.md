# EasyMusic

[English](README.md) · **简体中文** · [路线图](docs/product/roadmap.md) · [参与贡献](CONTRIBUTING.zh-CN.md)

EasyMusic 是给个人、家庭和小型朋友圈使用的自托管音乐项目。一台服务器管理一份共享曲库，每位用户都有自己的收藏、歌单和听歌记录。

> **[P0 技术验证](docs/specs/p0.md)已完成复核（有条件进入 P1）。** 核心可行性已验证，正式选定纯 Go SQLite 驱动（[ADR 0008](docs/adr/0008-sqlite-driver.md)），性能与多档环境缺口记入 [P0-12 结项复核](docs/development/p0-decision.md)。本机原型只用于合成数据实验，Android 安装包和公开容器镜像仍在规划中。

## 产品规划

- **单服务部署。** Go 服务内嵌 Web 管理后台，SQLite 保存业务数据，镜像包含 FFmpeg 和 ffprobe。音乐可以留在 NAS。
- **原生听歌。** 首先支持 Android 的后台播放、同步歌词、离线下载和账号切换，后续扩展 iOS、macOS 和 Windows。
- **自主运行。** 管理员创建用户。局域网听歌无需官方账号，默认关闭遥测。
- **可选导入。** 纯文本歌单在本地匹配。独立配置 AudioRelay 后可使用外部搜索、歌单链接解析和音乐导入。

## 从哪里开始

| 目标 | 入口 |
| --- | --- |
| 了解产品与交付计划 | [文档导航](docs/README.md) · [产品需求](docs/product/requirements.md) |
| 准备部署环境 | [存储与部署规划](deploy/README.zh-CN.md) |
| 从旧 Java 版带回音乐 | [迁移计划](docs/guides/migration.zh-CN.md) · [功能对照](docs/product/feature-matrix.md) |
| 理解技术取舍 | [总体架构](docs/architecture/overview.md) · [架构决策](docs/adr/README.md) |
| 查看核心服务计划 | [P1 规格](docs/specs/p1.md) · [任务与 Issue](docs/tasks/p1/README.md) · [P0 归档](docs/tasks/p0/README.md) |
| 私下报告安全问题 | [安全反馈](SECURITY.md) |

工程规格使用简体中文，面向用户的说明提供中英文版本。在仓库根目录运行 `./scripts/check.sh`，需要 Git、Python 3.9+、sqlc v1.31.1、Go 1.26.12 和用于 SQLite 对照的 C 编译器。检查包含文档校验、原型构建和真实 HTTP 测试。用 `server/bin/p0 -data "$(mktemp -d)"` 启动，另开终端执行 `curl http://127.0.0.1:8080/v1/health`，按 Ctrl+C 停止服务。

[Apache License 2.0](LICENSE) · [第三方材料](THIRD_PARTY.md)
