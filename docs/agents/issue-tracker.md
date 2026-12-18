# 任务跟踪与依赖

执行进度和依赖以 [GitHub Issues](https://github.com/yongchangsong/easy-music/issues) 为准。规格与任务卡留在仓库，按阶段维护任务索引，分别记录阶段内编号和实际 Issue 编号。见 [P1 任务索引](../tasks/p1/README.md)与 [P0 历史归档](../tasks/p0/README.md)。

## 仓库和权限

先用 `git remote -v` 及 `gh repo view --json nameWithOwner` 核对目标为 `yongchangsong/easy-music`。不要向旧版或 AudioRelay 仓库写入。发布、修改、评论、关闭、设置标签和远程 Git 操作须在明确授权范围内执行。

## 读写与依赖

- 新建前用 `gh issue list --state all` 查重，用 `gh issue view <编号> --json title,body,labels,comments,blockedBy` 读取任务。任务归入与所属阶段编号同名的里程碑。分诊遵循[标签表](triage-labels.md)。
- 用 `gh issue create --title "…" --body-file <文件>` 按前置顺序发布，正文链接对应版本的规格。需要父子关系时用 `--parent`。创建时使用 `--blocked-by` 关联直接前置，已有票用 `gh issue edit <编号> --add-blocked-by <前置编号>`。仅原生依赖不可用时在正文列出阻塞编号。
- 原生依赖以 GitHub 回读为准。只有全部前置已关闭才可开始。依赖结果截断时先补齐。标签不代表完成。

## Pull requests as a triage surface

**PRs as a request surface: no.** PR 用于代码审查。

## 单票与批量

- **单票**。用户指定一张 Issue 或要求只做一张时，只处理该票。已指定编号就直接读取该票及其前置依赖。未指定编号时按下方选票规则选一次。遇到阻塞时保留进度并说明原因。完成后停止，不查询或启动下一张。
- **批量**。仅在用户明确要求连续处理多张时启用。每完成一张，若仍有剩余名额，重新选票。遇到需额外授权的票，记录原因，在授权范围内继续可独立执行的任务。

## 自动选票

1. 每次选票先读[路线图](../product/roadmap.md)的「当前活跃阶段」，用该阶段编号匹配 GitHub 同名里程碑。多个里程碑可同时开放。若阶段不明确、对应里程碑缺失或已关闭，停止并说明原因。
2. 用 `gh issue list --milestone "<阶段编号>" --state open --limit 100 --json number,labels,blockedBy` 读取该里程碑的开放票。核对开放票总数及每张候选票的原生前置数量，结果截断时补齐后再判断。
3. 先筛选带 `ready-for-agent` 的票，再排除仍有开放前置的票。无前置或所有前置均已关闭的票中，取 GitHub Issue 编号最小的一张。没有符合条件的票时停止，不跨阶段选票。

## 执行、恢复与关票

沿用用户指定的工作流。调用 `implement` 时逐票完成开发、测试、审查和修复。提交、推送和远端操作分别遵循实际授权。中断后先保留未提交改动，核对原票、分支、远端提交、CI、评论和关闭状态，沿用原来的单票或批量范围，只补缺失步骤。

日常开发阶段 `.github/workflows/check.yml` 改为手动触发（`workflow_dispatch`），单票合并推送 `main` 后不再强等远端 CI。获授权推送 `main` 前须在本地干净检出通过 `./scripts/local.sh ./scripts/check.sh` 及受影响的专项/竞态测试；推送完成后核对远端 `main` 提交一致，且获授权时用 `gh issue comment` 将提交 SHA、本地验收证据（并注明远端 CI 未运行）附到该票，回读确认评论后用 `gh issue close` 关闭并核对关闭状态。仅在阶段结项、发布门禁或维护者显式要求触发远端 CI 时，手动运行 `check.yml` 并使用 `python3 scripts/checks/gate.py` 核对通过后再附 CI 链接关票。
