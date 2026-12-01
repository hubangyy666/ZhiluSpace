package com.zhilu.space.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.zhilu.space.data.local.entity.CommentEntity
import com.zhilu.space.data.local.entity.CommentStatus
import com.zhilu.space.data.local.entity.VideoInteractionEntity
import kotlinx.coroutines.flow.Flow

/**
 * ╔════════════════════════════════════════════════════════════════════╗
 * ║  【弱网同步难点 ★★★】点赞/收藏的乐观更新、确认、回滚 —— 全部在事务里完成  ║
 * ╚════════════════════════════════════════════════════════════════════╝
 *
 * 为什么"读-改-写"必须放在 @Transaction 里？
 *   用户快速连点时，两个协程可能同时读到 liked=false，各自 +1，最终计数错乱（经典 lost update）。
 *   Room 的写事务是串行的，事务内读改写 = 原子操作。
 */
enum class InteractionKind { LIKE, FAVORITE }

/** 乐观更新的结果：新的目标状态 + 本次操作的版本号（回调时用来判断"我还是不是最新意图"） */
data class OptimisticTicket(val kind: InteractionKind, val targetActive: Boolean, val version: Int)

@Dao
abstract class InteractionDao {

    @Query("SELECT * FROM video_interactions WHERE videoId = :videoId")
    abstract fun observe(videoId: String): Flow<VideoInteractionEntity?>

    @Query("SELECT * FROM video_interactions WHERE videoId = :videoId")
    abstract suspend fun get(videoId: String): VideoInteractionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsert(entity: VideoInteractionEntity)

    /**
     * 第 1 步：乐观更新。立刻翻转展示态，版本号 +1，在途请求数 +1。
     * UI 观察的是这张表，所以这一步一提交，界面就变了 —— 不等网络。
     */
    @Transaction
    open suspend fun applyOptimistic(videoId: String, kind: InteractionKind): OptimisticTicket {
        val cur = get(videoId) ?: VideoInteractionEntity(videoId)
        val updated = when (kind) {
            InteractionKind.LIKE -> {
                val target = !cur.liked
                cur.copy(
                    liked = target,
                    likeCount = (cur.likeCount + if (target) 1 else -1).coerceAtLeast(0),
                    likeVersion = cur.likeVersion + 1,
                )
            }
            InteractionKind.FAVORITE -> {
                val target = !cur.favorited
                cur.copy(
                    favorited = target,
                    favoriteCount = (cur.favoriteCount + if (target) 1 else -1).coerceAtLeast(0),
                    favoriteVersion = cur.favoriteVersion + 1,
                )
            }
        }.copy(pendingOps = cur.pendingOps + 1)
        upsert(updated)
        return when (kind) {
            InteractionKind.LIKE -> OptimisticTicket(kind, updated.liked, updated.likeVersion)
            InteractionKind.FAVORITE -> OptimisticTicket(kind, updated.favorited, updated.favoriteVersion)
        }
    }

    /**
     * 第 2a 步：请求成功。
     *  - 服务端确认态无条件更新（它就是真相）；
     *  - 展示态只有在"版本号没变"（期间用户没再点）时才用服务端数据校准计数；
     *    版本号变了 → 用户又点了，展示态保持用户最新意图，等后面的请求落地。
     */
    @Transaction
    open suspend fun confirm(videoId: String, ticket: OptimisticTicket, serverActive: Boolean, serverCount: Int) {
        val cur = get(videoId) ?: return
        var next = when (ticket.kind) {
            InteractionKind.LIKE -> cur.copy(serverLiked = serverActive, serverLikeCount = serverCount)
            InteractionKind.FAVORITE -> cur.copy(serverFavorited = serverActive, serverFavoriteCount = serverCount)
        }
        if (isLatest(cur, ticket)) {
            next = when (ticket.kind) {
                InteractionKind.LIKE -> next.copy(liked = serverActive, likeCount = serverCount)
                InteractionKind.FAVORITE -> next.copy(favorited = serverActive, favoriteCount = serverCount)
            }
        }
        upsert(next.copy(pendingOps = (cur.pendingOps - 1).coerceAtLeast(0)))
    }

    /**
     * 第 2b 步：请求失败 → 回滚。
     * 只有"我是最新意图"才回滚到服务端确认态；否则让更新的请求去决定最终状态。
     * @return true 表示真的发生了回滚（UI 需要提示用户"同步失败，已恢复"）
     */
    @Transaction
    open suspend fun rollback(videoId: String, ticket: OptimisticTicket): Boolean {
        val cur = get(videoId) ?: return false
        val latest = isLatest(cur, ticket)
        val next = if (!latest) cur else when (ticket.kind) {
            InteractionKind.LIKE -> cur.copy(liked = cur.serverLiked, likeCount = cur.serverLikeCount)
            InteractionKind.FAVORITE -> cur.copy(favorited = cur.serverFavorited, favoriteCount = cur.serverFavoriteCount)
        }
        upsert(next.copy(pendingOps = (cur.pendingOps - 1).coerceAtLeast(0)))
        return latest
    }

    /**
     * 服务端刷新（进入详情页拉到最新数据）。
     * 有在途请求时跳过展示态覆盖，否则用户刚点完赞，刷新回来又被旧数据"顶回去"。
     */
    @Transaction
    open suspend fun applyServerSnapshot(
        videoId: String, liked: Boolean, likeCount: Int, favorited: Boolean, favoriteCount: Int,
    ) {
        val cur = get(videoId) ?: VideoInteractionEntity(videoId)
        var next = cur.copy(
            serverLiked = liked, serverLikeCount = likeCount,
            serverFavorited = favorited, serverFavoriteCount = favoriteCount,
        )
        if (cur.pendingOps == 0) {
            next = next.copy(liked = liked, likeCount = likeCount, favorited = favorited, favoriteCount = favoriteCount)
        }
        upsert(next)
    }

    private fun isLatest(cur: VideoInteractionEntity, ticket: OptimisticTicket) = when (ticket.kind) {
        InteractionKind.LIKE -> cur.likeVersion == ticket.version
        InteractionKind.FAVORITE -> cur.favoriteVersion == ticket.version
    }
}

@Dao
abstract class CommentDao {

    @Query("SELECT * FROM comments WHERE videoId = :videoId ORDER BY createdAt DESC")
    abstract fun observeByVideo(videoId: String): Flow<List<CommentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(comment: CommentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsertAll(comments: List<CommentEntity>)

    @Query("UPDATE comments SET status = :status, serverId = :serverId WHERE localId = :localId")
    abstract suspend fun markSent(localId: String, serverId: String, status: CommentStatus = CommentStatus.SENT)

    @Query("DELETE FROM comments WHERE localId = :localId")
    abstract suspend fun delete(localId: String)

    @Query("DELETE FROM comments WHERE videoId = :videoId AND status = :status")
    protected abstract suspend fun deleteByStatus(videoId: String, status: CommentStatus)

    /**
     * 用服务端列表替换"已发送"的评论，保留"发送中"的本地评论。
     * 服务端评论的 localId = clientId（客户端当初生成的 UUID），
     * 所以"超时但服务端其实已收到"的评论刷新回来会和本地记录对齐，不会出现两条。
     */
    @Transaction
    open suspend fun replaceSent(videoId: String, serverComments: List<CommentEntity>) {
        deleteByStatus(videoId, CommentStatus.SENT)
        upsertAll(serverComments)
    }
}
