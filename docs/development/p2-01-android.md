# P2-01 · Android 工程选型建议

[任务与依赖](../tasks/p2/README.md) · [阶段验收 A01、A13](../specs/p2.md) · [原生客户端约定](../../android/AGENTS.md) · [独立客户端决策](../adr/0004-clients.md)

历史选型评审稿。现行 P2-01 构建方式和实机结果以 [M0-H 验收记录](../../prototypes/m0-h/README.md)为准。以下为选型当时的情况。范围到能独立安装、显示首次连接界面和验证应用身份的样板。以下版本来自本机已有发行包、Gradle 缓存中的 POM 和 AAR，供首次构建复现使用。项目尚未声明这些应用依赖，也未验证完整依赖解析或 APK 构建。

## 应用身份与设备覆盖

建议正式 applicationId 和 namespace 均为 `app.easymusic.android`，使用产品名，不含个人信息。调试版追加 `.debug`，显示名为「EasyMusic 调试版」。正式 ID 不带阶段号，后续升级沿用同一身份。组件授权标识如需独立命名，随实际 applicationId 派生。应用身份以成品包的标识验证。正式签名与渠道留到发布阶段。

建议 `minSdk = 26`（Android 8.0），样板采用 `compileSdk = 35` 和 `targetSdk = 35`。本机 SDK 的 API 表标明 `java.time.Instant` 始于 API 26，[生成读取器](../../android/contract/Wire.kt)直接调用 `Instant.parse`。这让时间解析可使用平台实现。若有必须保留的 Android 7.x 或更早设备，需要另评估核心库脱糖、时间解析和低版本播放测试成本。提高最低版本会排除部分可用旧机，目前没有相应需求依据。

| 环境 | 本地条件 | 应验证的行为 |
| --- | --- | --- |
| API 26 最低版本 | 未发现对应本地镜像 | 安装、冷启动、解析合法和非法 UTC 时间、首次连接界面与大字体布局 |
| API 35 主开发环境 | 已有 SDK、Build Tools 35.0.1 和模拟器镜像 | 构建调试包，检验应用 ID、系统栏避让、返回、深浅主题、中英文、读屏与离线提示 |
| 获准的真机 | 未验证 | 核对全新安装与首次连接。后续 A05、A10 补后台、锁屏及断网重启 |

[契约样例](../../scripts/contract/android.sh)的 D8 参数为 `--min-api 34`，只用于独立样例。保留该入口，应用最低版本另用 APK 实测。当前 SDK 选择仅用于 P2 样板，发布前复核目标版本。

## 工程结构

以 `android/` 为独立 Gradle Kotlin DSL 工程，初期只建 `:app`。根目录维护 Wrapper、设置和版本目录，应用内按业务分包。首批只建实际使用的包。若后续出现第二个消费者或需要强制隔离的编译边界，再拆库模块。

| 位置 | 职责 |
| --- | --- |
| `android/contract/` | 保持现有生成和检查路径。构建时用明确的文件清单只把 Wire.kt 同步到构建目录的生成源码集，排除 Sample.kt。生成文件无包声明，由数据适配层显式导入，禁止手改或另外维护一份 |
| `app/src/main/` 下的 `app`、`ui` | 单 Activity、Compose 主题和首次连接页。入口显式装配依赖，页面只接收状态与操作 |
| `session`、`catalog`、`library` | 分别管理服务器与账号、检索分页、个人资产。网络响应在数据边界映射，仓储按服务器实例与账号取数 |
| `playback`、`lyrics`、`downloads` | 队列、歌词、续传判定用纯 Kotlin。后续由播放服务持有播放器，页面通过控制器操作，下载与缓存分开管理 |
| `app/src/test/`、`app/src/androidTest/` | 本地验证纯业务行为，设备验证 Android 平台、实际存储和界面。依赖系统 org.json 的路径在设备或现有契约入口验证 |

## 依赖建议

下表前两行合为一次样板依赖审批。缓存只证明有候选产物。首次接入后先用离线解析核对实际版本、传递依赖和许可，缺项单列。Gradle 发行包和所列 Android、Kotlin 组件的本地主许可为 Apache-2.0，JDK 沿用既有环境。

| 时点 | 建议组合 | 理由、替代与维护成本 |
| --- | --- | --- |
| P2-01 构建 | JDK 21、Gradle 8.11.1、AGP 8.7.3，Kotlin Android 与 Compose 编译插件均为 2.1.0。Java 和 Kotlin 字节码目标统一为 17 | 复用已缓存组合，固定 Wrapper 和插件版本。升级时一起验证构建与契约。Gradle 内置 Kotlin 2.0.20 仍供原样例使用，无需改原脚本 |
| P2-01 界面 | activity-compose 1.9.3，Compose BOM 2024.12.01 统一管理 runtime、ui、foundation 1.7.6 和 Material 3 1.3.1 | 按[设计方向](../../android/DESIGN.md)实现原生界面。BOM 减少逐件对齐成本。首次连接单页用本地状态，不引入导航、依赖注入或图片库 |
| P2-02 网络与存储 | 先用平台 HttpURLConnection、org.json、SQLiteOpenHelper 和应用私有目录 | 沿用现有解析器，无额外运行库。需自行验证取消、超时、事务与恢复。若复杂度增加再比较 OkHttp、Room。凭据保护和网络策略按 P2-02 单独深审 |
| 首个领域测试 | 候选 JUnit 4.13.2，EPL-1.0，仅用于本地测试 | 复用已缓存测试框架，避免手写测试运行器。设备测试框架按首个自动化设备用例另评估 |
| P2-06 播放 | AndroidX Media3 ExoPlayer 与 Session 同用 1.5.1 | 使用项目的 compileSdk 35 构建。ExoPlayer 负责播放与音频焦点，MediaSessionService 将系统媒体操作交给应用队列。下载扩展与界面组件未列入本次依赖批准 |

## 维护者取舍与样板验收

维护者已确认使用不含个人信息的应用 ID、最低 API 26，并批准表中样板构建插件与 Compose 依赖。P2-06 实施时另行批准表中两项 Media3 依赖。

获准并建立工程后，在 android 目录运行 `./gradlew --offline :app:assembleDebug :app:lintDebug`。先检查合并清单与成品包身份，再按设备表操作。首次连接页允许填写后台地址并匿名检测。已有个人账号登录随会话切片验收。保留构建版本、设备条件与脱敏截图。A13 此时仅记录样板覆盖项，完整视觉与交互由 P2-10 补齐。
