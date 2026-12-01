package com.zhilu.space.data.repository

import com.zhilu.space.data.local.dao.SubtitleDao
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.remote.ApiService
import com.zhilu.space.util.SrtParser
import com.zhilu.space.util.KeyedSingleFlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * 【Repository · 字幕】"本地有就用本地，没有再拉网络"，拉到后持久化 + 建 FTS 索引。
 *
 * 两个调用入口：
 *  1. 播放页打开时 ensureSubtitles —— 在线播放过的视频，字幕也被持久化，之后离线可看、可搜；
 *  2. DownloadWorker 离线下载时 ensureSubtitles —— 对应简历"支持视频、字幕本地持久化"。
 *
 * 同课程共享进行中的加载（网络→解析→落库），不同课程可并发；缓存读取不排在其它课程的慢请求后面。
 * 请求合并有独立作用域和等待者计数，页面取消不影响仍在等待的下载任务，全部取消则停止上游。
 */
class SubtitleRepository(
    private val api: ApiService,
    private val subtitleDao: SubtitleDao,
    requestScope: CoroutineScope,
) {
    private val inFlight = KeyedSingleFlight<String, Boolean>(requestScope)

    fun observeCues(videoId: String): Flow<List<SubtitleCueEntity>> = subtitleDao.observeByVideo(videoId)

    /** @return true 表示本地已经有字幕（原本就有或刚拉取成功） */
    suspend fun ensureSubtitles(videoId: String): Boolean {
        if (subtitleDao.count(videoId) > 0) return true
        return inFlight.run(videoId) {
            // 第一次查库与加入任务之间，前一个任务可能已经完成；再次检查避免重复拉取/替换。
            if (subtitleDao.count(videoId) > 0) return@run true
            val dto = try {
                api.getSubtitles(videoId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@run false
            }
            val cues = withContext(Dispatchers.Default) {
                SrtParser.parse(dto.content).map {
                    SubtitleCueEntity(videoId = videoId, cueIndex = it.index,
                        startMs = it.startMs, endMs = it.endMs, text = it.text)
                }
            }
            subtitleDao.replaceAll(videoId, cues)
            true
        }
    }
}
