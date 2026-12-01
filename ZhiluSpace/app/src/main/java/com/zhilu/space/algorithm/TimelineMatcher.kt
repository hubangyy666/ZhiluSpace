package com.zhilu.space.algorithm

/**
 * ╔══════════════════════════════════════════════════════════════════════╗
 * ║  【核心算法 ★★★ 必须吃透】时序匹配：内存有序列表 + 二分查找 + 时间窗口容错      ║
 * ╚══════════════════════════════════════════════════════════════════════╝
 *
 * 对应简历："抓取视频毫秒时间戳，采用内存有序列表二分查找实现低功耗实时内容匹配"
 *
 * ─────────────────────────────── 要解决的问题 ───────────────────────────────
 * 播放器每 200ms 给我们一个"当前播放位置 positionMs"，我们要立刻回答：
 *   - 字幕：现在应该显示哪一条字幕？（区间 [startMs, endMs]）
 *   - 笔记：现在应该高亮哪一条笔记？（笔记本身是一个"时间点"，我们给它一个展示窗口）
 *
 * ─────────────────────────────── 方案取舍 ───────────────────────────────
 * ❌ 方案A：每次 tick 都查数据库 `SELECT ... WHERE startMs <= ? AND endMs >= ?`
 *    - 每秒 5 次 IO + 线程切换 + Cursor 分配，单次 1~10ms，耗电且有 GC 压力；
 *    - 查询是异步的，结果回来时 position 已经变了，可能出现"字幕闪一下"的乱序问题。
 * ❌ 方案B：线性遍历内存列表 O(n)
 *    - 一个 1 小时课程大约 1000+ 条字幕，每 200ms 遍历一次也能跑，但不优雅，n 大了浪费 CPU。
 * ✅ 方案C（采用）：数据变更时把列表按 startMs 排好序放内存（LongArray，无装箱），
 *    每次 tick 用二分查找 O(log n)，1000 条只需 ~10 次比较，纳秒级；
 *    再加一层"上次命中缓存"，连续播放时绝大多数 tick 是 O(1) 直接命中。
 *
 *    数据什么时候重建？只有字幕/笔记列表变化时（Room Flow 发射新列表）才 O(n) 重建一次，
 *    而不是每个 tick 都建，读多写少的典型场景。
 *
 * ─────────────────────────────── 时间窗口容错（重点） ───────────────────────────────
 * 为什么不能精确匹配 startMs <= pos <= endMs？
 *   1. 轮询有延迟：200ms 采样一次，拿到的 pos 最多"落后"真实画面 200ms，
 *      字幕会比声音晚出现 → 用 [leadToleranceMs] 允许"提前命中"（向未来看一个轮询周期）。
 *   2. 字幕之间有间隙：两条字幕之间常有 100~500ms 空白，如果严格匹配，
 *      字幕会"消失-出现-消失"地闪烁，列表高亮也会跳 → 用 [trailToleranceMs] 让上一条在小间隙内继续保持。
 *   3. Seek 精度：ExoPlayer 默认 EXACT seek，但如果改成 CLOSEST_SYNC（跳到关键帧，更快），
 *      实际位置会偏离目标几百毫秒，容错窗口能吸收这部分误差。
 *   4. 笔记是"点"不是"区间"：用户记笔记的那一刻往往晚于他想记的内容，
 *      所以笔记的高亮窗口 = [positionMs - noteLead, positionMs + noteHold]。
 *
 * ─────────────────────────────── 边界情况 ───────────────────────────────
 *  - 空列表 → 永远返回 NO_MATCH；
 *  - pos 在第一条之前（片头）→ NO_MATCH；
 *  - pos 超过最后一条 end + 容错 → NO_MATCH；
 *  - 区间重叠（例如两条笔记相隔 1 秒，窗口 3 秒）→ 取 startMs 最大的那条（"最新的覆盖旧的"），
 *    这正是 upperBound - 1 的天然语义；
 *  - 相同 startMs 的多条 → upperBound 保证取到最后一条，行为稳定；
 *  - 用户往回拖进度条 → 缓存失效，走二分，结果正确。
 */
class TimelineMatcher(
    items: List<TimeRange>,
    /** 允许"提前命中"的时间（推荐 = 轮询间隔，补偿采样延迟） */
    private val leadToleranceMs: Long,
    /** 区间结束后仍然保持命中的时间（吸收字幕间隙，防闪烁） */
    private val trailToleranceMs: Long,
) {

    /** 一个时间区间。笔记用 start=end=positionMs 也可以，窗口由容错参数控制。 */
    data class TimeRange(val startMs: Long, val endMs: Long)

    // 用 LongArray 而不是 List<Long>：避免装箱，内存连续，二分时 CPU 缓存友好
    private val starts: LongArray
    private val ends: LongArray

    /** 上一次命中的下标，连续播放时大概率仍然命中它，O(1) 快速路径 */
    private var lastHit: Int = NO_MATCH

    init {
        // 防御式编程：调用方（Room ORDER BY）理论上已排好序，这里再校验一次，
        // 一旦未排序二分结果就是错的且很难排查 —— 宁可 O(n log n) 排一次，也别静默出错
        val sorted = if (isSortedByStart(items)) items else items.sortedBy { it.startMs }
        starts = LongArray(sorted.size) { sorted[it].startMs }
        ends = LongArray(sorted.size) { sorted[it].endMs }
    }

    val size: Int get() = starts.size

    /**
     * 根据播放位置找到"当前命中项"的下标；没有命中返回 [NO_MATCH]。
     * 下标与构造时传入（排序后）的列表一一对应。
     */
    fun match(positionMs: Long): Int {
        if (starts.isEmpty()) return NO_MATCH

        // ① 快速路径：上次命中的仍然有效，并且"下一条"还没到开始时间，直接返回
        val cached = lastHit
        if (cached != NO_MATCH && cached < starts.size && isHit(cached, positionMs)) {
            val next = cached + 1
            val nextStarted = next < starts.size && starts[next] <= positionMs + leadToleranceMs
            if (!nextStarted) return cached
        }

        // ② 二分：找"最后一个 startMs <= pos + lead"的下标
        //    = upperBound(pos + lead) - 1
        val candidate = upperBound(starts, positionMs + leadToleranceMs) - 1

        // ③ 窗口校验：候选项存在，并且 pos 没有超出它的 end + trail
        val result = if (candidate >= 0 && isHit(candidate, positionMs)) candidate else NO_MATCH
        lastHit = result
        return result
    }

    /**
     * 找"最后一个 startMs <= pos"的下标（不带容错），用于列表"自动滚动到最近位置"。
     * 例如当前没有命中任何字幕（在大段空白里），列表也应该停在最近的上一条附近。
     */
    fun floorIndex(positionMs: Long): Int = upperBound(starts, positionMs) - 1

    private fun isHit(index: Int, positionMs: Long): Boolean =
        starts[index] <= positionMs + leadToleranceMs && positionMs <= ends[index] + trailToleranceMs

    companion object {
        const val NO_MATCH = -1

        /**
         * 【二分查找模板】upperBound：返回第一个 > target 的元素下标（不存在则返回 size）。
         *
         * 为什么用 upperBound 而不是普通的"找相等"？
         *   - 播放位置几乎不可能正好等于某个 startMs，我们要的是"<= pos 的最后一个"，
         *     这就是 upperBound - 1，是区间查找的标准写法；
         *   - 有重复 startMs 时，upperBound - 1 稳定落在最后一个重复元素上。
         *
         * 写法要点（面试手写容易错的地方）：
         *   - 区间是左闭右开 [lo, hi)，循环条件 lo < hi；
         *   - mid = lo + (hi - lo) / 2 （ushr 1 也行），防止 lo + hi 溢出；
         *   - arr[mid] <= target 时答案在右边 → lo = mid + 1；否则 hi = mid。
         */
        fun upperBound(arr: LongArray, target: Long): Int {
            var lo = 0
            var hi = arr.size
            while (lo < hi) {
                val mid = lo + (hi - lo) / 2
                if (arr[mid] <= target) lo = mid + 1 else hi = mid
            }
            return lo
        }

        private fun isSortedByStart(items: List<TimeRange>): Boolean {
            for (i in 1 until items.size) if (items[i - 1].startMs > items[i].startMs) return false
            return true
        }
    }
}

/**
 * 容错参数集中定义，方便面试时说清楚"每个数字为什么是这个值"。
 */
object TimelineTolerance {
    /** 轮询间隔：200ms。比 16ms(逐帧) 省电得多，又比 1s 精细，人对字幕延迟的感知阈值约 100~200ms */
    const val POLL_INTERVAL_MS = 200L

    /** 字幕提前量 = 一个轮询周期，补偿"采样落后" */
    const val SUBTITLE_LEAD_MS = POLL_INTERVAL_MS

    /** 字幕尾部保持 300ms：常见字幕间隙 < 300ms，在间隙里不闪烁 */
    const val SUBTITLE_TRAIL_MS = 300L

    /** 笔记提前 500ms 高亮：用户通常在"讲到某点之后"才点记笔记，给一点提前量 */
    const val NOTE_LEAD_MS = 500L

    /** 笔记高亮持续 3s：笔记是一个时间点，需要一个可感知的展示窗口 */
    const val NOTE_HOLD_MS = 3_000L
}
