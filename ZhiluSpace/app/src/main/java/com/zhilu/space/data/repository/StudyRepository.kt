package com.zhilu.space.data.repository

import com.zhilu.space.data.local.dao.StudyDao
import com.zhilu.space.data.local.entity.StudyDailyEntity
import com.zhilu.space.study.StudyTimeRules
import com.zhilu.space.util.toDayKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.YearMonth

/**
 * 【Repository · 学习行为数据】有效学习时长的存储与统计（学习日历、打卡、近 7 天趋势）。
 *
 * 按"本地自然日"聚合存储（一天一行），而不是存每一次播放会话：
 *  - 日历/趋势图只需要按天的数据，聚合存储查询最简单；
 *  - 数据量恒定（一年 365 行），不会膨胀。
 * 取舍：丢失了"每次学了哪个视频"的明细，简历只要求时长与打卡，够用。
 */
class StudyRepository(private val studyDao: StudyDao) {

    suspend fun addValidMs(deltaMs: Long, date: LocalDate = LocalDate.now()) {
        studyDao.addValidMs(date.toDayKey(), deltaMs)
    }

    data class StudyStats(
        /** date(yyyy-MM-dd) → 当天有效毫秒 */
        val daily: Map<String, Long>,
        val todayMs: Long,
        val totalMs: Long,
        /** 连续打卡天数（今天没打卡时从昨天往前数，今天还有机会，不应该断签） */
        val streakDays: Int,
        val checkInDays: Int,
    )

    fun observeStats(today: LocalDate = LocalDate.now()): Flow<StudyStats> =
        studyDao.observeAll().map { list -> computeStats(list, today) }

    companion object {
        /** 纯函数，便于单测 */
        fun computeStats(list: List<StudyDailyEntity>, today: LocalDate): StudyStats {
            val daily = list.associate { it.date to it.validMs }
            fun checked(d: LocalDate) = (daily[d.toDayKey()] ?: 0L) >= StudyTimeRules.CHECK_IN_THRESHOLD_MS
            var cursor = if (checked(today)) today else today.minusDays(1)
            var streak = 0
            while (checked(cursor)) {
                streak++
                cursor = cursor.minusDays(1)
            }
            return StudyStats(
                daily = daily,
                todayMs = daily[today.toDayKey()] ?: 0L,
                totalMs = daily.values.sum(),
                streakDays = streak,
                checkInDays = daily.values.count { it >= StudyTimeRules.CHECK_IN_THRESHOLD_MS },
            )
        }

        fun monthDays(month: YearMonth): List<LocalDate> = (1..month.lengthOfMonth()).map { month.atDay(it) }
    }
}
