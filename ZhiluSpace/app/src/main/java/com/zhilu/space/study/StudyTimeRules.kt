package com.zhilu.space.study

/**
 * ╔══════════════════════════════════════════════════════════════════════╗
 * ║  【学习时长防刷 ★★★ 核心判定规则】纯函数，可单元测试                         ║
 * ╚══════════════════════════════════════════════════════════════════════╝
 *
 * 对应简历："实现防刷的有效学习时长统计，结合播放器状态、App 前台生命周期、屏幕亮屏状态做时长校验"
 *
 * 每 1 秒做一次判定（一个 tick），只有全部条件满足，这 1 秒才计入"有效学习时长"：
 *
 *  ① 播放器正在播放 isPlaying
 *     （ExoPlayer 的 isPlaying = playWhenReady && STATE_READY && 没有被音频焦点抑制，
 *       缓冲中、暂停、播放结束都是 false —— 比自己判断 playWhenReady 准确）
 *  ② App 在前台（ProcessLifecycleOwner ≥ STARTED）
 *     防：切到别的 App 让视频在后台/画中画"挂机"
 *  ③ 屏幕亮着（PowerManager.isInteractive + SCREEN_ON/OFF 广播）
 *     防：锁屏挂机。为什么有了②还要③？ProcessLifecycleOwner 的 ON_STOP 有 700ms 延迟派发，
 *     且部分厂商锁屏后 Activity 并不立即 onStop；屏幕广播是更直接的信号，两者叠加做"纵深防御"
 *  ④ 播放进度真的在前进：0 < Δposition ≤ Δwall × speed × 1.5 + 300ms
 *     - Δposition ≤ 0：画面卡住（isPlaying 偶发误报、解码卡顿）或者往回拖 → 不计；
 *     - Δposition 远大于 Δwall×speed：说明这 1 秒内发生了"向前拖动" → 不计，
 *       防"拖进度条刷完成度"。
 *  ⑤ 时间来源用 SystemClock.elapsedRealtime（开机后单调递增），不用 System.currentTimeMillis：
 *     用户改系统时间无法伪造时长。
 *  ⑥ 单个 tick 最多计 2 秒：进程被冻结/主线程卡顿后恢复，Δwall 可能是几十秒，不能一次性补记。
 *
 * 计时口径：记"墙钟时间"而不是"视频时间"。2 倍速看 10 分钟视频，记 5 分钟 —— 学习时长衡量的是用户投入的时间。
 */
object StudyTimeRules {

    const val TICK_MS = 1_000L
    const val MAX_CREDIT_PER_TICK_MS = 2_000L
    const val SPEED_TOLERANCE = 1.5
    const val POSITION_SLACK_MS = 300L

    /** 内存累计超过 10 秒写一次库：减少 IO，同时最多丢 10 秒数据（进程被杀时），可接受 */
    const val FLUSH_THRESHOLD_MS = 10_000L

    /** 每天有效学习 ≥ 1 分钟算"打卡"（Demo 取小值方便演示，生产可配置为 10 分钟） */
    const val CHECK_IN_THRESHOLD_MS = 60_000L

    sealed interface Verdict {
        data class Valid(val creditMs: Long) : Verdict
        data class Invalid(val reason: String) : Verdict
    }

    fun judge(
        wallDeltaMs: Long,
        positionDeltaMs: Long,
        speed: Float,
        isPlaying: Boolean,
        isForeground: Boolean,
        isScreenOn: Boolean,
    ): Verdict {
        if (!isPlaying) return Verdict.Invalid("播放器未在播放")
        if (!isForeground) return Verdict.Invalid("App 不在前台")
        if (!isScreenOn) return Verdict.Invalid("屏幕已关闭")
        if (wallDeltaMs <= 0) return Verdict.Invalid("时钟异常")
        if (positionDeltaMs <= 0) return Verdict.Invalid("播放进度未推进")
        val maxReasonable = (wallDeltaMs * speed * SPEED_TOLERANCE).toLong() + POSITION_SLACK_MS
        if (positionDeltaMs > maxReasonable) return Verdict.Invalid("检测到拖动进度")
        return Verdict.Valid(minOf(wallDeltaMs, MAX_CREDIT_PER_TICK_MS))
    }
}
