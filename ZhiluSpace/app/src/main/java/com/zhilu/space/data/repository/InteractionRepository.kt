package com.zhilu.space.data.repository

import com.zhilu.space.data.local.dao.CommentDao
import com.zhilu.space.data.local.dao.InteractionDao
import com.zhilu.space.data.local.dao.InteractionKind
import com.zhilu.space.data.local.entity.CommentEntity
import com.zhilu.space.data.local.entity.CommentStatus
import com.zhilu.space.data.local.entity.VideoInteractionEntity
import com.zhilu.space.data.remote.ApiService
import com.zhilu.space.data.remote.dto.PostCommentReq
import com.zhilu.space.data.remote.dto.SetActiveReq
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * ╔══════════════════════════════════════════════════════════════════════╗
 * ║  【弱网同步难点 ★★★】点赞、收藏、评论：本地优先 + 异步同步 + 失败自动回滚     ║
 * ╚══════════════════════════════════════════════════════════════════════╝
 *
 * 对应简历："点赞、收藏、评论采用本地优先异步同步策略，弱网场景下先更新本地 UI，同步失败自动回滚"
 *
 * 数据流（单一数据源 Single Source of Truth）：
 *   UI ──observe──▶ Room ◀──写── Repository ──请求──▶ Server
 *   UI 永远只观察 Room；Repository 先写 Room（UI 立即变化），再异步请求服务端，根据结果确认或回滚。
 *
 * 四个关键设计：
 *  1. 接口幂等："设置为 X"而不是"切换"，重发不会把状态翻回去；
 *  2. 同一视频的请求串行（per-video Mutex）：保证请求到达服务端的顺序 = 用户点击顺序，
 *     否则"赞→取消赞"两个请求乱序到达，服务端最终状态与用户意图相反；
 *  3. 版本号：只有"最新一次点击"的请求结果才能改展示态（见 InteractionDao）；
 *  4. 回滚目标是"服务端最后确认态"，不是"点击前快照"。
 *
 * 为什么同步请求放在 appScope 而不是 viewModelScope？
 *   用户点完赞立刻返回上一页，ViewModel 销毁 → viewModelScope 取消 → 请求被取消，
 *   本地状态停留在"乐观态"永远不会确认/回滚（pendingOps 也永远不归零）。
 *   放在应用级作用域，请求能跑完。
 */
class InteractionRepository(
    private val api: ApiService,
    private val interactionDao: InteractionDao,
    private val commentDao: CommentDao,
    private val appScope: CoroutineScope,
) {

    /** 一次性事件：同步失败已回滚（UI 用 Snackbar 提示）。SharedFlow 不会在旋转屏幕后重放旧事件 */
    sealed interface SyncEvent {
        data class Rollback(val message: String) : SyncEvent
        /** 评论发送失败：把原文带回去，UI 回填到输入框，用户不用重新打字 */
        data class CommentFailed(val videoId: String, val content: String, val clientId: String) : SyncEvent
    }

    private val _events = MutableSharedFlow<SyncEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<SyncEvent> = _events

    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lockOf(videoId: String) = locks.getOrPut(videoId) { Mutex() }

    fun observeInteraction(videoId: String): Flow<VideoInteractionEntity?> = interactionDao.observe(videoId)

    fun toggleLike(videoId: String) = toggle(videoId, InteractionKind.LIKE)

    fun toggleFavorite(videoId: String) = toggle(videoId, InteractionKind.FAVORITE)

    private fun toggle(videoId: String, kind: InteractionKind) {
        appScope.launch {
            // ① 乐观更新：立即写本地，UI 马上变化（不在锁内，保证连点时每次点击都即时反馈）
            val ticket = interactionDao.applyOptimistic(videoId, kind)
            // ② 串行发送请求
            lockOf(videoId).withLock {
                try {
                    val req = SetActiveReq(ticket.targetActive)
                    val resp = when (kind) {
                        InteractionKind.LIKE -> api.setLike(videoId, req)
                        InteractionKind.FAVORITE -> api.setFavorite(videoId, req)
                    }
                    // ③a 成功：用服务端返回的权威计数校准
                    interactionDao.confirm(videoId, ticket, resp.active, resp.count)
                } catch (e: Exception) {
                    // ③b 失败：回滚到服务端确认态；只有真正回滚了才提示用户
                    val rolledBack = interactionDao.rollback(videoId, ticket)
                    if (rolledBack) {
                        val what = if (kind == InteractionKind.LIKE) "点赞" else "收藏"
                        _events.tryEmit(SyncEvent.Rollback("网络不佳，${what}同步失败，已恢复"))
                    }
                }
            }
        }
    }

    // ============================== 评论 ==============================

    fun observeComments(videoId: String): Flow<List<CommentEntity>> = commentDao.observeByVideo(videoId)

    suspend fun refreshComments(videoId: String) {
        runCatching { api.getComments(videoId) }.onSuccess { list ->
            commentDao.replaceSent(videoId, list.map {
                CommentEntity(
                    localId = it.clientId ?: it.id, serverId = it.id, videoId = it.videoId,
                    author = it.author, content = it.content, createdAt = it.createdAt, status = CommentStatus.SENT,
                )
            })
        }
    }

    /**
     * 发评论：
     *  ① 本地插入一条 SENDING 状态的评论（UI 立刻出现，带"发送中"标记）；
     *  ② 请求服务端，clientId = localId 作为幂等键；
     *  ③ 成功 → 标记 SENT；失败 → 删除这条本地评论（回滚），并把内容通过事件还给输入框。
     *
     * 边界：如果是"服务端已收到但响应丢失"，本地回滚了、服务端却有这条评论。
     *  → 下一次 refreshComments 会把它拉回来（localId = clientId 对齐），最终一致；
     *  → 失败事件会把 clientId 一起带回给 UI，用户原样重发时复用同一个 clientId，
     *    服务端按 clientId 去重，不会出现两条一模一样的评论。
     *
     * @param reuseClientId 重发时传入上次失败的 clientId（内容未修改时才复用）
     */
    fun sendComment(videoId: String, content: String, reuseClientId: String? = null) {
        val text = content.trim()
        if (text.isEmpty()) return
        appScope.launch {
            val local = CommentEntity(
                localId = reuseClientId ?: UUID.randomUUID().toString(), serverId = null, videoId = videoId,
                author = "我", content = text, createdAt = System.currentTimeMillis(), status = CommentStatus.SENDING,
            )
            commentDao.upsert(local)
            try {
                val dto = api.postComment(videoId, PostCommentReq(clientId = local.localId, content = text))
                commentDao.markSent(local.localId, dto.id)
            } catch (e: Exception) {
                commentDao.delete(local.localId)
                _events.tryEmit(SyncEvent.CommentFailed(videoId, text, local.localId))
            }
        }
    }
}
