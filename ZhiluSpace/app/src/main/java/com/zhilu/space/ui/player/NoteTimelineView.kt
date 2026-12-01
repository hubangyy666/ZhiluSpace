package com.zhilu.space.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import com.zhilu.space.util.formatMs
import kotlin.math.abs
import kotlin.math.max

/**
 * 笔记时间轴：Canvas 自绘进度、滑块和笔记标记，独立于 Media3 自带的控制条。
 *
 * 时间 ↔ 坐标使用同一段有效轨道；拖动只改本地 previewMs，松手才回调一次 seek。
 * 播放器状态持续通过 AndroidView.update 输入，拖动期间不会覆盖手指的预览位置。
 * DOWN 先保留事件，超过 touchSlop 后锁定方向：横向独占，纵向交还父容器。
 */
class NoteTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {
    data class Marker(val id: Long, val positionMs: Long)

    var onSeekRequested: ((Long) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(101, 118, 109)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
    }
    private val track = RectF()
    private val forest = Color.rgb(32, 88, 77)
    private val markerColor = Color.rgb(189, 108, 83)
    private var trackY = 0f
    private var markerY = 0f
    private var labelBaseline = 0f
    private var durationMs = 0L
    private var positionMs = 0L
    private var markers: List<Marker> = emptyList()
    private var activeMarkerId: Long? = null
    private var previewMs: Long? = null
    private var downX = 0f
    private var downY = 0f
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var gesture = Gesture.NONE
    private enum class Gesture { NONE, PENDING, HORIZONTAL, VERTICAL }

    init {
        isClickable = true
        isFocusable = true
        isEnabled = false // 元数据尚未就绪时不允许定位
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "笔记时间轴"
    }

    /** 只在输入有变化时重绘；标记排序不放在每次 onDraw / 播放 tick 中。 */
    fun updateTimeline(positionMs: Long, durationMs: Long, markers: List<Marker>, activeMarkerId: Long?) {
        val duration = durationMs.coerceAtLeast(0L)
        val position = positionMs.coerceIn(0L, duration)
        val markersChanged = this.markers != markers
        if (this.positionMs == position && this.durationMs == duration &&
            !markersChanged && this.activeMarkerId == activeMarkerId
        ) return
        this.positionMs = position
        this.durationMs = duration
        if (markersChanged) this.markers = markers.sortedBy { it.positionMs }
        this.activeMarkerId = activeMarkerId
        isEnabled = duration > 0L
        if (!isEnabled) finishGesture()
        previewMs = previewMs?.coerceIn(0L, duration)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 时间标签随系统字号增长；轨道和标记保持 dp 尺寸。
        val desiredHeight = labelPaint.fontSpacing + dp(48f) + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(dp(320f).toInt() + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(desiredHeight.toInt(), heightMeasureSpec),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val left = paddingLeft + dp(12f)
        val right = max(left, w - paddingRight - dp(12f))
        labelBaseline = paddingTop - labelPaint.fontMetrics.ascent
        trackY = paddingTop + labelPaint.fontSpacing + dp(16f)
        markerY = trackY + dp(16f)
        track.set(left, trackY - dp(2f), right, trackY + dp(2f))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val shown = previewMs ?: positionMs
        labelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("笔记时间轴 · ${markers.size}", track.left, labelBaseline, labelPaint)
        labelPaint.textAlign = Paint.Align.RIGHT
        val total = if (durationMs > 0L) formatMs(durationMs) else "--:--"
        canvas.drawText("${if (previewMs != null) "定位 " else ""}${formatMs(shown)} / $total",
            track.right, labelBaseline, labelPaint)

        paint.color = Color.rgb(228, 233, 224)
        canvas.drawRoundRect(track, dp(2f), dp(2f), paint)
        if (durationMs <= 0L || track.width() <= 0f) return
        val progressX = timeToX(shown)
        paint.color = forest
        canvas.drawRect(track.left, track.top, progressX, track.bottom, paint)
        for (marker in markers) {
            if (marker.positionMs !in 0L..durationMs) continue
            val x = timeToX(marker.positionMs)
            val active = marker.id == activeMarkerId
            paint.color = if (active) forest else markerColor
            paint.strokeWidth = dp(1f)
            canvas.drawLine(x, trackY + dp(5f), x, markerY - dp(5f), paint)
            if (active) {
                paint.alpha = 35
                canvas.drawCircle(x, markerY, dp(9f), paint)
                paint.alpha = 255
            }
            canvas.drawCircle(x, markerY, dp(if (active) 5f else 4f), paint)
        }
        paint.color = forest
        canvas.drawCircle(progressX, trackY, dp(if (previewMs != null) 8f else 6f), paint)
        if (isFocused) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.5f)
            canvas.drawRoundRect(track.left - dp(9f), trackY - dp(12f),
                track.right + dp(9f), markerY + dp(11f), dp(8f), dp(8f), paint)
            paint.style = Paint.Style.FILL
        }
    }

    private fun timeToX(timeMs: Long): Float =
        track.left + (timeMs.toDouble() / durationMs * track.width()).toFloat()

    private fun xToTime(x: Float): Long =
        (((x - track.left) / track.width()).coerceIn(0f, 1f).toDouble() * durationMs)
            .toLong().coerceIn(0L, durationMs)

    private fun markerAt(x: Float, y: Float): Marker? {
        if (abs(y - markerY) > dp(12f)) return null
        return markers.asSequence().filter { it.positionMs in 0L..durationMs }
            .minByOrNull { abs(timeToX(it.positionMs) - x) }
            ?.takeIf { abs(timeToX(it.positionMs) - x) <= dp(12f) }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || durationMs <= 0L || track.width() <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.y < trackY - dp(14f) || event.y > markerY + dp(14f)) return false
                downX = event.x
                downY = event.y
                pointerId = event.getPointerId(0)
                gesture = Gesture.PENDING
                isPressed = true
                // 确保先由自己判断方向；纵向确认后立即解除，不永久抢父容器滚动。
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index < 0 || gesture == Gesture.NONE) return false
                val x = event.getX(index)
                val dx = abs(x - downX)
                val dy = abs(event.getY(index) - downY)
                if (gesture == Gesture.PENDING && max(dx, dy) > touchSlop) {
                    gesture = if (dx > dy) Gesture.HORIZONTAL else Gesture.VERTICAL
                    if (gesture == Gesture.VERTICAL) {
                        isPressed = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                if (gesture == Gesture.HORIZONTAL) {
                    previewMs = xToTime(x)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (gesture == Gesture.NONE) return false
                val target = when (gesture) {
                    Gesture.PENDING -> markerAt(event.x, event.y)?.positionMs ?: xToTime(event.x)
                    Gesture.HORIZONTAL -> xToTime(event.x)
                    else -> null
                }
                val click = gesture == Gesture.PENDING
                finishGesture()
                if (click) performClick()
                target?.let(::requestSeek)
                return true
            }
            // 多指一律取消本次预览，避免活跃手指切换后进度突然跳变。
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                finishGesture()
                return true
            }
        }
        return false
    }

    private fun requestSeek(targetMs: Long) {
        positionMs = targetMs.coerceIn(0L, durationMs)
        invalidate()
        onSeekRequested?.invoke(positionMs)
    }

    private fun finishGesture() {
        parent?.requestDisallowInterceptTouchEvent(false)
        gesture = Gesture.NONE
        pointerId = MotionEvent.INVALID_POINTER_ID
        previewMs = null
        isPressed = false
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isEnabled) return super.onKeyDown(keyCode, event)
        val target = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> positionMs - 10_000L
            KeyEvent.KEYCODE_DPAD_RIGHT -> positionMs + 10_000L
            KeyEvent.KEYCODE_MOVE_HOME -> 0L
            KeyEvent.KEYCODE_MOVE_END -> durationMs
            else -> return super.onKeyDown(keyCode, event)
        }
        requestSeek(target)
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        info.text = "${formatMs(positionMs)} / ${formatMs(durationMs)}，${markers.count { it.positionMs in 0L..durationMs }} 条笔记"
        if (!isEnabled) return
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, durationMs.toFloat(), positionMs.toFloat(),
        )
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (isEnabled) {
            val target = when (action) {
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                    if (arguments?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) != true) return false
                    val value = arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)
                    if (!value.isFinite()) return false
                    value.toLong()
                }
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> positionMs + 10_000L
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> positionMs - 10_000L
                else -> return super.performAccessibilityAction(action, arguments)
            }
            requestSeek(target)
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onDetachedFromWindow() {
        finishGesture()
        super.onDetachedFromWindow()
    }

    /** AndroidView.onRelease 清理引用；不持有播放器、协程或 ViewModel。 */
    fun release() {
        finishGesture()
        onSeekRequested = null
    }
}
