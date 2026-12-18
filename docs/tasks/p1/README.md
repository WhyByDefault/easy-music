# P1 核心服务任务

[阶段规格与验收](../../specs/p1.md) · [进入 P1 的依据](../../development/p0-decision.md) · [任务跟踪规则](../../agents/issue-tracker.md)

执行进度见 [P1 里程碑](https://github.com/yongchangsong/easy-music/milestone/2)。任务卡与直接前置使用阶段内编号，GitHub 列为实际 Issue 编号。16 张卡对应 24 个验收场景。合并卡按 V 编号分别留证，全部满足后才完成该卡。卡片分诊描述规格准备情况，执行时以 GitHub 回读为准。P0-12 已关闭，P1-01 是唯一无阶段内前置的任务。

| 任务 | 可演示成果 | 直接前置 | 验收 | GitHub |
| --- | --- | --- | --- | --- |
| [P1-01](../../../.scratch/p1/issues/01-bootstrap.md) | 启动正式服务并验证存储恢复 | 无 | V01、V02 | [#14](https://github.com/yongchangsong/easy-music/issues/14) |
| [P1-02](../../../.scratch/p1/issues/02-contract.md) | 让三端校验正式接口契约 | 01 | V03 | [#15](https://github.com/yongchangsong/easy-music/issues/15) |
| [P1-03](../../../.scratch/p1/issues/03-bootstrap-admin.md) | 仅允许部署者初始化一次并登录 | 02 | V04 | [#16](https://github.com/yongchangsong/easy-music/issues/16) |
| [P1-04](../../../.scratch/p1/issues/04-members.md) | 管理成员、密码和设备会话 | 03 | V05、V06 | [#17](https://github.com/yongchangsong/easy-music/issues/17) |
| [P1-05](../../../.scratch/p1/issues/05-scan.md) | 扫描多来源曲库并提取元数据 | 04 | V07、V08 | [#18](https://github.com/yongchangsong/easy-music/issues/18) |
| [P1-06](../../../.scratch/p1/issues/06-availability.md) | 在断挂和手工下架后保留曲目身份 | 05 | V09 | [#19](https://github.com/yongchangsong/easy-music/issues/19) |
| [P1-07](../../../.scratch/p1/issues/07-uploads.md) | 批量上传并逐项恢复失败 | 06 | V10 | [#20](https://github.com/yongchangsong/easy-music/issues/20) |
| [P1-08](../../../.scratch/p1/issues/08-search.md) | 按分类浏览并用中文、拼音和歌词找曲 | 06 | V11、V12 | [#21](https://github.com/yongchangsong/easy-music/issues/21) |
| [P1-09](../../../.scratch/p1/issues/09-range.md) | 从真实曲库拖动和续传原音 | 06 | V13 | [#22](https://github.com/yongchangsong/easy-music/issues/22) |
| [P1-10](../../../.scratch/p1/issues/10-transcode.md) | 并发点播 AAC 并复用磁盘缓存 | 09 | V14、V15 | [#23](https://github.com/yongchangsong/easy-music/issues/23) |
| [P1-11](../../../.scratch/p1/issues/11-events.md) | 按成员幂等接收播放事件 | 06 | V16 | [#24](https://github.com/yongchangsong/easy-music/issues/24) |
| [P1-12](../../../.scratch/p1/issues/12-admin-users.md) | 通过内嵌后台完成首次登录和账号管理 | 04 | V17、V18 | [#25](https://github.com/yongchangsong/easy-music/issues/25) |
| [P1-13](../../../.scratch/p1/issues/13-admin-catalog.md) | 在后台收录、治理并试听音乐 | 07、08、10、12 | V19、V20 | [#26](https://github.com/yongchangsong/easy-music/issues/26) |
| [P1-14](../../../.scratch/p1/issues/14-acceptance.md) | 验证完整首播流程并切换到正式构建 | 11、13 | V21、V22 | [#27](https://github.com/yongchangsong/easy-music/issues/27) |
| [P1-15](../../../.scratch/p1/issues/15-load.md) | 实测正式账号下的组合负载 | 14 | V23 | [#28](https://github.com/yongchangsong/easy-music/issues/28) |
| [P1-16](../../../.scratch/p1/issues/16-decision.md) | 复核 P1 并决定是否进入 P2 | 15 | V24 | [#29](https://github.com/yongchangsong/easy-music/issues/29) |

## 依赖图

```mermaid
flowchart TD
  T01["01 启动与存储"]
  T02["02 三端契约"]
  T03["03 首次初始化"]
  T04["04 成员与设备"]
  T05["05 扫描与元数据"]
  T06["06 下架与恢复"]
  T07["07 批量上传"]
  T08["08 浏览与检索"]
  T09["09 原音续传"]
  T10["10 转码与缓存"]
  T11["11 播放事件"]
  T12["12 后台登录与账号"]
  T13["13 后台曲库与试听"]
  T14["14 首播与构建切换"]
  T15["15 组合负载"]
  T16["16 结项裁决"]
  T01 --> T02
  T02 --> T03
  T03 --> T04
  T04 --> T05
  T05 --> T06
  T06 --> T07
  T06 --> T08
  T06 --> T09
  T09 --> T10
  T06 --> T11
  T04 --> T12
  T07 --> T13
  T08 --> T13
  T10 --> T13
  T12 --> T13
  T11 --> T14
  T13 --> T14
  T14 --> T15
  T15 --> T16
```

## 执行顺序与交接

1. 01 启动正式服务并验证存储，02 接入三端契约检查。03 需人工深审初始化、凭据与会话策略的影响及回退办法。分诊不代替新增依赖、安全策略和真实数据操作审批。
2. 04 后可分别推进曲库扫描和管理后台。06 完成后，上传、检索、原音和事件可分别验证。13 用真实账号贯通后台收录、治理和试听。
3. 14 先验收首播与跨端行为，再切换正式构建并重跑回归。15 在切换后的构建上测量组合负载，16 复核全部证据。未通过的场景保留缺口，不能凭汇总报告关闭。
4. 开工前按 GitHub 列回读任务和原生依赖。逐项核对验收证据，分诊标签与完成状态分开记录。
