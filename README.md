# 知录空间 · ZhiluSpace

把看过的课程，变成随时能找回来的知识。

知录空间是一个使用 **Kotlin + Jetpack Compose** 开发的 Android 视频学习项目。围绕视频播放、时序笔记、字幕检索、离线下载和学习记录，完成从观看到复盘的客户端流程。

> 本项目用于学习与技术交流。业务接口由应用内 Mock 提供，无需部署后端；视频通过独立 HTTP 服务播放。上传功能演示分片协议和任务恢复，不包含真实服务端合并、转码或云端发布。

## 界面预览

以下为项目实际运行截图，来自不同 Android 设备，系统字体和屏幕比例可能不同。

<table>
  <tr>
    <th>课程首页</th>
    <th>视频播放与笔记时间轴</th>
    <th>字幕与笔记检索</th>
  </tr>
  <tr>
    <td valign="top"><img src="docs/screenshots/home.png" width="240" alt="课程首页：分类、课程封面和学习入口"></td>
    <td valign="top"><img src="docs/screenshots/player.png" width="240" alt="播放页：英文字幕、笔记时间轴和互动入口"></td>
    <td valign="top"><img src="docs/screenshots/search.png" width="240" alt="检索页：搜索课程字幕和个人笔记"></td>
  </tr>
  <tr>
    <th>离线空间</th>
    <th>视频发布演示</th>
    <th>学习统计与日历</th>
  </tr>
  <tr>
    <td valign="top"><img src="docs/screenshots/offline.png" width="240" alt="离线页：下载任务和在线播放缓存"></td>
    <td valign="top"><img src="docs/screenshots/upload.png" width="240" alt="发布页：选择视频与上传记录"></td>
    <td valign="top"><img src="docs/screenshots/study.png" width="240" alt="学习页：有效时长、打卡和学习日历"></td>
  </tr>
</table>

截图中的课程画面来自 MIT OpenCourseWare，插画来自 Open Doodles；各素材的授权见 [第三方资源说明](THIRD_PARTY_NOTICES.md)。

## 已实现功能

- **视频与时序笔记**：Media3 ExoPlayer 播放，字幕跟随与高亮；记录点击瞬间的播放时间，通过笔记列表或自定义时间轴回看。
- **离线全文检索**：Room + bundled SQLite FTS5 联合检索已入库字幕和笔记，支持中文短语、关键词高亮与命中时间点跳转。
- **双层视频存储**：在线播放采用 200 MB LRU 缓存；主动下载保存为独立完整文件，清理在线缓存不会删除离线课程。
- **持久化任务**：WorkManager 管理下载和模拟分片上传，支持进度、暂停、继续及中断后恢复；下载使用 HTTP Range。
- **本地优先互动**：点赞、收藏和评论先更新本地状态，异步同步；包含失败回滚、版本校验和弱网模拟。
- **学习记录**：结合播放状态、前台、亮屏和进度推进判定有效学习时长，展示学习日历、近七天记录与连续打卡。
- **列表与加载**：Paging3 分页，Coil 异步解码与共享图片缓存；同课程的重叠读取合并，缓存字幕优先返回。

## 技术栈

| 范围 | 方案 |
| --- | --- |
| 界面与状态 | Jetpack Compose、Material 3、Navigation、ViewModel、StateFlow |
| 数据 | Room 2.7.0、SQLite bundled 2.5.0、FTS5、Paging3 |
| 播放与任务 | Media3 1.5.1、WorkManager 2.10.0 |
| 网络与图片 | Retrofit 2.11.0、OkHttp 4.12.0、Coil 2.7.0 |
| 工程 | Kotlin 2.1.0、KSP、Gradle Version Catalog、手写依赖容器 |

依赖的完整版本见 [libs.versions.toml](ZhiluSpace/gradle/libs.versions.toml)。

## 快速运行

### 1. 构建客户端

准备 **JDK 17**、Android SDK 35，以及 Android 8.0（API 26）或以上设备。使用 Android Studio 打开仓库内的 **`ZhiluSpace/`** 目录，将 Gradle JDK 设为 17，然后同步并运行 `app`。

命令行构建（以下命令均在 `ZhiluSpace/` 中执行）：

```powershell
# Windows；JAVA_HOME 指向 JDK 17，ANDROID_HOME 指向本机 Android SDK。
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

```bash
# macOS / Linux
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK 输出到 `ZhiluSpace/app/build/outputs/apk/debug/app-debug.apk`。首次构建需要联网下载 Gradle 和依赖；SDK 路径由 Android Studio 生成的 `local.properties` 或 `ANDROID_HOME` 提供。

### 2. 准备课程视频

仓库保留 8 节 MIT 6.006 课程的目录、英文字幕和封面，**不提交 MP4 文件**。只体验界面、字幕与笔记功能时可先运行客户端；播放和下载需要完成以下配置。

安装 Python 3.11 或以上版本，在 `ZhiluSpace/` 中执行：

```powershell
# 默认只下载第 1 讲，约 102 MiB；--all 下载全部 8 讲，约 0.9 GiB。
python tools/download_sample_media.py --lecture 1

# 默认目录为仓库根目录的 media/，支持 Range 和可选限速。
python tools/media_server.py ../media 8000
```

保持视频服务运行，在另一个终端执行：

```powershell
adb devices
adb -s YOUR_DEVICE_SERIAL reverse tcp:8000 tcp:8000
```

App 默认访问 `http://127.0.0.1:8000/`。设备重新连接后需要重新执行端口映射；仅下载第 1 讲时，其余课程仍可查看目录与字幕，视频播放需要补齐对应文件。下载器按来源清单校验 SHA-1，也可以自行下载并使用 [catalog.json](ZhiluSpace/app/src/main/assets/courses/mit_6_006_s20/catalog.json) 中的文件名。

使用自己的 HTTPS 视频服务器时，保持目录中的文件名，并在构建时覆盖：

```powershell
.\gradlew.bat :app:assembleDebug -PmediaBaseUrl=https://your-host.example/courses/
```

### 3. 体验主要流程

1. 打开第一门课程，观看视频与英文字幕，点击「记笔记」保存一个时间点。
2. 在检索页搜索 `algorithm` 或笔记里的中文，点击结果回到对应位置。
3. 下载课程后断开网络，验证本地播放、字幕和笔记检索。
4. 在首页「更多选项 → 演示选项」开启弱网，观察互动失败回滚。
5. 前台亮屏播放一分钟，查看学习记录和打卡变化。

## 代码与文档

```text
ZhiluSpace/
├── app/src/main/          # 业务代码、课程字幕与界面资源
├── app/src/test/          # JVM 单元测试
├── app/src/androidTest/   # Android 功能与基准测试
├── app/src/benchmark/     # 独立测试包及测试数据库
├── gradle/               # 版本目录与 Gradle Wrapper
└── tools/                # 视频服务、素材下载、基准控制与报告脚本
docs/
├── architecture.md       # 数据流、核心实现与阅读路线
├── testing.md            # 测试命令、复测条件与验收清单
└── screenshots/          # README 使用的实际截图
```

进一步阅读：[架构与代码导读](docs/architecture.md) · [测试与验收](docs/testing.md) · [第三方资源说明](THIRD_PARTY_NOTICES.md)。

## 当前边界

- 没有独立后端、账号系统或跨设备同步；Mock 数据仅用于客户端演示。
- 上传完成后使用示例课程播放，不包含真实文件合并与转码。
- 学习时长校验在客户端执行，尚无服务端校验；内存累计尚未落库时，强杀进程可能丢失尾数。
- 数据库使用破坏性迁移，升级时可能清空业务数据；评论列表尚未分页。
- 视频服务停止后，未完成下载的课程无法播放；已下载课程仍可离线使用。

## 开源许可

本项目原创代码和文档采用 [MIT License](LICENSE)。**MIT 课程字幕、课程封面及截图中的课程画面按 CC BY-NC-SA 4.0 使用，不适用代码的 MIT 许可证**；Open Doodles 插画采用 CC0。素材出处、变更说明及许可证链接见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。本项目与 MIT OpenCourseWare 无隶属或背书关系。
