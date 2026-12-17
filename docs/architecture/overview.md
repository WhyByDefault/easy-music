# 总体架构

目标是单机运行的模块化单体。下图是计划中的依赖方向，组件的实现情况见[路线图](../product/roadmap.md)。

```mermaid
flowchart TB
  Native["Android · 未来 iOS / macOS / Windows"] --> API
  Browser["管理员浏览器"] --> Web
  subgraph App["EasyMusic · 单个 Go 服务"]
    Web["内嵌管理页面"] --> API["版本化 REST API"]
    API --> User["账号与个人资产"]
    API --> Music["共享曲库"]
    API --> Stream["流媒体与转码调度"]
    API --> Jobs["持久化后台任务"]
    Jobs --> Music
    Stream --> Music
  end
  User --> DB[("本机 SQLite")]
  Music --> DB
  Jobs --> DB
  Music --> Mount["只读音乐目录"]
  Music --> Managed["上传和导入目录"]
  Stream --> FF["FFmpeg 与转码缓存"]
  Jobs -. 可选 .-> Relay["AudioRelay"]
```

## 一首曲目的路径

1. 扫描器识别文件，使用 ffprobe 提取信息，计算主音频流指纹。文件校验在事务外完成。
2. 曲库在短事务中关联文件、曲目和索引。相同内容的新路径沿用 ID，用户的收藏和歌单始终引用曲目。
3. 成员搜索并点击播放。服务先检查账号和曲目状态，再按音质读取原音、已有缓存或申请转码。
4. 客户端累计有效播放，持久化事件并提交，网络重试不增加播放次数。
5. 下架阻止后续播放。联网设备清理已确认下架的副本，个人歌单可清理标记。

## 查阅设计

| 关心的问题 | 设计与约束 |
| --- | --- |
| 模块归属、异步写入 | [服务端](server.md) · [工程约束](../agents/architecture-rules.md) |
| 目录、断挂、备份 | [存储](storage.md) · [部署](../../deploy/README.zh-CN.md) |
| 拖动、并发、缓存 | [流媒体](streaming.md) |
| 外部任务中断与恢复 | [AudioRelay](audiorelay.md) |
| 多账号、离线、跨设备 | [客户端](clients.md) |
| 产品接口和兼容策略 | [OpenAPI](../../api/openapi/README.md) |
| 选型及重评条件 | [决策记录](../adr/README.md) |

## 工程定位

- 仓库 `yongchangsong/easy-music`，服务端计划模块 `github.com/yongchangsong/easy-music/server`，程序 `easymusic`，环境变量前缀 `EASYMUSIC_`。
- 计划镜像 `ghcr.io/yongchangsong/easy-music`，尚未发布。容器包含运行所需音频工具，裸机需单独提供。
- 管理后台随服务端发布。客户端各自使用语义化版本，按服务端能力展示功能。部署者可以只使用局域网和本地目录。
