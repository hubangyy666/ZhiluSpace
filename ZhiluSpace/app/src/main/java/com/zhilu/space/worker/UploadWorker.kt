package com.zhilu.space.worker

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zhilu.space.ZhiluApp
import com.zhilu.space.data.local.entity.UploadStatus
import com.zhilu.space.data.remote.dto.InitUploadReq
import com.zhilu.space.util.md5
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/**
 * ╔══════════════════════════════════════════════════════════════════════╗
 * ║  【WorkManager 难点 ★★★】视频分片上传 + 断点续传 Worker                      ║
 * ╚══════════════════════════════════════════════════════════════════════╝
 *
 * 对应简历："依托 WorkManager 实现视频分片上传、断点续传，杀后台也可恢复上传任务"
 *
 * 三步协议：init → PUT chunk × N → complete
 *  ① 计算文件 MD5（只算一次，存 Room；重启续传不再重复读整个文件）；
 *  ② init：服务端按 MD5 识别"同一个文件"，返回 uploadId + 已收到的分片列表；
 *  ③ 只上传缺失的分片，每片成功后更新 Room 进度（UI 观察 Room 显示进度条）；
 *  ④ complete：服务端校验分片齐全后合并、发布。
 *
 * 为什么"已传分片"以服务端返回为准，而不是本地记录？
 *   本地记录可能和服务端不一致：分片已经传到服务端，但响应丢了 / 写本地前进程被杀。
 *   以服务端为准最多"多传一片"（PUT 幂等，重复上传会覆盖），永远不会"漏传"。
 *
 * 两级重试：
 *  - 分片级：单片失败原地重试 3 次（1s、2s 退避），弱网下偶发失败不用整个任务重来；
 *  - 任务级：3 次都失败 → Result.retry()，交给 WorkManager 指数退避（10s、20s、40s…），并且有"联网"约束。
 *
 * 杀后台恢复的三个前提（缺一不可）：
 *  1. WorkManager 持久化任务 → 进程重启后自动重新调度 doWork；
 *  2. 文件访问权限持久化 → SAF 的 takePersistableUriPermission（见 UploadRepository），
 *     否则 GetContent 拿到的临时授权随进程死亡失效，恢复时报 SecurityException（真实踩坑）；
 *  3. 服务端保存上传会话 → init 能查回已传分片。
 *
 * 分片大小取舍：1MB（Demo）。越小 → 续传粒度越细、弱网单片成功率越高，但请求数多、头部开销大；
 *   越大 → 请求少，但单片失败重传代价大。生产常用 2~5MB，可按网络类型动态调整。
 */
class UploadWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private val container = (appContext as ZhiluApp).container
    private val dao = container.database.uploadDao()

    override suspend fun doWork(): Result {
        val taskId = inputData.getLong(KEY_TASK_ID, -1)
        var task = dao.get(taskId) ?: return Result.failure()
        if (task.status == UploadStatus.SUCCESS) return Result.success()
        val notifyId = (taskId + 10_000).toInt()
        runCatching { setForeground(WorkerNotifications.foregroundInfo(applicationContext, notifyId, "上传：${task.title}", -1)) }

        val uri = Uri.parse(task.uri)
        val api = container.api
        return try {
            // ① 文件 MD5（缓存）
            if (task.fileMd5 == null) {
                dao.updateStatus(taskId, UploadStatus.HASHING)
                val fileMd5 = withContext(Dispatchers.IO) {
                    val input = applicationContext.contentResolver.openInputStream(uri)
                        ?: throw FileNotFoundException("无法打开文件")
                    md5(input)
                }
                task = task.copy(fileMd5 = fileMd5)
                dao.update(task)
            }

            // ② init / 查询已传分片
            val init = api.initUpload(
                InitUploadReq(task.fileName, task.fileSize, task.fileMd5!!, task.chunkSize, task.title)
            )
            val uploaded = init.uploadedChunks.toMutableSet()
            task = task.copy(uploadId = init.uploadId, uploadedChunks = uploaded.size, status = UploadStatus.UPLOADING, errorMsg = null)
            dao.update(task)

            // ③ 逐片上传缺失分片
            withContext(Dispatchers.IO) {
                val pfd = applicationContext.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw FileNotFoundException("无法打开文件")
                pfd.use {
                    FileInputStream(it.fileDescriptor).channel.use { channel ->
                        val buf = ByteBuffer.allocate(task.chunkSize)
                        for (index in 0 until task.totalChunks) {
                            coroutineContext.ensureActive() // 暂停 = 取消协程，循环每片检查一次
                            if (index in uploaded) continue
                            // 用 FileChannel.position 随机定位到分片起点，不需要从头 skip
                            val offset = index.toLong() * task.chunkSize
                            buf.clear()
                            channel.position(offset)
                            while (buf.hasRemaining()) {
                                if (channel.read(buf) < 0) break
                            }
                            val len = buf.position()
                            val bytes = buf.array()
                            uploadChunkWithRetry(task.uploadId!!, index, bytes, len)
                            uploaded += index
                            dao.updateProgress(taskId, uploaded.size)
                            val pct = uploaded.size * 100 / task.totalChunks
                            runCatching {
                                setForeground(WorkerNotifications.foregroundInfo(applicationContext, notifyId, "上传：${task.title}", pct))
                            }
                        }
                    }
                }
            }

            // ④ complete
            val done = api.completeUpload(task.uploadId!!)
            dao.update(task.copy(uploadedChunks = task.totalChunks, status = UploadStatus.SUCCESS, videoId = done.videoId, errorMsg = null))
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val cur = dao.get(taskId)
                // 用户暂停时状态已经是 PAUSED；否则是系统中断，置为排队等待自动恢复
                if (cur != null && cur.status != UploadStatus.PAUSED) dao.updateStatus(taskId, UploadStatus.QUEUED)
            }
            throw e
        } catch (e: SecurityException) {
            dao.updateStatus(taskId, UploadStatus.FAILED, "文件访问权限已失效，请重新选择文件")
            Result.failure()
        } catch (e: FileNotFoundException) {
            dao.updateStatus(taskId, UploadStatus.FAILED, "源文件不存在")
            Result.failure()
        } catch (e: HttpException) {
            if (e.code() == 404) {
                // 服务端会话丢失（过期/被清理）：清掉 uploadId，下次重新 init
                dao.update(task.copy(uploadId = null, uploadedChunks = 0, status = UploadStatus.WAITING_RETRY))
            }
            retryOrFail(taskId, "服务端错误 ${e.code()}")
        } catch (e: IOException) {
            retryOrFail(taskId, "网络异常：${e.message}")
        }
    }

    /** 分片级重试：最多 3 次，1s/2s 退避 */
    private suspend fun uploadChunkWithRetry(uploadId: String, index: Int, bytes: ByteArray, len: Int) {
        var attempt = 0
        while (true) {
            try {
                val body = bytes.toRequestBody("application/octet-stream".toMediaType(), 0, len)
                container.api.uploadChunk(uploadId, index, md5(bytes, len), body)
                return
            } catch (e: IOException) {
                attempt++
                if (attempt >= CHUNK_MAX_ATTEMPTS) throw e
                delay(1000L * attempt)
            }
        }
    }

    private suspend fun retryOrFail(taskId: Long, msg: String): Result {
        // 用户已暂停：保持 PAUSED，不进入重试流程（被取消的 Worker 返回值会被 WorkManager 忽略）
        if (dao.get(taskId)?.status == UploadStatus.PAUSED) return Result.failure()
        return if (runAttemptCount < MAX_RETRY) {
            dao.updateStatus(taskId, UploadStatus.WAITING_RETRY, msg)
            Result.retry()
        } else {
            dao.updateStatus(taskId, UploadStatus.FAILED, msg)
            Result.failure()
        }
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val CHUNK_SIZE = 1024 * 1024
        const val CHUNK_MAX_ATTEMPTS = 3
        const val MAX_RETRY = 8
        fun uniqueName(taskId: Long) = "upload_$taskId"
    }
}
