# P0 技术验证任务

[阶段规格](../../specs/p0.md) · [性能实验](../../specs/benchmark.md) · [任务状态规则](../../agents/issue-tracker.md)

执行进度见 [P0 里程碑](https://github.com/yongchangsong/easy-music/milestone/1)。实测命令与结果见[工程入口](../../development/README.md)，结项复核与进入 P1 结论见 [P0-12 决策报告](../../development/p0-decision.md) 和 [ADR 0008](../../adr/0008-sqlite-driver.md)。`ready-for-agent` 表示规格完整，开工前还需确认 GitHub 上的直接前置任务已全部关闭。

## GitHub Issues

| 工作方向 | 任务链接 |
| --- | --- |
| 基础与存储 | [P0-01 启动 · #1](https://github.com/yongchangsong/easy-music/issues/1)　·　[P0-02 驱动对比 · #2](https://github.com/yongchangsong/easy-music/issues/2)　·　[P0-03 并发恢复 · #3](https://github.com/yongchangsong/easy-music/issues/3) |
| 曲库与导入 | [P0-04 检索 · #4](https://github.com/yongchangsong/easy-music/issues/4)　·　[P0-05 扫描 · #5](https://github.com/yongchangsong/easy-music/issues/5)　·　[P0-08 AudioRelay · #8](https://github.com/yongchangsong/easy-music/issues/8) |
| 播放与分发 | [P0-06 直传 · #6](https://github.com/yongchangsong/easy-music/issues/6)　·　[P0-07 转码 · #7](https://github.com/yongchangsong/easy-music/issues/7)　·　[P0-10 双架构分发 · #10](https://github.com/yongchangsong/easy-music/issues/10) |
| 契约与验收 | [P0-09 跨端契约 · #9](https://github.com/yongchangsong/easy-music/issues/9)　·　[P0-11 Go 性能 · #11](https://github.com/yongchangsong/easy-music/issues/11)　·　[P0-12 进入 P1 的条件 · #12](https://github.com/yongchangsong/easy-music/issues/12) |

## 立项基线

下表链接到仓库内的原始任务卡，前置列使用 P0 任务编号。

| 任务 | 可演示成果 | 直接前置 | 验收 |
| --- | --- | --- | --- |
| [P0-01](../../../.scratch/p0/issues/01-bootstrap.md) | 从干净检出启动最小服务 | 无 | V01 |
| [P0-02](../../../.scratch/p0/issues/02-drivers.md) | 用同一份曲库对比两类 SQLite 驱动 | 01 | V02 |
| [P0-03](../../../.scratch/p0/issues/03-concurrency.md) | 验证扫描与播放事件并写后能恢复 | 02 | V03 |
| [P0-04](../../../.scratch/p0/issues/04-search.md) | 用中文、拼音与歌词找回同一曲目 | 02 | V04 |
| [P0-05](../../../.scratch/p0/issues/05-scan.md) | 预览旧目录并验证断挂保护 | 02 | V05 |
| [P0-06](../../../.scratch/p0/issues/06-range.md) | 拖动与续传后逐字节还原原音 | 01 | V06 |
| [P0-07](../../../.scratch/p0/issues/07-transcode.md) | 六路点播共享一次可重试的转码 | 06 | V07 |
| [P0-08](../../../.scratch/p0/issues/08-audiorelay.md) | 导入外部歌曲并恢复失败的歌单项 | 05 | V08 |
| [P0-09](../../../.scratch/p0/issues/09-contract.md) | 让两端从同一契约读取服务能力 | 01 | V09 |
| [P0-10](../../../.scratch/p0/issues/10-package.md) | 在两种 Linux 架构上验证单容器播放 | 07 | V10 |
| [P0-11](../../../.scratch/p0/issues/11-benchmark.md) | 验证 Go 服务的性能基线 | 03、04、05、07 | V11 |
| [P0-12](../../../.scratch/p0/issues/12-decision.md) | 复核证据并决定是否进入 P1 | 08、09、10、11 | V12 |

## 依赖图

```mermaid
flowchart LR
  A["01 启动"] --> B["02 驱动"]
  A --> F["06 直传"]
  A --> I["09 契约"]
  B --> C["03 并发"]
  B --> D["04 检索"]
  B --> E["05 扫描"]
  E --> H["08 外部导入"]
  F --> G["07 转码"]
  G --> J["10 分发"]
  C --> K["11 性能"]
  D --> K
  E --> K
  G --> K
  H --> L["12 结论"]
  I --> L
  J --> L
  K --> L
```

01 完成后可并行准备驱动、直传与契约验证。06 使用独立音频样本，无需等待扫描。08 依赖曲库接收与去重，11 验证 Go 性能基线，不等待镜像产物。09 验证跨端契约生成，其他实验也应先约定自己的最小请求与响应。

验收时逐票更新状态、条件和证据。12 的结论可以是暂停并补验。汇总已失败或未验证的实验不代表批准进入 P1。
