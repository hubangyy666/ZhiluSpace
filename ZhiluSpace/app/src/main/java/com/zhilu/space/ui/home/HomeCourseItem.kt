package com.zhilu.space.ui.home

import com.zhilu.space.data.local.entity.VideoEntity
import com.zhilu.space.util.formatMs

/** 只携带卡片展示字段，更新时间等非展示字段不参与卡片输入比较。 */
data class HomeCourseItem(
    val id: String,
    val title: String,
    val authorLine: String,
    val badge: String,
    val duration: String,
    val isStructure: Boolean,
)

internal fun VideoEntity.toHomeCourseItem(): HomeCourseItem {
    val lesson = id.takeLast(2).toIntOrNull()
    return HomeCourseItem(
        id = id,
        title = title.substringAfter("讲：", title),
        authorLine = "$author · 第${lesson ?: 1}讲",
        badge = if (id.startsWith("mit_")) "公开课 · 英文字幕" else "学习分享",
        duration = formatMs(durationMs),
        isStructure = when (lesson) { 2, 4, 6, 7, 8 -> true; else -> false },
    )
}
