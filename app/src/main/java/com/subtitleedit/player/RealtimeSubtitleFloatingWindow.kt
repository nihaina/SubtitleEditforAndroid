package com.subtitleedit.player

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import com.subtitleedit.R
import com.subtitleedit.util.realtime.RealtimeCaption
import kotlin.math.abs
import kotlin.math.roundToInt

/** One application overlay. The caption remains the same view when its controls fold away. */
internal class RealtimeSubtitleFloatingWindow(
    private val context: Context,
    initialPlacement: RealtimeWindowPlacement,
    private val onPlacementChanged: (RealtimeWindowPlacement) -> Unit,
    private val onStop: () -> Unit,
    private val onOptionsChanged: (RealtimeSubtitleOptions) -> Unit,
) {
    // An activity can host the same panel in its own window without overlay permission.
    private val windowType = if (context is Activity) WindowManager.LayoutParams.TYPE_APPLICATION
        else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private fun canShow() = context is Activity || Settings.canDrawOverlays(context)
    private var overlay: Overlay? = null
    private var dialog: Dialog? = null
    private var placement = initialPlacement
    private val lines = mutableListOf<RealtimeCaption>()
    private var translationStart = 0
    private var showingHistory = false
    private var captionText = ""
    private var options = RealtimeSubtitleOptions()
    private var expanded = true
    private var finishing = false

    fun updateCaption(position: Int, line: RealtimeCaption, options: RealtimeSubtitleOptions) {
        if (lines.getOrNull(position) == line && this.options == options && showingHistory) return
        val previousCount = lines.size
        when {
            line.original.isEmpty() -> if (position == lines.lastIndex) lines.removeAt(position) else return
            position == lines.size -> lines.add(line)
            else -> lines[position] = line
        }
        overlay?.root?.history?.update(position, previousCount)
        refresh(options)
    }

    fun startTranslationAt(index: Int) {
        // Earlier translations belong to a different language or provider.
        translationStart = index
    }

    fun refresh(options: RealtimeSubtitleOptions) {
        val latest = lines.lastOrNull()
        val translation = options.translation
        show(latest?.display(translation.enabled, translation.bilingual).orEmpty(), options, false, latest != null)
    }

    fun render(text: String, options: RealtimeSubtitleOptions, listening: Boolean = false) {
        show(text, options, listening, false)
    }

    private fun show(text: String, options: RealtimeSubtitleOptions, listening: Boolean, history: Boolean) {
        if (!canShow()) {
            hide()
            return
        }
        val current = overlay
        val changed = this.options != options || showingHistory != history
        showingHistory = history
        val textChanged = captionText != text
        this.options = options
        captionText = text
        if (current == null || current.root.parent == null) {
            attach()
        } else {
            if (changed) current.root.applyOptions() else current.root.bindLatest()
            if (changed || (!expanded && (textChanged || current.root.isLayoutRequested))) updatePlacement(current)
        }
        overlay?.root?.caption?.alpha = if (listening && options.opacity >= 60) 0.6f else 1f
    }

    fun hide() {
        dialog?.dismiss()
        dialog = null
        val current = overlay ?: return
        overlay = null
        try {
            if (current.root.parent != null) current.manager.removeViewImmediate(current.root)
        } catch (_: IllegalArgumentException) {
            // The system already detached the overlay.
        }
    }

    private fun attach() {
        try {
            val windowContext = if (context !is Activity && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?: return
                context.createDisplayContext(display).createWindowContext(windowType, null)
            } else {
                context
            }
            val manager = windowContext.getSystemService(WindowManager::class.java) ?: return
            val root = RealtimeCaptionLayout(windowContext)
            val current = Overlay(manager, root, createLayoutParams())
            root.applyOptions()
            updatePlacement(current)
            manager.addView(root, current.params)
            overlay = current
        } catch (_: WindowManager.BadTokenException) {
            hide()
        } catch (_: WindowManager.InvalidDisplayException) {
            hide()
        } catch (_: SecurityException) {
            hide()
        }
    }

    @Suppress("RtlHardcoded")
    private fun createLayoutParams() = WindowManager.LayoutParams(
        WRAP_CONTENT, WRAP_CONTENT,
        windowType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        setTitle("RealtimeSubtitle")
        gravity = Gravity.TOP or Gravity.LEFT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            fitInsetsTypes = systemInsets()
            isFitInsetsIgnoringVisibility = true
        }
    }

    @Suppress("DEPRECATION")
    private fun usableSize(manager: WindowManager): Point = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val metrics = manager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(systemInsets())
        Point(metrics.bounds.width() - insets.left - insets.right, metrics.bounds.height() - insets.top - insets.bottom)
    } else {
        Point().also { manager.defaultDisplay.getSize(it) }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun systemInsets() = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()

    private fun updatePlacement(current: Overlay) {
        val root = current.root
        val screen = usableSize(current.manager)
        current.screenWidth = screen.x.coerceAtLeast(1)
        current.screenHeight = screen.y.coerceAtLeast(1)
        val preferredWidth = if (placement.widthDp > 0) root.context.captionPixels(placement.widthDp)
            else minOf(screen.x - root.context.captionPixels(32), root.context.captionPixels(640))
        val width = preferredWidth.coerceIn(current.minWidth, current.screenWidth)
        val height = if (expanded) {
            root.context.captionPixels(placement.heightDp).coerceIn(current.minHeight, current.screenHeight)
        } else if (options.showBilingual && showingHistory) {
            // Each language independently limits itself to its last two lines.
            current.screenHeight
        } else {
            root.context.captionPixels((options.fontSize * root.resources.configuration.fontScale * 3).roundToInt() + 8)
        }
        root.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height.coerceAtMost(current.screenHeight), if (expanded) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST),
        )
        val params = current.params
        val resized = params.width != width || params.height != root.measuredHeight
        params.width = width
        params.height = root.measuredHeight
        // Anchor both modes at the same point, even if the panel has to move inwards at an edge.
        val x = (current.screenWidth * placement.centerX - width / 2f).roundToInt().coerceIn(0, current.travelX)
        val y = (current.screenHeight * placement.centerY - root.anchorY(params.height)).roundToInt().coerceIn(0, current.travelY)
        if (!resized && params.x == x && params.y == y) return
        params.x = x
        params.y = y
        applyLayout(current)
    }

    private fun applyLayout(current: Overlay) {
        if (current.root.parent == null) return
        try {
            current.manager.updateViewLayout(current.root, current.params)
        } catch (_: IllegalArgumentException) {
            hide()
        } catch (_: SecurityException) {
            hide()
        }
    }

    fun beginFinishing() {
        finishing = true
        dialog?.dismiss()
        dialog = null
    }

    fun askToSave(
        error: String?,
        hasTranslations: Boolean,
        defaultFileName: String,
        onDiscard: () -> Unit,
        onSave: (fileName: String, includeTimes: Boolean, includeTranslations: Boolean) -> Unit,
    ): Boolean {
        options = options.copy(
            saveFileName = options.saveFileName.ifEmpty { defaultFileName },
            includeTranslations = if (hasTranslations) options.includeTranslations ?: false else null,
        )
        return openSettings(RealtimeSubtitleSettingsPage.SAVE, error, onDiscard) {
            options = it
            onSave(it.saveFileName, it.includeTimes, it.includeTranslations == true)
        }
    }

    private fun openSettings(
        page: RealtimeSubtitleSettingsPage,
        saveError: String? = null,
        onDiscard: () -> Unit = {},
        onConfirm: (RealtimeSubtitleOptions) -> Unit = onOptionsChanged,
    ): Boolean {
        val current = overlay ?: return false
        if (finishing && page != RealtimeSubtitleSettingsPage.SAVE) return false
        if (dialog?.isShowing == true || !canShow()) return false
        try {
            val sheet = realtimeSubtitleDialog(
                current.root.context, page, options, current.screenWidth, windowType, saveError, onDiscard, onConfirm,
            )
            sheet.setOnDismissListener { if (dialog === sheet) dialog = null }
            sheet.show()
            dialog = sheet
            if (page == RealtimeSubtitleSettingsPage.SAVE) current.root.visibility = View.GONE
            return true
        } catch (_: WindowManager.BadTokenException) {
            hide()
        } catch (_: WindowManager.InvalidDisplayException) {
            hide()
        } catch (_: SecurityException) {
            hide()
        }
        return false
    }

    private fun toggleExpanded() {
        val current = overlay ?: return
        expanded = !expanded
        current.root.applyOptions()
        updatePlacement(current)
    }

    private inner class RealtimeCaptionLayout(context: Context) : LinearLayout(context) {
        val caption = PlayerOverlayCaptionView(context, compact = true, followLatest = true)
        private val bilingual = RealtimeBilingualCaptionView(context, compact = true)
        private val panel = GradientDrawable()
        private val controls = RealtimeSubtitleControls(context)
        val history = RealtimeCaptionList(context, lines, ::toggleExpanded) { following ->
            controls.latest.visibility = if (following) GONE else VISIBLE
        }
        private val dragSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var drag: DragState? = null
        private var resize: EdgeResize? = null

        init {
            orientation = VERTICAL
            background = panel
            addView(controls.header, LayoutParams(MATCH_PARENT, context.captionPixels(40)))
            addView(caption)
            addView(bilingual, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(history, LayoutParams(MATCH_PARENT, 0, 1f).apply {
                marginStart = context.captionPixels(10)
                marginEnd = marginStart
            })
            controls.latest.setOnClickListener { history.followLatest() }
            addView(controls.divider, LayoutParams(MATCH_PARENT, 1).apply {
                marginStart = context.captionPixels(16)
                marginEnd = marginStart
            })
            addView(controls.footer, LayoutParams(MATCH_PARENT, context.captionPixels(68)))
            controls.collapse.setOnClickListener { toggleExpanded() }
            controls.font.setOnClickListener { openSettings(RealtimeSubtitleSettingsPage.APPEARANCE) }
            controls.language.setOnClickListener { openSettings(RealtimeSubtitleSettingsPage.LANGUAGE) }
            controls.stop.setOnClickListener { onStop() }
            controls.header.setOnTouchListener { view, event -> handleDrag(view, event) }
            caption.setOnClickListener { toggleExpanded() }
            caption.setOnTouchListener { view, event -> handleDrag(view, event) }
            bilingual.contentDescription = context.getString(R.string.realtime_subtitle_expand)
            bilingual.setOnClickListener { toggleExpanded() }
            bilingual.setOnTouchListener { view, event -> handleDrag(view, event) }
        }

        fun anchorY(windowHeight: Int) = if (bilingual.visibility == VISIBLE) bilingual.anchorY else windowHeight / 2f

        fun bindLatest() {
            if (bilingual.visibility == VISIBLE) {
                bilingual.bindLive(lines, options, translationStart)
            } else if (caption.visibility == VISIBLE) {
                caption.setCaption(captionText, null)
            }
        }

        fun applyOptions() {
            val visible = if (expanded) VISIBLE else GONE
            controls.header.visibility = visible
            controls.divider.visibility = visible
            controls.footer.visibility = visible
            controls.language.text = options.languageLabel(context)
            controls.latest.visibility = if (showingHistory && !history.following) VISIBLE else GONE
            val browsing = expanded && showingHistory
            val strips = !expanded && showingHistory && options.showBilingual
            history.visibility = if (browsing) VISIBLE else GONE
            history.applyOptions(options)
            caption.visibility = if (browsing || strips) GONE else VISIBLE
            bilingual.visibility = if (strips) VISIBLE else GONE
            bindLatest()
            panel.cornerRadius = context.captionPixels(if (expanded) 28 else 7).toFloat()
            panel.setColor(if (strips) Color.TRANSPARENT else options.backgroundColor)
            controls.setContrast(options.opacity < 60)
            caption.layoutParams = if (expanded) LayoutParams(MATCH_PARENT, 0, 1f).apply {
                marginStart = context.captionPixels(10)
                marginEnd = marginStart
            } else LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            caption.applyStyle(options.captionStyle(), force = true)
            caption.contentDescription = context.getString(
                if (expanded) R.string.realtime_subtitle_collapse else R.string.realtime_subtitle_expand,
            )
        }

        // Give buttons and subtitle taps their usual events until an edge actually moves.
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            val current = this@RealtimeSubtitleFloatingWindow.overlay ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resize = if (expanded) current.edgeAt(event) else null
                }
                MotionEvent.ACTION_MOVE -> return resize?.let { resizeWindow(current, it, event) } == true
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> resize = null
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val state = resize ?: return super.onTouchEvent(event)
            val current = this@RealtimeSubtitleFloatingWindow.overlay ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> resizeWindow(current, state, event)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resize = null
                    if (state.moved) onPlacementChanged(placement)
                }
            }
            return true
        }

        private fun resizeWindow(current: Overlay, edge: EdgeResize, event: MotionEvent): Boolean {
            val dx = (event.rawX - edge.rawX).roundToInt()
            val dy = (event.rawY - edge.rawY).roundToInt()
            if (!edge.moved && abs(dx * edge.horizontal) <= dragSlop && abs(dy * edge.vertical) <= dragSlop) return false
            edge.moved = true
            val start = edge.bounds
            val params = current.params
            // Each edge moves independently. The opposite edge remains under the same screen coordinate.
            val left = if (edge.horizontal < 0) (start.left + dx).coerceIn(0, start.right - current.minWidth) else start.left
            val right = if (edge.horizontal > 0) (start.right + dx).coerceIn(start.left + current.minWidth, current.screenWidth) else start.right
            val top = if (edge.vertical < 0) (start.top + dy).coerceIn(0, start.bottom - current.minHeight) else start.top
            val bottom = if (edge.vertical > 0) (start.bottom + dy).coerceIn(start.top + current.minHeight, current.screenHeight) else start.bottom
            params.x = left
            params.y = top
            params.width = right - left
            params.height = bottom - top
            val density = resources.displayMetrics.density
            placement = placement.copy(
                centerX = current.centerX,
                centerY = current.centerY,
                widthDp = if (edge.horizontal != 0) (params.width / density).roundToInt() else placement.widthDp,
                heightDp = if (edge.vertical != 0) (params.height / density).roundToInt() else placement.heightDp,
            )
            applyLayout(current)
            return true
        }

        private fun handleDrag(view: View, event: MotionEvent): Boolean {
            val current = this@RealtimeSubtitleFloatingWindow.overlay ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> drag = DragState(event.rawX, event.rawY, current.params.x, current.params.y)
                MotionEvent.ACTION_MOVE -> {
                    val state = drag ?: return false
                    val dx = (event.rawX - state.startX).roundToInt()
                    val dy = (event.rawY - state.startY).roundToInt()
                    if (abs(dx) > dragSlop || abs(dy) > dragSlop) state.moved = true
                    if (!state.moved) return true
                    val x = (state.windowX + dx).coerceIn(0, current.travelX)
                    val y = (state.windowY + dy).coerceIn(0, current.travelY)
                    if (x != current.params.x || y != current.params.y) {
                        current.params.x = x
                        current.params.y = y
                        placement = placement.copy(centerX = current.centerX, centerY = current.centerY)
                        applyLayout(current)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val state = drag ?: return false
                    drag = null
                    if (state.moved) onPlacementChanged(placement)
                    else if (event.actionMasked == MotionEvent.ACTION_UP && (view === caption || view === bilingual)) {
                        view.performClick()
                    }
                }
            }
            return true
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            drag = null
            resize = null
            post {
                val current = this@RealtimeSubtitleFloatingWindow.overlay ?: return@post
                if (current.root !== this || parent == null) return@post
                applyOptions()
                updatePlacement(current)
                dialog?.window?.setLayout(context.realtimeDialogWidth(usableSize(current.manager).x), WRAP_CONTENT)
            }
        }
    }

    private class Overlay(
        val manager: WindowManager,
        val root: RealtimeCaptionLayout,
        val params: WindowManager.LayoutParams,
    ) {
        var screenWidth = 1
        var screenHeight = 1
        val minWidth get() = minOf(screenWidth, root.context.captionPixels(208))
        val minHeight get() = minOf(screenHeight, root.context.captionPixels(160))
        val travelX get() = (screenWidth - params.width).coerceAtLeast(0)
        val travelY get() = (screenHeight - params.height).coerceAtLeast(0)
        val centerX get() = (params.x + params.width / 2f) / screenWidth
        val centerY get() = (params.y + root.anchorY(params.height)) / screenHeight

        fun edgeAt(event: MotionEvent): EdgeResize? {
            val inset = root.context.captionPixels(14)
            fun side(offset: Float, size: Int) = when {
                offset <= inset -> -1
                offset >= size - inset -> 1
                else -> 0
            }
            val horizontal = side(event.x, params.width)
            val vertical = side(event.y, params.height)
            if (horizontal == 0 && vertical == 0) return null
            return EdgeResize(
                event.rawX, event.rawY, horizontal, vertical,
                Rect(params.x, params.y, params.x + params.width, params.y + params.height),
            )
        }
    }

    private data class EdgeResize(
        val rawX: Float,
        val rawY: Float,
        val horizontal: Int,
        val vertical: Int,
        val bounds: Rect,
        var moved: Boolean = false,
    )

    private data class DragState(
        val startX: Float,
        val startY: Float,
        val windowX: Int,
        val windowY: Int,
        var moved: Boolean = false,
    )
}
