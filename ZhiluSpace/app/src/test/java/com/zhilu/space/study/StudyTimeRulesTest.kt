package com.zhilu.space.study

import com.zhilu.space.data.local.entity.StudyDailyEntity
import com.zhilu.space.data.repository.StudyRepository
import com.zhilu.space.study.StudyTimeRules.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 学习时长防刷规则 + 打卡统计单测 */
class StudyTimeRulesTest {

    private fun judge(
        wall: Long = 1000, pos: Long = 1000, speed: Float = 1f,
        playing: Boolean = true, fg: Boolean = true, screen: Boolean = true,
    ) = StudyTimeRules.judge(wall, pos, speed, playing, fg, screen)

    @Test fun normalPlayback_isValid() {
        assertEquals(Verdict.Valid(1000), judge())
    }

    @Test fun eachConditionBlocks() {
        assertTrue(judge(playing = false) is Verdict.Invalid)
        assertTrue(judge(fg = false) is Verdict.Invalid)
        assertTrue(judge(screen = false) is Verdict.Invalid)
    }

    @Test fun stalledOrBackward_isInvalid() {
        assertTrue(judge(pos = 0) is Verdict.Invalid)
        assertTrue(judge(pos = -5000) is Verdict.Invalid)
    }

    @Test fun seekForward_isInvalid() {
        // 1 秒内进度前进了 60 秒 → 拖动进度条
        assertEquals(Verdict.Invalid("检测到拖动进度"), judge(pos = 60_000))
    }

    @Test fun doubleSpeed_countsWallClock() {
        // 2 倍速：1 秒墙钟前进 2 秒视频，合法，但只记 1 秒
        assertEquals(Verdict.Valid(1000), judge(pos = 2000, speed = 2f))
    }

    @Test fun longFreeze_isCapped() {
        // 进程被冻结 30 秒后恢复，最多补记 2 秒
        assertEquals(Verdict.Valid(2000), judge(wall = 30_000, pos = 30_000))
    }

    @Test fun streak_countsBackFromYesterdayIfTodayNotDone() {
        val today = LocalDate.of(2026, 11, 21)
        val min = StudyTimeRules.CHECK_IN_THRESHOLD_MS
        val list = listOf(
            StudyDailyEntity("2026-11-18", min),
            StudyDailyEntity("2026-11-19", min),
            StudyDailyEntity("2026-11-20", min * 3),
            StudyDailyEntity("2026-11-21", 10_000), // 今天还没达标，不应断签
        )
        val s = StudyRepository.computeStats(list, today)
        assertEquals(3, s.streakDays)
        assertEquals(3, s.checkInDays)
        assertEquals(10_000L, s.todayMs)
    }
}
