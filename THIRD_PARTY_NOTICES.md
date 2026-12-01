# 第三方资源说明

根目录的 MIT License 适用于项目原创代码和文档。以下第三方内容保留各自许可，不因收录到本仓库而改用 MIT License。

## MIT OpenCourseWare 课程

- 课程：[6.006 Introduction to Algorithms, Spring 2020](https://ocw.mit.edu/courses/6-006-introduction-to-algorithms-spring-2020/)。
- 发布者：MIT OpenCourseWare；讲师：Erik Demaine、Jason Ku、Justin Solomon。
- 许可：[Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International](https://creativecommons.org/licenses/by-nc-sa/4.0/)。参见 [MIT OCW 使用条款](https://ocw.mit.edu/pages/privacy-and-terms-of-use/)。
- 涉及文件：`ZhiluSpace/app/src/main/assets/courses/mit_6_006_s20/lecture_01.srt` 至 `lecture_08.srt`；`ZhiluSpace/app/src/main/res/drawable-nodpi/course_mit_01.webp` 至 `course_mit_08.webp`；`docs/screenshots/home.png`、`player.png` 中的课程画面。
- 变更：保留原始英文字幕内容；目录标题及本地视频文件名译为中文；封面从对应视频约 00:20 处截取并转为 WebP；运行截图包含应用界面与课程画面。上述课程素材及其改编按 CC BY-NC-SA 4.0 分享，须遵守署名、非商业性使用及相同方式共享条件。
- 视频文件不随仓库分发。下载链接、原始 SHA-1 及课程归属记录保存在 [attribution.json](ZhiluSpace/app/src/main/assets/courses/mit_6_006_s20/attribution.json)，封面截取记录见 [course_covers.json](ZhiluSpace/app/src/main/assets/ui/course_covers.json)。

本项目为独立学习项目，不代表 MIT，也不表示 MIT 或讲师认可本项目。

## Open Doodles 插画

- 作者：Pablo Stanley；来源：[Open Doodles](https://www.opendoodles.com/)。
- 许可：[CC0 1.0 Universal](https://creativecommons.org/publicdomain/zero/1.0/)。
- 文件：`illustration_reading.png`、`illustration_plant.png`、`illustration_unboxing.png`，位于 `ZhiluSpace/app/src/main/res/drawable-nodpi/`，也出现在 README 的运行截图中。
- 原始图片未修改；应用显示时按布局约束采样和裁剪。来源链接及 SHA-256 见 [illustration_sources.json](ZhiluSpace/app/src/main/assets/ui/illustration_sources.json)。

## Gradle Wrapper 与构建依赖

`gradlew`、`gradlew.bat` 与 `gradle-wrapper.jar` 来自 Gradle，采用 [Apache License 2.0](licenses/Apache-2.0.txt)，保留脚本中的原始许可头。AndroidX、Kotlin、Media3、Room、WorkManager、Retrofit、OkHttp、Coil、Perfetto 等依赖通过官方仓库获取，各自保留上游许可证；本项目的 MIT License 不替代这些依赖的许可。

`tools/frame_timing_from_trace.py` 的指标定义参考 AndroidX Benchmark 1.3.3 的 `FrameTimingQuery.kt`（Apache-2.0）：[AndroidX 源码](https://android.googlesource.com/platform/frameworks/support/+/refs/tags/androidx-benchmark-1.3.3/benchmark/benchmark-macro/src/main/java/androidx/benchmark/macro/perfetto/FrameTimingQuery.kt)。该脚本为本项目的离线分析实现。
