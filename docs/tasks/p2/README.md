# P2 · 任务索引

依据[正式规格](../../specs/p2.md)。以下为独立可演示的纵向切片，编号为阶段内编号，依赖均为直接前置。粒度与阻塞关系已由维护者确认。执行状态见 [P2 里程碑](https://github.com/yongchangsong/easy-music/milestone/3)。

## P2-01 原型交接

- **确认截点**　[PR #47](https://github.com/yongchangsong/easy-music/pull/47) 合并提交 `1d8c851`，维护者确认 [M0-H 手机竖屏基线](../../../android/DESIGN.md)。[验收评论](https://github.com/yongchangsong/easy-music/issues/32#issuecomment-7868789153)记录分支通过、主干复检取消。临时启用授权已结束，日常只做本地检查。
- **复现**　[源码、归档命令与真机矩阵](../../../prototypes/m0-h/README.md) · [固定清单](../../../prototypes/m0-h/archive.json)。运行 `./scripts/local.sh --prototype`。双后台、队列恢复、离线状态均使用合成数据。正式认证、音频、设备能力及完整 A13 须另验。时间主题和四时段风景已确认延期，见[增量规格](../../specs/p2-h-refinement.md)。
- **接手**　依赖图中下一项为 [#33](https://github.com/yongchangsong/easy-music/issues/33)。先核对本地提交、工作树和任务实际状态，不重复实施。交接不授予启动后续开发的权限。

[Android 设计收敛与正式接入任务](design-convergence.md)列出共享浮岛、首页、曲库、跨页回归与最终联合验收的顺序。[收尾联合复验记录](../../development/p2-final-acceptance.md)记录当前候选、实际证据及维护者结项裁决。P2 已按该裁决结项。

## 任务与依赖

M0-H 0.3.1 细节接入及联合验收范围已确认，见[正式增量规格](../../specs/p2-h-refinement.md)。第一批 P2-16–P2-19 对应 T01–T04，作为 [#46](https://github.com/WhyByDefault/easy-music/issues/46) 的子任务按顺序推进。实施时先明确选择 [#50](https://github.com/WhyByDefault/easy-music/issues/50) 的首页续播、全屏播放、切歌及收起真机检查点；P2-19 统一收口 A13、A14 的剩余验收。

| 编号 | 任务 | 直接前置 | 可演示成果 | 验收 | GitHub |
| --- | --- | --- | --- | --- | --- |
| [P2-01](../../../.scratch/p2/issues/01-prototype.md) | 确认全 App 可点击原型 | 无 | 演示首次连接、后台切换、首页、音乐库、我的、播放器及离线下载。覆盖不可达、空状态和队列恢复，确认导航和关键交互 | [M0-H 原型走查](../../../prototypes/m0-h/README.md)，作为 A13 的设计输入 | [#32](https://github.com/yongchangsong/easy-music/issues/32) |
| [P2-02](../../../.scratch/p2/issues/02-first-connect.md) | 首次添加兼容后台 | 01 | 从全新安装输入地址并匿名检测。真实服务和独立契约后台均可验证，错误后保留输入 | A01 | [#33](https://github.com/yongchangsong/easy-music/issues/33) |
| [P2-03](../../../.scratch/p2/issues/03-accounts.md) | 登录并切换多个后台 | 02 | 每个后台保存一个个人账号。两套曲库同曲目 ID，切换后迟到响应和历史均不串用 | A02、A03 | [#34](https://github.com/yongchangsong/easy-music/issues/34) |
| [P2-04](../../../.scratch/p2/issues/04-account-management.md) | 管理后台与会话 | 03 | 改址核验、退出换号、撤销、移除账号数据和删除后台。验证授权边界及脱敏 | A02、A03、A11 | [#35](https://github.com/yongchangsong/easy-music/issues/35) |
| [P2-05](../../../.scratch/p2/issues/05-browse-play.md) | 从曲库找到并播放一首歌 | 03 | 分页、搜索、清历史和基础播放，显示实际音质并处理回退 | A04、A05 | [#36](https://github.com/yongchangsong/easy-music/issues/36) |
| [P2-06](../../../.scratch/p2/issues/06-playback.md) | 锁屏控制与恢复队列 | 05 | 全部播放、下一首、追加、重复项、排序撤销、随机循环、定时和锁屏恢复 | A05、A06 | [#37](https://github.com/yongchangsong/easy-music/issues/37) |
| [P2-07](../../../.scratch/p2/issues/07-lyrics.md) | 在线看歌词与调整偏移 | 06 | 双语逐字歌词随播放定位，坏歌词和缺失降级 | A07 | [#38](https://github.com/yongchangsong/easy-music/issues/38) |
| [P2-08](../../../.scratch/p2/issues/08-favorites.md) | 收藏并在另一设备读回 | 05 | 收藏幂等、账户隔离和下架标记。包含实际 API、存储与 UI | A08 | [#39](https://github.com/yongchangsong/easy-music/issues/39) |
| [P2-09](../../../.scratch/p2/issues/09-playlists.md) | 创建和编辑自己的歌单 | 05 | 从建单到封面和批量排序，过期版本保留未提交编辑，私密访问被拒 | A08 | [#40](https://github.com/yongchangsong/easy-music/issues/40) |
| [P2-10](../../../.scratch/p2/issues/10-public-playlists.md) | 订阅和复制公开歌单 | 09 | 订阅随原歌单更新，复制独立，改私密撤回访问和封面 | A08 | [#41](https://github.com/yongchangsong/easy-music/issues/41) |
| [P2-11](../../../.scratch/p2/issues/11-downloads.md) | 下载曲目并断网冷启动 | 04、06 | 选择档位、续传、取消和统计。断网重开可查看下载、歌词封面并播放 | A09、A10 | [#42](https://github.com/yongchangsong/easy-music/issues/42) |
| [P2-12](../../../.scratch/p2/issues/12-reconnect.md) | 重连核对下架和权限状态 | 11 | 明确下架才清理，网络故障不误删，撤销及未知 401 按各自规则处理 | A11 | [#43](https://github.com/yongchangsong/easy-music/issues/43) |
| [P2-13](../../../.scratch/p2/issues/13-events.md) | 重连按原账号补报有效播放 | 11 | 稳定标识幂等回读，明确拒绝的单条不阻塞其他记录，未知批次失败原样重试 | A12 | [#44](https://github.com/yongchangsong/easy-music/issues/44) |
| [P2-14](../../../.scratch/p2/issues/14-accessibility.md) | 完成三导航与无障碍体验 | 07、08、10、11 | 从首页恢复收听，贯通音乐库和我的，覆盖主题、大字体与读屏 | A13 | [#45](https://github.com/yongchangsong/easy-music/issues/45) |
| [P2-15](../../../.scratch/p2/issues/15-acceptance.md) | 联合验收多后台和真机离线 | 12、13、14 | 独立兼容后台联调，真机从首次安装到锁屏、断网重启、换后台和重连回读 | A14 | [#46](https://github.com/yongchangsong/easy-music/issues/46) |
| [P2-16](../../../.scratch/p2/issues/16-h-theme-player.md) | 接入 H 主题与稳定播放器 | 无 | 真机首页续播、全屏切歌及收起，随后覆盖四栏主题、小屏和大字体 | [A05、A06、A13 验收记录](../../development/p2-16-android.md) | [#50](https://github.com/WhyByDefault/easy-music/issues/50) |
| [P2-17](../../../.scratch/p2/issues/17-h-accessibility.md) | 完善真机读屏、歌词与队列操作 | 16 | TalkBack 完成导航、播放、歌词跳转及真实队列和资产操作 | [A06、A07、A08、A13 验收记录](../../development/p2-17-android.md) | [#51](https://github.com/WhyByDefault/easy-music/issues/51) |
| [P2-18](../../../.scratch/p2/issues/18-h-download-feedback.md) | 完善真实下载状态与操作反馈 | 17 | 真机多任务下载、取消结果朗读、断网恢复及离线搜索播放 | [A09、A10、A11、A13 验收记录](../../development/p2-18-android.md) | [#52](https://github.com/WhyByDefault/easy-music/issues/52) |
| [P2-19](../../../.scratch/p2/issues/19-h-device-acceptance.md) | 完成 P2 正式客户端联合真机验收 | 18 | 真机完整 P2 业务路径及 #46 剩余项的验收证据和裁决 | A01、A02、A03、A04、A05、A06、A07、A08、A09、A10、A11、A12、A13、A14 | [#53](https://github.com/WhyByDefault/easy-music/issues/53) |

01 使用合成数据和模拟状态走查。维护者确认导航和核心流程后，02 开始实现首次连接。原型验收与实际设备功能验收分别记录。

02 沿用[已批准的样板选型](../../development/p2-01-android.md)。03 的凭据和传输策略、04 涉及持久数据删除的行为、08–10 涉及持久数据升级的方案，按规格完成相应人工深审后实施。播放新增依赖另行确认。

建议按首次连接与会话、播放与个人资产、离线及整体联验三个里程碑组织。任务编号和远端 Issue 编号分别记录。
