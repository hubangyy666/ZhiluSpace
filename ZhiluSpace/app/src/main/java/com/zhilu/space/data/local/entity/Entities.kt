package com.zhilu.space.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 【数据层 · 实体定义】一个文件集中放所有 Room 实体，方便复盘时一眼看全表结构。
 *
 * 表一览：
 *  videos            视频元数据（Paging 拉到后顺手缓存，离线页/搜索结果要展示标题）
 *  notes             时序笔记（positionMs = 记笔记那一刻的播放毫秒时间戳）
 *  subtitle_cues     字幕条目（SRT 解析后入库，离线可用）
 *  note_fts / subtitle_fts   FTS5 虚拟表 —— 不是 @Entity！在 AppDatabase 回调里手写 SQL 创建（原因见 FtsSchema）
 *  video_interactions 点赞/收藏的"本地真相"（本地优先，UI 只观察这张表）
 *  comments          评论（含发送中状态）
 *  downloads         WorkManager 全量离线下载任务（第二层缓存的"账本"）
 *  upload_tasks      分片上传任务（断点续传的本地记录）
 *  study_daily       每日有效学习时长
 */

@Entity(tableName = "videos")
data class VideoEntity(
    @PrimaryKey val id: String,
    val title: String,
    val author: String,
    val description: String,
    val videoUrl: String,
    val durationMs: Long,
    val commentCount: Int,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "notes", indices = [Index("videoId")])
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    /** 记笔记时"点击按钮那一刻"抓取的播放位置（毫秒），而不是点保存的时刻 —— 用户打字可能花 30 秒 */
    val positionMs: Long,
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "subtitle_cues", indices = [Index("videoId")])
data class SubtitleCueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val cueIndex: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * 点赞/收藏状态 —— "本地优先 + 失败回滚"的数据基础。
 *
 * 字段分两组：
 *  - 展示态 liked/likeCount/favorited/favoriteCount：UI 观察的就是它们，点击后立刻修改（乐观更新）；
 *  - 服务端确认态 serverXxx：最后一次"服务端成功返回"的真实状态，失败时回滚到这里。
 *
 * 为什么回滚到"服务端确认态"而不是"点击前的快照"？
 *   快照可能本身就是一个还没确认的乐观状态（用户连点两次，第一次请求还在路上），
 *   回滚到快照 = 回滚到另一个"假状态"，最终本地和服务端不一致。
 *
 * likeVersion / favoriteVersion：每次本地点击 +1。网络回调时只有"版本号没变"才允许改展示态，
 *   版本号变了说明用户又点了一次，最新意图由后面那个请求负责落地，旧请求不能覆盖它。
 * pendingOps：仍在途的请求数，>0 时不接受"服务端刷新"覆盖本地，否则 UI 会跳回旧值。
 */
@Entity(tableName = "video_interactions")
data class VideoInteractionEntity(
    @PrimaryKey val videoId: String,
    val liked: Boolean = false,
    val likeCount: Int = 0,
    val favorited: Boolean = false,
    val favoriteCount: Int = 0,
    val serverLiked: Boolean = false,
    val serverLikeCount: Int = 0,
    val serverFavorited: Boolean = false,
    val serverFavoriteCount: Int = 0,
    val likeVersion: Int = 0,
    val favoriteVersion: Int = 0,
    val pendingOps: Int = 0,
)

enum class CommentStatus { SENDING, SENT }

@Entity(tableName = "comments", indices = [Index("videoId")])
data class CommentEntity(
    /** 客户端生成的 UUID：既是本地主键，也作为服务端幂等键（clientId），弱网重试不会产生重复评论 */
    @PrimaryKey val localId: String,
    val serverId: String?,
    val videoId: String,
    val author: String,
    val content: String,
    val createdAt: Long,
    val status: CommentStatus,
)

enum class DownloadStatus { QUEUED, RUNNING, PAUSED, COMPLETED, FAILED }

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val url: String,
    /** 下载完成后的本地绝对路径（filesDir/offline_videos/xxx.mp4） */
    val localPath: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: DownloadStatus,
    val errorMsg: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

enum class UploadStatus { QUEUED, HASHING, UPLOADING, PAUSED, WAITING_RETRY, SUCCESS, FAILED }

@Entity(tableName = "upload_tasks")
data class UploadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** SAF 返回的 content:// uri，已 takePersistableUriPermission，杀进程后仍可读 */
    val uri: String,
    val fileName: String,
    val fileSize: Long,
    val title: String,
    /** 文件 MD5 算一次就存下来，重启续传时不必重新读整个文件 */
    val fileMd5: String? = null,
    val uploadId: String? = null,
    val chunkSize: Int,
    val totalChunks: Int,
    val uploadedChunks: Int = 0,
    val status: UploadStatus = UploadStatus.QUEUED,
    val videoId: String? = null,
    val errorMsg: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** 每日有效学习时长（毫秒），date = "2026-11-21"（本地自然日） */
@Entity(tableName = "study_daily")
data class StudyDailyEntity(
    @PrimaryKey val date: String,
    val validMs: Long,
    val updatedAt: Long = System.currentTimeMillis(),
)
