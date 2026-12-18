# 任务跟踪与依赖

任务进度和依赖以 [GitHub Issues](https://github.com/yongchangsong/easy-music/issues) 为准。规格和任务卡留仓，按阶段索引区分阶段内编号与 Issue 编号，不沿用旧仓票号。

## 仓库和权限

操作前用 `git remote -v` 和 `gh repo view --json nameWithOwner` 核对目标为 `yongchangsong/easy-music`。禁止向旧版或 AudioRelay 仓库写入。提交、推送、发布、改票、评论、关票和标签操作各自须获明确授权。

## 读写与依赖

- 开工前用 `gh issue view <编号> --json title,body,labels,comments,blockedBy` 回读任务。补齐截断的依赖，全部前置关闭后才可开始。分诊见[标签表](triage-labels.md)。
- 建票前用 `gh issue list --state all` 查重。按前置顺序发布到阶段同名里程碑，正文链接对应版本的规格。按需用 `--parent` 关联父票。
- 创建时用 `--blocked-by <前置编号>`，已有票用 `gh issue edit <编号> --add-blocked-by <前置编号>`，关联后回读。仅原生依赖不可用时在正文列出阻塞编号。

## Pull requests as a triage surface

**PRs as a request surface: no.** PR 用于代码审查。

## 单票与批量

- **单票**只查指定票及其前置，未指定编号时自动选一次。受阻时保留进度并说明原因。完成后停止，不查询或启动下一张。
- **批量**仅在用户明确要求时启用。每完成一张且仍有名额时重新选票。遇到需额外授权的票，记录原因并继续可独立执行的已授权任务。

## 自动选票

1. 读取[路线图](../product/roadmap.md)的「当前活跃阶段」，匹配同名里程碑。阶段不明确、里程碑缺失或关闭时停止并说明原因。
2. 用 `gh issue list --milestone "<阶段编号>" --state open --limit 100 --json number,labels,blockedBy` 查询。核对开放票总数与原生前置数量，补齐截断结果。
3. 在带 `ready-for-agent` 且无开放前置的票中选 GitHub Issue 编号最小的一张。无候选时停止，不跨阶段。

## 执行、恢复与关票

沿用指定工作流。`implement` 逐票开发、测试、审查和修复。中断后保留未提交改动，核对原票、分支、远端提交、CI、评论及关闭状态，按原授权范围只补缺失步骤。

1. 推送 `main` 前须在本地干净检出通过 `./scripts/local.sh ./scripts/check.sh` 及受影响的专项和竞态测试。推送后核对远端 `main` 的提交 SHA 一致。
2. 日常单票无需等待远端 CI。仅在阶段结项、发布门禁或维护者明确要求时，获授权后手动触发 `check.yml`（`workflow_dispatch`），运行 `python3 scripts/checks/gate.py` 确认通过再关票。
3. 获授权后用 `gh issue comment` 附提交 SHA 和本地证据。远端 CI 已运行时附链接，否则注明未运行。回读确认评论且有关闭授权后，用 `gh issue close` 关票并核对状态。
