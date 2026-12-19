# EasyMusic 协作入口

- 工程说明和注释用简体中文，标识符用英文。改前查 `git status`，保留已有修改，改后审读完整差异及新增文件。
- 新阶段规划、拆票或实现前按任务范围查[开发流程](docs/agents/development.md)、[架构边界](docs/agents/architecture-rules.md)及模块约定。
- 交付前在根目录运行 `./scripts/local.sh ./scripts/check.sh`，按[验收规则](docs/agents/testing.md)补充专项验证。环境与命令见[工程入口](docs/development/README.md)。
- 新依赖先确认。凭据、私人配置、音频、签名材料和本机路径不得入库。迁移、删除数据或不可逆策略变更须先说明影响与回滚方案，等待人工审核。提交、推送、发布及远端写入均须明确授权。

## Agent skills

### Issue tracker

按 [GitHub Issues 规则](docs/agents/issue-tracker.md)处理任务票。自动选票时查[路线图](docs/product/roadmap.md)。

### Triage labels

分诊时查[标签表](docs/agents/triage-labels.md)。

### Domain docs

单一领域上下文（single-context）。业务改动按[领域说明](docs/agents/domain.md)定位术语、需求和决策。
