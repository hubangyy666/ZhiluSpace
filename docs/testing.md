# 测试与验收

以下命令在 `ZhiluSpace/` 中执行。Windows 使用 `gradlew.bat`，macOS / Linux 使用 `./gradlew`；Gradle 运行环境为 JDK 17。

## 本地构建与静态检查

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python tools/fts_check.py
python tools/search_benchmark_report.py --self-test
```

首次构建需要联网；依赖完整缓存后可附加 `--offline`。测试报告在 `app/build/reports/tests/testDebugUnitTest/`，Lint 报告在 `app/build/reports/lint-results-debug.html`。

## Android 功能回归

AndroidTest 指向独立的 `benchmark` 构建，包名为 `com.zhilu.space.benchmark`，不会覆盖日常包 `com.zhilu.space`。连接并解锁测试设备后：

```powershell
# 仅运行功能回归，不运行耗时的基准测试。
.\gradlew.bat :app:connectedBenchmarkAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.zhilu.space.player.NoteTimelineViewTest,com.zhilu.space.network.RepositoryNetworkTest,com.zhilu.space.ui.LocalImagesTest"
```

- 时间轴：标记原始时间点、拖动预览、取消、多指、父容器拦截、无障碍与播放意图保持。
- 网络/数据库：并发读取合并、共享失败后重试、取消到底层 Call、缓存与持久化。
- 图片：实际本地资源的后台解码、目标尺寸采样及重复加载命中内存缓存。

无人值守 CI 运行 JVM 测试、Lint 和 APK 构建；上述设备回归需要另行连接设备执行。

## 手工验收

先按照 [README](../README.md) 启动视频服务并执行 `adb reverse`。

| 场景 | 操作与预期 |
| --- | --- |
| 播放与字幕 | 打开第 1 讲，确认真实视频推进、英文字幕高亮与列表跟随 |
| 笔记与时间轴 | 点击记笔记并保存，点击标记回看；暂停后拖动仍保持暂停 |
| 检索 | 搜索 `algorithm` 和自写中文笔记；点击结果进入对应课程时间点 |
| 离线 | 完成下载后断网播放；清理在线缓存不会删除离线文件 |
| 下载续传 | 视频服务加 `--throttle 300`，下载中暂停/继续，观察 Range / 206 与进度 |
| 上传演示 | 选择本地视频，暂停后继续；完成后出现模拟发布记录，播放内容仍为示例课 |
| 弱网回滚 | 首页更多选项开启模拟弱网；点赞、收藏、评论失败时检查回滚与内容回填 |
| 学习时长 | 正常播放累计；暂停、后台或息屏不计有效时长；前台亮屏满一分钟后打卡 |

## 受控性能测试

这些工具用于构造场景下的比较，不代表真实用户流量、全局流畅度或功耗。原始设备记录、历史 APK、trace 与本机备份不随仓库分发。当前源码只有最终版本，不包含历史 baseline，不能把它重复标成两个版本制造对照结果。

### 检索、学习计时与网络

Windows PowerShell 脚本从 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 或 PATH 查找 adb，从 `JAVA_HOME` 查找 JDK；也可显式传入 `-Adb`、`-Jdk`。不指定 `-Serial` 时要求只有一个已连接设备。

```powershell
# 少样本流程检查；正式测量使用脚本默认次数并在同一设备复测。
.\tools\run_search_benchmark.ps1 -Serial YOUR_DEVICE_SERIAL -Sizes 1000 -Iterations 5 -Warmups 2
.\tools\run_study_benchmark.ps1 -Serial YOUR_DEVICE_SERIAL -Rounds 3
.\tools\run_network_benchmark.ps1 -Serial YOUR_DEVICE_SERIAL -Variant optimized
```

输出默认位于仓库根目录 `benchmark-results/search/`、`study/`、`network/`，均被 Git 忽略。`-SkipBuild -SkipInstall` 只用于已安装相同 APK 的场景，控制器会核对安装包哈希。网络脚本另需本地 `python` 命令。

- 检索：磁盘 Room/FTS，固定语料、种子、关键词及排序对照；计时不包含输入防抖与 UI 绘制。
- 学习计时：虚拟时间驱动受控采样回放，观测真实 SQLite 业务提交；不是实播十分钟，也不等于闪存写入或功耗。
- 网络：loopback HTTP 的固定延迟、正式 Repository 与磁盘 Room；测量包含等待、解析和入库，不代表公网 RTT。

### 首页 Perfetto

需要支持 FrameTimeline 的 Android API 31 或以上设备。安装可选分析依赖：

```powershell
python -m pip install -r tools/requirements.txt
.\gradlew.bat :app:assembleBenchmark

# 冻结当前最终版本，再录制三轮固定滑动；目录必须尚不存在。
python tools/freeze_home_scroll_build.py optimized ../benchmark-results/artifacts-current --experiment compose-layout
python tools/run_home_scroll_trace.py --serial YOUR_DEVICE_SERIAL --variant optimized --artifacts ../benchmark-results/artifacts-current --run-id current-run --iterations 3

python tools/frame_timing_from_trace.py ../benchmark-results/home-scroll/current-run
python tools/analyze_compose_scroll.py ../benchmark-results/home-scroll/current-run
python tools/analyze_home_scroll_traces.py ../benchmark-results/home-scroll/current-run
```

adb 可通过 `--adb` 显式指定，结果目录可通过 `--output-root` 覆盖。Perfetto Python 包首次使用时可能下载 Trace Processor。脚本需要系统 shell、Perfetto 和 UIAutomator 可用，测试期间保持首页前台、设备解锁。

有独立构建并冻结的 baseline 时，保持两版语料、设备、手势、编译模式和温度/充电条件一致，再比较结果。区分主线程执行、调度等待和 RenderThread 缓冲队列等待；组件测量区间包含子调用，不能相加为整帧耗时。报告保留慢样本与负收益，检查 trace 质量与配对覆盖率，不把模拟器结果写成真机结果。
