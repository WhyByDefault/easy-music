# 任务跟踪与依赖

执行任务以 [GitHub Issues](https://github.com/yongchangsong/easy-music/issues) 为准。规格留在仓库。保留 [P0 任务索引](../tasks/p0/README.md) 和本地任务卡作为立项基线，P0 编号与实际 Issue 编号分别记录。

## 仓库和权限

先用 `git remote -v` 及 `gh repo view --json nameWithOwner` 核对目标为 `yongchangsong/easy-music`。不要向旧版或 AudioRelay 仓库写入。发布、修改、评论、关闭、设置标签和远程 Git 操作须在明确授权范围内执行。

## 读写与依赖

- 用 `gh issue list --state all` 查重，用 `gh issue view <编号> --json title,body,labels,comments,blockedBy` 读取任务。P0 任务统一归入 `P0` 里程碑。分诊遵循[标签表](triage-labels.md)。
- 用 `gh issue create --title "…" --body-file <文件>` 按前置顺序发布，正文链接对应版本的规格。需要父子关系时用 `--parent`。创建时使用 `--blocked-by` 关联直接前置，已有票用 `gh issue edit <编号> --add-blocked-by <前置编号>`。仅原生依赖不可用时在正文列出阻塞编号。
- 原生依赖以 GitHub 回读为准。只有全部前置已关闭才可开始。完成时核对验收和证据，先用 `gh issue comment` 说明结果，再用 `gh issue close` 关闭。标签不代表完成。

## Pull requests as a triage surface

**PRs as a request surface: no.** PR 用于代码审查。

## 批量处理

每次选票重新读取 P0 全部开放票，按编号升序筛选 ready-for-agent 且全部原生前置已关闭的任务。依赖结果截断时先补齐。需要额外授权的任务记录原因，先做可独立执行的下一张。中断恢复时回读远端提交、CI、评论和关闭状态，仅补缺失步骤。

获授权推送 main 后，在干净的对应检出运行 `python3 scripts/checks/gate.py`。只有退出码为零才将输出的提交和 CI 链接附在验收评论中，回读确认后关票，再次核对状态并重新查询。失败先修复，超时或主干变化先核对，保持任务开放。
