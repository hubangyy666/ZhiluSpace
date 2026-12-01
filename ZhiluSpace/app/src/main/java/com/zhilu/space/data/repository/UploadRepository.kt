package com.zhilu.space.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.zhilu.space.data.local.dao.UploadDao
import com.zhilu.space.data.local.entity.UploadStatus
import com.zhilu.space.data.local.entity.UploadTaskEntity
import com.zhilu.space.worker.UploadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * 【Repository · 视频发布（分片上传）】
 *
 * 创建任务时做的三件事：
 *  1. takePersistableUriPermission：把 SAF 授权"持久化"，进程死亡/重启后 Worker 仍能读文件；
 *  2. 查询文件名和大小，计算分片数；
 *  3. 写 Room 任务记录 → 入队唯一任务 "upload_{taskId}"。
 */
class UploadRepository(
    private val context: Context,
    private val uploadDao: UploadDao,
    private val workManager: WorkManager,
) {
    fun observeTasks(): Flow<List<UploadTaskEntity>> = uploadDao.observeAll()

    suspend fun createTask(uri: Uri, title: String): Long = withContext(Dispatchers.IO) {
        // 必须配合 ActivityResultContracts.OpenDocument 使用（ACTION_OPEN_DOCUMENT 才能持久化授权）；
        // GetContent 返回的 uri 不支持持久化，调用会抛 SecurityException —— 这里 runCatching 兜底
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        var name = "video.mp4"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = c.getLong(sizeIdx)
            }
        }
        require(size > 0) { "无法获取文件大小" }
        val chunkSize = UploadWorker.CHUNK_SIZE
        val total = ((size + chunkSize - 1) / chunkSize).toInt() // 向上取整
        val id = uploadDao.insert(
            UploadTaskEntity(
                uri = uri.toString(), fileName = name, fileSize = size,
                title = title.ifBlank { name.substringBeforeLast('.') },
                chunkSize = chunkSize, totalChunks = total,
            )
        )
        schedule(id, ExistingWorkPolicy.KEEP)
        id
    }

    suspend fun pause(taskId: Long) {
        uploadDao.updateStatus(taskId, UploadStatus.PAUSED)
        workManager.cancelUniqueWork(UploadWorker.uniqueName(taskId))
    }

    suspend fun resume(taskId: Long) {
        uploadDao.updateStatus(taskId, UploadStatus.QUEUED)
        schedule(taskId, ExistingWorkPolicy.REPLACE)
    }

    suspend fun delete(taskId: Long) {
        workManager.cancelUniqueWork(UploadWorker.uniqueName(taskId))
        uploadDao.get(taskId)?.let { task ->
            // 释放持久化授权，避免占用系统的授权配额（每个 App 有上限）
            runCatching {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(task.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        uploadDao.delete(taskId)
    }

    private fun schedule(taskId: Long, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf(UploadWorker.KEY_TASK_ID to taskId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(UploadWorker.uniqueName(taskId), policy, request)
    }

    companion object {
        const val TAG = "video_upload"
    }
}
