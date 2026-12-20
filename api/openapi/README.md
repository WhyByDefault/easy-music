# HTTP 契约工作区

先定义版本化 REST 契约，再实现各端。[服务启动检查](../../docs/development/README.md)使用 `/v1/health` 和 `/v1/info`。三端兼容性要求见[契约规格](../../docs/specs/p1/s6-admin.md)。下方 P0 实验接口和样例仅供历史复验。

- 服务说明发布 API 版本、程序版本和可用能力。客户端按能力降级，无需推测服务器配置。旧版 Java 接口只作语义参照。
- 约定统一的 HTTP 状态和可机读业务码 `code`，响应包含 `status`、用户可见的 `detail`、可追踪的 `requestId`，字段错误按需提供 `errors`。不暴露内部异常和私有路径。
- 列表有稳定排序、分页和上限。时间使用 ISO 8601 UTC。批量写明原子性、幂等键和版本冲突的恢复方式。媒体读取单独验证 HEAD 与范围行为。
- 契约变化同时核对成功和失败样例、权限、必填字段、废弃策略和旧读者兼容性。生成结果通过固定命令重建。原生领域模型、缓存和播放状态由各端维护。
- AudioRelay v1 属于外部协议，见[交接规则](../../docs/architecture/audiorelay.md)，前端不直接访问该服务。

## 正式 v1 契约与生成检查（P1-02 / P1-03）

- **唯一输入与基线**：[v1.json](v1.json) 仅声明已正式实现的接口（公开 `GET /v1/health`、`GET /v1/info`、`GET /v1/bootstrap/status`、`POST /v1/bootstrap/admin`、`POST /v1/auth/login`、`POST /v1/auth/refresh`，受保护 `POST /v1/auth/logout`、`GET /v1/auth/me` 与管理员专用 `GET /v1/admin/status`以及下节的曲库扫描接口。认证使用 `bearerAuth`、`sessionCookie`、`csrfHeader`，限流使用 `Retry-After`）；[v1.baseline.json](v1.baseline.json) 固定 v1 向下兼容底线，禁止通过修改基线放行破坏性改动。
- **生成目标**：`python3 scripts/contract/generate.py --write` 同步生成正式 Go 传输类型 [server/internal/contract/wire.go](../../server/internal/contract/wire.go)（由 `server/internal/platform` 消费）、TypeScript 校验代码 [admin/contract/wire.ts](../../admin/contract/wire.ts)及 Kotlin 数据类与读取器 [android/contract/Wire.kt](../../android/contract/Wire.kt)。生成物禁止手改。
- **支持与拒绝边界**：生成器严格校验 OpenAPI 3.1.0，支持嵌套对象、多维嵌套数组、可选字段、字符串枚举、ISO 8601 UTC `date-time`、`int64`/浮点数边界、鉴权声明（`http` bearer 与 `apiKey` cookie/header）、游标分页参数与上限、逐项/原子批量请求与响应、二进制媒体（`audio/*`、`image/jpeg`、`image/png`、`application/octet-stream`、`multipart/byteranges`）、`HEAD`/`204`/`304` 无正文约束及必需响应头（`X-Request-Id`、`Cache-Control: no-store`）。遇到不支持的组合关键字（如 `oneOf`）、`$ref` 同级约束、保留标识符、未知鉴权方案、路径参数失配、直接必填循环引用或破坏性变更时直接报错。
- **复杂样例夹具隔离**：游标分页、多维数组、鉴权、批量与二进制媒体夹具位于 [scripts/contract/fixtures/complex_v1.json](../../scripts/contract/fixtures/complex_v1.json)，仅在临时目录生成并由 Go、TypeScript、Kotlin 编译器与回环测试消费，不进入正式 `easymusic` 构建产物。复现入口与实测记录见[P1-02 工程记录](../../docs/development/README.md#p1-02--三端校验正式接口契约)。

## 正式曲库扫描

来源登记和扫描接口位于 `/v1/admin/catalog`，沿用管理员会话与 Cookie 写请求的 CSRF 校验。请求和响应类型见 [OpenAPI v1](v1.json)。

1. `POST /sources` 提交 `{"path":"/music/library","probe":".volume-id"}`，返回 202 和首次全扫任务。来源必须位于部署允许目录内，`probe` 是可选的相对文件位置。仅登记时需要提供来源路径。
2. `POST /sources/{sourceId}/scans` 提交 `{"mode":"incremental"}` 或 `{"mode":"full"}`，返回 202。同源已有活跃任务返回 409。`GET /sources` 可分页回读来源 ID 及最近任务 ID。
3. `GET /scans/{scanId}` 回读状态、计数、检查点摘要和至多 100 条脱敏问题摘要。完整报告可通过 `GET /scans/{scanId}/findings` 分页回读，建议在终态后对照总数。`POST /scans/{scanId}/cancel` 返回 202。后台任务独立于提交请求的生命周期。重启时会核对检查点中的输入摘要并尝试续跑，核对失败或尚无检查点时可重新提交。
4. `GET /tracks` 和 `GET /tracks/{trackId}/copies` 支持 `limit` 与 `cursor`。元数据逐字段给出 `source`。LRC 同时返回原文本和结构化行，同一时间点的翻译保留为独立行。`GET /covers/{coverId}` 以 JPEG 或 PNG 字节返回当前可引用的封面。副本、诊断和检查点只返回文件摘要。

完整扫描校验来源后才结算缺失。坏音频报告 `audio_error`，该轮保留旧关联并可发布有效项。坏 LRC 报告 `lyrics_warning`，歌词回落到内嵌值。已登记的非空来源突变为空时报告 `empty_source` 并保留关联。

## 正式曲库可用性

- `GET /sources` 可报告 `degraded`（来源或遍历异常）与 `suspected_empty`（疑似空挂载）。省略 `status` 表示最近已裁决结果没有这两类异常。
- `GET /scans/{scanId}` 的 `emptyImpact` 给出受影响副本数、曲目数、无其他关联副本的曲目数和 UTC 到期时间。核实后用空请求体调用 `POST /scans/{scanId}/confirm-empty`，成功返回 200 并结算该来源的关联。确认有效期为 15 分钟，仅适用于该来源最新的扫描。来源身份、探针、目录快照或受影响曲目的副本分布变化时返回 409 `stale_empty_confirmation`，请重新扫描。
- `GET /tracks/{trackId}/availability` 按稳定曲目 ID 返回最近扫描裁决和关联副本数。状态为 `active`（有副本且来源已核实）、`unavailable`（仍有关联，所有对应来源暂不可用）、`missing`（已确认无关联）或 `manual`（手工下架）。管理员可用原 ID 回读零副本的曲目。
- `POST /tracks/{trackId}/delist` 与 `POST /tracks/{trackId}/restore` 使用空请求体，返回同一可用性对象及最近的 `delistedAt`、`restoredAt`（UTC）。重扫不解除手工下架。恢复前核对来源与文件摘要，无可用副本返回 409 `no_available_copy`，保留原状态。写请求沿用管理员角色和 Cookie 会话 CSRF 校验。

使用 Cookie 会话发送上述空请求体时，仍需提供 `Content-Type: application/json`、同源信息和 `X-CSRF-Token`。

## 正式批量上传

使用管理员 Bearer 会话，或使用带同源信息与 `X-CSRF-Token` 的管理员 Cookie 会话。先选择批次和条目标识，每个标识使用 1–64 个 ASCII 字母、数字、下划线或连字符。同一服务器上的批次标识须唯一。

- `POST /v1/admin/catalog/uploads/{batchId}` 接收 `multipart/form-data`。第一部分是逗号分隔的 `itemIds` 文本，例如 `part-a,part-b`，紧随等量同序的 `files` 文件部分。每批最多 8 项，正文最多 64 MiB，单项最多 16 MiB。允许后缀 `.flac`、`.alac`、`.m4a`、`.mp3` 和 `.aac`，实际容器、编码与完整音频解码均需通过校验。单项媒体处理限时 5 秒，批次处理限时 25 秒，仍受服务端 15 秒读请求限时约束。
- `GET /v1/admin/catalog/uploads/{batchId}` 和成功的 POST 都按首次提交顺序返回完整批次。每项的 `status` 为 `pending`、`created`、`duplicate` 或 `failed`。成功项返回曲目 `trackId`，失败项返回可机读 `code`。中断恢复后仍需提交的条目为 `failed/interrupted`。
- 读取暂存对象或核验同指纹受管副本失败时，该条目返回 `failed/item_unavailable`。计算摘要、探测或副本核验超过单项时限时，该条目返回 `failed/processing_timeout`。同批后续条目仍可继续处理。如需复用已入账的副本，先恢复对原文件的访问，再重试失败项。
- 首次提交固定批次成员。重试时可只发送失败的条目和所需文件，使用原批次与条目标识。误重放成功项只取回原回执。其他批次上传正在处理或重试加入新条目标识时返回 409。整批超限返回 413，尚未通过完整表单校验的请求不会发布曲目。
- 曲库按主音频指纹复用曲目 ID。已有扫描来源副本的曲目可新增一份受管副本，同一指纹最多一份受管副本。管理员副本响应使用源标识 `managed-uploads`。上传和重试不会解除手工下架。

## 正式音频读取与转码

`GET /v1/audio/{id}` 和 `HEAD /v1/audio/{id}` 使用正式共享曲目 ID，并接受成员 Bearer 会话或同源 Cookie 会话。管理员试听使用同一路径。`GET /v1/info` 的 `audio: true` 表示原音读取已启用，`transcode` 反映当前有效转码并发数是否大于 0。

- 查询参数 `quality` 可选 `original`（默认）、`aac_256`、`aac_128`、`aac_64`，其他取值或重复参数返回 400 `invalid_quality`。
- 默认原音成功响应带 `Accept-Ranges: bytes`、容器媒体类型、`Content-Length`、`X-Quality: original` 与按完整容器字节计算的强 `ETag`。转码产物统一以 `audio/mp4` 交付，携带产物完整字节的强 `ETag` 与实际档位 `X-Quality`。HEAD 忽略 Range，返回完整响应头，所有状态均无正文。
- **兼容 AAC 直传**：当核准源为 `audio/mp4` 容器、首条音频流为 AAC 且实测码率不超过目标档位 101%（64,640 / 129,280 / 258,560 bps）时，即使转码开关关闭也零编码直传原音字节，响应 `X-Quality: original`。
- **并发去重与转码错误码**：需要转码时，同曲目、源摘要、目标档位与编码参数版本共享单次受控 FFmpeg 编码并校验输出时长、编解码器与包数。转码关闭或有效并发为 0 时返回 409 `transcode_disabled`；有界等待队列已满或等待槽位超时返回 503 `transcode_busy`；编码或完整性校验失败返回 503 `transcode_failed`。经历等待后交付前会复核会话权限、曲目状态与源摘要一致性（变更时返回 503 `audio_unavailable`）。
- `Range: bytes=…` 支持单段、开放、后缀和多段。206 单段通过 `Content-Range` 标识范围，多段为 `multipart/byteranges`，各段均带类型和范围。最多 8 段，无可用区间或格式错误返回 416 及 `Content-Range: bytes */总长`。重叠总量超过总长时返回完整 200。
- `If-Match` 失败返回 412。`If-None-Match` 命中返回 304。通过前置条件后，`If-Range` 验证失败会忽略整个 Range，包括格式无效或超出段数的值，返回完整 200。日期与弱 ETag 按验证失败处理。续传时发送原响应的强 ETag 作为 `If-Range`，响应 206 时核对范围和总长再追加。若返回 200，用完整文件覆盖本地片段。
- 失效或缺少会话返回 401。404 的业务码区分 `unknown_track` 与已裁决的 `track_missing`。手工下架返回 410 `track_delisted`，来源失联或文件尚未核实返回 503 `audio_unavailable`。收到 503 后保留本地片段并允许重试。
- 客户端按 `Content-Length` 检查响应是否完整。服务发现已经发送的 200 或 206 响应在交付中截断时，用原响应状态和固定诊断码 `audio_stream_interrupted` 记录请求。

## 正式转码状态与缓存清理

仅管理员会话可访问，Cookie 写请求须同时满足同源、`Content-Type: application/json` 与 `X-CSRF-Token` 校验：

- `GET /v1/admin/transcode` 返回脱敏运行状态与磁盘缓存统计（`enabled`、`configuredMaxJobs`、`effectiveMaxJobs`、`activeJobs`、`waitingRequests`、`maxWaitingQueue`、`cacheMaxBytes`、`cacheUsedBytes`、`cacheEntryCount`、`cleanupScope`、`supportedQualities`、`profileVersion`），不暴露宿主目录路径。
- `DELETE /v1/admin/transcode/cache` 使用空请求体且不接受查询参数，成功返回 `204` 无正文。清理仅作用于派生转码缓存目录内的普通缓存文件，不中断正在读取的打开句柄，递增代际号阻止清理前的在途任务回填缓存，且绝不触碰只读来源或受管上传文件。

## 正式播放事件

成员本人最小播放事件写入与回读接口位于 `/v1/history/events`，支持成员或管理员的 Bearer / 同源 Cookie 会话（严格按认证会话中的 `user_id` 隔离，忽略且拒绝传入其他成员参数或旧版模拟头）：

- `POST /v1/history/events` 接收 `{"events":[...]}`（1–100 条），每条包含 `eventId`（1–64 位安全字符）、`trackId`（64 位小写十六进制）与 `playedAt`（严格 ISO 8601 UTC，接受 `Z` 或 `+00:00` 并归一化为 UTC `Z`，拒绝非零时区偏移与非法日历日期）。单批在单一短写事务内原子处理，返回 `{"accepted":N,"deduplicated":M}`。同成员同 `eventId` 且载荷一致时幂等去重；载荷不同返回 `409 event_conflict` 并整批回滚；未知曲目返回 `400 unknown_track` 并整批回滚；字段非法返回 `400 validation_error` 并附字段级错误。
- **下架时间窗规则**：对于曲目历史与当前下架区间 `[delistedAt, restoredAt)`，下架时刻及以前（`playedAt <= delistedAt`）允许补报，已提交事件在下架后重放保持幂等放行；严格晚于下架时刻且在恢复前（或未恢复）的新事件返回 `409 track_delisted` 并整批回滚。
- `GET /v1/history/events` 支持 `limit`（1–100，默认 20）与不透明键集游标 `cursor`，按 `(playedAt DESC, seq DESC)` 稳定倒序返回本人事件列表 `items`、总数 `total` 与可选 `nextCursor`（末页省略），不提供跨成员查询接口。

## 成员浏览与检索

[使用说明](../../docs/guides/browse-search.zh-CN.md) · [OpenAPI v1](v1.json)

- `GET /v1/catalog/tracks` 支持 `artistId`、`albumId`、`genreId`、`folderId`，多个筛选取交集。一般按小写曲目名及曲目 ID 排列。指定专辑时按碟号、曲号及曲目 ID 排列，未知序号置后。详情 `GET /v1/catalog/tracks/{trackId}` 返回逐字段来源、歌词和封面 ID。所有关联来源暂不可用时状态为 `unavailable`，其他可见曲目为 `active`。手工下架或无关联副本返回 404。
- `GET /v1/catalog/artists`、`/albums`、`/genres`、`/folders` 按小写名称和稳定分组 ID 排列。附 `/{groupId}` 读取详情。专辑由专辑名和专辑艺人集合确定。文件夹返回来源别名、相对层级和父分组 ID，根分组的 `relativePath` 为空串。文件夹列表可用 `parentId` 浏览下一级。文件夹曲目筛选包含其后代目录。各分组的 `trackCount` 按可见曲目去重。
- `GET /v1/catalog/covers/{coverId}` 需存在对封面有引用的可见曲目。浏览和封面从已提交的曲库投影读取。查询不会逐条核验物理文件。
- `GET /v1/catalog/search?q=...` 支持最多 100 字符和 8 个词。传 `fuzzy=1` 可追加至多一次字符编辑的近似命中，词数限 1、最少 4 字符。模糊只核验至多 512 个候选，超出时返回 `truncated: true`。索引查询超 250 ms 返回 503 `search_timeout`。全文页省略精确结果总数。结果按歌名精确、字段精确、歌名前缀、字段前缀、其他直接匹配、模糊匹配的顺序排列，同级按曲目 ID。服务无需保存查询历史。
- 列表默认 20 条，最多 100 条。游标绑定成员、接口、查询、筛选、隐含排序和页大小。非法或跨作用域游标返回 400 `invalid_request`。游标对应的投影失效时返回 400 `stale_cursor`。服务重启后应从第一页重新查询。末页省略 `nextCursor`。
- `POST /v1/admin/catalog/search/rebuild` 用空请求体发起重建。管理员会话校验沿用曲库写入规则，重复进行中的请求返回 409 `search_rebuild_busy`。重建按短事务更新，客户端断开或服务重启后待处理项可继续同步。执行中的扫描可继续提交。响应中的 `indexed` 统计该次请求亲自处理的投影项。

## 个人收藏与歌单

- `/v1/info` 分别用 `favorites`、`playlists`、`playlistSubscriptions`、`playlistCopy` 声明可选能力。字段缺省时 Android 隐藏相应入口。
- `GET /v1/library/favorites` 分页读取当前成员的收藏。向 `/v1/library/favorites/{trackId}` 发送 PUT 或 DELETE 幂等增删。已收藏的曲目下架后保留列表记录和状态。
- `/v1/library/playlists` 读取本人歌单与订阅、创建默认私密歌单。更新时提交版本及完整有序曲目集合。服务拒绝旧版本，客户端保留修改供成员核对。封面读写沿用歌单的可见性与版本，并限制 PNG 或 JPEG。
- `/v1/library/public-playlists` 提供公开歌单分页，`/subscription` 和 `/copy` 分别建立订阅和独立私密副本。原歌单改为私密时撤回访问及订阅，重新公开后可以重新订阅。

## P0 本机实验契约 v1

仅监听 IPv4 回环地址。无生产账号或真实数据。GET `/v1/health` 每次检查数据目录能否创建并移除临时探针，禁止缓存，成功返回 200 和 `{"ready":true}`。失去可写性返回 503 和 `{"ready":false,"status":503,"code":"not_ready","detail":"数据目录不可写","requestId":"…"}`，恢复可写后自动恢复。响应头 `X-Request-Id` 标识本次请求。配置或初始探针失败时退出，不对外监听。

未注册的接口返回 404 not_found，已注册路径不支持请求方法时返回 405 method_not_allowed 并保留 Allow。两者沿用统一 JSON 错误，附 X-Request-Id 和 Cache-Control: no-store。HEAD 可读取 GET 接口的响应头，成功和失败均无正文。追踪号由服务端生成，错误正文 requestId 与响应头一致。应用错误诊断按行输出 JSON 到标准错误，仅含 requestId、status 和 code。

启动时即使未启用 `-sample`，也要求 `-jobs` 在 0–3 之间、`-cache-bytes` 非负。显式指定的 `-source` 和 `-legacy` 各自须与 `-data` 指向不同的现有目录，解析符号链接后也不得互相包含。参数、目录隔离或启用的样本检查失败时，`-store new` 不创建实验库，不发布服务能力。

### V06 原音样本

仅 `-sample` 开启合成 WAV 实验。GET 或 HEAD `/v1/audio/{id}` 须带模拟成员头 `X-P0-Member: demo`。只有 ID 1 对应普通文件 `original.wav`。默认从 `-data` 读取，显式指定 `-source` 时只从该目录读取。请求不能指定路径。启动时读取一次内容摘要，测试期间只读且保持样本不变，更换文件后需重启。模拟身份仅供隔离环境。

- 完整响应为 200 audio/wav，带 Content-Length、Accept-Ranges 和以 SHA-256 标记的强 ETag。HEAD 忽略 Range 并且不发送正文。If-Match 校验失败返回 412。条件续传 If-Range 不匹配返回完整 200，客户端覆盖已有片段。
- Range 使用 bytes，单段 206 含 Content-Range，多段 206 为 multipart/byteranges。每次最多 8 段，总读取量至多为文件大小，重叠导致总量超限时忽略范围并返回完整文件。无可用区间或段数超限返回 416，Content-Range 为 `bytes */总长`。
- 缺少或无效模拟身份 401，未知曲目 404。数据目录出现 `delisted` 标记后新请求返回 410，文件失联、变更或不可读返回 503。错误返回统一 JSON，HEAD 仅返回头。不得从客户端展示文件路径。

### V02 存储实验

见[隔离曲库、索引与快照契约](storage.md)。通过 `-store new` 在空目录创建，`-store open` 只打开匹配版本的实验库。默认不启用。

### V05 只读旧目录

显式指定 `-store new|open -legacy <隔离来源>`。模拟管理员 demo 在 /v1/legacy 下 POST preview 读取 files、unique、duplicates、unsupported、errors、parsed、warning 和 token。仅无错误的非空来源允许 POST confirm 携带 JSON 字段 token，内容已变或未预览返回 409。确认后 POST incremental 复用未变音频，仅更新和新增，POST full 成功后才清理缺失关联。失联、空源或解析异常时写入请求返回 503，POST cancel 可取消正在解析的扫描。GET tracks 按 id 分页（limit 默认 20，最多 100，offset 默认 0），items 含 id、copies、lyrics 和 status（active、missing、manual）。POST tracks/{id}/delist 手工下架。变更成功返回统计或 ok。禁止传入媒体路径。findings 最多列 100 项，格式为原因和相对路径 SHA-256，以冒号分隔。已确认后只允许同一来源重扫，同路径换曲须全量，冲突返回 409。

已确认来源再次预览只返回统计和空 token。排除根目录的 covers、staging、external-staging 及隐藏管理区的非正式目录，普通子目录内的同名目录仍参与扫描。copies 只计算最近一次成功扫描可见的路径和实际存在的受管音频。增量扫描看不到最后一个路径时可暂时出现 copies 为 0、status 为 active，仍须完整扫描成功才能按路径缺失下架。手工下架优先。

### V07 合成音质实验

沿用 V06 身份、范围和下架规则。GET /v1/audio/1 可选 quality=original（默认）、64、128、256，其他值 400。响应 X-Quality 为实际档位，AAC 使用 audio/mp4。兼容 AAC 以 ffprobe 报告的首条音频流 bit_rate 为准。为容纳同档编码浮动，实测不超过目标的 101%（含 64,640、129,280、258,560 bps）时按原始字节直传，X-Quality 为 original。超过上限或源为 WAV 时需要转码。未开启转码时需转码的请求返回 409 transcode_disabled，生成失败 503 transcode_failed。DELETE /v1/audio-cache 仅 demo 可用，成功 204，无正文，附 X-Request-Id 和 Cache-Control: no-store。清空后在读请求可继续，先前在途产物不再入缓存。

### V08 单曲与实验歌单

-store 模式下 demo、peer 各有一张私有实验歌单。/v1/imports 下 POST preview 传 titles（1–50 个合成标题）或 input（测试解析器输入），返回 items 的 title、matched。POST search 传 title，search 和 add 可传上游页码 page（默认 1，最大 100，每页最多 100 个候选），返回精确匹配候选的 title 和 key。POST add 传 title，可带 key 确认外部候选，可设 append 为 true 追加该项。无 key 时仅匹配本地。外部任务按成员、测试标题和候选键记录，重试复用上游任务，成功后返回 id、title、member 和 lyrics。GET playlist 按追加顺序返回本人 items，分页沿用 tracks。未启用扩展的外部请求 409，候选失效或歧义 409，手工下架 410，交接失败 502。原始候选句柄、路径及凭据不返回。

预览和无 key 的添加只匹配当前可用、未手工下架的唯一指纹。已移走的旧路径不参与标题匹配和歌词选择，重名多曲须重新选择。歌单在分页前跳过不可用曲目，恢复后沿用原顺序。客户端标题列表无效返回 400 invalid，上游解析结果为空、超过 50 项或标题无效返回 502 transfer_failed。添加请求等待导入槽超时返回 503 import_busy，可稍后重试。

带 key 添加时，相同标题和候选键共用上游任务，丢回执先查询原任务。成功复用也登记发起成员，即使没有追加歌单。受管音频丢失且没有其他副本时，无 key 添加返回 502，使用原候选重试可重新交接。恢复必须匹配原指纹，任务过期或失败返回 409 select_again。有效本地同名歌词优先，后续同指纹交接只补全空的外部歌词。

### V09 服务说明

[OpenAPI 3.1.0 契约](v1.json)覆盖匿名 GET `/v1/info`。与健康检查共用可写探针、追踪头和禁止缓存策略。客户端可展示 API 版本 `apiVersion` 与程序版本 `version`，根据开关显示对应入口。开关只反映配置，访问具体资源仍需通过身份与权限校验。

- 默认返回 200 和 `{"apiVersion":"v1","version":"p0","audio":false}`。开启 `-sample` 后 `audio` 为真并返回 `transcode`，其值取决于 `-jobs` 是否为正。开启 `-store` 后返回 `relay`，其值取决于 `-relay-port` 是否非零，不探测上游。
- 缺失可选开关视为关闭，忽略未知字段。必需字段缺失或类型不符时应拒绝响应。
- 目录失去可写性返回 503 和 `{"status":503,"code":"not_ready","detail":"数据目录不可写","requestId":"…"}`。仅 `detail` 可直接作为用户提示。程序按状态和业务码处理错误，诊断时核对 `requestId` 与响应头 `X-Request-Id`。

[生成、兼容性检查与两端样例](../../docs/development/README.md#v09--服务能力契约)可独立于完整应用运行。

V10 仅在启用合成样本时提供 GET / 内嵌试听页。页面从同源读取能力和样本，沿用实验成员头，无新增业务接口。
