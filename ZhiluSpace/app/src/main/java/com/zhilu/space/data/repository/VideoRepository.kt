package com.zhilu.space.data.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.zhilu.space.data.local.dao.InteractionDao
import com.zhilu.space.data.local.dao.VideoDao
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.data.remote.ApiService
import com.zhilu.space.data.remote.dto.VideoDto
import com.zhilu.space.util.KeyedSingleFlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * 【Repository · 视频】首页 Paging3 分页 + 视频详情。
 *
 * Paging3 关键点（面试常问）：
 *  - PagingSource.load 负责"给定 key 取一页"，Pager 负责调度、预取（prefetchDistance）、合并；
 *  - UI 层 collectAsLazyPagingItems，滑到距底部 prefetchDistance 个时自动加载下一页；
 *  - getRefreshKey 决定"下拉刷新/数据失效后"从哪页重新加载，返回锚点附近的页能保持滚动位置。
 *  - 为什么没用 RemoteMediator（网络+数据库双源）？首页 feed 是在线浏览场景，离线需求由"离线下载"页满足，
 *    这里只把视频元数据顺手写入 Room，供离线页、搜索结果展示标题使用。
 */
class VideoRepository(
    private val api: ApiService,
    private val videoDao: VideoDao,
    private val interactionDao: InteractionDao,
    requestScope: CoroutineScope,
) {
    private val refreshes = KeyedSingleFlight<String, Unit>(requestScope)

    fun feed(): Flow<PagingData<VideoEntity>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = PAGE_SIZE,
            prefetchDistance = 3,
            enablePlaceholders = false,
        ),
        pagingSourceFactory = { VideoPagingSource(api, videoDao) },
    ).flow

    fun observeVideo(id: String): Flow<VideoEntity?> = videoDao.observe(id)

    suspend fun getLocal(id: String): VideoEntity? = videoDao.get(id)

    /**
     * 进入播放页时刷新一次详情（同时校准点赞/收藏计数）。
     * 失败直接吞掉：离线时用本地缓存的数据照样能看，这是"本地优先"的体现。
     */
    suspend fun refreshVideo(id: String): Unit = refreshes.run(id) {
        // 只合并重叠的读取，不缓存响应；下次进入仍会刷新，保留互动失败后的对账能力。
        val dto = try {
            api.getVideo(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@run
        }
        videoDao.upsertAll(listOf(dto.toEntity()))
        interactionDao.applyServerSnapshot(dto.id, dto.liked, dto.likeCount, dto.favorited, dto.favoriteCount)
    }

    companion object {
        const val PAGE_SIZE = 10
    }
}

class VideoPagingSource(
    private val api: ApiService,
    private val videoDao: VideoDao,
) : PagingSource<Int, VideoEntity>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, VideoEntity> {
        val page = params.key ?: 1
        return try {
            // 踩坑点：首次加载的 params.loadSize 默认是 pageSize * 3（initialLoadSize），
            // 而后端按 (page-1)*pageSize 算偏移，如果直接传 loadSize，第 2 页会和首屏数据重叠/错位。
            // 解决：始终传固定 PAGE_SIZE（并在 PagingConfig 里把 initialLoadSize 设成同样的值）。
            val resp = api.getVideos(page, VideoRepository.PAGE_SIZE)
            val entities = resp.items.map { it.toEntity() }
            videoDao.upsertAll(entities) // 顺手缓存元数据
            LoadResult.Page(
                data = entities,
                prevKey = if (page == 1) null else page - 1,
                nextKey = if (resp.hasMore) page + 1 else null,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // 返回 Error 而不是抛异常：Paging 会把它变成 LoadState.Error，UI 显示"重试"按钮
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, VideoEntity>): Int? =
        state.anchorPosition?.let { anchor ->
            val page = state.closestPageToPosition(anchor)
            page?.prevKey?.plus(1) ?: page?.nextKey?.minus(1)
        }
}

fun VideoDto.toEntity() = VideoEntity(
    id = id, title = title, author = author, description = description,
    videoUrl = videoUrl, durationMs = durationMs, commentCount = commentCount,
)
