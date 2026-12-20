# 功能迁移与验收矩阵

旧版参照为 EasyMusic 的 `5d0f954352920f26a155f64e472a059ba096c10e`。证据列给出旧版唯一文件名或文档名，供在独立旧仓中查找。只做过静态对照，不能据此推断旧版所有路径已实测。新项目不依赖旧仓构建。

**读表方法**　R 编号对应[业务需求](requirements.md)。保留指保留行为，重做指改实现或规则，移除需验证入口与能力均不存在。阶段是最晚交付点。所有行初始状态均为 **未实现 / 未验证**，包括移除项。完成时在结果列分别填实现状态、自动测试、实测证据链接和已知差异。新增行按阶段验收，原有能力及明确移除项进入 P3 检查。

## 用户和共享曲库

| ID | 能力与去向 | 旧版证据 | 阶段 | 可观察的验收条件 | 结果 |
| --- | --- | --- | --- | --- | --- |
| M01 | R01 初始管理员 · 保留 | SystemAndBootstrapIntegrationTest | P1 | 空库仅一次初始化成功，并发不会产生第二初始管理员 | 服务端与后台已实现。并发唯一初始化、重启锁定与 Chrome 空库初始化通过。[V04、V17、V21](../development/p1-decision.md#证据索引) |
| M02 | R01 注册、邀请码 · 移除 | OpenRegistrationIntegrationTest、InviteAndRegistrationIntegrationTest | P1 | 后端无注册和邀请接口，Web 无签发入口，P2 客户端无注册入口 | P1 服务端与 Web 移除通过。接口无注册与邀请，后台无签发入口。P2 核对 Android 注册入口。[V04、V17–V18](../development/p1-decision.md#证据索引) |
| M03 | R01 用户治理 · 重做 | AdminMemberManagementIntegrationTest、MembersPage.tsx | P1 | 管理员创建、启停、重置密码，普通用户拒绝访问管理功能 | 已实现。创建、启停、重置、普通成员拒绝及旧会话失效已通过 API 回归。桌面建号、手机视口重置和启停、独立浏览器会话并发撤销和第二设备回读通过。[V05–V06、V18](../development/p1-decision.md#证据索引) |
| M04 | R01 登录与多设备 · 保留 | LoginAndTokenLifecycleIntegrationTest、PasswordAndSessionsIntegrationTest | P2 | 登录、续期、退出、改密、撤销另一设备后旧会话不能继续操作 | P1 局部覆盖。服务端登录、续期、退出、改密、撤销及重启后失效通过。Android 会话管理留 P2。[V04–V06](../development/p1-decision.md#证据索引) |
| M05 | R01 逐人导入权限 · 移除 | ExternalImportIntegrationTest | P3 | 无独立权限开关。两种角色均可使用已配置的外部能力 | 待验 |
| M06 | R02 目录扫描 · 保留 | CatalogIntegrationTest、catalog-api.md | P1 | 全量与增量结果一致，增量不重复解析未变音频，检查配套歌词，保存错误摘要 | 已实现。多来源全量和增量副本清单一致，未变音频跳过解析，配套歌词更新、错误摘要、取消与续跑通过。[V07–V08](../development/README.md#p1-05--扫描多来源曲库并提取元数据) |
| M07 | R02 指纹与多路径 · 保留 | CatalogIntegrationTest | P1 | 改名、移动、改标签和新增同内容副本均不改 ID。移除一个副本仍可播 | 已实现。改名、移动、改标签及同指纹多副本保留 ID，仍有可用副本时可播放。替换容器后按新 ETag 安全续传。[V07、V09、V13](../development/p1-decision.md#证据索引) |
| M08 | R02 缺失与恢复 · 增强 | CatalogIntegrationTest | P1 | 断挂或部分失败不误下架。完整扫描确认最后一份缺失才下架，文件恢复沿用 ID | 已实现。断挂、疑似空挂载、部分失败保留关联，完整扫描确认最后副本缺失后不可播，恢复沿用 ID。真实 NAS 待验。[V09、V13](../development/p1-decision.md#证据索引) |
| M09 | R02 批量上传 · 保留 | adminFlows.test.tsx | P1 | 多音频逐项反馈，处理失败不出现半成品，保留只读源目录 | 已实现。混合批次逐项结果、复用和原文件保护通过。Chrome 同批重试恢复暂时失联项，已成功项回执一致。[V10、V19、V21](../development/p1-decision.md#证据索引) |
| M10 | R02 手动下架 · 保留 | TrackAvailabilityTest、AudioStreamingIntegrationTest | P2 | 下架后不出现在检索、漫游、推荐，所有档位拒播，重扫及外部导入不自动恢复 | P1 局部覆盖。服务端手工下架后成员检索隐藏，四档拒播，重扫与重复上传保留下架状态。漫游、推荐与外部导入留后续验收。[V09–V10、V13–V14、V21](../development/p1-decision.md#证据索引) |
| M11 | R02 旧目录预览 · 新增 | LocalAudioStorage.java | P3 | 包含隐藏上传和导入目录，排除暂存，预览不入库，确认后原文件摘要不变 | 待验 |
| M12 | R02 定时扫描与监听 · 新增 | 旧版手工扫描 | P4 | 可分别禁用，事件遗漏可被定时扫描补齐，失联保护同 M08 | 待验 |
| M13 | R02 主动恢复与永久删除 · 新增 | 旧版逻辑下架 | P4 | 管理员可恢复，删除须独立确认且范围仅限受管文件，挂载路径不可删 | P1 局部覆盖。恢复前核验仍有有效副本，恢复复用原曲 ID，现有后台无永久删除入口。受管文件永久删除留 P4。[V09、V19、V21](../development/p1-decision.md#证据索引) |
| M14 | R03 元数据治理 · 保留 | adminFlows.test.tsx、CatalogIntegrationTest | P3 | 编辑曲目、艺人、专辑，三类封面替换生效，重扫保持手工覆盖 | P1 局部覆盖。多艺人、专辑、碟序、元数据来源与封面回读通过。编辑、三类封面替换和重扫保留手工覆盖留 P3。[V08、V11](../development/p1-decision.md#证据索引) |
| M15 | R03 歌词来源 · 保留 | TrackDetailPage.tsx、catalog-api.md | P3 | 手工编辑可预览，清除后依次回落到同名 LRC 和内嵌歌词 | P1 局部覆盖。同名 LRC 更新和坏歌词降级通过，曲目详情可读歌词来源。手工编辑、预览与清除后的优先级回退留 P3。[V08、V11、V19](../development/p1-decision.md#证据索引) |
| M16 | R03 搜索与浏览 · 保留 | LibraryScreen.kt、CatalogIntegrationTest | P2 | 歌名与艺人、多词匹配、精确优先、分页、艺人曲目、全部播放、清空历史可用 | P1 局部覆盖。服务端匹配、排序、分页及艺人曲目通过。Android 全部播放、清空历史与设备走查留 P2。[V11–V12](../development/member-search.md#实测结果) |
| M17 | R03 完整检索 · 增强 | CatalogIntegrationTest 与 catalog-api.md 存在差异 | P4 | 增加歌词、专辑、可见歌单、拼音首字母及模糊匹配，专辑和流派原接口能力在 P3 保留 | P1 局部覆盖。歌词、专辑、拼音首字母、模糊及专辑和流派接口通过。可见歌单搜索留 P4，原有分类行为在 P3 复验。[V11–V12](../development/member-search.md#实测结果) |
| M18 | R03 分类与补全 · 增强 | CatalogController.java | P4 | 客户端按专辑、碟序、流派、文件夹浏览，补全默认关闭，启用后不覆盖手工值 | P1 局部覆盖。服务端分类与碟序通过。设备分类浏览和补全行为留后续阶段。[V11](../development/member-search.md#实测结果) |

## 播放和个人音乐资产

| ID | 能力与去向 | 旧版证据 | 阶段 | 可观察的验收条件 | 结果 |
| --- | --- | --- | --- | --- | --- |
| M19 | R04 原音直传 · 保留 | AudioStreamingIntegrationTest、StreamResponsePlanTest | P1 | 原音逐字节一致，HEAD 无正文，单段、后缀、多段、越界分别校验 | P1 服务端通过。原音字节、HEAD、单段、后缀、多段、越界与条件续传通过。Android 播放留 P2。[V13、V21](../development/p1-decision.md#证据索引) |
| M20 | R04 转码与缓存 · 保留 | TranscodeCacheIntegrationTest | P1 | 原音与 AAC 256/128 可用，同档同内容六请求只生成一次，失败可重试，缓存超额按 LRU 回收 | 已实现。档位、同档共享、失败重试、磁盘 LRU 与在读清理保护有证据。转码排队取消后的名额回收通过。浏览器清缓存时进行中读取完整，详情加载时快速切档已修复，真实服务延迟详情与正常重试均保持页面档位、播放请求和响应一致。[V14–V15、V20](../development/p1-decision.md#证据索引) |
| M21 | R04 设备音质 · 重做 | SettingsScreen.kt、MemberLibraryIntegrationTest | P2 | Wi-Fi、蜂窝、离线分别选档，设备间不相互覆盖，原音优先 | 待验 |
| M22 | R04 省流与限额 · 新增 | 旧版三档 | P4 | AAC 64、关闭转码、兼容低码率直传、转码并发限额可验证 | P1 局部覆盖。服务端 AAC 64、关闭转码、兼容直传与并发上限有验证，排队取消后的名额回收已复验。原生端省流策略留 P2/P4。[V14–V15](../development/p1-decision.md#证据索引) |
| M23 | R04 播放控制 · 保留 | EasyMusicPlayerController.kt、NowPlayingScreen.kt | P2 | 前后台切换、锁屏控制、拖动、上下首、短暂失败后从原位置重试、睡眠定时可用 | 待验 |
| M24 | R04 播放队列 · 保留 | PlayQueueControllerTest、QueueDragSessionTest、PlaybackSnapshotTest | P2 | 重复项、拖动和取消、移除、清空、随机、循环、冷启动恢复暂停位置均正确 | 待验 |
| M25 | R04 歌词 · 保留 | LyricsParserTest、LyricsViewPolicyTest | P2 | 双语合并、逐字定位和偏移正确，缺词、加载失败可继续播放 | 待验 |
| M26 | R04 进阶播放与歌词 · 增强 | NowPlayingScreen.kt | P4 | 验证 R04 全部进阶控制和音频焦点，无缝与淡入淡出互斥，歌词跳转、横屏、文件导入可用 | 待验 |
| M27 | R05 收藏 · 保留 | MemberLibraryIntegrationTest | P2 | 重复收藏与取消结果一致，跨设备可读，已下架收藏显示标记 | 待验 |
| M28 | R05 歌单编辑 · 保留 | PlaylistIntegrationTest、PlaylistBatchTest | P2 | 标题、介绍、封面、顺序、增删、批量处理、删除和下架清理生效，过期版本不覆盖修改 | 待验 |
| M29 | R05 公开歌单 · 保留 | PlaylistIntegrationTest | P2 | 订阅随原歌单更新，复制独立，改私密后原封面也不可读，取消订阅不影响副本 | 待验 |
| M30 | R05 智能歌单与 M3U · 新增 | 无 | P4 | 规则变化重算，M3U/M3U8 可往返，缺失项可预览，导出不含服务器私有路径 | 待验 |
| M31 | R06 纯文本导入 · 保留 | PlainTextPlaylistParserTest、PlaylistImportDisabledIntegrationTest | P3 | 关闭 AudioRelay 时仍能预览、选择候选、新建和追加 | 待验 |
| M32 | R06 外部搜索导入 · 重做 | ExternalImportIntegrationTest、ExternalImportRepositoryTest | P3 | 分页、候选过期、重复内容、任务历史、失败重试和入库后播放，暂存文件不可见 | 待验 |
| M33 | R06 歌单链接与补缺 · 重做 | PlaylistImportIntegrationTest、PlaylistImportStoreTest | P3 | 先匹配再确认，单批上限 50，部分失败单曲重试，补齐按成功顺序追加且不重复 | 待验 |
| M34 | R07 有效播放 · 保留 | PlayEventTrackerTest、PlayHistoryIntegrationTest | P3 | 30 秒或 50% 先到记一次，批次幂等、冲突回滚、下架前补报成功，下架后新事件拒绝 | P1 局部覆盖。服务端批次幂等、冲突回滚、下架时间窗与本人分页回读通过。端上 30 秒或 50% 触发留 P2/P3。[V16](../development/README.md#p1-11--成员幂等播放事件与下架时间窗) |
| M35 | R07 统计与历史 · 保留 | HistoryTest、StatisticsScreen.kt | P3 | 本地跨日、范围聚合、最近曲目和艺人、合唱去重，翻页不改变合计 | 待验 |
| M36 | R07 漫游与成员推荐 · 保留 | RoamTest、TrackRecommendationIntegrationTest | P3 | 随机只含有效曲目，每人每曲一条，支持更新、撤回、管理员治理及分页 | 待验 |
| M37 | R07 本地发现 · 新增 | 无 | P4 | 每日推荐、私人电台、相似曲目、热门、新增和排行可在无外部服务时计算 | 待验 |

## 设备、管理和交付

| ID | 能力与去向 | 旧版证据 | 阶段 | 可观察的验收条件 | 结果 |
| --- | --- | --- | --- | --- | --- |
| M38 | R08 多服务器与账号 · 重做 | BackendConfigurationTest、SessionManagerTest | P2 | 可预设、添加和切换服务器，同 ID 不串登录状态、缓存、下载或待报事件，新旧 App 可共存 | 待验 |
| M39 | R08 播放缓存与离线下载 · 保留 | DownloadRangeTest、OfflineDownloadsScreen.kt | P2 | 断点校验、并发控制、取消、删除、断网重开、存储统计，清缓存不清下载 | 待验 |
| M40 | R08 下架同步 · 保留 | EasyMusicViewModel.kt | P2 | 明确下架同步清理缓存、离线与队列，网络失败不能导致文件丢失 | 待验 |
| M41 | R08 完整离线 · 增强 | 旧版支持已下载音频与事件补报 | P4 | 断网重开可用封面、歌词、歌单。重连后同步编辑前先核验身份，版本冲突允许选择 | 待验 |
| M42 | R08 本地私人音乐 · 新增 | 旧 ADR 0006 仅有设计 | P4 | 扫描、导入、混播、移除仅影响本机，服务端无本地音频、歌单项和路径 | 待验 |
| M43 | R08 跨端恢复 · 新增 | PlaybackSnapshotTest 仅本机 | P4 | 主动续播进度，可选恢复共享队列，其他设备不会被动停止 | 待验 |
| M44 | R08 多端扩展 · 新增 | 无 | P6 | iOS、macOS、Windows 各按平台验收。远控、投放和桌面歌词按可用能力验证 | 待验 |
| M45 | R08 Android 外观 · 重做 | EasyMusicThemeTest、HomeScreen.kt | P2 | M0-H 四栏导航、悬浮播放条、全屏播放器、深浅主题、稳定深色播放器、真机读屏及小屏大字体可用。时间主题与四时段风景延期，见[增量规格](../specs/p2-h-refinement.md) | 待验 |
| M46 | R09 Web 管理 · 重做 | adminFlows.test.tsx、App.tsx | P3 | 管理员试听、曲库、扫描、外部任务、用户、设备、缓存管理均可用，普通用户不能进入 | P1 局部覆盖。内嵌后台初始化、建号、扫描、上传复用、原音与 AAC 试听有浏览器证据。普通成员拒绝、设备治理和缓存清理已联验。详情加载时快速切档已修复复验，外部任务留 P3。[V17–V21](../development/p1-decision.md#证据索引) |
| M47 | R09 管理增强 · 新增 | 无完整系统中心 | P4 | 概览、任务取消重试、配置来源、资源状态、操作日志与脱敏诊断可在手机浏览器操作 | P1 局部覆盖。浏览器联验覆盖受限概览、配置来源与锁定、异常来源、扫描取消重试、资源采样及脱敏追踪。实体手机、完整运维与操作日志留后续验收。[V19–V20](../development/p1-decision.md#证据索引) |
| M48 | R09 维护和升级 · 新增 | 旧版部署文档 | P5 | 三种备份、加密、校验、异机恢复、升级回退均演练，挂载音乐和缓存不进入归档 | 待验 |
| M49 | R09 分发和国际化 · 重做 | 旧 CI、Android 发布检查 | P5 | 双语产品与指南、单容器、双架构 Linux、签名 APK、版本与校验值、全新环境首播通过 | 待验 |
| M50 | R01 管理端隐私 · 明确限制 | PlaylistIntegrationTest 验证私密歌单 | P3 | 管理员可查运维信息及汇总，不能从管理接口读个人偏好、收藏、私密歌单、历史、实时播放和搜索 | P1 局部覆盖。成员最小字段集、脱敏诊断和本人事件隔离通过。偏好、收藏、私密歌单、实时播放和搜索的跨域隐私边界留 P2/P3。[V16、V18、V20](../development/p1-decision.md#证据索引) |
