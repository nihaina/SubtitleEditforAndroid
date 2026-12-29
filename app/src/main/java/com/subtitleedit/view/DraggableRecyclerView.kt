package com.subtitleedit.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.subtitleedit.ui.components.AppScrollbarStyle
import kotlin.math.roundToInt

/**
 * 带可拖拽滚动条的 RecyclerView。
 *
 * 与 DraggableScrollView 逻辑一致，区别：
 * - RecyclerView 有公开的 stopScroll()，无需反射
 * - RecyclerView 的 onDraw canvas 是视口坐标系，无需加 scrollY 补偿
 */
open class DraggableRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    private val density          = context.resources.displayMetrics.density
    private val thumbWidthPx     = AppScrollbarStyle.ThumbWidth * density
    private val thumbMarginPx    = AppScrollbarStyle.EdgeMargin * density
    private val touchZonePx      = AppScrollbarStyle.TouchWidth * density
    internal var thumbTouchExclusion: ((row: View) -> View?)? = null
    private val exclusionBounds = Rect()
    private val thumbMinHeightPx = AppScrollbarStyle.MinThumbHeight * density

    /** Use a stable drag handle when visible-row counts cannot describe the content height. */
    protected open val useFixedSizeScrollThumb: Boolean
        get() = false

    /** Custom metrics affect only this view's drawn/dragged thumb, not RecyclerView scrolling. */
    protected data class ScrollThumbMetrics(val range: Long, val extent: Int, val offset: Long)

    protected open fun computeScrollThumbMetrics(): ScrollThumbMetrics = ScrollThumbMetrics(
        computeVerticalScrollRange().toLong(),
        computeVerticalScrollExtent(),
        computeVerticalScrollOffset().toLong()
    )

    /** Return true when a subclass has applied its own thumb-to-content mapping. */
    protected open fun scrollToThumbRatio(ratio: Float): Boolean = false

    protected open fun onScrollThumbDragStateChanged(dragging: Boolean) = Unit

    private data class ThumbGeometry(
        val trackTop: Float,
        val trackHeight: Float,
        val thumbHeight: Float,
        val thumbTop: Float,
        val scrollRange: Float,
        val scrollExtent: Float
    ) {
        val maxThumbTop: Float
            get() = (trackHeight - thumbHeight).coerceAtLeast(0f)

        fun hasScrollRange(): Boolean = scrollRange > scrollExtent && maxThumbTop > 0f
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AppScrollbarStyle.ThumbColorArgb
    }
    private val thumbRect   = RectF()
    private val thumbRadius = thumbWidthPx / 2f

    private var thumbAlpha: Int = 0
        set(value) {
            field = value.coerceIn(0, 255)
            thumbPaint.alpha = field
            invalidate()
        }

    private var isDraggingThumb = false
    private var dragOffsetY     = 0f
    private var dragLastY        = 0f
    private var dragGeometry: ThumbGeometry? = null
    private var dragThumbTop: Float? = null
    private var pendingScrollRatio: Float? = null
    private var scrollFramePosted = false
    private var lastThumbAdapterPosition = RecyclerView.NO_POSITION
    private var lastThumbAdapterOffset = 0
    private var thumbDragScrollRangeItems = 0f
    private var thumbDragPositionCorrection = 0f
    private var thumbDragItemOffset = 0

    // 高频 MOVE 事件只保留最后一个目标位置，每帧最多触发一次 RecyclerView 布局。
    private val applyPendingScrollRunnable = Runnable {
        scrollFramePosted = false
        applyPendingThumbScroll()
    }

    // 淡出动画
    private var fadeStartTime  = 0L
    private var fadeStartAlpha = 0

    private val fadeRunnable = object : Runnable {
        override fun run() {
            val elapsed  = System.currentTimeMillis() - fadeStartTime
            val fraction = (elapsed.toFloat() / AppScrollbarStyle.FadeDurationMs).coerceIn(0f, 1f)
            thumbAlpha   = (fadeStartAlpha * (1f - fraction)).toInt()
            if (fraction < 1f) postDelayed(this, 16)
        }
    }

    private val startFadeRunnable = Runnable {
        fadeStartTime  = System.currentTimeMillis()
        fadeStartAlpha = thumbAlpha
        post(fadeRunnable)
    }

    // ──────────────────────────────────────────────
    // 触摸事件
    // ──────────────────────────────────────────────

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
            isInThumbTouchZone(ev.x, ev.y) && canDragThumb()) {
            stopScroll()   // RecyclerView 公开方法，直接调用
            return true
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {

            MotionEvent.ACTION_DOWN -> {
                if (isInThumbTouchZone(ev.x, ev.y) && canDragThumb()) {
                    stopScroll()
                    // Treat every DOWN as a fresh drag transaction. In particular, discard a
                    // coalesced MOVE target left by an interrupted gesture before the new finger
                    // position is sampled.
                    removeCallbacks(applyPendingScrollRunnable)
                    scrollFramePosted = false
                    pendingScrollRatio = null
                    lastThumbAdapterPosition = RecyclerView.NO_POSITION
                    thumbDragPositionCorrection = 0f
                    // A previous drag may have left LinearLayoutManager with a pending
                    // scrollToPositionWithOffset request. Reconcile it to the currently visible
                    // row before taking the new drag anchor, otherwise that old request can be
                    // consumed after the new finger movement and make the viewport jump back.
                    cancelPendingLinearLayoutScroll()
                    val geometry = calculateThumbGeometry()
                    isDraggingThumb = true
                    dragLastY = ev.y
                    dragGeometry = geometry
                    // Insets may have changed after the last draw but before this DOWN event.
                    // Anchor to the thumb the user actually sees when available; the next MOVE
                    // will re-anchor if the new layout geometry has become active.
                    val drawnThumbTop = if (!thumbRect.isEmpty()) {
                        thumbRect.top
                    } else {
                        geometry.trackTop + geometry.thumbTop
                    }
                    dragOffsetY = ev.y - drawnThumbTop
                    dragThumbTop = (drawnThumbTop - geometry.trackTop)
                        .coerceIn(0f, geometry.maxThumbTop)
                    captureThumbDragAnchor(geometry)
                    onScrollThumbDragStateChanged(true)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    showThumb()
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDraggingThumb) {
                    // 数据刷新后列表可能已经不再可滚动，立即结束旧滑块的拖拽状态。
                    if (!canDragThumb()) {
                        finishThumbDrag()
                        return true
                    }

                    val geometry = calculateThumbGeometry()
                    val previousGeometry = dragGeometry
                    if (previousGeometry == null || !sameTrackGeometry(previousGeometry, geometry)) {
                        // Insets/layout changes (most commonly an IME hide) can alter the
                        // RecyclerView track between two MOVE events. Re-anchor to the thumb that
                        // is actually visible at the last finger position before mapping the new
                        // event, otherwise the drag appears vertically offset.
                        dragOffsetY = dragLastY - geometry.trackTop - geometry.thumbTop
                        dragGeometry = geometry
                        dragThumbTop = geometry.thumbTop
                        captureThumbDragAnchor(geometry)
                        onScrollThumbDragStateChanged(true)
                    }
                    // Keep the scroll-range snapshot captured at the start of this track
                    // geometry. LinearLayoutManager estimates pixel ranges from currently
                    // visible rows; source rows can wrap to different heights, so those values
                    // change while scrolling. Recomputing the mapping from every estimate lets a
                    // quick down/up drag feed an older ratio back into a subsequent slow drag.
                    val mappingGeometry = dragGeometry ?: geometry
                    val targetThumbTop = (ev.y - mappingGeometry.trackTop - dragOffsetY)
                        .coerceIn(0f, mappingGeometry.maxThumbTop)
                    val maxScroll      = mappingGeometry.scrollRange - mappingGeometry.scrollExtent
                    if (mappingGeometry.maxThumbTop > 0f && maxScroll > 0f) {
                        val ratio     = targetThumbTop / mappingGeometry.maxThumbTop
                        // The handle follows the pointer in pixels. RecyclerView's rounded
                        // item offsets and changing visible-row estimates must not feed back
                        // into its position while the finger is still down.
                        dragThumbTop = targetThumbTop
                        invalidate()
                        enqueueThumbScroll(ratio)
                    }
                    dragLastY = ev.y
                    showThumb()
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDraggingThumb) {
                    applyPendingThumbScroll()
                    finishThumbDrag()
                    return true
                }
            }
        }
        return super.onTouchEvent(ev)
    }

    // ──────────────────────────────────────────────
    // 滚动变化 → 显示滚动条
    // ──────────────────────────────────────────────

    override fun onScrolled(dx: Int, dy: Int) {
        super.onScrolled(dx, dy)
        if (dy != 0) showThumb()
    }

    private fun showThumb() {
        removeCallbacks(startFadeRunnable)
        removeCallbacks(fadeRunnable)
        if (isDraggingThumb && thumbAlpha == AppScrollbarStyle.VisibleAlpha) return
        thumbAlpha = AppScrollbarStyle.VisibleAlpha
        if (!isDraggingThumb) {
            postDelayed(startFadeRunnable, AppScrollbarStyle.FadeDelayMs)
        }
    }

    fun showDragThumb() {
        if (canDragThumb()) showThumb()
    }

    private fun scheduleFadeOut() {
        removeCallbacks(startFadeRunnable)
        removeCallbacks(fadeRunnable)
        postDelayed(startFadeRunnable, AppScrollbarStyle.FadeDelayMs)
    }

    // ──────────────────────────────────────────────
    // 自绘滚动条
    // ──────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
    }

    /** Draw after RecyclerView children so full-width rows cannot cover the thumb. */
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        drawThumb(canvas)
    }

    private fun drawThumb(canvas: Canvas) {
        if (thumbAlpha <= 0) {
            thumbRect.setEmpty()
            return
        }

        val geometry = calculateThumbGeometry()
        if (!geometry.hasScrollRange()) {
            thumbRect.setEmpty()
            return
        }
        // 贴 View 真正右边缘，忽略 padding，保证滚动条在屏幕最右侧
        val left  = width - thumbMarginPx - thumbWidthPx
        val right = left + thumbWidthPx
        val top    = geometry.trackTop + geometry.thumbTop
        val bottom = top + geometry.thumbHeight

        thumbRect.set(left, top, right, bottom)
        canvas.drawRoundRect(thumbRect, thumbRadius, thumbRadius, thumbPaint)
    }

    // ──────────────────────────────────────────────
    // 辅助计算
    // ──────────────────────────────────────────────

    private fun isInThumbTouchZone(x: Float, y: Float): Boolean {
        if (x < width - touchZonePx) return false
        val geometry = calculateThumbGeometry()
        if (!geometry.hasScrollRange()) return false
        val thumbTop = geometry.trackTop + geometry.thumbTop
        if (y < thumbTop || y > thumbTop + geometry.thumbHeight) return false
        // Keep the thumb and its outer margin draggable even while it is faded out.
        // The expanded touch target must yield to the row's own actions.
        val exclusion = thumbTouchExclusion ?: return true
        if (x >= width - thumbMarginPx - thumbWidthPx) return true
        val row = findChildViewUnder(x, y) ?: return true
        val target = exclusion(row) ?: return true
        target.getDrawingRect(exclusionBounds)
        offsetDescendantRectToMyCoords(target, exclusionBounds)
        return !exclusionBounds.contains(x.toInt(), y.toInt())
    }

    private fun canDragThumb(): Boolean =
        calculateThumbGeometry().hasScrollRange()

    private fun enqueueThumbScroll(targetRatio: Float) {
        pendingScrollRatio = targetRatio
        if (!scrollFramePosted) {
            scrollFramePosted = true
            postOnAnimation(applyPendingScrollRunnable)
        }
    }

    private fun applyPendingThumbScroll() {
        val targetRatio = pendingScrollRatio ?: return
        pendingScrollRatio = null
        if (!isDraggingThumb || !canDragThumb()) return
        if (scrollToThumbRatio(targetRatio)) return

        val linearLayoutManager = layoutManager as? LinearLayoutManager
        val itemCount = adapter?.itemCount ?: 0
        if (linearLayoutManager != null && itemCount > 0) {
            // Use the scrollable range, not itemCount - 1: the viewport already contains
            // several rows. Using all rows magnifies movement by N / (N - visibleRows).
            val targetItem = (targetRatio * thumbDragScrollRangeItems +
                thumbDragPositionCorrection).coerceIn(0f, (itemCount - 1).toFloat())
            val targetPosition = when {
                targetRatio <= 0f -> 0
                targetRatio >= 1f -> itemCount - 1
                else -> targetItem.roundToInt()
            }
            val targetOffset = if (targetRatio <= 0f || targetRatio >= 1f) {
                0
            } else {
                thumbDragItemOffset
            }
            if (targetPosition != lastThumbAdapterPosition || targetOffset != lastThumbAdapterOffset) {
                linearLayoutManager.scrollToPositionWithOffset(targetPosition, targetOffset)
                lastThumbAdapterPosition = targetPosition
                lastThumbAdapterOffset = targetOffset
            }
        } else {
            val maxScroll = computeVerticalScrollRange() - computeVerticalScrollExtent()
            val delta = (targetRatio * maxScroll).toInt() - computeVerticalScrollOffset()
            if (delta != 0) scrollBy(0, delta)
        }
    }

    private fun finishThumbDrag() {
        isDraggingThumb = false
        onScrollThumbDragStateChanged(false)
        dragGeometry = null
        dragThumbTop = null
        pendingScrollRatio = null
        lastThumbAdapterPosition = RecyclerView.NO_POSITION
        thumbDragPositionCorrection = 0f
        if (scrollFramePosted) {
            removeCallbacks(applyPendingScrollRunnable)
            scrollFramePosted = false
        }
        parent?.requestDisallowInterceptTouchEvent(false)
        scheduleFadeOut()
    }

    private fun captureThumbDragAnchor(geometry: ThumbGeometry) {
        val linearLayoutManager = layoutManager as? LinearLayoutManager ?: return
        val itemCount = adapter?.itemCount ?: return
        if (itemCount <= 0) return

        lastThumbAdapterPosition = RecyclerView.NO_POSITION

        thumbDragScrollRangeItems = if (geometry.scrollRange > 0f) {
            itemCount * (1f - geometry.scrollExtent / geometry.scrollRange)
        } else {
            0f
        }
        val currentRatio = if (geometry.maxThumbTop > 0f) {
            (dragThumbTop ?: geometry.thumbTop) / geometry.maxThumbTop
        } else {
            0f
        }
        val firstVisiblePosition = linearLayoutManager.findFirstVisibleItemPosition()
        if (firstVisiblePosition != RecyclerView.NO_POSITION) {
            val child = linearLayoutManager.findViewByPosition(firstVisiblePosition) ?: return
            thumbDragPositionCorrection = firstVisiblePosition - currentRatio * thumbDragScrollRangeItems
            // Grabbing the thumb must preserve the partially visible row's pixel offset.
            thumbDragItemOffset = linearLayoutManager.getDecoratedTop(child) - paddingTop
        }
    }

    /**
     * Replace any pending position jump with the currently visible row and offset. RecyclerView
     * applies LinearLayoutManager's pending scroll on a later layout pass; without this reset a
     * fast reverse drag can leave the old target queued until the next drag starts.
     */
    private fun cancelPendingLinearLayoutScroll() {
        val linearLayoutManager = layoutManager as? LinearLayoutManager ?: return
        val firstVisiblePosition = linearLayoutManager.findFirstVisibleItemPosition()
        if (firstVisiblePosition == RecyclerView.NO_POSITION) return
        val child = linearLayoutManager.findViewByPosition(firstVisiblePosition) ?: return
        val offset = linearLayoutManager.getDecoratedTop(child) - paddingTop
        linearLayoutManager.scrollToPositionWithOffset(firstVisiblePosition, offset)
    }

    private fun calculateThumbGeometry(): ThumbGeometry {
        val metrics = computeScrollThumbMetrics()
        val scrollRange = metrics.range.toFloat().coerceAtLeast(0f)
        val scrollExtent = metrics.extent.toFloat().coerceAtLeast(0f)
        val trackTop = paddingTop.toFloat()
        val trackHeight = (height - paddingTop - paddingBottom).toFloat().coerceAtLeast(0f)
        val minThumbHeight = thumbMinHeightPx.coerceAtMost(trackHeight)
        val activeGeometry = dragGeometry?.takeIf {
            it.trackTop == trackTop && it.trackHeight == trackHeight
        }
        val thumbHeight = when {
            scrollRange <= 0f -> trackHeight
            activeGeometry != null -> activeGeometry.thumbHeight
            useFixedSizeScrollThumb -> minThumbHeight
            else -> (scrollExtent / scrollRange * trackHeight)
                .coerceIn(minThumbHeight, trackHeight)
        }
        val maxThumbTop = (trackHeight - thumbHeight).coerceAtLeast(0f)
        val maxScroll = (scrollRange - scrollExtent).coerceAtLeast(0f)
        val thumbTop = (dragThumbTop ?: if (maxScroll > 0f && maxThumbTop > 0f) {
            metrics.offset.toFloat() / maxScroll * maxThumbTop
        } else {
            0f
        }).coerceIn(0f, maxThumbTop)
        return ThumbGeometry(
            trackTop = trackTop,
            trackHeight = trackHeight,
            thumbHeight = thumbHeight,
            thumbTop = thumbTop,
            scrollRange = scrollRange,
            scrollExtent = scrollExtent
        )
    }

    private fun sameTrackGeometry(first: ThumbGeometry, second: ThumbGeometry): Boolean =
        first.trackTop == second.trackTop &&
            first.trackHeight == second.trackHeight
}
