# P2-18 · 真实下载状态与操作反馈验收

2026-12-20，依据 [T03 增量规格](../specs/p2-h-refinement.md) 和 [#52](https://github.com/WhyByDefault/easy-music/issues/52)，实现基线为 `ed4c5cb`。按维护者本次指令，由于真机不可用，端上验证使用 Android 15（API 35）模拟器 `echo_api35` 配合隔离真实 Go 后台与合成 FLAC 媒体完成。

- **代码完成度**：已完成（下载状态/结果领域模型、持续可关闭反馈横幅、删除失败重试入口、离线搜索清空、双语资源及审查修正均已实现）。
- **测试完成度**：部分完成（API 35 模拟器主流程与领域/根检查已通过；下列标注「未验证」的边界项保留原判定）。

## 环境与数据

- **客户端**：正式 Android Debug 0.1.0，Android SDK 35、Gradle 8.11.1，使用项目内已有离线缓存 `tmp/p2-batch/gradle-home` 构建并通过 `lintDebug`。
- **模拟器**：`echo_api35`（`sdk_gphone64_arm64`，Android 15 / API 35，1080×2400 px、420 dpi、字体倍率 1.0，TalkBack `com.google.android.marvin.talkback` 运行中）。
- **隔离后台**：容器内正式 `easymusic` 服务（`linux/arm64`，开启转码，独立临时数据目录）+ 可控本机故障代理（`127.0.0.1:18081` 经 `adb reverse` 接入，支持慢速分片与首片后注入 HTTP 503），测试会员 `alice` 与 `bob`。
- **合成媒体**：4 首约 1.7–1.75 MB 的合成 FLAC（`Harbor Echo`、`Morning Breeze`、`Night Train`、`River Light`，单曲超过 3 个 512 KB 下载分片）。其中 `River Light`、`Night Train` 含内嵌 PNG 封面与双语 `.lrc` 歌词，`Harbor Echo` 含内嵌封面，`Morning Breeze` 无封面无歌词。
- 截图、脱敏代理日志与临时服务产物均保存在本地忽略目录 `tmp/p2-52/`，不纳入仓库。

## 验收结果

| 场景 | 基线和环境 | 操作与预期 | 实际与证据 | 判定 |
| --- | --- | --- | --- | --- |
| A09 · 多任务状态与领域规则 | `ed4c5cb` + 本票改动，JVM + API 35 模拟器 | 连续发起多首下载，核对排队、下载中、进度、暂停、失败、已取消、已保存可播及并发/ETag/200/206/503/重复请求 | `DownloadCheck` 验证 2 路并发上限、`QUEUED`、强 ETag、200/206/503、弱 ETag/错范围/截断/错档拒收、`DownloadStartResult`、`resolveDownloadDisplayState` 全部 7 种状态及退出清理；模拟器实测 `Harbor Echo`/`Morning Breeze` 完成、`Night Train` 显示 `下载中 · 512 KB / 1 MB · 29%` 进度条。证据 `01_downloads_sheet.png`。 | 通过 |
| A09 · 503 失败与保留进度 | `ed4c5cb` + 本票改动，API 35 模拟器 + 故障代理 | 对 `River Light` 在首个 512 KB 分片后注入真实 HTTP 503 | 代理记录 `bytes=0-524287` 返回 `206`、偏移 `524288` 返回 `503`。汇总显示 `失败 1`，行内显示 `下载失败 · 512 KB / 1 MB · 29%`、`离线不可播` 与 `后台暂不可用，已保留可续传片段` 及 `重试` 按钮；其他已完成曲目不受影响。证据 `07_http_503_failed.png`。 | 通过 |
| A13 · 持续取消结果与字幕播报 | `ed4c5cb` + 本票改动，API 35 模拟器（TalkBack 开启） | 取消进行中的 `River Light`，验证含曲名横幅持续存在、Compose 焦点停留及关闭按钮可用 | 取消后横幅显示 `已取消「River Light」的下载，已保留 512 KB 可续传进度` 与 `关闭提示`，3 秒后仍保持 `[FOCUSED]`；行状态变为 `已取消 · 512 KB / 1 MB · 29%` 与 `继续` 按钮。TalkBack 字幕实时播报了取消删除（`已取消删除「Morning Breeze」，离线文件已保留`）和继续下载（`已继续下载「River Light」`）。证据 `03_delete_canceled_feedback.png`、`08_canceled_with_kept.png`。 | 通过 |
| A13 · 取消下载语音音频与无障碍焦点核对 | 真机不可用，API 35 模拟器 | 采集取消下载瞬间的真实 `isAccessibilityFocused` 与 TalkBack 语音音频输出 | 当前仅采集到 Compose `[FOCUSED]` 与取消删除/继续下载字幕，未采集真机或音频文件；实测观察到对话框关闭后 TalkBack 绿框焦点可能停留在原列表行按钮上。 | 未验证 |
| A09 · 删除确认、取消与成功回读 | `ed4c5cb` + 本票改动，API 35 模拟器 | 取消删除保留文件并提示，确认删除更新计数与占用 | 取消删除后保留 `Morning Breeze` 并持续提示 `已取消删除「Morning Breeze」，离线文件已保留`；确认删除 `Harbor Echo` 后持续提示 `已删除「Harbor Echo」的离线下载`，汇总由 3 首/5 MB 更新为 2 首/3 MB。证据 `03_delete_confirm.png`、`03_delete_canceled_feedback.png`、`06_delete_success.png`。 | 通过 |
| A09 · 删除失败真实 I/O 注入 | API 35 非 root 模拟器 | 注入真实文件系统删除失败并点击重试恢复 | 代码已实现删除失败错误横幅与 `重试` 按钮，但非 root 模拟器无法向应用私有目录注入真实删除失败；`DownloadCheck` 仅覆盖旧 epoch 拒绝删除。 | 未验证 |
| A10 · 断网冷启动、搜索、播放与清缓存 | `ed4c5cb` + 本票改动，API 35 模拟器（飞行模式） | 断网强停重开，搜索无匹配与清空恢复，离线播放并读取封面歌词，清播放缓存保留下载 | 飞行模式冷启动显示 `离线` 与当前后台/账号，`River Light` 显示 `等待联网 · 512 KB / 1 MB · 29%` 且 `继续` 禁用；搜索 `zzzzzzzz` 显示 `没有匹配的下载` 及 `清空搜索`，清空后恢复列表并归还搜索焦点；离线播放 `Night Train` 进入 `PlaybackState.PLAYING` 并播完显示 `Playback completed`，迷你条显示 `原音 · 离线`；已保存双语 `.lrc` 歌词与内嵌 PNG 封面正常读取；清播放缓存后提示 `已清除播放缓存，离线下载已保留` 且 3 首下载完整保留。证据 `02_search_no_match.png`、`04_cache_cleared.png`、`05_saved_lyrics.png`、`09_offline_cold_start.png`、`10_offline_playback.png`。 | 通过 |
| A09/A11 · 复网续传与账号隔离 | `ed4c5cb` + 本票改动，API 35 模拟器 | 关闭飞行模式续传 `River Light`；退出 `alice` 登录 `bob` 检查下载与提示归属 | 复网后 `River Light` 显示 `已暂停 · 512 KB / 1 MB · 29%`，点击 `继续` 依次通过 `206` 续传 `524288-1048575`、`1048576-1572863`、`1572864-2097151`（共 1,751,345 字节），完成后拉取元数据与绿色内嵌封面并显示 `已保存，可离线播放 · 1 MB`；切换至 `bob` 后显示 `0 downloaded · 0 B used` 与 `No offline downloads`，无 `alice` 数据或反馈泄漏。证据 `11_resumed_completed.png`、`13_bob_isolated_empty.png`。 | 通过 |
| A11 · 重连下架清理端上回读 | API 35 模拟器 | 复网后由后台下架一首曲目，验证重连清理结果与提示一致性 | 领域层 `ReconnectCheck` 已通过，本轮模拟器未执行后台下架并重连清理的端上回读演练。 | 未验证 |
| A13 · 本票中英文下载资源 | `ed4c5cb` + 本票改动，API 35 模拟器 | 切换应用语言为英文并复核下载页新增文案 | 标题、汇总、搜索、状态、操作与空态均已切换为英文（`Offline downloads`、`3 downloaded · 5 MB used`、`Saved · playable offline`、`Clear cache` 等）。证据 `12_downloads_english.png`。 | 通过 |
| A13 · 既有音质简称英文资源 | API 35 模拟器（英文） | 下载行与选档对话框音质标签显示英文 | 既有 `AudioQuality.shortLabel` 与 `AudioQuality.label` 为中文硬编码（如 `原音`），本票范围不改音质契约与 `AudioQuality.kt`，保留待后续统一本地化。 | 未验证 |
| 工程检查与构建 | macOS arm64、Go 1.26.12、JDK 21、SDK 35 | `./android/checks/run.sh`、正式 Debug 构建、`lintDebug`、`./scripts/local.sh ./scripts/check.sh` | 安全静态守卫、Android 全部领域检查、`assembleDebug`、`lintDebug` 及根检查均退出码 0（使用项目已有缓存 `tmp/p2-batch/gradle-home`）。 | 通过 |
| 宿主媒体集成跳过项 | macOS arm64（无 FFmpeg/FFprobe） | `scripts/p1` 53 项集成测试中依赖 FFmpeg/FFprobe 的 27 项 | 27 项因宿主缺少 FFmpeg/FFprobe 跳过；不在本票范围内，需要时用 `./scripts/local.sh --media` 在容器补验。 | 未验证 |

## 遗留说明与清理

- 物理真机不可用，端上验证由 API 35 模拟器完成；真机复核可随 T04（#53）联合终验一并处理。
- 交付前停止并清理隔离容器 `em-p2-52-server`、本机故障代理与 `adb reverse` 规则，恢复模拟器网络与应用默认语言。
