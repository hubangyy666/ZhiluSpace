package com.zhilu.space.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zhilu.space.MainActivity
import com.zhilu.space.ZhiluApp
import com.zhilu.space.ui.player.NoteTimeline
import com.zhilu.space.ui.player.NoteTimelineView
import com.zhilu.space.ui.player.PlayerViewModel
import com.zhilu.space.ui.theme.ZhiluTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** 真实 Android View 事件分发 + Compose 桥接测试，不启动其他 benchmark 用例。 */
@RunWith(AndroidJUnit4::class)
class NoteTimelineViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val duration = 100_000L

    private fun <T> main(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private class Host(context: Context) : FrameLayout(context) {
        val interceptRequests = mutableListOf<Boolean>()
        var verticalIntercepts = 0
        private var downY = 0f
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            interceptRequests += disallowIntercept
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) downY = ev.y
            if (ev.actionMasked == MotionEvent.ACTION_MOVE && abs(ev.y - downY) > 20) {
                verticalIntercepts++
                return true
            }
            return false
        }
        override fun onTouchEvent(event: MotionEvent) = true
    }

    private inner class Fixture {
        val seeks = mutableListOf<Long>()
        val host = Host(context)
        val view = NoteTimelineView(context).apply { onSeekRequested = { seeks += it } }
        val scale = context.resources.displayMetrics.density
        val markers = listOf(NoteTimelineView.Marker(1, 23_456), NoteTimelineView.Marker(2, 80_000))
        init {
            host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            view.updateTimeline(10_000, duration, markers, null)
            resize(360)
        }
        fun resize(widthDp: Int) {
            host.measure(View.MeasureSpec.makeMeasureSpec((widthDp * scale).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((200 * scale).toInt(), View.MeasureSpec.AT_MOST))
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        }
        fun x(fraction: Float) = 12 * scale + fraction * (view.width - 24 * scale)
        val trackY get() = view.height - 32 * scale
        val markerY get() = trackY + 16 * scale
        fun event(action: Int, x: Float, y: Float = trackY): Boolean {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            return try { host.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun click(x: Float, y: Float = trackY) {
            event(MotionEvent.ACTION_DOWN, x, y)
            event(MotionEvent.ACTION_UP, x, y)
        }
        fun pixelAt(fraction: Float): Int {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return bitmap.getPixel(x(fraction).toInt(), trackY.toInt()).also { bitmap.recycle() }
        }
    }

    @Test fun markerTap_usesExactTimestamp_afterResizeAndDataChanges() = main {
        val f = Fixture()
        // 偏离圆点中心但仍在命中半径内：必须取原始时间戳，而非按坐标换算。
        f.click(f.x(.23456f) + 6 * f.scale, f.markerY)
        assertEquals(listOf(23_456L), f.seeks)
        f.resize(600)
        f.click(f.x(.8f) - 6 * f.scale, f.markerY)
        assertEquals(80_000L, f.seeks.last())
        // 删除旧标记后，同一坐标按普通轨道定位；新标记立即可点击。
        f.view.updateTimeline(0, duration, listOf(NoteTimelineView.Marker(3, 50_000)), 3)
        f.click(f.x(.5f) + 6 * f.scale, f.markerY)
        assertEquals(50_000L, f.seeks.last())
        f.click(f.x(.23456f) + 6 * f.scale, f.markerY)
        assertTrue("已删除的标记不应再吸附点击", f.seeks.last() > 23_956L)
    }

    @Test fun dragging_previewsWithoutSeeking_andPlaybackUpdatesDoNotOverwritePreview() = main {
        val f = Fixture()
        f.event(MotionEvent.ACTION_DOWN, f.x(.1f))
        f.event(MotionEvent.ACTION_MOVE, f.x(.8f))
        assertTrue(f.seeks.isEmpty())
        f.view.updateTimeline(15_000, duration, f.markers, null)
        assertEquals(Color.rgb(32, 88, 77), f.pixelAt(.6f))
        f.event(MotionEvent.ACTION_UP, f.x(.8f))
        assertEquals(1, f.seeks.size)
        assertTrue(abs(f.seeks.single() - 80_000L) < 5)
        assertFalse(f.host.interceptRequests.last())
        assertEquals(0, f.host.verticalIntercepts)
    }

    @Test fun draggingOutsideTrack_clampsToBothEnds() = main {
        val f = Fixture()
        for (end in listOf(-100f, f.view.width + 100f)) {
            f.event(MotionEvent.ACTION_DOWN, f.x(.5f))
            f.event(MotionEvent.ACTION_MOVE, end)
            f.event(MotionEvent.ACTION_UP, end)
        }
        assertEquals(listOf(0L, duration), f.seeks)
    }

    @Test fun verticalSwipe_returnsInterceptionToParent_withoutSeeking() = main {
        val f = Fixture()
        f.event(MotionEvent.ACTION_DOWN, f.x(.5f))
        f.event(MotionEvent.ACTION_MOVE, f.x(.5f), f.trackY + 30 * f.scale)
        assertFalse(f.host.interceptRequests.last())
        f.event(MotionEvent.ACTION_MOVE, f.x(.5f), f.trackY + 40 * f.scale)
        f.event(MotionEvent.ACTION_UP, f.x(.5f), f.trackY + 40 * f.scale)
        assertTrue(f.host.verticalIntercepts > 0)
        assertTrue(f.seeks.isEmpty())
    }

    @Test fun cancelAndRelease_discardPreview_withoutSeeking() = main {
        val f = Fixture()
        f.event(MotionEvent.ACTION_DOWN, f.x(.1f))
        f.event(MotionEvent.ACTION_MOVE, f.x(.8f))
        f.event(MotionEvent.ACTION_CANCEL, f.x(.8f))
        assertTrue(f.seeks.isEmpty())
        assertEquals(Color.rgb(228, 233, 224), f.pixelAt(.6f))
        f.view.release()
        f.click(f.x(.5f))
        assertTrue(f.seeks.isEmpty())
        assertFalse(f.host.interceptRequests.last())
    }

    @Test fun secondPointer_cancelsGesture_withoutAccidentalCommit() = main {
        val f = Fixture()
        f.event(MotionEvent.ACTION_DOWN, f.x(.1f))
        f.event(MotionEvent.ACTION_MOVE, f.x(.8f))
        val properties = Array(2) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coordinates = Array(2) { index -> MotionEvent.PointerCoords().apply { x = f.x(.8f) + index * 10; y = f.trackY; pressure = 1f; size = 1f } }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, properties, coordinates, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { f.host.dispatchTouchEvent(event) } finally { event.recycle() }
        f.event(MotionEvent.ACTION_UP, f.x(.8f))
        assertTrue(f.seeks.isEmpty())
        assertFalse(f.host.interceptRequests.last())
    }

    @Test fun unknownDurationAndTooNarrowLayout_ignoreTouchSafely() = main {
        val f = Fixture()
        f.view.updateTimeline(0, 0, f.markers, null)
        f.click(f.x(.5f))
        assertFalse(f.view.isEnabled)
        assertTrue(f.seeks.isEmpty())
        f.view.updateTimeline(0, duration, f.markers, null)
        f.resize(10)
        f.click(5f)
        assertTrue(f.seeks.isEmpty())
    }

    @Test fun accessibility_seeksAndClamps_andRejectsInvalidValues() = main {
        val f = Fixture()
        val info = AccessibilityNodeInfo.obtain()
        try {
            f.view.onInitializeAccessibilityNodeInfo(info)
            assertEquals("android.widget.SeekBar", info.className.toString())
            assertEquals(duration.toFloat(), info.rangeInfo.max)
            assertTrue(info.text.contains("2 条笔记"))
        } finally { info.recycle() }
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 150_000f) }
        assertTrue(f.view.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
        assertEquals(duration, f.seeks.single())
        args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN)
        assertFalse(f.view.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
        assertEquals(1, f.seeks.size)
    }

    @Test fun timelineSeek_preservesPausedAndPlayingIntent() = main {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = PlayerViewModel(
                (context.applicationContext as ZhiluApp).container,
                SavedStateHandle(mapOf("videoId" to "mit_6_006_01")),
            ) as T
        }
        try {
            val vm = ViewModelProvider(store, factory)[PlayerViewModel::class.java]
            vm.playerManager.pause()
            vm.seekFromTimeline(20_000)
            assertFalse(vm.playerManager.player.playWhenReady)
            vm.playerManager.play()
            vm.seekFromTimeline(40_000)
            assertTrue(vm.playerManager.player.playWhenReady)
        } finally { store.clear() }
    }

    @Test fun composeAndroidView_updatesExistingView_andReleasesCallback() {
        val position = mutableStateOf(10_000L)
        val markers = mutableStateOf(listOf(NoteTimelineView.Marker(1, 23_456)))
        val seeks = mutableListOf<Long>()
        val recomposed = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var nativeView: NoteTimelineView? = null
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        ZhiluTheme {
                            val shownPosition = position.value
                            NoteTimeline(shownPosition, duration, markers.value, null, onSeek = { seeks += it })
                            // waitForIdleSync 只等待消息队列空闲，不保证下一帧的重组已执行。
                            SideEffect { if (shownPosition == 40_000L) recomposed.countDown() }
                        }
                    }
                })
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                nativeView = findTimeline(activity.window.decorView)
                assertNotNull(nativeView)
                position.value = 40_000L
                markers.value = listOf(NoteTimelineView.Marker(2, 70_000))
            }
            assertTrue("Compose 未完成状态更新", recomposed.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val view = findTimeline(activity.window.decorView)!!
                assertSame(nativeView, view)
                val info = AccessibilityNodeInfo.obtain()
                try {
                    view.onInitializeAccessibilityNodeInfo(info)
                    assertEquals(40_000f, info.rangeInfo.current)
                } finally { info.recycle() }
                view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
                assertEquals(listOf(50_000L), seeks)
                activity.setContentView(FrameLayout(activity))
            }
            instrumentation.waitForIdleSync()
            main { assertNull(nativeView!!.onSeekRequested) }
        }
    }

    private fun findTimeline(view: View): NoteTimelineView? {
        if (view is NoteTimelineView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findTimeline(view.getChildAt(index))?.let { return it }
        }
        return null
    }
}
