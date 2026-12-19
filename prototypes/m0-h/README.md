# P2-01 · M0-H 可点击原型验收

[任务 #32](https://github.com/yongchangsong/easy-music/issues/32) · [正式规格](../../docs/specs/p2.md) · [维护者确认的视觉基线](../../android/DESIGN.md)

**结论**　M0-H 主要视觉与交互已由维护者确认。下表为补齐两项演示后的本地验收，三条原型条件均有实机证据。验收版 0.1.1（2）仅补充后台选择、可变队列和快照恢复。验收时尚未关票，后续交付见 [P2 交接记录](../../docs/tasks/p2/README.md)。

## 重现

在仓库根目录配置 JDK 21、Android SDK 35 和 ANDROID_HOME。沿用仓库的 Gradle Wrapper。首次构建需要能访问已有依赖仓库，缓存齐全后可加 --offline。

```sh
android/gradlew -p prototypes/m0-h :app:assembleDebug :app:lintDebug
# 缓存就绪后，日常本地验证含队列快照回归
./scripts/local.sh --prototype
adb install -r prototypes/m0-h/app/build/outputs/apk/debug/app-debug.apk
```

打开「音乐样板 H」，选择「演示后台 A」或「演示后台 B」自动填入合成数据，再点登录。不要输入真实凭据。应用 ID 为 `app.easymusic.android.prototype.h`，不申请网络权限。播放由计时器驱动，断网为样板开关，下载只切换状态。头像和封面为生成素材，图标含自绘矢量及转换后的 Google Material Design Icons 和 Material Symbols，见 [许可](ICON-LICENSE)。

## 真机记录

设备 24129PN74C，Android 17，1200 × 2670，字体缩放 1.0，中文浅色。截图为同次走查缩略图，录屏为 480 × 1068。离线场景未更改手机网络。下列队列首次数量以未修改过的演示后台为准，重复走查用实际移除前后数量比对。

| 场景 | 操作与预期 | 实际与证据 | 判定 |
|---|---|---|---|
| 首次连接与重试 | 在[登录表单](evidence/cold.png)选 A，地址末尾加 2 后登录，修正地址重试 | [错误时保留输入](evidence/error.png)，重新选 A 后进入[首页](evidence/end.png) | 通过 |
| 浏览与空态 | 进入曲库和我的，打开空歌单 | [曲库列表](evidence/lib.png)、[账号卡](evidence/profile.png)、[空态及添加入口](evidence/empty.png) | 通过 |
| 改变 A 队列 | 播放《月下航行》，移出下一首《晴天来信》，暂停后回看 | [13 首](evidence/queue.png)变为 [12 首，00:30](evidence/before.png)，下一首为《慢速唱片》 | 通过 |
| 切换到 B | 我的 → 退出登录 → 确认 → 登录服务器 → 演示后台 B | [未登录](evidence/out.png)后显示 [studio.example](evidence/studio.png)，[13 首、山海之间、00:00](evidence/bqueue.png) | 通过 |
| 中断与恢复 | 结束样板进程后冷启动，重新选择 A，应恢复上次队列并等待用户播放 | [冷启动表单](evidence/cold.png) → [恢复提示与暂停键态](evidence/restored.png) → [12 首、月下航行、00:30，下一首慢速唱片](evidence/after.png) | 通过 |
| 模拟离线 | [开启断网](evidence/offline.png)，播放未下载曲目，按引导选已下载歌曲 | [未下载被阻止](evidence/blocked.png)，[风吹过黄昏进入模拟播放](evidence/play.png) | 通过 |
| 刷歌与下载 | 关闭模拟断网，刷歌上滑切歌，再下载并回看 | [刷歌](evidence/feed.png) → [切歌](evidence/swipe.png) → [下载标识](evidence/downloaded.png) → [下载列表新增月下航行](evidence/readback.png) | 通过 |
| 导航与播放器 | 下载页回首页，展开迷你条，横滑看歌词再返回，下拉收起 | [连续真机录屏](evidence/player.mp4) | 通过 |

快照仅含合成队列顺序、曲目编号与进度，按演示后台分开保存。退出清除会话内的歌单和下载状态，保留演示队列以供回放。这里没有正式认证、服务发现或真实音频播放。上述场景只作为 A13 输入。深浅色全覆盖、英文、小屏、大字体、读屏、减少动画和真实设备音频行为仍须后续专项验收。

## 构建与检查

真机安装及冷启动通过。Debug 构建通过。Lint 首次离线缓存不全，按原依赖联网复验通过，0 错误、34 警告（23 项未使用资源、6 项矢量路径、3 项版本提示、应用图标与偏移写法各 1 项）。不升级依赖或修改正式客户端。

仓库根目录运行 `./scripts/local.sh ./scripts/check.sh` 退出码为 0。末组 53 项测试中因缺少 ffmpeg 和 ffprobe 跳过 27 项，未作为媒体验收通过。

## 固定版本归档

从仓库根目录执行以下命令，需要本地包含 #32 合并提交。只导出[清单](archive.json)指定的历史文件，不含正式应用、其他候选、安装包、工作区改动或签名。验收记录保留当时的描述。全仓规格及许可文档指向包外的延伸资料请在原仓查阅。

```sh
~/.workflow/scripts/archive-prototype prototypes/m0-h/archive.json tmp/P2-01-M0-H.zip
unzip -n tmp/P2-01-M0-H.zip -d tmp/P2-01-M0-H
cd tmp/P2-01-M0-H
android/gradlew -p prototypes/m0-h --offline :app:assembleDebug :app:lintDebug
```

使用新的输出路径和空目录。ZIP 内 manifest.json 记录提交和逐文件 SHA-256。解包构建依赖本机已有 SDK 和 Gradle 缓存。根目录统一检查核对当前清单、应用身份、工具指纹和证据引用。历史文件与当前版本有意分叉时，保留原归档并为新版本建立独立清单与检查。
