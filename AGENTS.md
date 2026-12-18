# EasyMusic 协作入口

- 开始前检查 Git 状态并保留已有修改。先读[领域说明](docs/agents/domain.md)、[架构边界](docs/agents/architecture-rules.md)和涉及模块的约定。代码标识符用英文，工程说明和注释用简体中文。
- 从[项目手册](docs/README.md)了解进度，按[路线图](docs/product/roadmap.md)确定当前活跃阶段。开发 [P1 核心服务](docs/specs/p1.md)前查阅[任务索引](docs/tasks/p1/README.md)，按[任务跟踪](docs/agents/issue-tracker.md)核对前置任务与实际授权，禁止把旧仓的任务号当成当前任务。
- 在仓库根目录运行 `./scripts/check.sh`。按照[开发流程](docs/agents/development.md)和[验收规则](docs/agents/testing.md)补充受影响的验证，审读完整差异及新增文件。当前检查范围见[工程入口](docs/development/README.md)。
- 新依赖需先确认。不要把私人配置、音频、签名材料或本机路径写入仓库。数据迁移、删除和不可逆策略变更须先说明影响和恢复办法并等人工审核。未获明确授权不提交、推送、发布或更改远程资源。

## Agent skills

### Issue tracker

在 yongchangsong/easy-music 的 GitHub Issues 跟踪任务，规格留仓。见 [任务跟踪](docs/agents/issue-tracker.md)。

### Triage labels

使用五个默认分诊标签。见 [分诊标签](docs/agents/triage-labels.md)。

### Domain docs

采用 single-context 布局。见 [领域说明](docs/agents/domain.md)。
