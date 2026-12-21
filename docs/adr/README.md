# 架构决策记录

序号仅适用于新项目。旧版 ADR 作为对照资料，不直接继承旧技术约束。已采纳表示方向获得确认，相关组件可能尚未实现。

| ADR | 决策 | 立项依据 |
| --- | --- | --- |
| 0001 | [Go 单服务承载核心音乐链路](0001-deployment.md) | Q1–Q3、Q8–Q10、Q73 |
| 0002 | [SQLite WAL、显式 SQL 和驱动对照](0002-sqlite.md) | Q8、Q58–Q60、Q71 |
| 0003 | [分离曲目身份与文件位置](0003-catalog.md) | Q4、Q16、Q29–Q31、Q38、Q75 |
| 0004 | [契约优先和独立客户端](0004-clients.md) | Q11–Q14、Q19–Q21、Q49、Q55–Q57、Q61 |
| 0005 | [两种角色与个人数据边界](0005-privacy.md) | Q23、Q24、Q27、Q33、Q35、Q41、Q44 |
| 0006 | [由独立 AudioRelay 提供可选外部能力](0006-relay.md) | Q22、Q27、Q28、Q62 |
| 0007 | [原音按范围读取，转码按需求复用](0007-streaming.md) | Q34、Q39、Q62 |
| 0008 | [选用纯 Go SQLite 驱动（modernc.org/sqlite）](0008-sqlite-driver.md) | ADR 0002、P0-12 |
| 0009 | [Android 视觉基线回调至原 M0-H 原型](0009-m0-h-visual-baseline.md) | M0-H、P2-16–P2-18 联调对比 |
| 0010 | [Android 全屏播放器与歌词页采用方案 A「澄净声场」](0010-direction-a-player-lyrics.md) | 方案 A 探索、抛光与 UX 复盘 |
| 0011 | [Android P2 设计收敛](0011-p2-android-design-convergence.md) | P2 首页、曲库、浮岛与播放收敛 |
| 0012 | [Android「我的与个人歌单」界面与交互定稿](0012-android-mine-and-playlists.md) | 方向二顶栏 + 方向四极简正文、歌单全高视图与一键加歌 |

驱动正式选型、性能预算建议和实验原型去留见 [P0-12 结项复核](../development/p0-decision.md)。变更已采纳方案时新增决策，说明取代关系、依据和影响，保留原记录。
