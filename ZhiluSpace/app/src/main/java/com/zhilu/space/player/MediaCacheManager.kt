package com.zhilu.space.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.io.File

/**
 * ╔══════════════════════════════════════════════════════════════════════════╗
 * ║  【双层缓存难点 ★★★】在线临时分片缓存 vs WorkManager 全量离线下载 —— 隔离设计    ║
 * ╚══════════════════════════════════════════════════════════════════════════╝
 *
 * 对应简历："设计双层缓存隔离方案，区分播放器在线临时分片缓存与 WorkManager 全量离线下载"
 *
 * ┌────────────┬───────────────────────────────┬─────────────────────────────────┐
 * │            │ 第一层：在线播放缓存（本类管理）    │ 第二层：离线下载（DownloadWorker）    │
 * ├────────────┼───────────────────────────────┼─────────────────────────────────┤
 * │ 目的        │ 边播边存，拖回去重看不再耗流量      │ 无网络也能完整学习                   │
 * │ 内容        │ 播放过的"片段"（不完整）          │ 完整 mp4 文件 + 字幕入库             │
 * │ 目录        │ cacheDir/media_online         │ filesDir/offline_videos         │
 * │ 淘汰        │ LRU，总量上限 200MB，自动淘汰      │ 永不自动淘汰，只由用户删除             │
 * │ 生命周期     │ 系统空间不足时可被系统清理          │ 跟随 App，用户可控                   │
 * │ 触发        │ ExoPlayer 播放时被动写入           │ 用户点"下载"主动触发，后台可续传        │
 * │ 账本        │ SimpleCache 自带索引数据库         │ Room downloads 表（进度/状态）       │
 * └────────────┴───────────────────────────────┴─────────────────────────────────┘
 *
 * 为什么一定要隔离，不能"都放 SimpleCache 里"？
 *  1. LRU 会误删：用户下载了 10 节课准备坐飞机看，结果刷了几个在线视频，LRU 把离线内容淘汰了 —— 严重体验事故；
 *  2. 完整性无法保证：SimpleCache 里的是分片，"有缓存"不等于"完整可离线播放"，无法给用户一个确定的"已下载"状态；
 *  3. 存储位置语义不同：cacheDir 属于"可再生数据"，Android 存储清理会清它；用户下载的内容属于"用户数据"，应放 filesDir；
 *  4. 可观测性：离线下载需要精确进度、暂停/继续、失败重试，用 Room + WorkManager 管理更可控。
 *
 * 播放时如何选层？见 DownloadRepository.resolvePlaybackSource：
 *   已下载完成且文件存在 → 直接读本地文件（不经过缓存层，避免同一份数据存两遍）；
 *   否则 → 在线 URL + CacheDataSource（第一层缓存）。
 *
 * 踩坑点：SimpleCache 同一个目录在一个进程里只能有一个实例，
 * 重复 new 会抛 IllegalStateException("Another SimpleCache instance uses the folder")，
 * 所以本类在 AppContainer 里是单例，并且 SimpleCache 用 lazy 只创建一次。
 */
@OptIn(UnstableApi::class)
class MediaCacheManager(
    private val context: Context,
    private val mediaClient: OkHttpClient,
) {
    private val onlineCacheDir = File(context.cacheDir, "media_online")
    val offlineDir: File = File(context.filesDir, "offline_videos").apply { mkdirs() }

    /** 第一层：在线播放 LRU 缓存 */
    val onlineCache: SimpleCache by lazy {
        SimpleCache(
            onlineCacheDir,
            LeastRecentlyUsedCacheEvictor(ONLINE_CACHE_MAX_BYTES),
            StandaloneDatabaseProvider(context),
        )
    }

    /**
     * 在线播放用的数据源工厂：先查缓存，未命中再走 OkHttp 网络并同时写入缓存。
     * FLAG_IGNORE_CACHE_ON_ERROR：缓存读出错（文件损坏等）时直接走网络，而不是播放失败。
     */
    fun onlineDataSourceFactory(): DataSource.Factory {
        val upstream = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(mediaClient))
        return CacheDataSource.Factory()
            .setCache(onlineCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** 离线播放用的数据源工厂：直接读本地文件，不经过 CacheDataSource */
    fun localDataSourceFactory(): DataSource.Factory = DefaultDataSource.Factory(context)

    fun offlineFileFor(videoId: String) = File(offlineDir, "$videoId.mp4")

    /** 下载中的临时文件：下载完成校验通过后才 rename 成正式文件，保证"正式文件一定完整" */
    fun partFileFor(videoId: String) = File(offlineDir, "$videoId.mp4.part")

    fun onlineCacheBytes(): Long = onlineCache.cacheSpace

    fun offlineBytes(): Long = offlineDir.listFiles()?.sumOf { it.length() } ?: 0L

    /** 清空第一层缓存 —— 不会影响任何离线下载文件，这就是"隔离"的直观体现 */
    fun clearOnlineCache() {
        onlineCache.keys.toList().forEach { onlineCache.removeResource(it) }
    }

    companion object {
        const val ONLINE_CACHE_MAX_BYTES = 200L * 1024 * 1024
    }
}
