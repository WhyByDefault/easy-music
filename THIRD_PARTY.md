# Third-party materials · 第三方材料

The planning snapshot contains no repackaged application code, music, fonts, artwork or bundled third-party runtime. The project uses the [official Apache 2.0 text](https://www.apache.org/licenses/LICENSE-2.0.txt) in [LICENSE](LICENSE) and preserves the EasyMusic contributor attribution in [NOTICE](NOTICE).

新仓采用 Apache-2.0 官方原文并保留贡献者署名。旧版 LICENSE 与官方文本存在差异，后续迁入旧代码前须逐项核对适用声明与复用条件。旧测试文件名用于追溯需求。AudioRelay 是独立的可选服务，未随本仓库分发。文档检查使用 Git、Python 标准库，CI 沿用旧工程的 GitHub Actions `actions/checkout@v4`。

## 引入与分发前检查

- 将来源、版本或提交、用途、许可证、原始声明、修改说明及随包文件路径记入本清单。保留适用的 NOTICE。
- Android 源码和测试按模块评审，单独确认字体、图标、风景图等素材来源。无法核实授权的素材不迁入。
- P0 核对 SQLite 驱动、sqlc、生成器及 FFmpeg 的实际版本与构建选项。发布前分别清点二进制、容器、前端包、APK 随附内容。
- 测试音频由脚本合成，歌词与标签使用原创样本。外部平台实现、插件和用户音乐不进入发行物。

## P0 实验工具与驱动

- [modernc.org/sqlite v1.64.0](https://pkg.go.dev/modernc.org/sqlite@v1.64.0)，BSD-3-Clause，The Sqlite Authors，纯 Go 候选。原声明位于模块 LICENSE。
- [mattn/go-sqlite3 v1.14.55](https://github.com/mattn/go-sqlite3/tree/v1.14.55)，MIT，Yasuhiro Matsumoto，P0 隔离检出中启用 FTS5 的 CGO 候选。原声明位于该模块 LICENSE。
- [sqlc v1.31.1](https://github.com/sqlc-dev/sqlc/tree/v1.31.1)，MIT，仅构建时生成[曲库查询](server/internal/catalogscan/queries/)与[历史查询](server/internal/playhistory/queries/)，保留生成标记。Go 1.26.12 与官方 golang:1.26.12 镜像用于构建测试。
- 两种 SQLite 实现均未经修改，每个实验二进制只链接其一。P0 两种驱动的依赖与校验记录见隔离检出的 `server/go.mod` 和 `server/go.sum`。当前仅验证，不分发工具、驱动或二进制，选型后需按实际随包依赖收齐声明。
- V05、V07、V08 使用 Debian 13 提供的 [FFmpeg 与 ffprobe](https://ffmpeg.org/) 7.1.6，独立命令行工具，未修改。实验只调用本机工具，未随服务二进制打包。分发镜像前须核对具体构建开关、许可和源码提供义务。

## 跨端与外部联调

- V09 使用 Node.js 22.23.4 和 TypeScript 5.9.3 做样例运行与类型检查。CI 的[归档校验](scripts/contract/ci-typescript.sh)固定 npm 发行包及 SHA-256。本地复验用 Kotlin 2.0.20 编译器和标准库、OpenJDK 21.0.5、Android SDK Platform 35、Build Tools 35.0.1、ADB 37.0.3 和 API 35 模拟器。标准库仅进入临时运行样例。工具、SDK、样例 JAR 和 DEX 均不随仓库分发。
- [Go](server/internal/contract/wire.go)、[TypeScript](admin/contract/wire.ts) 与 [Kotlin](android/contract/Wire.kt) 文件由[仓内生成器](scripts/contract/generate.py)读取[本仓契约](api/openapi/v1.json)产生，保留生成标记。编译器和独立运行时的原始许可及声明留在各自发行包，正式打包前按实际随附内容复核。
- V08 使用独立服务 `ghcr.io/yongchangsong/audiorelay@sha256:11034e0ff70943cfc9766f60f437292bc5ba9fd40191076e68e3c88d0e773b58`，镜像标注上游版本 `b7657b52b3c88265047eeb6dcbac4921b0a30b37`。仅以本地 amd64 镜像和[合成插件](scripts/relay/synthetic.py)断网联调。未修改、打包或再分发该镜像，未接入商业音源。

## P1 正式曲库检索

- [Unicode 17.0.0 Unihan](https://www.unicode.org/Public/17.0.0/ucd/Unihan.zip)，Copyright © Unicode, Inc.，Unicode-3.0。正式 Go 服务内嵌由 `kMandarin` 提取的[普通话注音表](server/internal/catalogscan/unihan/kMandarin.txt)，用于离线查询。导出时选首读音、去声调并按码点排序，过程及摘要见[检索验收记录](docs/development/member-search.md)。分发正式服务时随附[原始许可声明](server/internal/catalogscan/unihan/LICENSE.txt)。

## P1 同源管理后台（Q57 前端构建与内嵌依赖）

管理后台源码位于 [admin/](admin/)，锁定清单位于 [admin/package.json](admin/package.json) 与 [admin/package-lock.json](admin/package-lock.json)，确定性离线构建产物通过 `//go:embed` 内嵌于 [server/internal/adminui/dist/](server/internal/adminui/dist/)。路由、状态机、双语 i18n 与 SVG 图标均在仓内自写，不加载任何远程 CDN 脚本、字体或样式。

- [react](https://www.npmjs.com/package/react) `19.3.1`，MIT，Meta Platforms, Inc.，运行期组件树渲染（打入内嵌 JS 产物）。替代方案：Preact 或原生 Web Components；维护成本低，长期稳定且与 Q57/旧后台迁移口径一致。
- [react-dom](https://www.npmjs.com/package/react-dom) `19.3.1`，MIT，Meta Platforms, Inc.，运行期浏览器 DOM 挂载（打入内嵌 JS 产物）。替代方案：Preact `preact/compat`；与 `react` 同源同版本维护，升级成本低。
- [vite](https://www.npmjs.com/package/vite) `8.4.4`，MIT，Evan You and Vite contributors，仅构建时打包与开发代理，不进入最终发行二进制。替代方案：esbuild 或 Rollup；维护成本低，官方插件生态成熟且支持确定性静态输出。
- [@vitejs/plugin-react](https://www.npmjs.com/package/@vitejs/plugin-react) `6.3.1`，MIT，Vite contributors，仅构建时 React JSX 编译。替代方案：`@vitejs/plugin-react-swc`；由 Vite 官方维护，跟随 Vite/React 版本同步升级成本低。
- [tailwindcss](https://www.npmjs.com/package/tailwindcss) `4.3.5`，MIT，Tailwind Labs, Inc.，构建时按需生成静态 CSS（仅产物 CSS 进入内嵌目录）。替代方案：纯手写 CSS/CSS Modules；维护成本低，v4 零额外 PostCSS 链且便于落实严格 CSP 无内联样式。
- [@tailwindcss/vite](https://www.npmjs.com/package/@tailwindcss/vite) `4.3.5`，MIT，Tailwind Labs, Inc.，仅构建时 Vite Tailwind 集成插件。替代方案：`@tailwindcss/postcss`；与 `tailwindcss` 同仓同版本发布，配置维护成本更低。
- [typescript](https://www.npmjs.com/package/typescript) `5.9.3`，Apache-2.0，Microsoft Corporation，仅构建与类型检查时使用（复用仓内已锁定的契约校验版本）。替代方案：JSDoc 类型标注；维护成本极低，且与 [admin/contract/wire.ts](admin/contract/wire.ts) 强类型校验共享同一编译器。
- [@types/react](https://www.npmjs.com/package/@types/react) `19.3.4`，MIT，DefinitelyTyped contributors，仅类型检查时使用。替代方案：自写声明文件（成本高）；社区事实标准，仅需随 `react` 主版本对齐。
- [@types/react-dom](https://www.npmjs.com/package/@types/react-dom) `19.3.0`，MIT，DefinitelyTyped contributors，仅类型检查时使用。替代方案：自写声明文件；仅需随 `react-dom` 主版本对齐，无运行期开销。

以上依赖均未经源码修改，完整传递依赖与完整性摘要固定于 [admin/package-lock.json](admin/package-lock.json)。正式发布前按 `react` / `react-dom` 实际随包范围收齐许可文本。

## V10 本地镜像

[P0 隔离检出](docs/development/p1-first-play.md#p0-隔离复验)中的 Dockerfile 以 Debian trixie-slim 为基础，按多架构摘要固定基础层和 [mwader/static-ffmpeg](https://github.com/wader/static-ffmpeg) 7.1.1。仅原样复制 FFmpeg 和 ffprobe 两个命令到 /usr/bin，独立进程调用。工具声明 Copyright (c) the FFmpeg developers，启用 --enable-gpl 和 --enable-version3。基础系统声明见镜像 /usr/share/doc，构建目录 packages.txt、ffmpeg.txt、ffprobe.txt 分别记录系统包和工具构建选项。Go 依赖由 server/go.mod 和 go.sum 固定。仅本地验证，未分发镜像。分发前仍须逐项复核静态链接库、许可文本及对应源码提供义务。

Local validation only. The Debian image includes unmodified FFmpeg and ffprobe 7.1.1 executables from mwader/static-ffmpeg. Review all bundled libraries, notices and corresponding source obligations before distribution.

## Android 原型 M0-H（P2-01）

- [Google Material Design Icons](https://github.com/google/material-design-icons) 和 [Material Symbols](https://fonts.google.com/icons)，Google，Apache-2.0，保留[原始许可](prototypes/m0-h/ICON-LICENSE)。样板 0.1.1 取自 Google 发布的 SVG 快照，未记录统一的上游提交，以[源文件 SHA-256 清单](prototypes/m0-h/icons.sha256)标识逐件版本。将 SVG 路径和坐标转换为 Android VectorDrawable，在界面中着色。清单中的每个文件对应 prototypes/m0-h/app/src/main/res/drawable/ 下同名 XML，用于导航和播放控件。
- 同目录 thin_*、lyric_style 为自绘图标。art、records 为生成的合成封面。截图与录屏均来自本项目样板。样板独立构建，正式客户端发布前另行核对实际使用的材料。

## Android 正式应用播放与界面图标（P2）

- [AndroidX Media3 1.5.1](https://github.com/androidx/media/tree/1.5.1) 的 `media3-exoplayer` 与 `media3-session`，The Android Open Source Project，[Apache-2.0](https://github.com/androidx/media/blob/1.5.1/LICENSE)，从 Google Maven 原样解析并随 APK 打包。用于解码、音频焦点、媒体会话与后台通知。直接依赖版本见 [Android 构建配置](android/app/build.gradle.kts)，发布前按实际 APK 的传递依赖复核许可和声明。
- [Google Material Design Icons](https://github.com/google/material-design-icons) 和 [Material Symbols](https://fonts.google.com/icons)，Google，Apache-2.0，沿用[原始许可](prototypes/m0-h/ICON-LICENSE)与[源文件 SHA-256 清单](prototypes/m0-h/icons.sha256)。正式客户端从 `prototypes/m0-h/app/src/main/res/drawable/` 原样迁入以下 16 个 VectorDrawable 至 `android/app/src/main/res/drawable/`，用于四栏导航、顶栏与「我的」离线下载入口、账号头像占位、封面占位、迷你播放条与全屏播放器控制：`home_light.xml`、`home_materialicons.xml`、`explore_light.xml`、`explore_materialicons.xml`、`album_light.xml`、`album_materialicons.xml`、`person_light.xml`、`person_materialicons.xml`、`download.xml`、`play_arrow_round.xml`、`pause_round.xml`、`fast_rewind_round.xml`、`fast_forward_round.xml`、`repeat_light.xml`、`playlist_play_round.xml`、`widgets_light.xml`。
- `android/app/src/main/res/drawable/` 下的 `thin_queue.xml`、`thin_list.xml`、`thin_wave.xml`、`thin_download.xml`、`thin_more.xml`、`lyric_style.xml` 共 6 个文件为本项目自绘线性矢量（随本仓库 Apache-2.0 发布），用于迷你播放条队列入口、全屏播放器工具栏与歌词样式入口。
