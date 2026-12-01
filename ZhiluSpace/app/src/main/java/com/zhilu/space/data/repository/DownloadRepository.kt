package com.zhilu.space.data.repository

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.zhilu.space.data.local.dao.DownloadDao
import com.zhilu.space.data.local.entity.DownloadEntity
import com.zhilu.space.data.local.entity.DownloadStatus
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.player.MediaCacheManager
import com.zhilu.space.player.PlaybackSource
import com.zhilu.space.worker.DownloadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * 【Repository · 离线下载】WorkManager 任务的"遥控器" + 播放源选层。
 *
 * enqueueUniqueWork + 唯一名 "download_{videoId}"：
 *   同一个视频重复点下载不会产生两个并发 Worker 同时写同一个 .part 文件（那会把文件写坏）。
 *   KEEP：已有任务在跑就忽略新请求；继续下载用 REPLACE（旧任务已取消）。
 */
class DownloadRepository(
    private val downloadDao: DownloadDao,
    private val workManager: WorkManager,
    private val cacheManager: MediaCacheManager,
) {
    fun observeAll(): Flow<List<DownloadEntity>> = downloadDao.observeAll()

    fun observe(videoId: String): Flow<DownloadEntity?> = downloadDao.observe(videoId)

    suspend fun enqueue(video: VideoEntity) {
        val existing = downloadDao.get(video.id)
        if (existing?.status == DownloadStatus.COMPLETED) return
        downloadDao.upsert(
            DownloadEntity(
                videoId = video.id, title = video.title, url = video.videoUrl, localPath = null,
                totalBytes = existing?.totalBytes ?: 0, downloadedBytes = existing?.downloadedBytes ?: 0,
                status = DownloadStatus.QUEUED,
            )
        )
        schedule(video.id, ExistingWorkPolicy.KEEP)
    }

    suspend fun pause(videoId: String) {
        // 顺序很重要：先写 PAUSED 再取消，Worker 在取消回调里读到 PAUSED 才知道是"用户暂停"而不是"系统中断"
        downloadDao.updateStatus(videoId, DownloadStatus.PAUSED)
        workManager.cancelUniqueWork(DownloadWorker.uniqueName(videoId))
    }

    suspend fun resume(videoId: String) {
        downloadDao.updateStatus(videoId, DownloadStatus.QUEUED)
        schedule(videoId, ExistingWorkPolicy.REPLACE)
    }

    suspend fun delete(videoId: String) {
        workManager.cancelUniqueWork(DownloadWorker.uniqueName(videoId))
        withContext(Dispatchers.IO) {
            cacheManager.offlineFileFor(videoId).delete()
            cacheManager.partFileFor(videoId).delete()
        }
        downloadDao.delete(videoId)
    }

    /**
     * 播放选层：已完整下载 → 本地文件；否则 → 在线 URL（经过 LRU 缓存层）。
     * 额外校验 file.exists()：用户可能通过系统设置"清除数据"之外的方式删了文件，数据库状态不可全信。
     */
    suspend fun resolvePlaybackSource(videoId: String, onlineUrl: String): PlaybackSource {
        val dl = downloadDao.get(videoId)
        val file = cacheManager.offlineFileFor(videoId)
        val exists = withContext(Dispatchers.IO) { file.exists() }
        return if (dl?.status == DownloadStatus.COMPLETED && exists) {
            PlaybackSource(file.toURI().toString(), isLocal = true)
        } else {
            PlaybackSource(onlineUrl, isLocal = false)
        }
    }

    data class StorageStats(val onlineCacheBytes: Long, val offlineBytes: Long)

    suspend fun storageStats() = withContext(Dispatchers.IO) {
        StorageStats(cacheManager.onlineCacheBytes(), cacheManager.offlineBytes())
    }

    suspend fun clearOnlineCache() = withContext(Dispatchers.IO) { cacheManager.clearOnlineCache() }

    private fun schedule(videoId: String, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_VIDEO_ID to videoId))
            // 约束：有网络才执行；没网时任务挂起，网络恢复自动开始 —— 不需要自己监听网络
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(DownloadWorker.uniqueName(videoId), policy, request)
    }

    companion object {
        const val TAG = "offline_download"
    }
}
