package com.zhilu.space.data.remote.dto

/**
 * 【网络层 · DTO】与 Mock 后端约定的 JSON 结构。
 * DTO 与 Room Entity 分开：接口字段变化不直接影响本地表结构（防腐层）。
 */

data class PageDto<T>(
    val page: Int,
    val pageSize: Int,
    val hasMore: Boolean,
    val items: List<T>,
)

data class VideoDto(
    val id: String,
    val title: String,
    val author: String,
    val description: String,
    val videoUrl: String,
    val durationMs: Long,
    val likeCount: Int,
    val favoriteCount: Int,
    val commentCount: Int,
    val liked: Boolean,
    val favorited: Boolean,
)

data class SubtitleDto(val videoId: String, val format: String, val content: String)

/**
 * 点赞/收藏请求体：传"目标状态"而不是"切换"。
 * 幂等设计：同一个请求重发 N 次结果一样（toggle 接口重发会把赞点回去），弱网重试的前提。
 */
data class SetActiveReq(val active: Boolean)
data class ActiveResultDto(val active: Boolean, val count: Int)

data class CommentDto(
    val id: String,
    /** 客户端幂等键：服务端按它去重，重复提交返回同一条评论 */
    val clientId: String?,
    val videoId: String,
    val author: String,
    val content: String,
    val createdAt: Long,
)

data class PostCommentReq(val clientId: String, val content: String)

// ---------------- 分片上传 ----------------
data class InitUploadReq(
    val fileName: String,
    val fileSize: Long,
    val fileMd5: String,
    val chunkSize: Int,
    val title: String,
)

/** uploadedChunks：服务端已经收到的分片下标 —— 断点续传以服务端为准 */
data class InitUploadResp(val uploadId: String, val uploadedChunks: List<Int>)
data class ChunkResp(val chunkIndex: Int, val received: Boolean)
data class CompleteUploadResp(val videoId: String)
