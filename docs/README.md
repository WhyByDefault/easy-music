# EasyMusic 项目手册

**当前进度** P0 技术验证已完成复核，通过 [ADR 0008](adr/0008-sqlite-driver.md) 选定纯 Go SQLite 驱动，[P0-12 结论](development/p0-decision.md)裁决**有条件进入 P1**（未达标分页与多档环境缺口带入 P1/P3 补验，本机入口见[工程入口](development/README.md)）。首次接手可从下面三个问题开始。

| 想解决的问题 | 先读 | 接下来 |
| --- | --- | --- |
| 谁会使用、什么算完成？ | [定位](product/vision.md) · [需求](product/requirements.md) | [迁移对照](product/feature-matrix.md) · [路线图](product/roadmap.md) |
| 为什么这样设计？ | [决策索引](product/decisions.md) · [术语](../GLOSSARY.md) | [架构](architecture/overview.md) · [ADR](adr/README.md) |
| 第一项开发做什么？ | [P0 规格](specs/p0.md) · [任务依赖](tasks/p0/README.md) | [P0-01](../.scratch/p0/issues/01-bootstrap.md) · [测试与验收](agents/testing.md) |

## 按角色阅读

- 部署者可先了解[存储布局](../deploy/README.zh-CN.md)、[旧音频迁移](guides/migration.zh-CN.md)与[发布检查](releases/README.md)。
- 服务端开发者查阅[模块边界](architecture/server.md)、[存储与恢复](architecture/storage.md)、[流媒体](architecture/streaming.md)、[AudioRelay](architecture/audiorelay.md)与[接口契约](../api/openapi/README.md)。
- 客户端开发者查阅[多端行为](architecture/clients.md)、[Android 设计](../android/DESIGN.md)、[管理后台设计](../admin/DESIGN.md)。
- 贡献者查阅[开发流程](agents/development.md)、[任务跟踪](agents/issue-tracker.md)、[工程检查](development/README.md)和[性能实验](specs/benchmark.md)。

产品规则改动先改需求及对应迁移项。长期技术取舍更新 ADR。实际测试记录附在任务或版本记录，未经实测的目标不可写成发布能力。
