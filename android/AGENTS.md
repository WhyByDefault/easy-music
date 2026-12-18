# Android 工程

开发前读[设计方向](DESIGN.md)与[多端规则](../docs/architecture/clients.md)。[P1-02](../.scratch/p1/issues/02-contract.md) 在 P0-09 契约消费样例基础上验证 Kotlin 端对正式接口的兼容性。当前没有 Gradle 工程，P2 建立可运行的 Android 应用。

- 采用 Kotlin、Compose 和 Media3。新应用身份须能与旧应用并存，不能复制签名材料、预设个人地址或访问旧应用私人目录。
- 队列、歌词、事件判定和下载范围校验先移植有效行为测试，再评估实现。按业务拆分状态，不把网络、导入和播放集中到单个 ViewModel。
- 用 UI 无关的测试验证领域规则。后台、锁屏、冷启动、下载恢复、耳机和网络切换必须补设备证据。切账号后核对缓存和待同步事件的归属。
