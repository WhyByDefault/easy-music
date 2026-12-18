# EasyMusic

[English](README.md) · **简体中文** · [路线图](docs/product/roadmap.md) · [参与贡献](CONTRIBUTING.zh-CN.md)

EasyMusic 是给个人、家庭和小型朋友圈使用的自托管音乐项目。一台服务器管理一份共享曲库，每位用户都有自己的收藏、歌单和听歌记录。

> **[P1 核心服务](docs/specs/p1.md)开发中，尚未完成阶段验收。** 当前正在推进[服务启动与存储恢复](https://github.com/yongchangsong/easy-music/issues/14)。[P0 结项复核](docs/development/p0-decision.md)批准有条件进入 P1，记录了性能与环境补验要求。Android 安装包和公开容器镜像尚未发布。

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

工程规格使用简体中文，面向用户的说明提供中英文版本。

## 本地试运行 P1 服务

准备 Git、Python 3.9+、sqlc v1.31.1、Go 1.26.12 和 P0 驱动对照所需的 C 编译器。在仓库根目录运行[工程检查](docs/development/README.md)，通过后用独立的临时目录启动服务。

```sh
./scripts/check.sh
EASYMUSIC_DATA_DIR="$(mktemp -d)" server/bin/easymusic
```

另开终端执行 `curl http://127.0.0.1:8080/v1/health`，就绪时返回 `{"ready":true}`。在服务终端按 Ctrl+C 停止。P0 原型仅用于合成数据实验，请勿与 P1 共用数据目录。

[Apache License 2.0](LICENSE) · [第三方材料](THIRD_PARTY.md)
