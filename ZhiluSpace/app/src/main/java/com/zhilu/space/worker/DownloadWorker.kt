package com.zhilu.space.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zhilu.space.ZhiluApp
import com.zhilu.space.data.local.entity.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * ╔══════════════════════════════════════════════════════════════════════╗
 * ║  【WorkManager 难点 ★★★】全量离线下载 Worker（双层缓存的第二层）             ║
 * ╚══════════════════════════════════════════════════════════════════════╝
 *
 * 流程：
 *  ① 尝试提升为前台服务（带进度通知）；
 *  ② 先把字幕拉下来入库（字幕本地持久化，离线可看可搜）；
 *  ③ HTTP Range 断点续传下载 mp4 到 .part 临时文件；
 *  ④ 校验大小 → rename 成正式文件 → Room 标记 COMPLETED。
 *
 * 断点续传原理：
 *  - .part 文件的长度 = 已下载字节数（文件本身就是进度记录，比数据库里的数字更可靠：
 *    数据库进度是节流写入的，可能落后于文件真实长度）；
 *  - 重启后带 `Range: bytes=已下载-` 请求，服务端返回 206 + 剩余部分，追加写入。
 *  - 服务端不支持 Range（返回 200）→ 只能从头下，清空 .part；
 *  - 返回 416（Range 不合法）→ 说明 .part 已经是完整文件或已损坏，按大小判断。
 *
 * 杀后台恢复：WorkManager 把任务持久化在它自己的数据库里，进程被杀/手机重启后会重新调度，
 * 再次执行 doWork 时从 .part 长度继续 —— 这就是"杀后台也可恢复"的本质。
 *
 * 暂停 vs 系统中断：
 *  - 用户暂停：Repository 先把状态写成 PAUSED，再 cancelUniqueWork → 协程被取消；
 *  - 系统中断（断网、约束不满足）：状态还是 RUNNING → 我们改成 QUEUED，WorkManager 条件满足后自动重跑。
 *
 * 可改进点（面试加分项）：用 ETag/If-Range 校验服务端文件是否变化，变化了就不能续传旧 .part。
 */
class DownloadWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private val container = (appContext as ZhiluApp).container

    override suspend fun doWork(): Result {
        val videoId = inputData.getString(KEY_VIDEO_ID) ?: return Result.failure()
        val dao = container.database.downloadDao()
        val task = dao.get(videoId) ?: return Result.failure()
        val cache = container.mediaCacheManager
        val target = cache.offlineFileFor(videoId)
        val part = cache.partFileFor(videoId)

        if (task.status == DownloadStatus.COMPLETED && target.exists()) return Result.success()

        runCatching { setForeground(WorkerNotifications.foregroundInfo(applicationContext, videoId.hashCode(), "下载：${task.title}", -1)) }
        dao.updateStatus(videoId, DownloadStatus.RUNNING)

        // ② 字幕持久化（失败不阻塞视频下载，播放时还会再尝试）
        container.subtitleRepository.ensureSubtitles(videoId)

        var downloaded = if (part.exists()) part.length() else 0L
        var total = task.totalBytes
        return try {
            withContext(Dispatchers.IO) {
                val reqBuilder = Request.Builder().url(task.url)
                if (downloaded > 0) reqBuilder.header("Range", "bytes=$downloaded-")
                container.mediaClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val append: Boolean
                    when (resp.code) {
                        206 -> append = true
                        200 -> { downloaded = 0; append = false } // 服务端不支持 Range，从头下载
                        416 -> {
                            // .part 已经和服务端文件一样大 → 直接完成；否则文件异常，删掉重来
                            if (total > 0 && downloaded == total) {
                                finish(videoId, part, target, downloaded)
                                return@withContext Result.success()
                            }
                            part.delete()
                            throw IOException("Range 不合法，已清理临时文件")
                        }
                        else -> throw IOException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IOException("空响应体")
                    total = parseTotal(resp.header("Content-Range")) ?: (downloaded + body.contentLength())

                    val buffer = ByteArray(64 * 1024)
                    var lastReport = 0L
                    FileOutputStream(part, append).use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                // 阻塞 IO 循环里必须手动检查取消，否则暂停按钮按了也停不下来
                                coroutineContext.ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                downloaded += n
                                // 进度节流：500ms 写一次库，避免每 64KB 一次数据库写 + UI 重组
                                val now = System.currentTimeMillis()
                                if (now - lastReport > 500) {
                                    lastReport = now
                                    dao.updateProgress(videoId, downloaded, total, DownloadStatus.RUNNING)
                                    val pct = if (total > 0) (downloaded * 100 / total).toInt() else -1
                                    runCatching {
                                        setForeground(WorkerNotifications.foregroundInfo(applicationContext, videoId.hashCode(), "下载：${task.title}", pct))
                                    }
                                }
                            }
                        }
                    }
                    if (total > 0 && downloaded != total) throw IOException("文件不完整：$downloaded/$total")
                    finish(videoId, part, target, downloaded)
                    Result.success()
                }
            }
        } catch (e: CancellationException) {
            // 被取消（用户暂停 / 系统停止）：保存进度。必须用 NonCancellable，否则在已取消的协程里写库会直接失败
            withContext(NonCancellable) {
                val cur = dao.get(videoId)
                val status = if (cur?.status == DownloadStatus.PAUSED) DownloadStatus.PAUSED else DownloadStatus.QUEUED
                if (cur != null) dao.updateProgress(videoId, part.length(), total, status)
            }
            throw e
        } catch (e: Exception) {
            dao.updateProgress(videoId, part.length(), total, DownloadStatus.QUEUED)
            // 用户已暂停：保持 PAUSED，不进入重试流程
            if (dao.get(videoId)?.status == DownloadStatus.PAUSED) return Result.failure()
            if (runAttemptCount < MAX_RETRY) {
                dao.updateStatus(videoId, DownloadStatus.QUEUED, "网络异常，等待自动重试：${e.message}")
                Result.retry() // 按 Repository 里配置的指数退避重新调度
            } else {
                dao.updateStatus(videoId, DownloadStatus.FAILED, e.message)
                Result.failure()
            }
        }
    }

    private suspend fun finish(videoId: String, part: java.io.File, target: java.io.File, size: Long) {
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("重命名失败")
        container.database.downloadDao().markCompleted(videoId, target.absolutePath, size)
    }

    /** Content-Range: bytes 100-999/1000 → 1000 */
    private fun parseTotal(contentRange: String?): Long? =
        contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()

    companion object {
        const val KEY_VIDEO_ID = "video_id"
        const val MAX_RETRY = 5
        fun uniqueName(videoId: String) = "download_$videoId"
    }
}
