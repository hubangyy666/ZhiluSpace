package com.zhilu.space.ui.player

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zhilu.space.algorithm.TimelineMatcher
import com.zhilu.space.algorithm.TimelineTolerance
import com.zhilu.space.data.local.entity.CommentEntity
import com.zhilu.space.data.local.entity.DownloadEntity
import com.zhilu.space.data.local.entity.NoteEntity
import com.zhilu.space.data.local.entity.SubtitleCueEntity
import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.data.local.entity.VideoInteractionEntity
import com.zhilu.space.data.repository.InteractionRepository
import com.zhilu.space.di.AppContainer
import com.zhilu.space.player.PlayerManager
import com.zhilu.space.study.StudyTimeTracker
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 【阅读顺序：播放页 ViewModel ★★★】—— 所有核心能力在这里汇合：
 *
 *   PlayerManager ──200ms 位置流──┐
 *   Room 字幕/笔记(有序) ──map──▶ TimelineMatcher ──combine──▶ activeCueIndex / activeNoteIndex ──▶ UI 高亮+滚动
 *   DownloadRepository ──▶ 选择播放源（本地文件 / 在线+LRU缓存）
 *   InteractionRepository ──▶ 点赞收藏评论（本地优先 + 回滚事件）
 *   StudyTimeTracker ──▶ 有效学习时长（防刷）
 *
 * 为什么播放器放在 ViewModel 而不是 Composable 里 remember？
 *   屏幕旋转时 Composable 会重建，播放器若跟着重建会中断播放、重新缓冲；ViewModel 跨配置变更存活。
 */
class PlayerViewModel(
    private val c: AppContainer,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val videoId: String = checkNotNull(savedStateHandle["videoId"])
    private val startMs: Long = savedStateHandle["startMs"] ?: 0L

    val playerManager = PlayerManager(c.appContext, c.mediaCacheManager)

    private val tracker = StudyTimeTracker(
        c.studyRepository, c.appForegroundMonitor.isForeground, c.screenStateMonitor.isScreenOn, c.appScope,
    )
    val studyStatus: StateFlow<StudyTimeTracker.Status> = tracker.status

    // ------------------------- 数据流（全部来自 Room，单一数据源） -------------------------
    val video: StateFlow<VideoEntity?> = c.videoRepository.observeVideo(videoId).stateInVm(null)
    val interaction: StateFlow<VideoInteractionEntity?> = c.interactionRepository.observeInteraction(videoId).stateInVm(null)
    val comments: StateFlow<List<CommentEntity>> = c.interactionRepository.observeComments(videoId).stateInVm(emptyList())
    val download: StateFlow<DownloadEntity?> = c.downloadRepository.observe(videoId).stateInVm(null)
    val cues: StateFlow<List<SubtitleCueEntity>> = c.subtitleRepository.observeCues(videoId).stateInVm(emptyList())
    val notes: StateFlow<List<NoteEntity>> = c.noteRepository.observeNotes(videoId).stateInVm(emptyList())

    /** 本次播放是否来自离线文件（UI 展示"离线播放/在线播放"标签，直观验证双层缓存选层） */
    private val _playingLocal = MutableStateFlow<Boolean?>(null)
    val playingLocal: StateFlow<Boolean?> = _playingLocal

    val playerError: StateFlow<String?> = playerManager.error

    // ------------------------- ★ 时序匹配：位置流 × 有序列表 ------------------------
    /**
     * 列表变化时才重建 Matcher（O(n)），每个 tick 只做 O(log n)/O(1) 的匹配。
     * Room 查询已经 ORDER BY startMs/positionMs，所以构造时无需排序。
     */
    private val subtitleMatcher = cues.map { list ->
        TimelineMatcher(
            list.map { TimelineMatcher.TimeRange(it.startMs, it.endMs) },
            leadToleranceMs = TimelineTolerance.SUBTITLE_LEAD_MS,
            trailToleranceMs = TimelineTolerance.SUBTITLE_TRAIL_MS,
        )
    }
    private val noteMatcher = notes.map { list ->
        TimelineMatcher(
            // 笔记是时间点：start = end = positionMs，展示窗口完全由容错参数决定
            list.map { TimelineMatcher.TimeRange(it.positionMs, it.positionMs) },
            leadToleranceMs = TimelineTolerance.NOTE_LEAD_MS,
            trailToleranceMs = TimelineTolerance.NOTE_HOLD_MS,
        )
    }

    /**
     * stateIn：字幕、笔记匹配和自定义时间轴共用一个 200ms 轮询。
     * WhileSubscribed：页面不可见（UI 停止收集）5 秒后，轮询自动停止 —— 后台不空转。
     */
    val positionMs: StateFlow<Long> = playerManager.positionFlow().stateInVm(startMs)
    val durationMs: StateFlow<Long> = playerManager.durationMs

    /**
     * distinctUntilChanged 是省电的关键之一：位置每 200ms 变一次，但命中下标通常几秒才变一次，
     * 只有下标真正变化时才通知 UI 重组 + 滚动列表。
     */
    val activeCueIndex: StateFlow<Int> = combine(positionMs, subtitleMatcher) { pos, m -> m.match(pos) }
        .distinctUntilChanged().stateInVm(TimelineMatcher.NO_MATCH)

    val activeNoteIndex: StateFlow<Int> = combine(positionMs, noteMatcher) { pos, m -> m.match(pos) }
        .distinctUntilChanged().stateInVm(TimelineMatcher.NO_MATCH)

    // ------------------------- 一次性 UI 事件 -------------------------
    sealed interface UiEvent {
        data class Message(val text: String) : UiEvent
        data class RefillComment(val text: String) : UiEvent
    }

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<UiEvent> = _events

    /** 上一次发送失败的评论（内容 + clientId），原样重发时复用 clientId，服务端幂等去重 */
    private var lastFailedComment: Pair<String, String>? = null

    init {
        viewModelScope.launch { preparePlayback() }
        viewModelScope.launch { c.subtitleRepository.ensureSubtitles(videoId) }
        viewModelScope.launch { c.interactionRepository.refreshComments(videoId) }
        viewModelScope.launch {
            c.interactionRepository.events.collect { e ->
                when (e) {
                    is InteractionRepository.SyncEvent.Rollback -> _events.emit(UiEvent.Message(e.message))
                    is InteractionRepository.SyncEvent.CommentFailed -> if (e.videoId == videoId) {
                        lastFailedComment = e.content to e.clientId
                        _events.emit(UiEvent.Message("网络不佳，评论发送失败，已撤回并保留内容"))
                        _events.emit(UiEvent.RefillComment(e.content))
                    }
                }
            }
        }
        // 学习时长计时：在主线程读取播放器快照
        tracker.start(viewModelScope) { playerManager.snapshot() }
    }

    private suspend fun preparePlayback() {
        // 本地有缓存的元数据就先用（离线也能播），同时后台刷新详情和点赞计数
        var v = c.videoRepository.getLocal(videoId)
        if (v == null) {
            c.videoRepository.refreshVideo(videoId)
            v = c.videoRepository.getLocal(videoId)
        } else {
            viewModelScope.launch { c.videoRepository.refreshVideo(videoId) }
        }
        if (v == null) {
            _events.emit(UiEvent.Message("视频信息不可用（离线且无缓存）"))
            return
        }
        val source = c.downloadRepository.resolvePlaybackSource(videoId, v.videoUrl)
        _playingLocal.value = source.isLocal
        playerManager.prepare(source, startMs)
    }

    // ------------------------- 时序笔记 -------------------------

    /**
     * 点击"记笔记"按钮的瞬间抓取时间戳并暂停 —— 而不是在用户点"保存"时才取。
     * 用户写一条笔记可能要 30 秒，如果保存时才取，时间戳就偏离了他想记录的内容。
     */
    fun captureNotePosition(): Long {
        val pos = playerManager.currentPositionMs()
        playerManager.pause()
        return pos
    }

    fun saveNote(positionMs: Long, content: String) {
        if (content.isBlank()) return
        viewModelScope.launch { c.noteRepository.addNote(videoId, positionMs, content) }
        playerManager.play()
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch { c.noteRepository.deleteNote(id) }
    }

    /** 点击字幕/笔记跳转：seek 后 PlayerManager 会通过 seekEvents 立即推送新位置，高亮即时更新 */
    fun seekTo(positionMs: Long) {
        playerManager.seekTo(positionMs)
        playerManager.play()
    }

    /** 时间轴只负责定位，保留用户当前的播放 / 暂停状态。 */
    fun seekFromTimeline(positionMs: Long) {
        playerManager.seekTo(positionMs)
    }

    // ------------------------- 互动 -------------------------
    fun toggleLike() = c.interactionRepository.toggleLike(videoId)
    fun toggleFavorite() = c.interactionRepository.toggleFavorite(videoId)

    fun sendComment(text: String) {
        val reuse = lastFailedComment?.takeIf { it.first == text.trim() }?.second
        lastFailedComment = null
        c.interactionRepository.sendComment(videoId, text, reuse)
    }

    // ------------------------- 离线下载 -------------------------
    fun download() {
        val v = video.value ?: return
        viewModelScope.launch {
            c.downloadRepository.enqueue(v)
            _events.emit(UiEvent.Message("已加入离线下载，可在「离线」页查看进度"))
        }
    }

    /*
     * 说明：这里刻意没有在页面 onStop 时自动暂停播放。
     * 很多学习 App 允许"后台听课"，这恰恰是挂机刷时长的主要手段 ——
     * 保留后台播放，才能验证 StudyTimeTracker 的"前台 + 亮屏"校验确实生效（返回页面后可看到被拦截的秒数）。
     */

    override fun onCleared() {
        tracker.stop() // 最后一次 flush 在 appScope 中执行，不会被取消
        playerManager.release()
    }

    private fun <T> kotlinx.coroutines.flow.Flow<T>.stateInVm(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
