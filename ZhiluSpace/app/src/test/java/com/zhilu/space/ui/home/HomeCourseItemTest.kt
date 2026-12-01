package com.zhilu.space.ui.home

import com.zhilu.space.data.local.entity.VideoEntity
import org.junit.Assert.*
import org.junit.Test

class HomeCourseItemTest {
    private val video = VideoEntity("mit_6_006_02", "第2讲：数据结构", "MIT", "介绍", "https://example.test/video", 3_723_000, 0, 1)

    @Test fun formatsTheSameDisplayedFields() {
        val item = video.toHomeCourseItem()
        assertEquals("数据结构", item.title)
        assertEquals("MIT · 第2讲", item.authorLine)
        assertEquals("1:02:03", item.duration)
        assertEquals("公开课 · 英文字幕", item.badge)
        assertTrue(item.isStructure)
    }

    @Test fun nonVisualRefreshDoesNotChangeCardInputsButVisibleEditsDo() {
        assertEquals(video.toHomeCourseItem(), video.copy(updatedAt = 99, commentCount = 100,
            description = "新介绍", videoUrl = "https://example.test/new").toHomeCourseItem())
        assertNotEquals(video.toHomeCourseItem(), video.copy(title = "新标题").toHomeCourseItem())
        assertNotEquals(video.toHomeCourseItem(), video.copy(durationMs = 5000).toHomeCourseItem())
        assertNotEquals(video.toHomeCourseItem(), video.copy(author = "新作者").toHomeCourseItem())
    }

    @Test fun uploadedCourseKeepsTitleAndExistingFallbacks() {
        val item = video.copy(id = "upload_xyz", title = "自己的课程", durationMs = -1).toHomeCourseItem()
        assertEquals("自己的课程", item.title)
        assertEquals("学习分享", item.badge)
        assertEquals("MIT · 第1讲", item.authorLine)
        assertEquals("00:00", item.duration)
        assertFalse(item.isStructure)
    }
}
