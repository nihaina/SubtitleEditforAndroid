package com.subtitleedit.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.DashPathEffect
import android.util.AttributeSet
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.subtitleedit.EditorTimingRange
import com.subtitleedit.EditorWaveformDragEvent
import com.subtitleedit.audio.WaveformChunkRequest
import com.subtitleedit.audio.WaveformPeaks
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SubtitleEntryOps
import com.subtitleedit.util.SubtitleFormattingTagOps
import com.subtitleedit.util.settings.WaveformCollision
import com.subtitleedit.util.settings.WaveformSettings
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Thirty-second chunks are shared across zoom levels within the current media session. */
class WaveformTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // ==================== 常量 ====================

    enum class DragMode { NONE, MOVE, RESIZE_START, RESIZE_END }

    companion object {
        /** 每个 chunk 的时长（毫秒）*/
        const val CHUNK_DURATION_MS = WaveformChunkRequest.DURATION_MS

        private const val WAVEFORM_CACHE_BYTES = 8 * 1024 * 1024
        private const val PREFETCH_CHUNKS = 2

        /** 最大放大：屏幕显示 2 秒 */
        private const val MIN_VISIBLE_MS = 2_000L

        /** 最大缩小：屏幕显示 10 分钟 */
        private const val MAX_VISIBLE_MS = 600_000L

        /** 默认视图：显示 3 分钟 */
        private const val DEFAULT_VISIBLE_MS = 180_000L

        // Each level retains a subset of the previous lines, aligned to the same time origin.
        private val GRID_INTERVALS_MS = longArrayOf(
            100, 500, 1_000, 5_000, 10_000, 30_000, 60_000, 120_000, 600_000
        )
        private const val GRID_MIN_SIDE_DP = 3f

        /**
         * 字幕块单击的短确认延迟。
         *
         * 系统 onSingleTapConfirmed 需要等待完整双击窗口（通常约 300ms），
         * 对单点选中反馈偏慢；120ms 仍给双击手势留出取消机会，同时更接近即时响应。
         */
        private const val SINGLE_TAP_SELECTION_DELAY_MS = 120L

        private const val SPECTROGRAM_CHUNK_WIDTH = 2048

        private const val MIN_SUBTITLE_DURATION_MS = 100L

        /** 播放头在时间轴上的触摸命中范围（dp），避免必须点到细线本身。 */
        private const val PLAYHEAD_TOUCH_TOLERANCE_DP = 24f

        private const val MIN_SPECTROGRAM_CACHE_BYTES = 16 * 1024 * 1024
        private const val MAX_SPECTROGRAM_CACHE_BYTES = 48 * 1024 * 1024
        private val nextSubtitleDragKey = AtomicLong(1L)
    }

    // ==================== 数据 ====================

    private var subtitles: MutableList<SubtitleEntry> = mutableListOf()
    private var durationMs: Long = 0
    private var totalChunks = 0

    private val chunkData = object : LruCache<Int, WaveformPeaks>(WAVEFORM_CACHE_BYTES) {
        override fun sizeOf(key: Int, value: WaveformPeaks) = value.byteCount
    }

    private data class ChunkWindow(val range: IntRange, val focus: Int, val spectrumSize: Pair<Int, Int>?)
    private var lastWindow: ChunkWindow? = null
    private var detached = false

    internal var onChunkRequests: ((List<WaveformChunkRequest>, IntRange) -> Unit)? = null
        set(value) {
            field = value
            lastWindow = null
            requestVisibleChunks()
        }

    // ==================== 视口 ====================

    private var visibleStartMs: Long = 0
    private var visibleDurationMs: Long = DEFAULT_VISIBLE_MS

    // ==================== 状态 ====================

    private var isInitialized = false
    private var playheadMs = 0L
    private var browsingAway = false
    internal var referenceHeightPx = 0
        set(value) {
            if (field == value) return
            field = value
            if (displayMode == DisplayMode.SPECTROGRAM) requestVisibleChunks()
            invalidate()
        }
    internal var options = WaveformSettings()
        set(value) {
            field = value
            textPaint.textSize = value.fontSizePx.toFloat()
            if (value.seekOnDrag) browsingAway = false
            invalidate()
        }
    internal var onWaveformTap: ((timeMs: Long, pause: Boolean) -> Unit)? = null

    // ==================== 拖拽 ====================

    private var dragMode = DragMode.NONE
    private var currentSubtitle: SubtitleEntry? = null
    private var currentSubtitleIndex = -1
    private var currentSubtitleDragKey = 0L
    private var subtitleDragActive = false
    private var draggedSourceEntry: SubtitleEntry? = null
    private var dragStartX = 0f
    private var dragStartStartTime = 0L
    private var dragStartEndTime = 0L
    private var isDraggingWaveform = false
    private var dragStartVisibleStartMs = 0L
    private var downOnSelectedSubtitle = false  // ACTION_DOWN 时是否点在已选中字幕上
    private var isDraggingPlayhead = false
    private var isIgnoringRulerTouch = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastActiveTouchX = 0f
    /** 打轴由另一根手指启动时，避免原有波形触摸序列在退出打轴后继续触发拖动或点击。 */
    private var discardTouchSequenceAfterTimestamping = false
    private var isPinching = false
    private var pinchStartSpan = 0f
    private var pinchStartVisibleDurationMs = 0L
    private var pinchAnchorTimeMs = 0L
    private var suppressTapSelection = false
    private var pendingSingleTapSelection: Runnable? = null

    // ==================== Bitmap 缓存 ====================

    private var waveformCache: Bitmap? = null
    private var waveformCanvas: Canvas? = null
    private var waveformDirty = true
    private var waveformLines = FloatArray(0)

    // ==================== 选中 ====================

    private var selectedIndices: Set<Int> = emptySet()
    private var limitedPlaybackIndex: Int? = null

    // ==================== 振幅缩放 ====================
    /** 垂直振幅缩放倍数，默认 1.0，范围 0.2 ~ 4.0 */
    private var amplitudeScale: Float = 1.0f

    // ==================== 显示模式 ====================
    enum class DisplayMode { WAVEFORM, SPECTROGRAM }
    private var displayMode = DisplayMode.WAVEFORM

    // ==================== 频谱图分块 ====================
    /** 频谱 Bitmap 使用按字节计费的 LRU，避免浏览长媒体后无限占用堆内存。 */
    private val spectrogramChunks = object : LruCache<Int, Bitmap>(spectrogramCacheBytes()) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)

        override fun entryRemoved(evicted: Boolean, key: Int, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue && !oldValue.isRecycled) {
                oldValue.recycle()
            }
        }
    }
    // ==================== 回调 ====================

    var onSelectedIndicesChangeListener: ((Set<Int>) -> Unit)? = null
    var onTimelineClickListener: ((Float) -> Unit)? = null
    internal var onSubtitleDragListener: ((EditorWaveformDragEvent) -> Boolean)? = null
    var onDraggedViewportPlayheadCorrection: ((positionMs: Long) -> Unit)? = null
    var onLimitedPlaybackRangeChange: ((subtitleIndex: Int?) -> Unit)? = null
    var onLimitedPlaybackStartRequest: ((subtitleIndex: Int) -> Unit)? = null
    var onSubtitleStartSeekRequest: ((positionMs: Long) -> Unit)? = null
    var onLimitedPlaybackRangeOutOfView: (() -> Unit)? = null

    // ==================== 打轴模式 ====================

    private var isTimestampingMode = false
    private var timestampStartMs = 0L
    private var timestampAnchorX = 0f
    private var lastTouchXForTimestamp = 0f
    /** 虚拟缓冲区等于当前视口时长，使不同缩放下都可拖出完整一屏。 */
    private fun timestampVirtualPaddingMs(): Long =
        visibleDurationMs.coerceIn(250L, MAX_VISIBLE_MS)

    // ==================== 画笔（全部预创建，避免 onDraw 中分配对象）====================

    private val waveformPaint = Paint().apply {
        color = Color.parseColor("#4FC3F7")
        strokeWidth = 1f
        isAntiAlias = false   // 垂直线无需抗锯齿
        style = Paint.Style.STROKE
    }

    private val placeholderPaint = Paint().apply {
        color = Color.parseColor("#3A3A3A")
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }

    private val gridPaint = Paint().apply {
        color = 0x38FFFFFF
        strokeWidth = 1f
    }

    private val timeRulerPaint = Paint().apply {
        color = Color.parseColor("#9E9E9E")
        textSize = 24f
        isAntiAlias = true
    }

    private val subtitlePaint = Paint().apply {
        color = Color.parseColor("#4CAF50")
        isAntiAlias = true
    }

    private val selectedSubtitlePaint = Paint().apply {
        color = Color.parseColor("#2196F3")
        isAntiAlias = true
    }

    /** 选中字幕块：中间移动区（蓝色，略深） */
    private val subtitleMoveZonePaint = Paint().apply {
        color = Color.parseColor("#1976D2")
        isAntiAlias = true
    }

    /** 选中字幕块：左/右缩放柄区（琥珀色） */
    private val subtitleResizeHandlePaint = Paint().apply {
        color = Color.parseColor("#F57C00")
        isAntiAlias = true
    }

    /** 缩放柄上的箭头符号 */
    private val handleIconPaint = Paint().apply {
        color = Color.WHITE
        textSize = 22f
        isAntiAlias = true
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 28f
        isAntiAlias = true
        isFakeBoldText = true
    }

    private val playheadPaint = Paint().apply {
        color = Color.parseColor("#FF5722")
        strokeWidth = 0.75f * resources.displayMetrics.density
        isAntiAlias = true
    }

    private val loadingPaint = Paint().apply {
        color = Color.parseColor("#9E9E9E")
        isAntiAlias = true
    }

    private val waveformBgPaint = Paint().apply { color = Color.parseColor("#262626") }
    private val timeRulerBgPaint = Paint().apply { color = Color.parseColor("#1A1A1A") }
    private val subtitleBgPaint = Paint().apply { color = Color.parseColor("#1A1A1A") }

    // ==================== 打轴预览画笔 ====================
    private val timestampPreviewPaint = Paint().apply {
        color = Color.argb(100, 76, 175, 80)  // 半透明绿色
        style = Paint.Style.FILL
    }
    private val timestampPreviewBorderPaint = Paint().apply {
        color = Color.argb(200, 76, 175, 80)
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = false
    }
    private val limitedPlaybackPaint = Paint().apply {
        color = Color.argb(72, 244, 67, 54)
        style = Paint.Style.FILL
    }
    private val limitedPlaybackBorderPaint = Paint().apply {
        color = Color.argb(220, 244, 67, 54)
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = false
    }

    // ==================== 字幕边界虚线画笔 ====================
    private val subtitleEdgePaint = Paint().apply {
        color = Color.parseColor("#A54CAF50")   // 绿色半透明
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = false
        pathEffect = DashPathEffect(floatArrayOf(6f, 4f), 0f)
    }
    private val subtitleEdgeSelectedPaint = Paint().apply {
        color = Color.parseColor("#CC64B5F6")   // 蓝色半透明
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = false
        pathEffect = DashPathEffect(floatArrayOf(6f, 4f), 0f)
    }

    // ==================== 手势 ====================

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (suppressTapSelection) {
                    suppressTapSelection = false
                    return true
                }
                scheduleSingleTap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                cancelPendingSingleTap()
                val subtitleIndex = findSubtitleIndex(e.x, e.y)
                if (subtitleIndex >= 0) {
                    if (subtitleIndex == limitedPlaybackIndex) {
                        onLimitedPlaybackStartRequest?.invoke(subtitleIndex)
                    } else {
                        subtitles.getOrNull(subtitleIndex)?.let { subtitle ->
                            onSubtitleStartSeekRequest?.invoke(subtitle.startTime)
                        }
                    }
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                // 字幕拖动和限定区间长按共用同一触摸序列。拖动已开始或已越过
                // 自定义拖动阈值时，忽略仍在等待队列中的长按回调。
                if (isTimestampingMode || isPinching || isDraggingWaveform ||
                    dragMode != DragMode.NONE || suppressTapSelection ||
                    (downOnSelectedSubtitle && abs(lastActiveTouchX - dragStartX) > 8f)) {
                    return
                }
                val subtitleIndex = findSubtitleIndex(e.x, e.y)
                if (subtitleIndex < 0) return
                limitedPlaybackIndex = if (limitedPlaybackIndex == subtitleIndex) null else subtitleIndex
                onLimitedPlaybackRangeChange?.invoke(limitedPlaybackIndex)
                invalidate()
            }
        })

    // 播放头上次绘制的 X 坐标，用于局部刷新（脏区更新）
    private var lastPlayheadX = -1f
    private val playheadDirtyRect = Rect()
    private val spectrumSource = Rect()
    private val spectrumDestination = RectF()

    init {
        // 软件渲染对 invalidate(Rect) 的响应更直接，且方便局部绘制缓存
        // 硬件加速在处理频繁的小面积重绘时反而可能变慢，因为它涉及复杂的纹理更新
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    // ==================== 生命周期 ====================

    fun release() {
        finishSubtitleDrag()
        cancelPendingSingleTap()
        isInitialized = false
        totalChunks = 0
        durationMs = 0L
        clearMediaChunks()
        waveformLines = FloatArray(0)
        selectedIndices = emptySet()
    }

    internal fun clearMediaChunks() {
        lastWindow = null
        chunkData.evictAll()
        spectrogramChunks.evictAll()
        releaseWaveformBitmap()
        invalidateCache()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        detached = false
        requestVisibleChunks()
    }

    override fun onDetachedFromWindow() {
        // A temporary Compose detach stops queued work without dropping cached or running chunks.
        detached = true
        requestVisibleChunks()
        finishSubtitleDrag()
        cancelPendingSingleTap()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateCache()
        requestVisibleChunks()
    }

    // ==================== 坐标转换 ====================

    private fun timeToX(timeMs: Long): Float {
        if (visibleDurationMs <= 0) return 0f
        return timeToXUnclamped(timeMs).coerceAtLeast(0f)
    }

    /** 用于可被画布裁剪的元素，保留离开屏幕左侧后的真实坐标。 */
    private fun timeToXUnclamped(timeMs: Long): Float {
        if (visibleDurationMs <= 0) return 0f
        return (timeMs - visibleStartMs).toFloat() / visibleDurationMs * width
    }

    private fun xToTime(x: Float): Long {
        if (width <= 0) return 0L
        return (visibleStartMs + x / width * visibleDurationMs).toLong()
            .coerceIn(0L, durationMs)
    }

    // ==================== Chunk 工具 ====================

    private fun chunkStartMs(idx: Int) = idx * CHUNK_DURATION_MS
    private fun chunkEndMs(idx: Int) = min((idx + 1) * CHUNK_DURATION_MS, durationMs)
    private fun timeToChunkIndex(ms: Long) = (ms / CHUNK_DURATION_MS).toInt()

    // The viewport is half-open. Timestamping can move either edge outside the media.
    private fun visibleChunks(): IntRange {
        val start = max(0L, visibleStartMs)
        val end = min(durationMs, visibleStartMs + visibleDurationMs)
        return if (end <= start) IntRange.EMPTY else timeToChunkIndex(start)..timeToChunkIndex(end - 1)
    }

    private fun requestVisibleChunks() {
        val submit = onChunkRequests ?: return
        val range = if (isInitialized && !detached && width > 0 && height > 0) visibleChunks()
            else IntRange.EMPTY
        if (range.isEmpty()) {
            if (lastWindow != null) submit(emptyList(), IntRange.EMPTY)
            lastWindow = null
            return
        }
        val focus = timeToChunkIndex(playheadMs).coerceIn(range)
        val size = if (displayMode == DisplayMode.SPECTROGRAM) getSpectrogramCacheDimensions() else null
        val window = ChunkWindow(range, focus, size)
        if (window == lastWindow) return
        lastWindow = window

        val requests = mutableListOf<WaveformChunkRequest>()
        fun request(index: Int) {
            if (index !in 0 until totalChunks) return
            if (size == null) {
                if (hasWaveformChunk(index)) return
            } else {
                val bitmap = spectrogramChunks.get(index)
                if (bitmap != null && bitmap.width == size.first && bitmap.height == size.second) return
                if (bitmap != null) spectrogramChunks.remove(index)
            }
            requests.add(WaveformChunkRequest(index, chunkStartMs(index), chunkEndMs(index), size))
        }

        range.sortedBy { abs(it - focus) }.forEach(::request)
        if (size == null) {
            for (distance in 1..PREFETCH_CHUNKS) {
                request(range.last + distance)
                request(range.first - distance)
            }
        }
        submit(requests, range)
    }

    // ==================== 缓存管理 ====================

    private fun releaseWaveformBitmap() {
        waveformCanvas = null
        waveformCache?.recycle()
        waveformCache = null
    }

    private fun invalidateCache() {
        waveformDirty = true
        lastPlayheadX = -1f
    }

    // ==================== 绘制 ====================

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        if (!isInitialized) {
            drawLoadingSpinner(canvas)
            return
        }

        val h      = height.toFloat()
        val rulerH = timeRulerHeight()
        val waveH = waveformHeight()
        val subH = subtitleTrackHeight()

        drawTimeRuler(canvas, rulerH)
        when (displayMode) {
            DisplayMode.WAVEFORM -> {
                drawWaveform(canvas, rulerH, waveH)
                if (options.showGrid) drawGrid(canvas, rulerH, waveH)
            }
            DisplayMode.SPECTROGRAM -> drawSpectrogram(canvas, rulerH, waveH)
        }
        drawSubtitles(canvas, rulerH + waveH, subH)
        // 字幕边界虚线：独立 pass，不受 subtitle clipRect 限制，可穿入波形区
        drawSubtitleEdgeLines(canvas, rulerH, waveH + subH)
        // 打轴预览框
        if (isTimestampingMode) {
            drawTimestampPreview(canvas, rulerH, waveH, subH)
        }
        drawLimitedPlaybackRange(canvas, rulerH, waveH, subH)
        drawPlayhead(canvas, h)
    }

    // ---------- 时间刻度 ----------

    private fun drawGrid(canvas: Canvas, top: Float, waveHeight: Float) {
        if (visibleDurationMs <= 0) return
        // Keep 100 ms squares at editing zoom. Fade to coarser time steps on long timelines.
        val pxPerMs = width.toFloat() / visibleDurationMs
        val density = resources.displayMetrics.density
        val last = GRID_INTERVALS_MS.lastIndex
        var level = 0
        while (level < last && GRID_INTERVALS_MS[level] * pxPerMs < GRID_MIN_SIDE_DP * density) level++
        val interval = GRID_INTERVALS_MS[level]
        val side = interval * pxPerMs
        val alpha = gridPaint.alpha
        // Fade only the intermediate lines across the last 1 dp before changing level.
        val minorAlpha = (alpha * (side / density - GRID_MIN_SIDE_DP)).toInt().coerceIn(0, alpha)
        val stride = if (level == last || minorAlpha == alpha) 1L else GRID_INTERVALS_MS[level + 1] / interval

        // Anchor columns to media time, including the negative padding available while timing.
        var deltaMs = Math.floorMod(-visibleStartMs, interval)
        var column = (visibleStartMs + deltaMs) / interval
        while (deltaMs <= visibleDurationMs) {
            gridPaint.alpha = if (column % stride == 0L) alpha else minorAlpha
            val x = deltaMs * pxPerMs
            canvas.drawLine(x, top, x, top + waveHeight, gridPaint)
            deltaMs += interval
            column++
        }
        var row = 1
        while (row * side < waveHeight) {
            gridPaint.alpha = if (row % stride == 0L) alpha else minorAlpha
            val y = top + row * side
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
            row++
        }
        gridPaint.alpha = alpha
    }

    private fun drawTimeRuler(canvas: Canvas, rulerH: Float) {
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), rulerH)
        canvas.drawRect(0f, 0f, width.toFloat(), rulerH, timeRulerBgPaint)

        // 1. 根据可见时长选一个"整点对齐"的主刻度间隔
        //    目标：屏幕上出现 5~8 个主刻度
        val intervalMs = pickNiceInterval(visibleDurationMs)

        // 2. 副刻度间隔 = 主刻度 / 5（最小 100ms）
        val minorIntervalMs = (intervalMs / 5L).coerceAtLeast(100L)

        val visibleEndMs = visibleStartMs + visibleDurationMs

        // 3. 先画副刻度（细线，无文字）
        val minorStart = (visibleStartMs / minorIntervalMs) * minorIntervalMs
        var t = minorStart
        while (t <= visibleEndMs) {
            if (t % intervalMs != 0L) {          // 非主刻度才画副刻度
                val x = timeToX(t)
                if (x in 0f..width.toFloat()) {
                    canvas.drawLine(x, rulerH * 0.65f, x, rulerH, timeRulerPaint.apply {
                        alpha = 80
                    })
                }
            }
            t += minorIntervalMs
        }
        timeRulerPaint.alpha = 255

        // 4. 画主刻度（长线 + 文字），从最近的主刻度整点开始
        val majorStart = (visibleStartMs / intervalMs) * intervalMs
        t = majorStart
        var prevLabelRight = -Float.MAX_VALUE   // 防止文字重叠
        while (t <= visibleEndMs) {
            val x = timeToX(t)
            if (x >= 0f && x <= width.toFloat()) {
                // 长刻度线
                canvas.drawLine(x, rulerH * 0.25f, x, rulerH, timeRulerPaint)

                // 文字：只在不与前一个标签重叠时才绘制
                val label = formatRulerTime(t, intervalMs)
                val labelW = timeRulerPaint.measureText(label)
                val labelX = (x + 4f).coerceAtMost(width - labelW - 2f)
                if (labelX > prevLabelRight + 4f) {
                    canvas.drawText(label, labelX, rulerH * 0.78f, timeRulerPaint)
                    prevLabelRight = labelX + labelW
                }
            }
            t += intervalMs
        }

        canvas.restore()
    }

    /**
     * 根据可见时长选出最合适的主刻度间隔（毫秒），目标在屏幕上出现 5~8 个刻度。
     *
     * 候选间隔列表（均为"整点"：整百 ms / 整秒 / 整分钟）：
     * 100ms, 200ms, 500ms,
     * 1s, 2s, 5s, 10s, 15s, 30s,
     * 1min, 2min, 5min, 10min
     */
    private fun pickNiceInterval(visibleMs: Long): Long {
        val candidates = longArrayOf(
            100, 200, 500,
            1_000, 2_000, 5_000, 10_000, 15_000, 30_000,
            60_000, 120_000, 300_000, 600_000
        )
        // 目标 6 个主刻度
        val target = visibleMs / 6L
        return candidates.minByOrNull { abs(it - target) } ?: 1_000L
    }

    /**
     * 格式化刻度标签，根据当前间隔决定精度：
     * - 间隔 < 1s  → 显示 m:ss.S（精确到百毫秒）
     * - 间隔 < 1min → 显示 m:ss
     * - 间隔 >= 1min → 显示 h:mm:ss 或 m:ss
     */
    private fun formatRulerTime(ms: Long, intervalMs: Long): String {
        val h  =  ms / 3_600_000L
        val m  = (ms % 3_600_000L) / 60_000L
        val s  = (ms % 60_000L) / 1_000L
        val ds = (ms % 1_000L) / 100L   // 十分之一秒

        return when {
            intervalMs < 1_000L ->
                if (h > 0) String.format(Locale.getDefault(), "%d:%02d:%02d.%d", h, m, s, ds)
                else       String.format(Locale.getDefault(), "%d:%02d.%d", m, s, ds)
            h > 0 ->
                String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s)
            else ->
                String.format(Locale.getDefault(), "%d:%02d", m, s)
        }
    }

    // ---------- 频谱图（分块版本）----------

    private fun drawSpectrogram(canvas: Canvas, yOffset: Float, spectH: Float) {
        canvas.save()
        canvas.clipRect(0f, yOffset, width.toFloat(), yOffset + spectH)
        canvas.drawRect(0f, yOffset, width.toFloat(), yOffset + spectH, waveformBgPaint)

        if (durationMs <= 0) { canvas.restore(); return }

        for (chunkIdx in visibleChunks()) {
            val chunkStart = chunkStartMs(chunkIdx)
            val chunkEnd   = chunkEndMs(chunkIdx)
            val chunkDur   = (chunkEnd - chunkStart).toFloat()

            // 该 chunk 在当前视口中实际可见的时间段
            val visStart = maxOf(visibleStartMs, chunkStart)
            val visEnd   = minOf(visibleStartMs + visibleDurationMs, chunkEnd)

            val dstLeft  = timeToX(visStart)
            val dstRight = timeToX(visEnd)
            if (dstLeft >= dstRight) continue

            val bmp = spectrogramChunks.get(chunkIdx)
            if (bmp == null) {
                canvas.drawRect(dstLeft, yOffset, dstRight, yOffset + spectH, placeholderPaint)
                continue
            }

            // 将可见时间段映射到 bitmap 的像素列范围（src），绘制到屏幕范围（dst）
            val srcLeft  = ((visStart  - chunkStart) / chunkDur * bmp.width)
                .toInt().coerceIn(0, bmp.width - 1)
            val srcRight = ((visEnd    - chunkStart) / chunkDur * bmp.width)
                .toInt().coerceIn(srcLeft + 1, bmp.width)

            spectrumSource.set(srcLeft, 0, srcRight, bmp.height)
            spectrumDestination.set(dstLeft, yOffset, dstRight, yOffset + spectH)
            canvas.drawBitmap(bmp, spectrumSource, spectrumDestination, null)
        }

        canvas.restore()
    }

    // ---------- 波形（带 Bitmap 缓存）----------

    private fun drawWaveform(canvas: Canvas, yOffset: Float, waveH: Float) {
        val waveHeight = waveH.toInt()
        val cached = waveformCache
        if (cached == null || cached.width != width || cached.height != waveHeight) {
            releaseWaveformBitmap()
            val bitmap = Bitmap.createBitmap(width, waveHeight, Bitmap.Config.ARGB_8888)
            waveformCache = bitmap
            waveformCanvas = Canvas(bitmap)
            waveformLines = FloatArray(width * 4)
            waveformDirty = true
        }
        if (waveformDirty) {
            renderWaveformToCache(requireNotNull(waveformCanvas), waveHeight)
            waveformDirty = false
        }
        canvas.drawBitmap(requireNotNull(waveformCache), 0f, yOffset, null)
    }

    private fun renderWaveformToCache(c: Canvas, waveHeight: Int) {
        c.drawColor(waveformBgPaint.color)
        val centerY = waveHeight / 2f
        val amplitude = centerY * 0.9f
        val lines = waveformLines
        for (chunkIdx in visibleChunks()) {
            val chunkStart = chunkStartMs(chunkIdx)
            val chunkEnd = chunkEndMs(chunkIdx)
            val px1 = timeToX(chunkStart).toInt().coerceIn(0, width)
            // A column crossing a chunk boundary must include peaks from both chunks.
            val px2 = ceil(timeToX(chunkEnd)).toInt().coerceIn(0, width)
            if (px1 >= px2) continue

            val chunk = chunkData.get(chunkIdx)
            if (chunk == null) {
                c.drawRect(px1.toFloat(), centerY - 4f, px2.toFloat(), centerY + 4f, placeholderPaint)
                continue
            }

            val chunkDuration = chunkEnd - chunkStart
            val level = chunk.forPixels(width.toFloat() * chunkDuration / visibleDurationMs)
            val data = level.data
            val frameCount = data.size / 2
            // Work relative to this chunk. Absolute Float timestamps lose precision on long media.
            val framesPerPixel = visibleDurationMs * level.framesPerMs / width
            val firstFrame = (visibleStartMs - chunkStart) * level.framesPerMs
            var count = 0
            for (px in px1 until px2) {
                val from = (firstFrame + px * framesPerPixel).toInt().coerceIn(0, frameCount - 1)
                val to = ceil(firstFrame + (px + 1) * framesPerPixel).toInt().coerceIn(from + 1, frameCount)
                var peakMax = 0f
                var peakMin = 0f
                for (i in from until to) {
                    peakMax = max(peakMax, data[i * 2])
                    peakMin = max(peakMin, data[i * 2 + 1])
                }
                lines[count++] = px.toFloat()
                lines[count++] = centerY - (peakMax * amplitude * amplitudeScale).coerceAtMost(amplitude)
                lines[count++] = px.toFloat()
                lines[count++] = centerY + (peakMin * amplitude * amplitudeScale).coerceAtMost(amplitude)
            }
            c.drawLines(lines, 0, count, waveformPaint)
        }
    }

    // ---------- 字幕块 ----------

    /** 与 detectDragMode 保持同步：左右边缘 30px 为缩放热区 */
    private val HANDLE_ZONE_W = 30f

    private fun drawSubtitles(canvas: Canvas, yOffset: Float, trackH: Float) {
        canvas.save()
        canvas.clipRect(0f, yOffset, width.toFloat(), yOffset + trackH)
        canvas.drawRect(0f, yOffset, width.toFloat(), yOffset + trackH, subtitleBgPaint)

        val boxTop = yOffset + trackH * 0.15f
        val boxBot = yOffset + trackH * 0.90f
        val boxH   = boxBot - boxTop
        val iconY  = boxTop + boxH / 2f + 8f
        val textY = boxTop + (boxH - textPaint.ascent() - textPaint.descent()) / 2f

        val visibleStartIndex = firstVisibleSubtitleIndex()
        val visibleEndIndex = visibleSubtitleEndExclusive()

        // 第一遍：绘制未选中的字幕块
        var index = visibleStartIndex
        while (index < visibleEndIndex) {
            val sub = subtitles[index]
            if (index in selectedIndices) {
                index++
                continue
            }
            if (sub.endTime < visibleStartMs || sub.startTime > visibleStartMs + visibleDurationMs) {
                index++
                continue
            }

            val x1 = timeToX(sub.startTime)
            val x2 = timeToX(sub.endTime)
            val rw = max(x2 - x1, 4f)
            canvas.drawRoundRect(RectF(x1, boxTop, x1 + rw, boxBot), 4f, 4f, subtitlePaint)

            val displayText = SubtitleFormattingTagOps.remove(
                sub.text,
                SubtitleFormattingTagOps.Kind.ALL
            )
            if (displayText.isNotEmpty()) {
                val availW = rw - 20f
                if (availW > 12f) {
                    canvas.drawText(clipText(displayText, availW), x1 + 10f, textY, textPaint)
                }
            }
            index++
        }

        // 第二遍：绘制选中的字幕块（置顶）
        index = visibleStartIndex
        while (index < visibleEndIndex) {
            if (index !in selectedIndices) {
                index++
                continue
            }
            val sub = subtitles[index]
            if (sub.endTime < visibleStartMs || sub.startTime > visibleStartMs + visibleDurationMs) {
                index++
                continue
            }

            val rawStartX = timeToXUnclamped(sub.startTime)
            val x1 = timeToX(sub.startTime)
            val x2 = timeToX(sub.endTime)
            val rw = max(x2 - x1, 4f)
            val hw = HANDLE_ZONE_W.coerceAtMost(rw / 3f)
            // 左柄部分或全部离屏后，移动区从左柄的实际右边缘继续绘制，避免预留空隙。
            val moveZoneLeft = maxOf(x1, rawStartX + hw)
            val moveZoneRight = x1 + rw - hw

            // 左缩放柄使用真实坐标，离屏时由画布裁剪，不能钉在左侧边缘。
            canvas.drawRoundRect(RectF(rawStartX, boxTop, rawStartX + hw, boxBot), 4f, 4f, subtitleResizeHandlePaint)
            // 右缩放柄
            canvas.drawRoundRect(RectF(x1 + rw - hw, boxTop, x1 + rw, boxBot), 4f, 4f, subtitleResizeHandlePaint)
            // 中间移动区
            if (moveZoneRight > moveZoneLeft) {
                canvas.drawRect(RectF(moveZoneLeft, boxTop, moveZoneRight, boxBot), subtitleMoveZonePaint)
            }
            // 柄上箭头图标
            if (hw >= 14f) {
                canvas.drawText("‹", rawStartX + hw / 2f, iconY, handleIconPaint)
                canvas.drawText("›", x1 + rw - hw / 2f, iconY, handleIconPaint)
            }

            // 字幕文本
            val displayText = SubtitleFormattingTagOps.remove(
                sub.text,
                SubtitleFormattingTagOps.Kind.ALL
            )
            if (displayText.isNotEmpty()) {
                val textStartX = moveZoneLeft + 4f
                val availW = moveZoneRight - textStartX - 4f
                if (availW > 12f) {
                    canvas.drawText(clipText(displayText, availW), textStartX, textY, textPaint)
                }
            }
            index++
        }
        canvas.restore()
    }

    /**
     * 字幕边界虚线：从波形区顶部画到字幕区底部，穿越两个区域。
     * 不加 clipRect，直接绘制在全 canvas 上。
     */
    private fun drawSubtitleEdgeLines(canvas: Canvas, waveTop: Float, totalH: Float) {
        val lineTop = waveTop          // 波形区顶部
        val lineBot = waveTop + totalH // 字幕区底部

        val visibleStartIndex = firstVisibleSubtitleIndex()
        val visibleEndIndex = visibleSubtitleEndExclusive()
        var index = visibleStartIndex
        while (index < visibleEndIndex) {
            val sub = subtitles[index]
            if (sub.endTime < visibleStartMs || sub.startTime > visibleStartMs + visibleDurationMs) {
                index++
                continue
            }

            val edgePaint = if (index in selectedIndices) subtitleEdgeSelectedPaint else subtitleEdgePaint

            val x1 = timeToX(sub.startTime)
            val x2 = timeToX(sub.endTime)

            if (x1 in 0f..width.toFloat()) {
                canvas.drawLine(x1, lineTop, x1, lineBot, edgePaint)
            }
            if (x2 in 0f..width.toFloat()) {
                canvas.drawLine(x2, lineTop, x2, lineBot, edgePaint)
            }
            index++
        }
    }

    private fun drawTimestampPreview(canvas: Canvas, rulerH: Float, waveH: Float, subH: Float) {
        val startX = timeToX(timestampStartMs)
        val endX = timestampAnchorX
        val left = minOf(startX, endX)
        val right = maxOf(startX, endX)
        if (right - left < 2f) return

        val top = rulerH
        val bottom = rulerH + waveH + subH
        val rect = RectF(left, top, right, bottom)
        canvas.drawRect(rect, timestampPreviewPaint)
        canvas.drawRect(rect, timestampPreviewBorderPaint)
    }

    private fun drawLimitedPlaybackRange(canvas: Canvas, rulerH: Float, waveH: Float, subH: Float) {
        val index = limitedPlaybackIndex ?: return
        val subtitle = subtitles.getOrNull(index) ?: return
        val left = timeToXUnclamped(subtitle.startTime)
        val right = timeToXUnclamped(subtitle.endTime)
        if (right <= 0f || left >= width.toFloat()) return

        val rect = RectF(left, rulerH, right, rulerH + waveH + subH)
        canvas.drawRect(rect, limitedPlaybackPaint)
        canvas.drawRect(rect, limitedPlaybackBorderPaint)
    }

    /** O(log n) 二分裁剪文本 */
    private fun clipText(text: String, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        if (textPaint.measureText(text) <= maxWidth) return text
        var lo = 0; var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (textPaint.measureText(text.substring(0, mid) + "...") <= maxWidth) lo = mid else hi = mid - 1
        }
        return if (lo > 0) text.substring(0, lo) + "..." else ""
    }

    // ---------- 播放头 ----------

    private fun drawPlayhead(canvas: Canvas, viewH: Float) {
        if (durationMs <= 0) return
        val x = timeToXUnclamped(playheadMs)
        if (x < 0 || x > width) return
        canvas.drawLine(x, 0f, x, viewH, playheadPaint)
        canvas.drawLine(x - 8f, 0f, x, 8f, playheadPaint)
        canvas.drawLine(x + 8f, 0f, x, 8f, playheadPaint)
    }

    // ---------- 加载动画 ----------

    private fun drawLoadingSpinner(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        loadingPaint.style = Paint.Style.STROKE
        loadingPaint.strokeWidth = 4f
        canvas.drawCircle(cx, cy, 40f, loadingPaint)
        loadingPaint.style = Paint.Style.FILL
        loadingPaint.textSize = 32f
        loadingPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("加载中...", cx, cy + 60f, loadingPaint)
    }

    // ==================== 触摸 ====================

    private fun referenceHeight() = if (referenceHeightPx > 0) referenceHeightPx else height
    private fun subtitleTrackHeight() = referenceHeight() * 0.25f
    private fun timeRulerHeight() = referenceHeight() * 0.08f
    private fun waveformHeight() = (height - timeRulerHeight() - subtitleTrackHeight()).coerceAtLeast(1f)

    // Keep the original extended drag target above the subtitle track.
    private fun subtitleTrackY(): Float = height - referenceHeight() * 0.35f
    private fun isInSubtitleArea(y: Float) = y >= subtitleTrackY() && y <= height.toFloat()
    private fun isInTimeRuler(y: Float): Boolean = y >= 0f && y < timeRulerHeight()

    private fun isNearPlayhead(x: Float): Boolean {
        if (durationMs <= 0L || width <= 0) return false
        val playheadX = timeToXUnclamped(playheadMs)
        val tolerance = PLAYHEAD_TOUCH_TOLERANCE_DP * resources.displayMetrics.density
        return abs(x - playheadX) <= tolerance
    }

    /** Move the playhead to a horizontal touch position and notify the playback controller. */
    private fun seekPlayheadAtX(x: Float) {
        if (durationMs <= 0L || width <= 0) return
        val timeMs = xToTime(x)
        playheadMs = timeMs
        if (lastWindow?.focus != timeToChunkIndex(timeMs)) requestVisibleChunks()
        onTimelineClickListener?.invoke(timeMs.toFloat() / durationMs)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) finishSubtitleDrag()
        if (!isTimestampingMode && discardTouchSequenceAfterTimestamping) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                discardTouchSequenceAfterTimestamping = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
            return true
        }

        // A touch elsewhere on the ruler is intentionally inert. Consume the whole sequence so
        // it cannot fall through to the waveform viewport-pan gesture.
        if (isIgnoringRulerTouch) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                isIgnoringRulerTouch = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
            return true
        }

        // 打轴模式：允许视口进入音频两端的虚拟缓冲区，便于从边界向外打轴。
        if (isTimestampingMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    lastTouchXForTimestamp = event.x
                    lastActiveTouchX = event.x
                }
                MotionEvent.ACTION_MOVE -> {
                    // 多指期间不把任意一根手指的移动误判为时间轴拖动。
                    if (event.pointerCount > 1) return true
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    if (pointerIndex < 0) return true
                    val touchX = event.getX(pointerIndex)
                    val dx = touchX - lastTouchXForTimestamp
                    val dMs = (-dx / width * visibleDurationMs).toLong()
                    val virtualPaddingMs = timestampVirtualPaddingMs()
                    val startMs = (visibleStartMs + dMs).coerceIn(
                        -virtualPaddingMs,
                        maxOf(0L, durationMs - visibleDurationMs) + virtualPaddingMs
                    )
                    if (startMs != visibleStartMs) {
                        visibleStartMs = startMs
                        invalidateCache()
                        requestVisibleChunks()
                    }
                    lastTouchXForTimestamp = touchX
                    lastActiveTouchX = touchX
                    invalidate()
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    rebaseToRemainingPointer(event, timestamping = true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    discardTouchSequenceAfterTimestamping = false
                }
            }
            return true
        }

        // The ruler is a dedicated playhead scrub area. Waveform touches continue to pan the
        // viewport, while ruler touches select and drag the playback position directly.
        if (isDraggingPlayhead) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1) seekPlayheadAtX(event.x)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDraggingPlayhead = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isInTimeRuler(event.y)) {
            cancelPendingSingleTap()
            if (isNearPlayhead(event.x)) {
                suppressTapSelection = true
                isDraggingPlayhead = true
                activePointerId = event.getPointerId(0)
                // DOWN only captures the current playhead; it does not seek to arbitrary ruler taps.
                invalidate()
            } else {
                isIgnoringRulerTouch = true
            }
            return true
        }

        // GestureDetector 可能在处理本次 MOVE 时立即触发长按，先记录最新坐标，
        // 让长按回调能识别同一事件中刚刚越过阈值的拖动。
        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1) {
            val pointerIndex = event.findPointerIndex(activePointerId)
            if (pointerIndex >= 0) lastActiveTouchX = event.getX(pointerIndex)
        }
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                dragStartX = event.x
                lastActiveTouchX = event.x
                suppressTapSelection = false

                if (isInSubtitleArea(event.y)) {
                    val idx = findSubtitleIndexAtX(event.x)
                    val sub = subtitles.getOrNull(idx)
                    if (sub != null && idx >= 0) {
                        currentSubtitle = sub
                        currentSubtitleIndex = idx
                        if (idx in selectedIndices) {
                            // 已选中：DOWN 时保持 NONE，等 MOVE 时确认真正拖动再设置 dragMode
                            downOnSelectedSubtitle = true
                            dragMode = DragMode.NONE
                            dragStartStartTime = sub.startTime
                            dragStartEndTime = sub.endTime
                        } else {
                            downOnSelectedSubtitle = false
                            dragMode = DragMode.NONE
                        }
                    } else {
                        downOnSelectedSubtitle = false
                        currentSubtitle = null
                        currentSubtitleIndex = -1
                    }
                    isDraggingWaveform = false
                } else {
                    downOnSelectedSubtitle = false
                    isDraggingWaveform = true
                    dragStartVisibleStartMs = visibleStartMs
                    dragMode = DragMode.NONE
                    currentSubtitle = null
                    currentSubtitleIndex = -1
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                suppressTapSelection = true
                if (event.pointerCount >= 2) beginPinch(event)
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                isPinching = false
                rebaseToRemainingPointer(event, timestamping = false)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    if (!isPinching) beginPinch(event)
                    updatePinch(event)
                    return true
                }
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return true
                val touchX = event.getX(pointerIndex)
                lastActiveTouchX = touchX
                val dx = touchX - dragStartX

                if (isDraggingWaveform) {
                    val dt = (dx / width * visibleDurationMs).toLong()
                    val newStart = (dragStartVisibleStartMs - dt)
                        .coerceIn(0L, max(0L, durationMs - visibleDurationMs))
                    if (newStart != visibleStartMs) {
                        visibleStartMs = newStart
                        if (options.seekOnDrag) correctPlayheadAfterViewportDrag()
                        else browsingAway = true
                        notifyIfLimitedPlaybackRangeOutOfView()
                        invalidateCache()
                        requestVisibleChunks()
                        invalidate()
                    }
                    return true
                }

                // 已选中字幕的延迟拖拽激活：位移超过 8px 才确认为拖拽操作
                if (downOnSelectedSubtitle && dragMode == DragMode.NONE && currentSubtitle != null) {
                    if (Math.abs(dx) > 8f) {
                        if (!beginSubtitleDrag()) return true
                        dragMode = detectDragMode(dragStartX, currentSubtitle!!)
                        suppressTapSelection = true
                    } else {
                        return true  // 位移不够，还不是拖拽
                    }
                }

                if (dragMode == DragMode.NONE || currentSubtitle == null) return true
                val s = currentSubtitle!!
                val dt = xToTime(touchX) - xToTime(dragStartX)
                val bounds = if (options.collision == WaveformCollision.ALLOW) {
                    SubtitleEntryOps.DragNeighborBounds(null, durationMs)
                } else SubtitleEntryOps.dragNeighborBounds(
                    currentStartTime = s.startTime,
                    currentEndTime = s.endTime,
                    entries = subtitles,
                    currentIndex = currentSubtitleIndex
                )

                var changed = false
                when (dragMode) {
                    DragMode.MOVE -> {
                        val range = SubtitleEntryOps.clampMoveToNeighbors(
                            originalStartTime = dragStartStartTime,
                            originalEndTime = dragStartEndTime,
                            desiredStartTime = dragStartStartTime + dt,
                            previousEndTime = bounds.previousEndTime,
                            nextStartTime = bounds.nextStartTime
                        )
                        s.startTime = range.startTime
                        s.endTime = range.endTime
                        changed = true
                    }
                    DragMode.RESIZE_START -> {
                        s.startTime = SubtitleEntryOps.clampStartToNeighbors(
                            originalStartTime = dragStartStartTime,
                            currentEndTime = s.endTime,
                            desiredStartTime = dragStartStartTime + dt,
                            previousEndTime = bounds.previousEndTime,
                            minimumDurationMs = MIN_SUBTITLE_DURATION_MS
                        )
                        changed = true
                    }
                    DragMode.RESIZE_END -> {
                        s.endTime = SubtitleEntryOps.clampEndToNeighbors(
                            originalEndTime = dragStartEndTime,
                            currentStartTime = s.startTime,
                            desiredEndTime = dragStartEndTime + dt,
                            nextStartTime = bounds.nextStartTime,
                            minimumDurationMs = MIN_SUBTITLE_DURATION_MS
                        )
                        s.endTimeModified = true
                        changed = true
                    }
                    DragMode.NONE -> {}
                }
                if (changed) {
                    val accepted = onSubtitleDragListener?.invoke(EditorWaveformDragEvent.Update(
                        currentSubtitleDragKey,
                        EditorTimingRange(s.startTime, s.endTime, s.endTimeModified),
                        desiredMoveStart = if (dragMode == DragMode.MOVE) dragStartStartTime + dt else null
                    )) ?: false
                    if (accepted && dragMode == DragMode.MOVE) {
                        draggedSourceEntry?.let { EditorTimingRange.of(it).applyTo(s) }
                    }
                    if (!accepted) {
                        // The host can reject a stale gesture after a document or mode change.
                        // Restore the last authoritative row, never leave the private preview
                        // installed as an uncommitted document mutation.
                        draggedSourceEntry?.let { source ->
                            if (subtitles.getOrNull(currentSubtitleIndex)?.stableId == source.stableId) {
                                subtitles[currentSubtitleIndex] = source
                            }
                        }
                        finishSubtitleDrag()
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // CANCEL has always committed the current timing, just like UP.
                finishSubtitleDrag()
                isDraggingWaveform = false
                isPinching = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun beginSubtitleDrag(): Boolean {
        if (subtitleDragActive) return true
        val source = currentSubtitle ?: return false
        val index = currentSubtitleIndex
        val key = nextSubtitleDragKey.getAndIncrement()
        val moving = detectDragMode(dragStartX, source) == DragMode.MOVE
        if (onSubtitleDragListener?.invoke(EditorWaveformDragEvent.Begin(key, source.stableId, moving)) != true) {
            downOnSelectedSubtitle = false
            currentSubtitle = null
            currentSubtitleIndex = -1
            return false
        }
        if (subtitles.getOrNull(index)?.stableId != source.stableId) {
            onSubtitleDragListener?.invoke(EditorWaveformDragEvent.Finish(key))
            return false
        }
        // initialize()/setSubtitles() borrow live model rows. Only the dragged
        // row is detached, before any MOVE can change its timing fields.
        draggedSourceEntry = source
        currentSubtitle = source.copy().also { subtitles[index] = it }
        currentSubtitleDragKey = key
        subtitleDragActive = true
        return true
    }

    /** Finish once before a touch, lifecycle or document replacement abandons the gesture. */
    fun finishSubtitleDrag() {
        val key = currentSubtitleDragKey
        val wasActive = subtitleDragActive
        val draggedList = subtitles
        val index = currentSubtitleIndex
        val preview = currentSubtitle
        val source = draggedSourceEntry
        // A finish callback may immediately rebind subtitle data. Clear our
        // session first so that reentrant replacements cannot finish it twice.
        subtitleDragActive = false
        currentSubtitleDragKey = 0L
        draggedSourceEntry = null
        downOnSelectedSubtitle = false
        dragMode = DragMode.NONE
        currentSubtitle = null
        currentSubtitleIndex = -1
        try {
            if (wasActive) onSubtitleDragListener?.invoke(EditorWaveformDragEvent.Finish(key))
        } finally {
            // The model may normalize the preview (for example, a resize back
            // to its original range). Borrow its authoritative row again so
            // the next gesture starts with those normalized fields. A Finish
            // callback can replace the document or start a new gesture.
            if (wasActive && source != null && !subtitleDragActive &&
                subtitles === draggedList && subtitles.getOrNull(index) === preview
            ) subtitles[index] = source
        }
    }

    /** 用户拖动视口使播放头离开屏幕时，将播放头强制移到当前视口左边缘。 */
    private fun correctPlayheadAfterViewportDrag() {
        if (durationMs <= 0L) return
        val visibleEndMs = visibleStartMs + visibleDurationMs
        if (playheadMs >= visibleStartMs && playheadMs <= visibleEndMs) return

        val correctedPositionMs = visibleStartMs.coerceIn(0L, durationMs)
        playheadMs = correctedPositionMs
        onDraggedViewportPlayheadCorrection?.invoke(correctedPositionMs)
    }

    private fun notifyIfLimitedPlaybackRangeOutOfView() {
        val index = limitedPlaybackIndex ?: return
        val subtitle = subtitles.getOrNull(index) ?: return
        val visibleEndMs = visibleStartMs + visibleDurationMs
        if (subtitle.endTime < visibleStartMs || subtitle.startTime > visibleEndMs) {
            onLimitedPlaybackRangeOutOfView?.invoke()
        }
    }

    private fun beginPinch(event: MotionEvent) {
        if (event.pointerCount < 2 || width <= 0) return
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)
        pinchStartSpan = hypot(dx, dy).coerceAtLeast(1f)
        pinchStartVisibleDurationMs = visibleDurationMs
        val focusX = (event.getX(0) + event.getX(1)) / 2f
        pinchAnchorTimeMs = xToTime(focusX)
        isPinching = true
    }

    private fun updatePinch(event: MotionEvent) {
        if (!isPinching || event.pointerCount < 2 || width <= 0) return
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)
        val currentSpan = hypot(dx, dy).coerceAtLeast(1f)
        val scaleFactor = currentSpan / pinchStartSpan
        val newDuration = (pinchStartVisibleDurationMs / scaleFactor)
            .toLong()
            .coerceIn(MIN_VISIBLE_MS, MAX_VISIBLE_MS)

        val focusX = (event.getX(0) + event.getX(1)) / 2f
        val newStart = (pinchAnchorTimeMs - focusX / width * newDuration)
            .toLong()
            .coerceIn(0L, max(0L, durationMs - newDuration))
        if (newDuration == visibleDurationMs && newStart == visibleStartMs) return

        visibleDurationMs = newDuration
        visibleStartMs = newStart
        invalidateCache()
        requestVisibleChunks()
        invalidate()
    }

    /**
     * 多指切回单指时，将当前位置设为新的拖动基准。
     * MotionEvent 的 pointer index 会在手指抬起后重新排列，不能继续沿用旧的 event.x 基准。
     */
    private fun rebaseToRemainingPointer(event: MotionEvent, timestamping: Boolean) {
        val liftedIndex = event.actionIndex
        val liftedPointerId = event.getPointerId(liftedIndex)

        var remainingIndex = if (activePointerId != liftedPointerId) {
            event.findPointerIndex(activePointerId)
        } else {
            -1
        }
        if (remainingIndex < 0 || remainingIndex == liftedIndex) {
            remainingIndex = (0 until event.pointerCount).firstOrNull { it != liftedIndex } ?: -1
        }

        if (remainingIndex < 0) {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return
        }

        activePointerId = event.getPointerId(remainingIndex)
        val remainingX = event.getX(remainingIndex)
        lastActiveTouchX = remainingX
        if (timestamping) {
            lastTouchXForTimestamp = remainingX
            return
        }

        dragStartX = remainingX
        dragStartVisibleStartMs = visibleStartMs
        currentSubtitle?.let { subtitle ->
            dragStartStartTime = subtitle.startTime
            dragStartEndTime = subtitle.endTime
        }
    }

    private fun selectSubtitle(index: Int) {
        if (index !in 0 until subtitles.size) return
        selectedIndices = setOf(index)
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        invalidate()
    }

    fun selectSubtitleIndex(index: Int): Boolean {
        if (index !in subtitles.indices) return false
        if (selectedIndices == setOf(index)) return true
        selectedIndices = setOf(index)
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        invalidate()
        return true
    }

    private fun clearSelection() {
        selectedIndices = emptySet()
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        invalidate()
    }

    private fun scheduleSingleTap(x: Float, y: Float) {
        cancelPendingSingleTap()
        val action = Runnable {
            pendingSingleTapSelection = null
            val subtitleIndex = findSubtitleIndex(x, y)
            if (subtitleIndex >= 0) {
                if (subtitleIndex in selectedIndices) clearSelection() else selectSubtitle(subtitleIndex)
            } else {
                if (isInSubtitleArea(y)) clearSelection()
                performWaveformTap(x)
            }
        }
        pendingSingleTapSelection = action
        postDelayed(action, SINGLE_TAP_SELECTION_DELAY_MS)
    }

    internal fun performWaveformTap(x: Float) {
        if (durationMs <= 0 || width <= 0) return
        val target = xToTime(x)
        val action = options.tapAction
        if (action.select) {
            val index = findSubtitleIndexAtX(x)
            if (index >= 0) selectSubtitleIndex(index) else clearSelection()
        }
        browsingAway = false
        onWaveformTap?.invoke(target, action.pause) ?: onTimelineClickListener?.invoke(target.toFloat() / durationMs)
        if (action.center) scrollToTime(target - visibleDurationMs / 2)
    }

    internal fun resumeFollowingPlayhead() {
        browsingAway = false
    }

    private fun cancelPendingSingleTap() {
        pendingSingleTapSelection?.let(::removeCallbacks)
        pendingSingleTapSelection = null
    }

    private fun findSubtitleIndexAtX(x: Float): Int {
        // 选中项绘制在最上层，命中时也应优先。
        var index = visibleSubtitleEndExclusive() - 1
        val visibleStartIndex = firstVisibleSubtitleIndex()
        while (index >= visibleStartIndex) {
            if (index in selectedIndices) {
                val subtitle = subtitles[index]
                if (x in timeToXUnclamped(subtitle.startTime)..timeToXUnclamped(subtitle.endTime)) {
                    return index
                }
            }
            index--
        }

        index = visibleSubtitleEndExclusive() - 1
        while (index >= visibleStartIndex) {
            if (index in selectedIndices) {
                index--
                continue
            }
            val subtitle = subtitles[index]
            if (x in timeToXUnclamped(subtitle.startTime)..timeToXUnclamped(subtitle.endTime)) return index
            index--
        }
        return -1
    }

    private fun findSubtitleIndex(x: Float, y: Float): Int {
        if (!isInSubtitleArea(y)) return -1
        return findSubtitleIndexAtX(x)
    }

    private fun detectDragMode(x: Float, sub: SubtitleEntry): DragMode {
        val sx = timeToXUnclamped(sub.startTime); val ex = timeToXUnclamped(sub.endTime)
        return when {
            abs(x - sx) < 30f -> DragMode.RESIZE_START
            abs(x - ex) < 30f -> DragMode.RESIZE_END
            else -> DragMode.MOVE
        }
    }

    // ==================== 公共 API ====================

    /**
     * 初始化时间轴（不含波形数据）。
     * 调用后立即可渲染，波形区域显示占位灰线，chunk 数据按需加载后自动刷新。
     */
    fun initialize(durationMs: Long, subtitles: List<SubtitleEntry>, positionMs: Long = 0L) {
        finishSubtitleDrag()
        cancelPendingSingleTap()
        browsingAway = false
        this.durationMs = durationMs.coerceAtLeast(0L)
        this.subtitles = subtitles.toMutableList()
        selectedIndices = emptySet()
        limitedPlaybackIndex = null
        onLimitedPlaybackRangeChange?.invoke(null)
        totalChunks = ((this.durationMs + CHUNK_DURATION_MS - 1) / CHUNK_DURATION_MS).toInt()
        isInitialized = true
        val position = positionMs.coerceIn(0L, this.durationMs)
        playheadMs = position
        visibleDurationMs = minOf(DEFAULT_VISIBLE_MS, this.durationMs)
        visibleStartMs = if (position < visibleDurationMs) 0L
            else min(position, this.durationMs - visibleDurationMs)
        clearMediaChunks()
        requestVisibleChunks()
    }

    internal fun hasWaveformChunk(index: Int) = chunkData.get(index) != null

    internal fun updateChunk(chunkIndex: Int, data: WaveformPeaks) {
        if (chunkIndex !in 0 until totalChunks) return
        chunkData.put(chunkIndex, data)
        if (displayMode == DisplayMode.WAVEFORM && chunkIndex in visibleChunks()) {
            invalidateCache()
            postInvalidateOnAnimation()
        }
    }

    fun setCurrentPosition(position: Float) {
        setPlaybackPositionMs((durationMs * position.coerceIn(0f, 1f).toDouble()).roundToLong())
    }

    /** Keep the player's exact millisecond when prioritizing a block on a long timeline. */
    internal fun setPlaybackPositionMs(positionMs: Long) {
        if (durationMs <= 0) return
        val position = positionMs.coerceIn(0L, durationMs)
        if (playheadMs == position) return
        playheadMs = position

        val end = visibleStartMs + visibleDurationMs
        val inView = position >= visibleStartMs && (position < end || position == durationMs && position == end)
        if (inView) browsingAway = false
        if (browsingAway) return
        if (!inView) {
            visibleStartMs = position.coerceIn(0L, max(0L, durationMs - visibleDurationMs))
            invalidateCache()
            requestVisibleChunks()
            lastPlayheadX = timeToX(position)
            invalidate()
            return
        }

        if (lastWindow?.focus != timeToChunkIndex(position)) requestVisibleChunks()
        val newX = timeToX(position)
        val oldX = lastPlayheadX
        if (oldX == newX) return
        lastPlayheadX = newX
        val padding = 10f
        playheadDirtyRect.set(
            (minOf(oldX, newX) - padding).toInt().coerceAtLeast(0),
            0,
            (maxOf(oldX, newX) + padding).toInt().coerceAtMost(width),
            height
        )
        if (playheadDirtyRect.isEmpty) invalidate() else invalidate(playheadDirtyRect)
    }

    /**
     * 跳转到指定时间（如点击字幕列表）。
     * 视口贴左对齐到 timeMs，优先加载该位置附近的 chunk。
     */
    fun seekToTime(timeMs: Long) {
        browsingAway = false
        visibleStartMs = timeMs.coerceIn(0L, max(0L, durationMs - visibleDurationMs))
        invalidateCache()
        requestVisibleChunks()
        invalidate()
    }

    fun setSelectedIndices(indices: Set<Int>) {
        selectedIndices = indices; invalidate()
    }

    fun getSelectedIndices(): Set<Int> = selectedIndices

    fun setSubtitles(list: List<SubtitleEntry>) {
        finishSubtitleDrag()
        subtitles = list.toMutableList()
        selectedIndices = emptySet()
        if (limitedPlaybackIndex?.let { it !in subtitles.indices } == true) {
            limitedPlaybackIndex = null
            onLimitedPlaybackRangeChange?.invoke(null)
        }
        post { invalidate() }
    }

    /** Replace one contiguous subtitle range without copying the entire document. */
    fun replaceSubtitleRange(startIndex: Int, removedCount: Int, inserted: List<SubtitleEntry>): Boolean {
        if (startIndex !in 0..subtitles.size || removedCount < 0 ||
            startIndex + removedCount > subtitles.size
        ) return false
        finishSubtitleDrag()
        val delta = inserted.size - removedCount
        var dirtyLeft = Float.POSITIVE_INFINITY
        var dirtyRight = Float.NEGATIVE_INFINITY
        for (index in startIndex until startIndex + removedCount) {
            val subtitle = subtitles[index]
            dirtyLeft = min(dirtyLeft, timeToX(subtitle.startTime))
            dirtyRight = max(dirtyRight, timeToX(subtitle.endTime))
        }
        inserted.forEach { subtitle ->
            dirtyLeft = min(dirtyLeft, timeToX(subtitle.startTime))
            dirtyRight = max(dirtyRight, timeToX(subtitle.endTime))
        }
        selectedIndices = selectedIndices.mapNotNull { index ->
            when {
                index < startIndex -> index
                index >= startIndex + removedCount -> index + delta
                else -> null
            }
        }.filter { it in 0 until (subtitles.size + delta) }.toSet()
        val previousLimitedPlayback = limitedPlaybackIndex
        limitedPlaybackIndex = limitedPlaybackIndex?.let { index ->
            when {
                index < startIndex -> index
                index >= startIndex + removedCount -> index + delta
                else -> null
            }
        }
        subtitles.subList(startIndex, startIndex + removedCount).clear()
        subtitles.addAll(startIndex, inserted)
        if (previousLimitedPlayback != null && limitedPlaybackIndex == null) {
            onLimitedPlaybackRangeChange?.invoke(null)
        }
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        invalidateSubtitleRegion(dirtyLeft, dirtyRight)
        return true
    }

    /** Update only changed subtitle blocks while keeping the timeline list allocation intact. */
    fun updateSubtitleEntries(changes: Map<Int, SubtitleEntry>, totalCount: Int): Boolean {
        if (subtitles.size != totalCount) return false
        if (changes.keys.any { it !in subtitles.indices }) return false
        if (subtitleDragActive && changes[currentSubtitleIndex]?.let {
                it.stableId != currentSubtitle?.stableId
            } == true) finishSubtitleDrag()
        var dirtyLeft = Float.POSITIVE_INFINITY
        var dirtyRight = Float.NEGATIVE_INFINITY
        changes.forEach { (index, entry) ->
            val previous = subtitles[index]
            dirtyLeft = min(dirtyLeft, min(timeToX(previous.startTime), timeToX(entry.startTime)))
            dirtyRight = max(dirtyRight, max(timeToX(previous.endTime), timeToX(entry.endTime)))
            val preview = currentSubtitle.takeIf { subtitleDragActive && index == currentSubtitleIndex }
            if (preview != null) {
                // A source preview or row refresh must not reconnect the dragged
                // row to the live model or replace its private timing preview.
                preview.index = entry.index
                preview.text = entry.text
                preview.cueIdentifier = entry.cueIdentifier
                preview.cueSettings = entry.cueSettings
                draggedSourceEntry = entry
                subtitles[index] = preview
            } else {
                subtitles[index] = entry
            }
        }
        if (changes.isNotEmpty()) invalidateSubtitleRegion(dirtyLeft, dirtyRight)
        return true
    }

    fun removeSubtitleIndices(deletedIndices: Set<Int>): Boolean {
        if (deletedIndices.isEmpty()) return true
        if (deletedIndices.any { it !in subtitles.indices }) return false
        finishSubtitleDrag()

        val sortedDeleted = deletedIndices.sorted()
        var dirtyLeft = Float.POSITIVE_INFINITY
        var dirtyRight = Float.NEGATIVE_INFINITY
        sortedDeleted.forEach { index ->
            val subtitle = subtitles[index]
            dirtyLeft = min(dirtyLeft, timeToX(subtitle.startTime))
            dirtyRight = max(dirtyRight, timeToX(subtitle.endTime))
        }
        selectedIndices = selectedIndices.mapNotNull { index ->
            if (index in deletedIndices) null else index - sortedDeleted.count { it < index }
        }.toSet()
        limitedPlaybackIndex = limitedPlaybackIndex?.let { index ->
            if (index in deletedIndices) {
                onLimitedPlaybackRangeChange?.invoke(null)
                null
            } else {
                index - sortedDeleted.count { it < index }
            }
        }

        var rangeEnd = sortedDeleted.last()
        var rangeStart = rangeEnd
        for (position in sortedDeleted.dropLast(1).asReversed()) {
            if (position + 1 == rangeStart) {
                rangeStart = position
            } else {
                subtitles.subList(rangeStart, rangeEnd + 1).clear()
                rangeStart = position
                rangeEnd = position
            }
        }
        subtitles.subList(rangeStart, rangeEnd + 1).clear()
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        invalidateSubtitleRegion(dirtyLeft, dirtyRight)
        return true
    }

    private fun firstVisibleSubtitleIndex(): Int {
        // Free dragging can move a row past another without changing list order.
        if (options.collision == WaveformCollision.ALLOW) return 0
        var low = 0
        var high = subtitles.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (subtitles[middle].startTime < visibleStartMs) low = middle + 1 else high = middle
        }
        return (low - 1).coerceAtLeast(0)
    }

    private fun visibleSubtitleEndExclusive(): Int {
        if (options.collision == WaveformCollision.ALLOW) return subtitles.size
        val visibleEndMs = visibleStartMs + visibleDurationMs
        var low = 0
        var high = subtitles.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (subtitles[middle].startTime <= visibleEndMs) low = middle + 1 else high = middle
        }
        return low
    }

    private fun invalidateSubtitleRegion(left: Float, right: Float) {
        if (left == Float.POSITIVE_INFINITY || right == Float.NEGATIVE_INFINITY) return
        val padding = 8f
        val dirty = Rect(
            (left - padding).toInt().coerceAtLeast(0),
            0,
            (right + padding).toInt().coerceAtMost(width),
            height
        )
        if (dirty.left < dirty.right) invalidate(dirty) else invalidate()
    }

    /** Refresh subtitle data without dropping the block currently selected on the timeline. */
    fun setSubtitlesPreserveSelection(list: List<SubtitleEntry>) {
        finishSubtitleDrag()
        val previousSelection = selectedIndices
        val previousLimitedPlayback = limitedPlaybackIndex
        subtitles = list.toMutableList()
        selectedIndices = selectedIndices.filter { it in subtitles.indices }.toSet()
        limitedPlaybackIndex = limitedPlaybackIndex?.takeIf { it in subtitles.indices }
        if (previousLimitedPlayback != null && limitedPlaybackIndex == null) {
            onLimitedPlaybackRangeChange?.invoke(null)
        }
        if (selectedIndices != previousSelection || limitedPlaybackIndex != previousLimitedPlayback) {
            onSelectedIndicesChangeListener?.invoke(selectedIndices)
        }
        post { invalidate() }
    }

    fun setSubtitlesKeepSelection(list: List<SubtitleEntry>, insertedAt: Int) {
        finishSubtitleDrag()
        subtitles = list.toMutableList()
        // 插入位置在选中索引之前或等于时，选中索引 +1
        selectedIndices = selectedIndices.map { if (it >= insertedAt) it + 1 else it }.toSet()
        limitedPlaybackIndex = limitedPlaybackIndex?.let { if (it >= insertedAt) it + 1 else it }
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        post { invalidate() }
    }

    /**
     * 删除字幕后保持选中状态
     * @param list 新的字幕列表
     * @param deletedIndices 被删除的索引集合（删除前的索引）
     */
    fun setSubtitlesAfterDelete(list: List<SubtitleEntry>, deletedIndices: Set<Int>) {
        finishSubtitleDrag()
        subtitles = list.toMutableList()
        // 移除被删除的索引，并调整剩余索引
        val sortedDeleted = deletedIndices.sorted()
        selectedIndices = selectedIndices.mapNotNull { idx ->
            if (idx in deletedIndices) {
                null  // 被删除的索引移除
            } else {
                // 计算有多少个被删除的索引在当前索引之前
                val offset = sortedDeleted.count { it < idx }
                idx - offset
            }
        }.toSet()
        limitedPlaybackIndex = limitedPlaybackIndex?.let { index ->
            if (index in deletedIndices) {
                onLimitedPlaybackRangeChange?.invoke(null)
                null
            } else {
                index - sortedDeleted.count { it < index }
            }
        }
        onSelectedIndicesChangeListener?.invoke(selectedIndices)
        post { invalidate() }
    }

    // ==================== 打轴模式 ====================

    fun startTimestamping(startMs: Long) {
        finishSubtitleDrag()
        cancelPendingSingleTap()
        discardTouchSequenceAfterTimestamping = activePointerId != MotionEvent.INVALID_POINTER_ID
        if (discardTouchSequenceAfterTimestamping) {
            lastTouchXForTimestamp = lastActiveTouchX
        }
        downOnSelectedSubtitle = false
        dragMode = DragMode.NONE
        currentSubtitle = null
        currentSubtitleIndex = -1
        isDraggingWaveform = false
        isPinching = false
        isTimestampingMode = true
        timestampStartMs = startMs
        timestampAnchorX = timeToX(startMs)
        invalidate()
    }

    fun stopTimestamping(): Long {
        isTimestampingMode = false
        val endMs = xToTime(timestampAnchorX)
        // 虚拟缓冲区仅用于打轴手势，退出后恢复普通视口边界。
        val normalMaxStart = maxOf(0L, durationMs - visibleDurationMs)
        if (visibleStartMs !in 0L..normalMaxStart) {
            visibleStartMs = visibleStartMs.coerceIn(0L, normalMaxStart)
            invalidateCache()
            requestVisibleChunks()
        }
        invalidate()
        return endMs
    }

    fun isInTimestampingMode() = isTimestampingMode

    fun getSubtitles(): List<SubtitleEntry> = subtitles.toList()

    /**
     * 兼容旧版 API：一次性传入字幕列表，立即渲染字幕块。
     * 波形数据忽略（由 onChunkRequests 分块加载）。
     * Activity 未迁移到 initialize() 之前调用此方法可确保字幕正常显示。
     */
    fun setTimelineData(
        durationMs: Long,
        subtitles: List<SubtitleEntry>,
        @Suppress("UNUSED_PARAMETER") waveformAmplitudes: FloatArray = FloatArray(0)
    ) {
        initialize(durationMs, subtitles)
    }

    fun scrollToTime(timeMs: Long) {
        visibleStartMs = timeMs.coerceIn(0L, max(0L, durationMs - visibleDurationMs))
        invalidateCache()
        requestVisibleChunks()
        invalidate()
    }

    /**
     * 重新触发可见区域的 chunk 加载请求
     * 用于在回调设置完成后重新加载已缓存的数据
     */
    fun refreshVisibleChunks() {
        lastWindow = null
        requestVisibleChunks()
    }

    // ==================== 公共 API - 振幅缩放 ====================

    /** 放大振幅（每次 ×1.25） */
    fun zoomInAmplitude() {
        amplitudeScale = (amplitudeScale * 1.25f).coerceAtMost(10.0f)
        invalidateCache()
        invalidate()
    }

    /** 缩小振幅（每次 ×0.8） */
    fun zoomOutAmplitude() {
        amplitudeScale = (amplitudeScale * 0.8f).coerceAtLeast(0.2f)
        invalidateCache()
        invalidate()
    }

    /** 重置振幅缩放为默认值 */
    fun resetAmplitudeScale() {
        amplitudeScale = 1.0f
        invalidateCache()
        invalidate()
    }

    // ==================== 公共 API - 显示模式 ====================

    /**
     * 切换显示模式（波形 / 频谱）
     */
    fun setDisplayMode(mode: DisplayMode) {
        if (displayMode == mode) return
        displayMode = mode
        if (mode == DisplayMode.SPECTROGRAM) releaseWaveformBitmap()
        invalidateCache()
        requestVisibleChunks()
        invalidate()
    }
    fun getDisplayMode(): DisplayMode = displayMode

    /** Budget for a non-aligned viewport too, so panning does not resize every tile. */
    fun getSpectrogramCacheDimensions(): Pair<Int, Int>? {
        if (height <= 0) return null
        val h = waveformHeight().toInt().coerceAtLeast(64)
        val visibleCount = ((visibleDurationMs + CHUNK_DURATION_MS - 1) / CHUNK_DURATION_MS).toInt() + 1
        val count = min(totalChunks, visibleCount).coerceAtLeast(1)
        val widthBudget = spectrogramChunks.maxSize() / (count * h * 4)
        val w = Integer.highestOneBit(widthBudget.coerceIn(1, SPECTROGRAM_CHUNK_WIDTH))
        return w to h
    }

    fun updateSpectrogramChunk(chunkIndex: Int, bmp: Bitmap): Boolean {
        val size = getSpectrogramCacheDimensions()
        if (chunkIndex !in visibleChunks() || size == null ||
            bmp.width != size.first || bmp.height != size.second
        ) {
            bmp.recycle()
            return false
        }
        spectrogramChunks.put(chunkIndex, bmp)
        if (displayMode == DisplayMode.SPECTROGRAM) postInvalidateOnAnimation()
        return true
    }

    private fun spectrogramCacheBytes(): Int {
        val target = Runtime.getRuntime().maxMemory() / 8L
        return target.coerceIn(
            MIN_SPECTROGRAM_CACHE_BYTES.toLong(),
            MAX_SPECTROGRAM_CACHE_BYTES.toLong()
        ).toInt()
    }

}
