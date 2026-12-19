# V10 · 本地打包和试听

本文的 P0 实验使用 [P0 隔离检出](p1-first-play.md#p0-隔离复验)运行。

仅用于隔离合成样本。服务始终监听 IPv4 回环地址。容器内用回环请求验收，不发布端口，不访问外部数据库或 AudioRelay。宿主浏览器使用裸机程序。

## 构建与断网回归

在仓库根目录使用 Go 1.26.12、Python 3.9+ 和支持两种目标平台的 Docker。读取峰值需要 cgroup v2 提供 memory.peak。输出目录必须不存在。构建时需要基础镜像和 go.sum 中的模块，验收时仅用本地镜像。脚本使用本地标签 easy-music-p0:v10-amd64 和 easy-music-p0:v10-arm64。

```sh
set -e
mkdir -p tmp
for arch in amd64 arm64; do
  sh scripts/p0/package.sh "$arch" "tmp/package-$arch"
  python3 scripts/p0/check_package.py "$arch"
done
```

[构建](../../scripts/p0/package.sh)使用纯 Go 驱动、内嵌 HTML、去除本机路径和版本控制信息。两次构建可比较程序 SHA-256。镜像 ID 记录本次构建，文件时间戳与构建器元数据可能影响 ID。[回归](../../scripts/p0/check_package.py)用临时目录创建 30 秒 WAV，分别检查错误源路径与错误数据路径，挂载只读源目录与独立可写数据目录，以非特权用户启动。首次用 new 写入曲目，读取页面、逐字节核对原音、探测并解码 AAC。停止并移除容器后用 open 重建并回读曲目，最后比对源摘要。无持久业务数据。

## 裸机

准备可执行的 FFmpeg 和 ffprobe，使用全新临时目录。在浏览器打开终端输出的回环地址，分别点击原音和 AAC，观察时间推进。仅使用脚本合成的音频，建议静音。缺少工具时应在监听前退出并指出工具名。

```sh
set -e
work=$(mktemp -d)
mkdir "$work/source" "$work/data"
PYTHONPATH=scripts/p0 python3 -c 'from test_audio import sample, Path; import sys; sample(Path(sys.argv[1]))' "$work/source/original.wav"
(cd server && CGO_ENABLED=0 go build -trimpath -o "$work/p0" ./cmd/p0)
"$work/p0" -port 0 -data "$work/data" -source "$work/source" -sample -jobs 1 \
  -ffmpeg "$(command -v ffmpeg)" -ffprobe "$(command -v ffprobe)"
```

## 2026-12-18 记录

基线 bf6c695 加本票改动（含 15f81d7 后页面修复）。macOS arm64、OrbStack、Docker 29.8.2。Chrome 桌面静音实测原音和 AAC 进度分别到 3.86 秒和 7.12 秒，AAC 到达 30 秒终点。宿主原生程序使用显式路径包装器，经断网实验容器调用 Debian FFmpeg 和 ffprobe 7.1.6。工具路径缺失时分别收到 FFmpeg 和 ffprobe 提示，空实验目录未写入。未验证宿主原生安装音频工具、独立 Linux 裸机或扬声器输出。

程序、首次运行后 docker image inspect 报告的镜像大小与容器峰值单位均为字节。峰值为单次播放及验证后读取的 cgroup v2 memory.peak，包含验证工具与页缓存，仅用于打包观察，不作 V11 性能结论。工具版本、构建选项与系统包见[第三方材料](../../THIRD_PARTY.md)。两个平台均不推送。

| Linux | 程序大小与 SHA-256 | 镜像大小与 ID（SHA-256） | 结果 |
| --- | --- | --- | --- |
| amd64 | 16976697 · `548ca8cde67c66f92e8a33d6e91f718a7a623329e4be7b71443987d3ddbac33e` | 520761103 · `9227062acf349c638243c98d6f69cba702949ad8b4d9ba08049fa40415b95fdd` | 编译、模拟运行通过。AAC 487239 字节，峰值 101617664。无 amd64 硬件实测 |
| arm64 | 16108411 · `5902af952b851fb927c15d7698e42e31cc10288de5e0865ba1e3b7f130ca0b37` | 472281832 · `c85b617a46a3d5a379c1da36ca329ca2aade5bc57a1c22c7c3fc56c9581293e1` | 编译、arm64 硬件上同架构 Linux 虚拟机运行通过。AAC 487291 字节，峰值 22265856 |

两架构各两次编译摘要一致。页面响应、原音、AAC 解码、目录错误、重建回读均通过。只读源重建前后 SHA-256 均为 `c3d79352f17ba1fa3e028926196c5f772fb648060d04322ba89bf618bb42e056`。容器内以显式路径调用 FFmpeg 和 ffprobe 7.1.1。


## 复验记录

- 宿主路径实验使用已有本地实验镜像 easy-p0-lab:local，内含 Debian 13 的音频工具。以下两个脚本分别保存为临时目录中的 encode 和 probe，赋予可执行权限后，在上述裸机命令中改用 `-ffmpeg "$work/encode" -ffprobe "$work/probe"`。仅挂载本次临时产物目录和待探测合成文件。编码器从文件描述符 3 读取。

```sh
#!/bin/sh
for path do :; done
exec docker run --rm -i --pull never --network none -v "$(dirname "$path"):$(dirname "$path")" easy-p0-lab:local sh -c 'exec ffmpeg "$@" 3<&0' sh "$@" <&3
```

```sh
#!/bin/sh
for path do :; done
exec docker run --rm --pull never --network none -v "$path:$path:ro" easy-p0-lab:local ffprobe "$@"
```

- 页面修复后，使用 arm64 镜像默认参数与同样的隔离挂载。通过临时宿主回环转发器，仅转发根页面、info 和两档样本 GET，沿用验收脚本的 docker exec 与 Bash 回环连接。容器不发布端口。Chrome 159，1280×823，system-ui 16px，静音。数据目录失去写权限后 info 返回 503，页面显示“数据目录不可写”。恢复权限后点击“重新检查”，原音和 AAC 分别播放至 2.84 和 2.20 秒。临时转发已停止。截图随本次交付提供，工作区证据位于 `tmp/v10/error.png` 和 `tmp/v10/container.png`。完整构建与验收日志为 `tmp/v10/result-{amd64,arm64}.log`。

## 从宿主浏览器打开隔离容器

以下命令使用上文临时目录中的合成样本。将架构改为本机已构建的标签。运行[临时转发](../../scripts/p0/preview.py)后访问输出的地址，按 Ctrl+C 停止，再关闭样本容器。普通端口映射无法连接容器内的回环地址。

```sh
mkdir "$work/container-data"
chmod 777 "$work/container-data"
cid=$(docker run -d --rm --network none --pull never \
  -v "$work/source:/source:ro" -v "$work/container-data:/data" easy-music-p0:v10-arm64)
python3 scripts/p0/preview.py "$cid"
docker stop "$cid"
```
