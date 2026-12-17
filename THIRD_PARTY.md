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
- [mattn/go-sqlite3 v1.14.55](https://github.com/mattn/go-sqlite3/tree/v1.14.55)，MIT，Yasuhiro Matsumoto，启用 FTS5 的 CGO 候选。原声明位于模块 LICENSE。
- [sqlc v1.31.1](https://github.com/sqlc-dev/sqlc/tree/v1.31.1)，MIT，仅构建时生成[查询](server/internal/catalog/queries/)，保留生成标记。Go 1.26.12 与官方 golang:1.26.12 镜像用于构建测试。
- 两种 SQLite 实现均未经修改，每个实验二进制只链接其一。传递依赖与校验记录见 [go.mod](server/go.mod) 和 [go.sum](server/go.sum)。当前仅验证，不分发工具、驱动或二进制，选型后需按实际随包依赖收齐声明。
- V05、V07 使用 Debian 13 提供的 [FFmpeg 与 ffprobe](https://ffmpeg.org/) 7.1.6，独立命令行工具，未修改。实验只调用本机工具，未随服务二进制打包。分发镜像前须核对具体构建开关、许可和源码提供义务。
