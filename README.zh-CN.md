# EasyMusic

[English](README.md) · **简体中文** · [路线图](docs/product/roadmap.md) · [参与贡献](CONTRIBUTING.zh-CN.md)

EasyMusic 是给个人、家庭和小型朋友圈使用的自托管音乐项目。一台服务器管理一份共享曲库，每位用户都有自己的收藏、歌单和听歌记录。

> **项目仍在开发中，尚未发布稳定版。** 当前阶段和交付目标见[路线图](docs/product/roadmap.md)，任务进度见 [GitHub Issues](https://github.com/yongchangsong/easy-music/issues)。

## 产品规划

- **单服务部署。** Go 服务内嵌 Web 管理后台，SQLite 保存业务数据，镜像包含 FFmpeg 和 ffprobe。音乐可以留在 NAS。
- **原生听歌。** 首先支持 Android 的后台播放、同步歌词、离线下载和账号切换，后续扩展 iOS、macOS 和 Windows。
- **自主运行。** 管理员创建用户。局域网听歌无需官方账号，默认关闭遥测。
- **可选导入。** 纯文本歌单在本地匹配。独立配置 AudioRelay 后可使用外部搜索、歌单链接解析和音乐导入。

## 从哪里开始

| 目标 | 入口 |
| --- | --- |
| 了解产品定位与需求 | [产品定位](docs/product/vision.md) · [产品需求](docs/product/requirements.md) |
| 准备部署环境 | [存储与部署规划](deploy/README.zh-CN.md) |
| 从旧 Java 版带回音乐 | [迁移计划](docs/guides/migration.zh-CN.md) · [功能对照](docs/product/feature-matrix.md) |
| 理解技术取舍 | [总体架构](docs/architecture/overview.md) · [架构决策](docs/adr/README.md) |
| 查阅规格与验证记录 | [项目手册](docs/README.md) · [工程实测](docs/development/README.md) |
| 私下报告安全问题 | [安全反馈](SECURITY.md) |

工程规格使用简体中文，面向用户的说明提供中英文版本。

## 本地试运行

准备 Git、Python 3.9+、sqlc v1.31.1、Go 1.26.12。在仓库根目录运行[工程检查](docs/development/README.md)，通过后用独立的临时目录启动服务。

```sh
./scripts/check.sh
EASYMUSIC_DATA_DIR="$(mktemp -d)" server/bin/easymusic
```

另开终端执行 `curl http://127.0.0.1:8080/v1/health`，就绪时返回 `{"ready":true}`。在服务终端按 Ctrl+C 停止。用包含 FFmpeg 和 ffprobe 的本地 Linux 镜像运行 `./scripts/local.sh --media test_first_play` 完成首播回归。[验收记录](docs/development/p1-first-play.md)也提供 P0 隔离复现命令。

## 播放原音

使用成员账号登录后，通过 `GET /v1/audio/{id}` 读取共享曲库中的曲目。用 `HEAD` 获取媒体类型、文件长度和强 ETag。续传时同时发送字节 `Range` 和携带上次 ETag 的 `If-Range`。验证值过期时，服务会忽略整个范围，包括格式无效或超出八段的请求。按 `Content-Length` 核对响应正文完整性。收到完整且匹配的 206 时追加字节，收到完整 200 时用原音覆盖已有片段。管理员试听沿用相同的可用性规则。参见[原音接口](api/openapi/README.md#正式原音读取)。

[Apache License 2.0](LICENSE) · [第三方材料](THIRD_PARTY.md)
