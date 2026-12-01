package com.zhilu.space.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.zhilu.space.data.local.entity.DownloadEntity
import com.zhilu.space.data.local.entity.DownloadStatus
import com.zhilu.space.data.local.entity.StudyDailyEntity
import com.zhilu.space.data.local.entity.UploadStatus
import com.zhilu.space.data.local.entity.UploadTaskEntity
import kotlinx.coroutines.flow.Flow

/**
 * 【数据层 · 任务类 DAO】下载、上传、学习时长。
 *
 * 设计要点：WorkManager 自己也会持久化任务（它内部也是一个 Room 库），
 * 但它只知道"任务跑没跑完"，不知道"下载到第几个字节、传到第几个分片"。
 * 所以业务进度单独存一份在我们自己的表里：
 *   - UI 直接观察这些表（Flow），不依赖 WorkInfo，杀进程重进也能看到进度；
 *   - Worker 重启时从表里读进度，实现断点续传。
 */

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE videoId = :videoId")
    fun observe(videoId: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads WHERE videoId = :videoId")
    suspend fun get(videoId: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    /**
     * 踩坑点（状态竞态）：用户点"暂停"→ Repository 写 PAUSED → cancel Worker，
     * 但 Worker 可能在"收到取消"之前又执行了一次进度写入，把 PAUSED 覆盖回 RUNNING，
     * 结果界面显示"下载中"，实际任务已经停了。
     * 所以进度写入用 CASE：已经是 PAUSED 的只更新字节数，不改状态。
     */
    @Query(
        "UPDATE downloads SET downloadedBytes = :downloaded, totalBytes = :total, " +
            "status = CASE WHEN status = 'PAUSED' THEN status ELSE :status END, " +
            "errorMsg = NULL, updatedAt = :now WHERE videoId = :videoId"
    )
    suspend fun updateProgress(
        videoId: String, downloaded: Long, total: Long,
        status: DownloadStatus, now: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE downloads SET status = :status, errorMsg = :error, updatedAt = :now WHERE videoId = :videoId")
    suspend fun updateStatus(
        videoId: String, status: DownloadStatus, error: String? = null, now: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE downloads SET status = 'COMPLETED', localPath = :path, downloadedBytes = :size, " +
            "totalBytes = :size, updatedAt = :now WHERE videoId = :videoId"
    )
    suspend fun markCompleted(videoId: String, path: String, size: Long, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM downloads WHERE videoId = :videoId")
    suspend fun delete(videoId: String)
}

@Dao
interface UploadDao {
    @Query("SELECT * FROM upload_tasks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<UploadTaskEntity>>

    @Query("SELECT * FROM upload_tasks WHERE id = :id")
    suspend fun get(id: Long): UploadTaskEntity?

    @Insert
    suspend fun insert(task: UploadTaskEntity): Long

    @Update
    suspend fun update(task: UploadTaskEntity)

    /** 同 DownloadDao.updateProgress：已暂停的任务只更新进度，不覆盖 PAUSED 状态 */
    @Query(
        "UPDATE upload_tasks SET uploadedChunks = :uploaded, " +
            "status = CASE WHEN status = 'PAUSED' THEN status ELSE :status END WHERE id = :id"
    )
    suspend fun updateProgress(id: Long, uploaded: Int, status: UploadStatus = UploadStatus.UPLOADING)

    @Query("UPDATE upload_tasks SET status = :status, errorMsg = :error WHERE id = :id")
    suspend fun updateStatus(id: Long, status: UploadStatus, error: String? = null)

    @Query("DELETE FROM upload_tasks WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
abstract class StudyDao {
    @Query("SELECT * FROM study_daily ORDER BY date ASC")
    abstract fun observeAll(): Flow<List<StudyDailyEntity>>

    @Query("SELECT * FROM study_daily WHERE date = :date")
    abstract suspend fun get(date: String): StudyDailyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsert(entity: StudyDailyEntity)

    /** 累加某天的有效时长（读-加-写放在一个事务里，防止并发 flush 时丢数据） */
    @Transaction
    open suspend fun addValidMs(date: String, deltaMs: Long) {
        val cur = get(date)
        upsert(StudyDailyEntity(date, (cur?.validMs ?: 0L) + deltaMs))
    }
}
