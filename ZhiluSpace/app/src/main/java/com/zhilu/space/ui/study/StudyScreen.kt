package com.zhilu.space.ui.study

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import coil.compose.AsyncImage
import com.zhilu.space.R
import com.zhilu.space.ui.components.*
import com.zhilu.space.ui.theme.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zhilu.space.data.repository.StudyRepository
import com.zhilu.space.study.StudyTimeRules
import com.zhilu.space.ui.appViewModel
import com.zhilu.space.ui.theme.HeatLevels
import com.zhilu.space.util.formatDuration
import com.zhilu.space.util.toDayKey
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.YearMonth

/**
 * 【UI · 学习日历】有效学习时长的可视化：今日/连续打卡/累计 + 月度热力日历 + 近 7 天柱状图。
 *
 * 不引入图表库：日历是 7 列网格、柱状图用 Canvas 画，代码量小、可控，也避免为一个页面增加依赖体积。
 */
class StudyViewModel(repo: StudyRepository) : ViewModel() {
    val stats: StateFlow<StudyRepository.StudyStats?> =
        repo.observeStats().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

@Composable
fun StudyScreen() {
    val vm = appViewModel { c -> StudyViewModel(c.studyRepository) }
    val stats by vm.stats.collectAsStateWithLifecycle()
    var month by remember { mutableStateOf(YearMonth.now()) }
    val s = stats
    if (s == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val checkedToday = s.todayMs >= StudyTimeRules.CHECK_IN_THRESHOLD_MS
    val remaining = ((StudyTimeRules.CHECK_IN_THRESHOLD_MS - s.todayMs).coerceAtLeast(0) + 999) / 1000

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        PageHeading("看见每一点进步", "不必着急，成长正在悄悄发生", "我的学习 / GROWTH")
        SoftPanel(Modifier.fillMaxWidth(), color = Mint) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("今日专注", style = MaterialTheme.typography.bodyMedium, color = Forest)
                    Spacer(Modifier.height(6.dp))
                    Text(formatDuration(s.todayMs), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Spacer(Modifier.height(10.dp))
                    TinyTag(if (checkedToday) "今日已打卡 ✓" else "再学 ${remaining} 秒，即可打卡", background = Color.White)
                }
                AsyncImage(model = R.drawable.illustration_plant, contentDescription = null,
                    modifier = Modifier.size(105.dp, 120.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard("连续打卡", "${s.streakDays} 天", Modifier.weight(1f))
            StatCard("累计学习", formatDuration(s.totalMs), Modifier.weight(1f))
            StatCard("打卡天数", "${s.checkInDays} 天", Modifier.weight(1f))
        }
        SectionHeading("学习足迹", "每天一点，积少成多")
        SoftPanel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { month = month.minusMonths(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上个月") }
                Text("${month.year} 年 ${month.monthValue} 月", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                IconButton(onClick = { month = month.plusMonths(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下个月") }
            }
            Spacer(Modifier.height(8.dp))
            CalendarGrid(month, s.daily)
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("少", fontSize = 10.sp, color = Muted)
                HeatLevels.forEach { Box(Modifier.padding(3.dp).size(10.dp).background(it, RoundedCornerShape(3.dp))) }
                Text("多", fontSize = 10.sp, color = Muted)
            }
        }
        SectionHeading("这一周的积累", "专注时长 / 分钟")
        SoftPanel(Modifier.fillMaxWidth()) { WeekBars(s.daily) }
        Text("播放时保持前台与亮屏，即可积累有效学习时长。每天学满 ${StudyTimeRules.CHECK_IN_THRESHOLD_MS / 60_000} 分钟自动打卡。",
            style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(vertical = 20.dp))
    }
}

@Composable
private fun StatCard(title: String, value: String, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 14.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = Muted)
            Spacer(Modifier.height(5.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

/** 月历：周一开头，前面用空格子补齐到当月 1 号所在的星期 */
@Composable
private fun CalendarGrid(month: YearMonth, daily: Map<String, Long>) {
    val days = StudyRepository.monthDays(month)
    val leading = month.atDay(1).dayOfWeek.value - 1 // 周一=1 → 0 个空格
    val cells: List<LocalDate?> = List(leading) { null } + days
    val today = LocalDate.now()
    Row(Modifier.fillMaxWidth()) {
        listOf("一", "二", "三", "四", "五", "六", "日").forEach {
            Text(it, Modifier.weight(1f), fontSize = 12.sp, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    cells.chunked(7).forEach { week ->
        Row(Modifier.fillMaxWidth()) {
            for (i in 0 until 7) {
                val date = week.getOrNull(i)
                Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp), contentAlignment = Alignment.Center) {
                    if (date != null) {
                        val ms = daily[date.toDayKey()] ?: 0L
                        Box(
                            Modifier.fillMaxSize().background(HeatLevels[heatLevel(ms)], RoundedCornerShape(8.dp))
                                .then(if (date == today) Modifier.border(1.5.dp, Forest, RoundedCornerShape(8.dp)) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${date.dayOfMonth}",
                                fontSize = 12.sp,
                                fontWeight = if (date == today) FontWeight.Bold else FontWeight.Normal,
                                color = if (heatLevel(ms) >= 3) Color.White else Color.DarkGray,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 热力等级：0 / <1 分钟(未打卡) / <10 / <30 / ≥30 分钟 */
private fun heatLevel(ms: Long): Int {
    val min = ms / 60_000.0
    return when {
        ms <= 0 -> 0
        ms < StudyTimeRules.CHECK_IN_THRESHOLD_MS -> 1
        min < 10 -> 2
        min < 30 -> 3
        else -> 4
    }
}

@Composable
private fun WeekBars(daily: Map<String, Long>) {
    val today = LocalDate.now()
    val days = (6 downTo 0).map { today.minusDays(it.toLong()) }
    val values = days.map { (daily[it.toDayKey()] ?: 0L) / 60_000f }
    val max = (values.maxOrNull() ?: 0f).coerceAtLeast(1f)
    val barColor = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(top = 8.dp)) {
        val slot = size.width / days.size
        val barW = slot * 0.5f
        values.forEachIndexed { i, v ->
            val h = size.height * (v / max)
            drawRoundRect(
                color = barColor,
                topLeft = Offset(i * slot + (slot - barW) / 2, size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(6f, 6f),
            )
        }
    }
    Row(Modifier.fillMaxWidth()) {
        days.forEachIndexed { i, d ->
            Text(
                "${d.monthValue}/${d.dayOfMonth}\n${"%.1f".format(values[i])}",
                Modifier.weight(1f), fontSize = 11.sp, color = Muted,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}
