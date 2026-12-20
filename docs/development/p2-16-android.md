# P2-16 · H 主题与稳定播放器验收

2026-12-20，依据 [0.3.1 增量规格 T01](../specs/p2-h-refinement.md)和 [#50](https://github.com/WhyByDefault/easy-music/issues/50)。实现基线为 `16de323`，正式 Android Debug 0.1.0，最终真机验证 APK SHA-256 为 `ae44c5a63e7438457a4601a67bab61b9b8aad350af4f6416eafefaf0985ff3ce`。

## 环境与证据

- Xiaomi 15（24129PN74C），Android 17，1200×2670 px、520 dpi、字体倍率 1.0。紧凑环境使用 1080×1920 px、480 dpi（360×640 dp），字体倍率 1.5 与 2.0。
- 使用 USB 调试反向端口接入隔离的正式后台及测试会员，四首 100 秒 FLAC 分别包含明色、暗色、复杂合成内嵌封面及缺图，第三首含长标题。三个封面均经会员 API 返回 200、image/png。断网演示使用飞行模式，结束后恢复测试前设置。
- 截图、脱敏状态记录及录屏保留在本地验收目录（文件名称见下表）。音频、录屏、测试账号及本机路径不纳入仓库。

| 场景 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- |
| A05、A06 · 首页续播 | 暂停、强停冷启、主动续播、展开、切歌并收起 | 首轮暂停 24436 ms、冷启动显示 00:24，续播起点 24346 ms。最终 APK 暂停 13723 ms、冷启动显示 00:13，续播起点 13583 ms，随后页面显示 00:16。媒体会话 PLAYING，AudioTrack started、44100 Hz、单声道。四首队列回读并核对当前项。证据 `demo.mp4`、`final-pause.log`、`final-cold-repeat.log`、`final-resume-repeat.log`、`final-queue.log`。 | 通过 |
| A05、A13 · 封面和分页 | 曲库起播、从我的回到播放条，四种封面及三页播放器 | 普通及刷歌播放器固定深底 #152827；真实资料、歌词、缺词及缺图状态可读，长标题与实际曲目一致。证据 `player-bright-cover.png`、`player-dark-cover.png`、`player-complex-cover.png`、`player-no-cover.png`、`player-details.png`、`library-dark.log`。 | 通过 |
| A13 · 外观 | 深色、浅色、跟随系统，冷启动和系统模式切换 | 偏好回读 DARK、LIGHT、SYSTEM；首页、曲库、我的与弹层主题切换，播放器保持深底。证据 `home-light-cold.png`、`home-dark-cold.png`、`home-system-light.png`、`home-system-dark.png`、`library-light.png`、`mine-dark.png`、`player-more-light.png`。 | 通过 |
| A06、A13 · 手势 | 普通横向分页、刷歌上下切曲、短拖、上下拖动收起、系统返回 | 刷歌 Track 1 短拖后曲目及播放意图保持，上滑到 Track 2、下滑回 Track 1，收起时仍播放。证据 `demo.mp4`、`feed.mp4`、`feed-short-drag.log`、`feed-collapsed-state.log`。 | 通过 |
| A13 · 减少动画与手势中断 | 三项系统动画倍率为 0，注入实际 DOWN/MOVE/CANCEL，随后切曲、分页、返回及收起 | 取消时仍播放 Track 2，随后上滑切 Track 3，收起时继续播放、位置 3017 ms。证据 `zero.mp4`、`zero-cancel.log`、`zero-up.log`、`zero-collapsed-state.log`。 | 通过 |
| A13 · 小屏、大字体 | 360×640 dp、1.5 倍、2 倍字体，检查控制区和系统手势区 | 五键核心播控均可见，音效状态与图标分开显示，分页点击区各为 48 dp；大字体首页续播卡可滚动访问位置及按钮。实测发现的音效遮叠与续播卡挤压均已修复并复验。证据 `small-player-1.5.png`、`final-player-2.0.png`、`final-effect-sheet-2.0.png`、`final-page-click-2.0.png`、`final-home-scroll-2.0.png`。 | 通过 |
| A13 · 离线 | 飞行模式下冷启动未下载曲目，识别账号、位置和不可续播反馈 | 显示当前后台、账号、离线、Track 3 原位置 01:24 / 01:40、不可离线播放提示及禁用续播按钮。证据 `final-offline-home-2.0.png`、`final-offline-scroll-2.0.png`。 | 通过 |
| A13 · 双语资源 | 切换应用英文再恢复 | 本次直接受影响的搜索、后台与账号、位置和续播均为英文。既有频道等未改动的中文硬编码留对应任务完善。证据 `final-home-english.png`、`final-home-english.log`。 | 通过（本次资源） |
| 工程检查 | `./scripts/local.sh ./scripts/check.sh`、正式 Debug 构建、Lint、`./android/checks/run.sh` | 根检查和正式构建、Lint、Android 领域检查均已通过；53 项宿主媒体集成检查中 27 项因缺少 FFmpeg/FFprobe 跳过。证据 `p2-50-root-acceptance.log`、`p2-50-domain.log`。 | 通过（跳过项未验证） |

## 裁决与交接

T01 实现及真机验收完成。扬声器声音未单独采集，媒体会话与系统 AudioTrack 输出状态已核实。宿主跳过项不在此次界面改动范围。完整 TalkBack、下载反馈与 P2 联合设备验收由 T02–T04 继续。初次 USB 断开及大字体缺陷已分别恢复和修复。验收结束后还原设备显示、字体、外观、语言、动画、网络及原活跃后台，停止隔离测试服务；未删除测试账号数据。
