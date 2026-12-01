# 架构与代码导读

工程目录为 `ZhiluSpace/`，Kotlin 包名为 `com.zhilu.space`。整体采用 MVVM、Repository 和手写依赖容器，Room 保存课程、字幕、笔记、互动状态、任务进度和学习记录；页面还会观察播放器与任务等内存状态。

## 数据流

```mermaid
flowchart TD
    UI[Compose 页面] -->|用户事件| VM[ViewModel]
    VM --> Repo[Repository]
    Repo --> API[Retrofit / OkHttp Mock]
    API -->|结果写回| DB[(Room + FTS5)]
    Repo --> DB
    DB -->|Flow| VM
    VM -->|StateFlow| UI
    Repo --> WM[WorkManager]
    WM --> Files[离线视频与上传任务]
    Player[Media3 PlayerManager] -->|播放状态与位置| VM
```

业务接口在 `MockServerInterceptor` 中拦截；视频流经过独立客户端访问真实 HTTP 服务。接入真实后端需要实现相应业务协议与数据持久化，不能仅靠更换域名完成生产接入。

## 从哪里开始读

以下路径均相对于 `ZhiluSpace/app/src/main/java/com/zhilu/space/`。

| 阅读顺序 | 文件或目录 | 重点 |
| --- | --- | --- |
| 1 | `ZhiluApp.kt`、`di/AppContainer.kt` | 应用级依赖、协程作用域、共享图片加载器 |
| 2 | `MainActivity.kt`、`ui/AppNavHost.kt` | 单 Activity、五个主入口、带时间点的播放路由 |
| 3 | `data/local/` | Room 表、事务、FTS5 索引与 DAO |
| 4 | `data/remote/` | API、Mock、弱网开关与模拟上传会话 |
| 5 | `player/`、`ui/player/PlayerViewModel.kt` | 播放位置、字幕、笔记与页面状态的组合 |
| 6 | `algorithm/TimelineMatcher.kt` | 有序数组二分、上次命中缓存、时间窗口容错 |
| 7 | `ui/player/NoteTimelineView.kt`、`NoteTimeline.kt` | Canvas、标记命中、触摸方向判断、AndroidView 桥接 |
| 8 | `data/repository/`、`worker/` | 本地优先同步、下载与模拟分片上传 |
| 9 | `study/`、`ui/study/` | 有效时长校验、批量落库、日历与统计 |

## 核心实现

### 字幕与笔记匹配

`PlayerManager.positionFlow()` 播放时默认每 200ms 读取播放位置，暂停时停止周期轮询，seek 后立即发出位置。播放页共用一个位置 StateFlow，在内存有序数组上匹配字幕和笔记；连续命中优先走缓存，跨条目或拖动后用二分定位。提前量和尾部保持窗口用于减轻采样延迟与字幕间隙引起的闪烁。

原生 `NoteTimelineView` 绘制轨道、进度与笔记标记。横向拖动先预览、松手提交定位；取消、多指或 View 释放不提交。时间轴定位保留播放/暂停意图，通过 `AndroidView` 接入 Compose。

### 全文检索

`AppDatabase` 使用 `BundledSQLiteDriver`，`FtsSchema` 手动创建 FTS5 表。笔记和字幕的业务写入与索引更新在同一事务中完成，删除通过触发器清理索引。`CjkTokenizer` 将中文单字切分并构造短语查询；搜索结果带 videoId 与 positionMs，通过导航参数定位视频。

FTS 的耗时受命中率、排序与返回数量影响。不能把有倒排索引理解为任意关键词都比 LIKE 快。

### 缓存与持久化任务

在线缓存位于 `cacheDir/media_online`，使用上限 200 MB 的 LRU；离线完整文件位于 `filesDir/offline_videos`，由用户主动删除。播放时优先检查已完成下载且文件存在，否则访问在线缓存与网络。

下载通过 HTTP Range 与 `.part` 临时文件续传。上传使用 SAF 持久化授权，以及 Mock 的 init → chunk → complete 协议；服务端已收分片集合决定续传起点。WorkManager 提供约束、重试与任务重新调度，Room 保存可展示的任务进度。

### 本地优先互动

点赞与收藏先更新 Room 展示态，按视频串行发送幂等的设置请求；确认态和版本号防止旧响应覆盖新意图。失败时按条件回滚到最后确认态。评论使用 clientId 处理重发去重，失败后回填输入内容。网络响应丢失时，下次刷新用于校准状态。

### 学习计时

`StudyTimeTracker` 约每秒采样，`StudyTimeRules` 检查播放、前台、亮屏、进度推进与时间差；倍速影响合理进度上限，记录的仍是实际投入时间。累计 10 秒有效时长后批量保存，正常离开播放页时通过应用作用域补写尾数。强杀进程不保证尾数完整保存。

### 列表与网络加载

首页用 Paging3、稳定课程 key 与 contentType 区分列表结构。`HomeCourseItem` 将展示字段转换放到后台分页事件处理，再缓存结果。Coil 按显示约束解码本地图片并复用共享内存缓存。

`KeyedSingleFlight` 按课程合并重叠读取；字幕命中本地缓存时直接返回，未命中时共享请求、解析与落库任务。单个等待者退出不取消其他等待者，全部退出才取消上游；完成结果不长期缓存，写操作不参与合并。

## 测试入口

JVM 测试覆盖时序匹配、中文分词与 SRT、学习规则、请求合并及首页展示模型。Android 测试覆盖时间轴、真实 HTTP/Room 交互、图片解码和受控基准。命令与验收步骤见 [testing.md](testing.md)。
