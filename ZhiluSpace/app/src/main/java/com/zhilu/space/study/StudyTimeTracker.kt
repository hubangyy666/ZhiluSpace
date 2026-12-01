package com.zhilu.space.study

import android.os.SystemClock
import com.zhilu.space.data.repository.StudyRepository
import com.zhilu.space.player.PlaybackSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 【学习时长 · 计时器】每个播放页一个实例（PlayerViewModel 创建）。
 *
 * 职责：每秒采集一次"播放器快照 + 前台 + 亮屏"，交给 [StudyTimeRules.judge] 判定，
 *       有效时长先在内存累计，满 10 秒或离开播放页时批量写入 Room（study_daily 表）。
 *
 * 为什么判定逻辑单独抽成 StudyTimeRules 纯函数？
 *   计时器依赖 Android（时钟、生命周期），不好测；规则是纯逻辑，
 *   抽出来就能写 JVM 单元测试覆盖"拖动进度/锁屏/后台/卡顿"等所有分支（见 StudyTimeRulesTest）。
 *
 * 为什么 tick 是 1 秒而不是复用 200ms 的位置轮询？
 *   时长统计不需要 200ms 精度；1 秒一次判定计算量更小，且与"每秒计一次"的直觉口径一致。
 */
class StudyTimeTracker(
    private val studyRepository: StudyRepository,
    private val isForeground: StateFlow<Boolean>,
    private val isScreenOn: StateFlow<Boolean>,
    /** 应用级作用域：离开页面时的最后一次 flush 不能因为 viewModelScope 取消而丢失 */
    private val appScope: CoroutineScope,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    /**
     * @param sessionValidMs 本次播放页累计的有效时长
     * @param blockedMs 本次被防刷规则拦截的时长（播放器在播，但被判无效的部分），演示/验收用
     */
    data class Status(
        val sessionValidMs: Long = 0,
        val blockedMs: Long = 0,
        val counting: Boolean = false,
        val reason: String = "未开始",
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private var job: Job? = null
    private var pendingMs = 0L

    /**
     * @param scope 通常是 viewModelScope（主线程，读取 ExoPlayer 状态必须在主线程）
     * @param snapshotProvider 返回当前播放器快照
     */
    fun start(scope: CoroutineScope, snapshotProvider: () -> PlaybackSnapshot) {
        if (job?.isActive == true) return
        job = scope.launch {
            var lastWall = clock()
            var lastPos = snapshotProvider().positionMs
            while (isActive) {
                delay(StudyTimeRules.TICK_MS)
                val now = clock()
                val wallDelta = now - lastWall
                val snap = snapshotProvider()
                val verdict = StudyTimeRules.judge(
                    wallDeltaMs = wallDelta,
                    positionDeltaMs = snap.positionMs - lastPos,
                    speed = snap.speed,
                    isPlaying = snap.isPlaying,
                    isForeground = isForeground.value,
                    isScreenOn = isScreenOn.value,
                )
                lastWall = now
                lastPos = snap.positionMs
                when (verdict) {
                    is StudyTimeRules.Verdict.Valid -> {
                        pendingMs += verdict.creditMs
                        val s = _status.value
                        _status.value = s.copy(sessionValidMs = s.sessionValidMs + verdict.creditMs, counting = true, reason = "计时中")
                        if (pendingMs >= StudyTimeRules.FLUSH_THRESHOLD_MS) flush()
                    }
                    is StudyTimeRules.Verdict.Invalid -> {
                        val s = _status.value
                        // 只有"播放器确实在播"却被判无效，才算"被拦截"（暂停本来就不该计时，不算拦截）
                        val blocked = if (snap.isPlaying) minOf(wallDelta, StudyTimeRules.MAX_CREDIT_PER_TICK_MS) else 0L
                        _status.value = s.copy(blockedMs = s.blockedMs + blocked, counting = false, reason = verdict.reason)
                    }
                }
            }
        }
    }

    /** 停止计时并把剩余时长落库（在 appScope 中执行，保证页面销毁后也能写完） */
    fun stop() {
        job?.cancel()
        job = null
        flush()
    }

    private fun flush() {
        val delta = pendingMs
        if (delta <= 0) return
        pendingMs = 0
        appScope.launch { studyRepository.addValidMs(delta) }
    }
}
