# 参与 EasyMusic

[English](CONTRIBUTING.md)

当前正在开发 [P1 核心服务](docs/specs/p1.md)，欢迎评审规格、贡献实现和可复现的测试。先查阅[任务索引](docs/tasks/p1/README.md)，再到 [P1 里程碑](https://github.com/yongchangsong/easy-music/milestone/2)核对任务状态与前置依赖。技术验证记录见 [P0 归档](docs/tasks/p0/README.md)。

1. 查阅[领域术语](GLOSSARY.md)和相关规格。修改行为前，先说明预期结果及至少一个失败场景。
2. 从 `main` 开短分支，每个 PR 聚焦一项可独立验证的改动。跨端接口先更新契约，再改调用方。
3. 在仓库根目录使用 Git、Python 3.9+、sqlc v1.31.1、Go 1.26.12 和用于 SQLite 对照的 C 编译器运行 `./scripts/check.sh`。列出相关测试结果和无法验证的条件。见[构建说明](docs/development/README.md)。
4. 同步面向用户的中英文文档。界面改动附实际截图，性能结论附同等条件的测量结果。

优先使用已有依赖。新增依赖前先讨论用途、许可证和维护成本。测试用合成音频和虚构元数据。不要提交真实曲库、私人配置、签名密钥、未经许可的素材或第三方平台抓取实现。复用材料按[第三方清单](THIRD_PARTY.md)标明来源。

安全问题按[私密反馈流程](SECURITY.md)处理。
