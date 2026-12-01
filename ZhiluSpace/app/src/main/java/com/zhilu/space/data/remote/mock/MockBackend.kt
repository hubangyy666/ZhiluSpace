package com.zhilu.space.data.remote.mock

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.zhilu.space.BuildConfig
import com.zhilu.space.data.remote.dto.ActiveResultDto
import com.zhilu.space.data.remote.dto.ChunkResp
import com.zhilu.space.data.remote.dto.CommentDto
import com.zhilu.space.data.remote.dto.CompleteUploadResp
import com.zhilu.space.data.remote.dto.InitUploadReq
import com.zhilu.space.data.remote.dto.InitUploadResp
import com.zhilu.space.data.remote.dto.PageDto
import com.zhilu.space.data.remote.dto.PostCommentReq
import com.zhilu.space.data.remote.dto.SubtitleDto
import com.zhilu.space.data.remote.dto.VideoDto
import java.util.UUID

/**
 * 【Mock 后端 · 业务逻辑】模拟服务端的"数据库 + 业务规则"。
 *
 * - 视频/点赞/评论状态放内存（App 重启会重置，Demo 足够）；
 * - **上传会话持久化到 SharedPreferences**：因为断点续传要演示"杀进程后恢复"，
 *   真实服务端的上传记录不会因为客户端进程死亡而消失，Mock 也必须做到这一点，
 *   否则杀进程后 init 拿到的已传分片是空的，演示不出续传效果。
 * - 所有方法 @Synchronized：OkHttp 多线程并发调用拦截器，模拟服务端的并发安全。
 */
class MockBackend(context: Context) {

    private val assets = context.applicationContext.assets
    private val gson = Gson()
    private val prefs = context.getSharedPreferences("mock_server", Context.MODE_PRIVATE)

    private data class Sample(
        val id: String,
        val file: String,
        val title: String,
        val durationMs: Long,
        val subtitleAsset: String,
    )

    // 视频保存在 D 盘；APK 只携带课程目录、出处和原始英文字幕。
    // 独立的课程 ID 避免复用旧演示视频的字幕、缓存或离线文件。
    private val samples: List<Sample> = assets.open("courses/mit_6_006_s20/catalog.json").bufferedReader().use {
        gson.fromJson(it, object : TypeToken<List<Sample>>() {}.type)
    }

    private fun mediaUrl(sample: Sample): String = BuildConfig.MEDIA_BASE_URL + Uri.encode(sample.file)

    private val catalog: MutableList<VideoDto> = buildCatalog()
    private val comments = mutableMapOf<String, MutableList<CommentDto>>()

    private fun buildCatalog(): MutableList<VideoDto> {
        val list = mutableListOf<VideoDto>()
        // 先放用户自己发布过的视频（持久化的）
        list += loadPublished()
        for ((i, sample) in samples.withIndex()) {
            list += VideoDto(
                id = sample.id,
                title = sample.title,
                author = "MIT OpenCourseWare",
                description = "MIT 6.006 · Spring 2020 · Erik Demaine / Jason Ku / Justin Solomon · CC BY-NC-SA 4.0",
                videoUrl = mediaUrl(sample),
                durationMs = sample.durationMs,
                likeCount = 20 + (i * 37) % 300,
                favoriteCount = 5 + (i * 13) % 80,
                commentCount = 3,
                liked = false,
                favorited = false,
            )
        }
        return list
    }

    @Synchronized
    fun getVideos(page: Int, pageSize: Int): PageDto<VideoDto> {
        val from = ((page - 1) * pageSize).coerceAtLeast(0)
        val to = (from + pageSize).coerceAtMost(catalog.size)
        val items = if (from >= catalog.size) emptyList() else catalog.subList(from, to).toList()
        return PageDto(page, pageSize, hasMore = to < catalog.size, items = items)
    }

    @Synchronized
    fun getVideo(id: String): VideoDto? = catalog.firstOrNull { it.id == id }

    /** 读取课程原始 SRT，使字幕与视频的内容和时间戳一致；入库和 FTS 索引逻辑保持不变。 */
    @Synchronized
    fun getSubtitles(id: String): SubtitleDto? {
        getVideo(id) ?: return null
        val sample = samples.firstOrNull { it.id == id } ?: samples.first()
        val content = assets.open(sample.subtitleAsset).bufferedReader().use { it.readText() }
        return SubtitleDto(id, "srt", content)
    }

    @Synchronized
    fun setLike(id: String, active: Boolean): ActiveResultDto? {
        val idx = catalog.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
        val v = catalog[idx]
        // 幂等：目标状态与当前一致时不改计数
        val count = if (v.liked == active) v.likeCount else v.likeCount + if (active) 1 else -1
        catalog[idx] = v.copy(liked = active, likeCount = count)
        return ActiveResultDto(active, count)
    }

    @Synchronized
    fun setFavorite(id: String, active: Boolean): ActiveResultDto? {
        val idx = catalog.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
        val v = catalog[idx]
        val count = if (v.favorited == active) v.favoriteCount else v.favoriteCount + if (active) 1 else -1
        catalog[idx] = v.copy(favorited = active, favoriteCount = count)
        return ActiveResultDto(active, count)
    }

    @Synchronized
    fun getComments(videoId: String): List<CommentDto> = commentsOf(videoId).sortedByDescending { it.createdAt }

    /** 按 clientId 去重：弱网下"响应丢失 → 客户端重发"不会产生两条评论 */
    @Synchronized
    fun postComment(videoId: String, req: PostCommentReq): CommentDto {
        val list = commentsOf(videoId)
        list.firstOrNull { it.clientId == req.clientId }?.let { return it }
        val dto = CommentDto(
            id = "c_" + UUID.randomUUID().toString().take(8), clientId = req.clientId, videoId = videoId,
            author = "我", content = req.content, createdAt = System.currentTimeMillis(),
        )
        list += dto
        return dto
    }

    private fun commentsOf(videoId: String) = comments.getOrPut(videoId) {
        val now = System.currentTimeMillis()
        mutableListOf(
            CommentDto("c_${videoId}_1", null, videoId, "同学A", "讲得很清楚，已记笔记", now - 3_600_000),
            CommentDto("c_${videoId}_2", null, videoId, "同学B", "字幕检索太方便了", now - 7_200_000),
            CommentDto("c_${videoId}_3", null, videoId, "同学C", "求下一讲！", now - 86_400_000),
        )
    }

    // ======================== 分片上传（持久化） ========================

    private data class UploadSession(
        val uploadId: String,
        val fileMd5: String,
        val fileName: String,
        val fileSize: Long,
        val chunkSize: Int,
        val totalChunks: Int,
        val title: String,
        val received: MutableSet<Int>,
    )

    /**
     * 同一个 fileMd5 + chunkSize 再次 init → 返回原会话和已收分片（续传）；
     * 否则新建会话。
     */
    @Synchronized
    fun initUpload(req: InitUploadReq): InitUploadResp {
        val existing = loadSessions().values.firstOrNull { it.fileMd5 == req.fileMd5 && it.chunkSize == req.chunkSize }
        if (existing != null) return InitUploadResp(existing.uploadId, existing.received.sorted())
        val total = ((req.fileSize + req.chunkSize - 1) / req.chunkSize).toInt()
        val session = UploadSession(
            "up_" + UUID.randomUUID().toString().take(12), req.fileMd5, req.fileName,
            req.fileSize, req.chunkSize, total, req.title, mutableSetOf(),
        )
        saveSession(session)
        return InitUploadResp(session.uploadId, emptyList())
    }

    /** @return null = 会话不存在；抛 IllegalArgumentException = 分片校验失败 */
    @Synchronized
    fun receiveChunk(uploadId: String, index: Int, md5Header: String?, actualMd5: String): ChunkResp? {
        val session = loadSessions()[uploadId] ?: return null
        require(index in 0 until session.totalChunks) { "chunk index out of range" }
        // 分片完整性校验：弱网下 body 可能被截断，MD5 对不上直接拒收，客户端会重传
        require(md5Header == null || md5Header.equals(actualMd5, ignoreCase = true)) { "chunk md5 mismatch" }
        session.received += index
        saveSession(session)
        return ChunkResp(index, true)
    }

    @Synchronized
    fun completeUpload(uploadId: String): CompleteUploadResp? {
        val sessions = loadSessions()
        val session = sessions[uploadId] ?: return null
        check(session.received.size == session.totalChunks) {
            "missing chunks: ${session.totalChunks - session.received.size}"
        }
        // Mock 上传只校验分片并保存会话，完成后用第一节课程演示播放。
        val sample = samples.first()
        val video = VideoDto(
            id = "u_" + uploadId.takeLast(8), title = session.title, author = "我",
            description = "上传演示：${session.fileName}（播放 MIT 课程示例，CC BY-NC-SA 4.0）",
            videoUrl = mediaUrl(sample), durationMs = sample.durationMs,
            likeCount = 0, favoriteCount = 0, commentCount = 0, liked = false, favorited = false,
        )
        catalog.add(0, video)
        savePublished(listOf(video) + loadPublished())
        prefs.edit().putString(KEY_SESSIONS, gson.toJson(sessions.minus(uploadId))).apply()
        return CompleteUploadResp(video.id)
    }

    private fun loadSessions(): Map<String, UploadSession> {
        val json = prefs.getString(KEY_SESSIONS, null) ?: return emptyMap()
        val type = object : TypeToken<Map<String, UploadSession>>() {}.type
        return gson.fromJson<Map<String, UploadSession>>(json, type)
            .mapValues { (_, s) -> s.copy(received = s.received.toMutableSet()) }
    }

    private fun saveSession(session: UploadSession) {
        val all = loadSessions().toMutableMap().apply { put(session.uploadId, session) }
        // commit() 同步写：模拟服务端"先落盘再响应"，防止响应发出后进程被杀导致记录丢失
        prefs.edit().putString(KEY_SESSIONS, gson.toJson(all)).commit()
    }

    private fun loadPublished(): List<VideoDto> {
        val json = prefs.getString(KEY_PUBLISHED, null) ?: return emptyList()
        val published: List<VideoDto> = gson.fromJson(json, object : TypeToken<List<VideoDto>>() {}.type)
        // 旧版本的 Mock 发布记录也改用可用的课程示例，保留发布记录和会话。
        val sample = samples.first()
        return published.map { it.copy(videoUrl = mediaUrl(sample), durationMs = sample.durationMs) }
    }

    private fun savePublished(list: List<VideoDto>) {
        prefs.edit().putString(KEY_PUBLISHED, gson.toJson(list)).apply()
    }

    companion object {
        private const val KEY_SESSIONS = "upload_sessions"
        private const val KEY_PUBLISHED = "published_videos"
    }
}
