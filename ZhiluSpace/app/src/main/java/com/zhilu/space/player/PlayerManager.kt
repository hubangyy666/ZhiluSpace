package com.zhilu.space.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.zhilu.space.algorithm.TimelineTolerance
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge

/** 播放源：uri + 是否本地文件（决定走哪一层数据源） */
data class PlaybackSource(val uri: String, val isLocal: Boolean)

/** 给学习时长统计用的播放器快照 */
data class PlaybackSnapshot(val isPlaying: Boolean, val positionMs: Long, val speed: Float)

/**
 * 【播放器管理器】封装 ExoPlayer，对外暴露 Flow 化的状态。
 *
 * 生命周期：由 PlayerViewModel 持有（屏幕旋转不重建播放器、不中断播放），onCleared 时 release。
 *
 * 线程约束（踩坑点）：ExoPlayer 的所有方法必须在创建它的线程（这里是主线程）调用，
 * 否则抛 IllegalStateException("Player is accessed on the wrong thread")。
 * 所以 positionFlow 里读 currentPosition 的循环跑在 viewModelScope（Main）上 —— 读取本身极轻量，不会卡 UI。
 */
@OptIn(UnstableApi::class)
class PlayerManager(
    context: Context,
    private val cacheManager: MediaCacheManager,
) {
    val player: ExoPlayer = ExoPlayer.Builder(context)
        // 拔耳机时自动暂停（同时也让学习时长停止计时）
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** seek 事件：拖动进度条/点击字幕跳转后立即推送一次位置，不必等下一个 200ms tick */
    private val seekEvents = MutableSharedFlow<Long>(extraBufferCapacity = 1)

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) _durationMs.value = player.duration.coerceAtLeast(0)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
        ) {
            seekEvents.tryEmit(newPosition.positionMs)
        }

        override fun onPlayerError(error: PlaybackException) {
            _error.value = "播放失败：${error.errorCodeName}"
        }
    }

    init {
        player.addListener(listener)
    }

    /**
     * 准备播放。根据 source.isLocal 选择数据源（双层缓存的"选层"发生在这里）。
     * 用 ProgressiveMediaSource 显式指定数据源工厂，而不是全局 DefaultMediaSourceFactory，
     * 因为同一个播放器在不同视频间可能需要不同的数据源（本地 / 在线+缓存）。
     */
    fun prepare(source: PlaybackSource, startPositionMs: Long) {
        _error.value = null
        val factory = if (source.isLocal) cacheManager.localDataSourceFactory() else cacheManager.onlineDataSourceFactory()
        val mediaSource = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(source.uri))
        player.setMediaSource(mediaSource, startPositionMs.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = true
    }

    /**
     * ╔════════════════════════════════════════════════════════════╗
     * ║  【200ms 轮询 ★★】播放位置流                                  ║
     * ╚════════════════════════════════════════════════════════════╝
     *
     * 为什么要轮询？Player.Listener 没有"播放位置持续变化"的回调（只有 seek 等离散事件），
     * 获取连续位置的官方做法就是定时读 currentPosition。
     *
     * 为什么是 200ms？
     *  - 16ms（每帧）：位置精度没有意义（字幕粒度是秒级），每秒 60 次匹配 + 可能的重组，白白耗电；
     *  - 1000ms：字幕最多晚 1 秒出现，高亮明显"跟不上"声音；
     *  - 200ms：人对字幕延迟的感知阈值约 100~200ms，再配合 TimelineMatcher 的 200ms 提前量补偿，体感同步。
     *
     * 省电细节：
     *  - flatMapLatest：只有 isPlaying=true 时才循环；暂停后旧循环被自动取消，不空转；
     *  - 暂停时只发一次当前位置；seek 时通过 seekEvents 立即补发一次，保证跳转后高亮即时更新；
     *  - 下游 distinctUntilChanged（在 ViewModel 里对"命中下标"去重），位置变了但命中项没变时不触发重组。
     */
    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    fun positionFlow(intervalMs: Long = TimelineTolerance.POLL_INTERVAL_MS): Flow<Long> {
        val ticks = isPlaying.flatMapLatest { playing ->
            if (playing) {
                flow {
                    while (true) {
                        emit(player.currentPosition)
                        delay(intervalMs)
                    }
                }
            } else {
                flowOf(player.currentPosition)
            }
        }
        return merge(ticks, seekEvents)
    }

    fun currentPositionMs(): Long = player.currentPosition

    fun snapshot() = PlaybackSnapshot(
        isPlaying = player.isPlaying,
        positionMs = player.currentPosition,
        speed = player.playbackParameters.speed,
    )

    fun seekTo(positionMs: Long) = player.seekTo(positionMs.coerceAtLeast(0))

    fun pause() = player.pause()

    fun play() = player.play()

    fun release() {
        player.removeListener(listener)
        player.release()
    }
}
