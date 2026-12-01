package com.zhilu.space.algorithm

import com.zhilu.space.algorithm.TimelineMatcher.Companion.NO_MATCH
import com.zhilu.space.algorithm.TimelineMatcher.TimeRange
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 时序匹配算法单测 —— 面试时可以直接讲"我用哪些用例验证了边界"。
 */
class TimelineMatcherTest {

    // 三条字幕：[1000,4000] 间隙200ms [4200,7000] 间隙800ms [7800,9000]
    private val cues = listOf(TimeRange(1000, 4000), TimeRange(4200, 7000), TimeRange(7800, 9000))
    private fun subtitleMatcher() = TimelineMatcher(cues, leadToleranceMs = 200, trailToleranceMs = 300)

    @Test fun upperBound_basic() {
        val arr = longArrayOf(10, 20, 20, 30)
        assertEquals(0, TimelineMatcher.upperBound(arr, 5))
        assertEquals(1, TimelineMatcher.upperBound(arr, 10))
        assertEquals(3, TimelineMatcher.upperBound(arr, 20)) // 重复元素：落在最后一个 20 之后
        assertEquals(4, TimelineMatcher.upperBound(arr, 99))
        assertEquals(0, TimelineMatcher.upperBound(LongArray(0), 1))
    }

    @Test fun emptyList_neverMatches() {
        assertEquals(NO_MATCH, TimelineMatcher(emptyList(), 200, 300).match(1000))
    }

    @Test fun beforeFirst_noMatch_butLeadToleranceHitsEarly() {
        val m = subtitleMatcher()
        assertEquals(NO_MATCH, m.match(500))
        assertEquals(0, m.match(850)) // 提前 150ms（<200ms 提前量）即命中
    }

    @Test fun insideRange_hits() {
        val m = subtitleMatcher()
        assertEquals(0, m.match(2000))
        assertEquals(1, m.match(5000))
        assertEquals(2, m.match(8000))
    }

    @Test fun smallGap_isAbsorbed_noFlicker() {
        val m = subtitleMatcher()
        // 4000~4200 的 200ms 间隙：4100 时下一条在提前量内，直接切到下一条，不会出现空白
        assertEquals(1, m.match(4100))
        // 4050：仍在第 0 条的尾部容错内，同时第 1 条也在提前量内 → 取最新的一条
        assertEquals(1, m.match(4050))
    }

    @Test fun bigGap_showsNothingAfterTolerance() {
        val m = subtitleMatcher()
        assertEquals(1, m.match(7250))        // 7000 + 300 容错内
        assertEquals(NO_MATCH, m.match(7400)) // 超出容错，且下一条 7800 不在 200ms 提前量内
        assertEquals(2, m.match(7650))        // 进入下一条提前量
    }

    @Test fun afterLast_noMatch() {
        val m = subtitleMatcher()
        assertEquals(2, m.match(9300))
        assertEquals(NO_MATCH, m.match(9301))
    }

    @Test fun seekBackward_cacheInvalidated() {
        val m = subtitleMatcher()
        assertEquals(2, m.match(8000))
        assertEquals(0, m.match(1500)) // 往回拖，快速路径失效，走二分仍正确
        assertEquals(0, m.match(1700)) // 快速路径命中
    }

    @Test fun unsortedInput_isSortedDefensively() {
        val m = TimelineMatcher(cues.reversed(), 200, 300)
        assertEquals(0, m.match(2000))
        assertEquals(2, m.match(8000))
    }

    @Test fun notes_pointWithHoldWindow_latestWins() {
        // 笔记是点：10s、11s、30s；提前 500ms，保持 3s
        val notes = listOf(10_000L, 11_000L, 30_000L).map { TimeRange(it, it) }
        val m = TimelineMatcher(notes, leadToleranceMs = 500, trailToleranceMs = 3_000)
        assertEquals(NO_MATCH, m.match(9_000))
        assertEquals(0, m.match(9_600))   // 提前 400ms
        assertEquals(1, m.match(11_500))  // 两条窗口重叠，取最新的
        assertEquals(1, m.match(14_000))  // 11s + 3s 保持
        assertEquals(NO_MATCH, m.match(14_001))
        assertEquals(2, m.match(31_000))
    }

    @Test fun floorIndex_forAutoScroll() {
        val m = subtitleMatcher()
        assertEquals(-1, m.floorIndex(0))
        assertEquals(1, m.floorIndex(7500)) // 空白区也能定位到最近的上一条
    }
}
