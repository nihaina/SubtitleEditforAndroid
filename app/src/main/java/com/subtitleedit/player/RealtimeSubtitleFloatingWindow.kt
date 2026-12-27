package com.subtitleedit.player

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.subtitleedit.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** Floating caption window with the controls dedicated to realtime subtitles. */
internal class RealtimeSubtitleFloatingWindow(
    context: Context,
    initialPosition: PlayerFloatingSubtitlePosition?,
    private val onPositionChanged: (PlayerFloatingSubtitlePosition) -> Unit,
    private val onStop: () -> Unit,
    private val onFontSizeDelta: (Int) -> Unit,
) {
    private val app = context.applicationContext
    private var overlay: Overlay? = null
    private var position = initialPosition
    private var captionText = ""
    private var style = PlayerFloatingSubtitleStyle()
    private var expanded = true

    fun render(text: String, style: PlayerFloatingSubtitleStyle) {
        if (!Settings.canDrawOverlays(app)) {
            hide()
            return
        }
        val current = overlay
        val measureAgain = captionText != text || this.style != style
        captionText = text
        this.style = style
        if (current != null && current.root.parent != null) {
            updateContent(current, measureAgain)
        } else {
            attach()
        }
    }

    fun hide() {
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
            val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return
            val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                app.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } else {
                app
            }
            val manager = windowContext.getSystemService(WindowManager::class.java) ?: return
            val root = RealtimeCaptionLayout(windowContext)
            val current = Overlay(manager, root, createLayoutParams())
            updateContent(current, measureAgain = true)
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
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        setTitle(WINDOW_TITLE)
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

    private fun updateContent(current: Overlay, measureAgain: Boolean) {
        // The dedicated window supplies the dark panel background. Keep the
        // reused caption renderer transparent inside that panel.
        current.root.caption.applyStyle(style.copy(backgroundColorArgb = Color.TRANSPARENT))
        current.root.caption.setCaption(captionText, null)
        current.root.caption.visibility = if (captionText.isEmpty()) View.GONE else View.VISIBLE
        current.root.controls.setExpanded(expanded)
        if (!measureAgain) return
        current.params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        current.params.alpha = 1f
        updatePlacement(current)
    }

    private fun updatePlacement(current: Overlay) {
        val root = current.root
        val screen = usableSize(current.manager)
        current.params.width = (screen.x - root.context.pixels(24)).coerceIn(1, root.context.pixels(640))
        root.measure(View.MeasureSpec.makeMeasureSpec(current.params.width, View.MeasureSpec.EXACTLY), 0)
        current.travelY = (screen.y - root.measuredHeight).coerceAtLeast(0)
        current.screenHeight = screen.y.coerceAtLeast(1)
        current.params.x = (screen.x - current.params.width).coerceAtLeast(0) / 2
        current.params.y = if (position == null) {
            (current.travelY - root.context.pixels(DEFAULT_BOTTOM_SPACING_DP)).coerceAtLeast(0)
        } else {
            (current.screenHeight * position!!.y).roundToInt().coerceIn(0, current.travelY)
        }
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

    private fun toggleExpanded() {
        expanded = !expanded
        overlay?.let { updateContent(it, measureAgain = true) }
    }

    private inner class RealtimeCaptionLayout(context: Context) : LinearLayout(context) {
        val caption = PlayerOverlayCaptionView(context)
        val controls = RealtimeSubtitleFloatingControls(context)
        private val dragSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var drag: DragState? = null

        init {
            orientation = VERTICAL
            background = roundedBackground(0xFF202020.toInt(), 28)
            addView(controls.header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(caption, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(controls.divider, LayoutParams(MATCH_PARENT, dp(1)))
            addView(controls.footer, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.expand.setOnClickListener { toggleExpanded() }
            controls.font.setOnClickListener { onFontSizeDelta(FONT_SIZE_STEP) }
            controls.font.setOnLongClickListener {
                onFontSizeDelta(-FONT_SIZE_STEP)
                true
            }
            controls.stop.setOnClickListener { onStop() }
            controls.handle.setOnTouchListener { _, event -> handleDrag(event) }
            caption.setOnTouchListener { _, event -> handleDrag(event) }
        }

        private fun handleDrag(event: MotionEvent): Boolean {
            val current = this@RealtimeSubtitleFloatingWindow.overlay ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drag = DragState(event.rawX, event.rawY, current.params.y)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val state = drag ?: return false
                    val dx = (event.rawX - state.startX).roundToInt()
                    val dy = (event.rawY - state.startY).roundToInt()
                    if (abs(dx) > dragSlop || abs(dy) > dragSlop) state.moved = true
                    if (!state.moved) return true
                    val y = (state.windowY + dy).coerceIn(0, current.travelY)
                    if (y != current.params.y) {
                        current.params.y = y
                        position = PlayerFloatingSubtitlePosition(y.toFloat() / current.screenHeight)
                        applyLayout(current)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val state = drag
                    drag = null
                    if (state?.moved == true) position?.let(onPositionChanged)
                    return true
                }
            }
            return false
        }

        private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    }

    private class RealtimeSubtitleFloatingControls(private val context: Context) {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(4))
        }
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(10))
        }
        val divider = View(context).apply { setBackgroundColor(0x553F3F3F) }
        val expand = textButton("↗", "展开或收起实时字幕控件")
        val font = textButton("Tᵀ", "调整字幕字号")
        val handle = View(context).apply {
            background = roundedBackground(0xFF888888.toInt(), 8)
        }
        val language = textButton("自动", "字幕翻译暂未启用").apply { isEnabled = false; alpha = 0.7f }
        val stop = iconButton(R.drawable.ic_stop, "停止实时字幕").apply {
            background = roundedBackground(0xFFFFFFFF.toInt(), 100)
            imageTintList = ContextCompat.getColorStateList(context, android.R.color.black)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        init {
            header.addView(expand, buttonParams())
            header.addView(font, buttonParams())
            header.addView(handle, LinearLayout.LayoutParams(dp(88), dp(8)).apply {
                weight = 1f
                marginStart = dp(24)
                marginEnd = dp(24)
            })
            header.addView(language, LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)))
            footer.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            footer.addView(stop, LinearLayout.LayoutParams(dp(56), dp(56)))
        }

        fun setExpanded(expanded: Boolean) {
            val visibility = if (expanded) View.VISIBLE else View.GONE
            divider.visibility = visibility
            footer.visibility = visibility
        }

        private fun buttonParams() = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }

        private fun textButton(text: String, description: String) = TextView(context).apply {
            this.text = text
            this.contentDescription = description
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 19f
            gravity = Gravity.CENTER
            background = roundedBackground(0x443F3F3F, 24)
            isClickable = true
            isFocusable = true
        }

        private fun iconButton(icon: Int, description: String) = ImageButton(context).apply {
            setImageResource(icon)
            contentDescription = description
            imageTintList = ContextCompat.getColorStateList(context, android.R.color.white)
            background = roundedBackground(0x443F3F3F, 24)
            isClickable = true
            isFocusable = true
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    }

    private data class Overlay(
        val manager: WindowManager,
        val root: RealtimeCaptionLayout,
        val params: WindowManager.LayoutParams,
    ) {
        var travelY = 0
        var screenHeight = 1
    }

    private data class DragState(
        val startX: Float,
        val startY: Float,
        val windowY: Int,
        var moved: Boolean = false,
    )

    private companion object {
        const val WINDOW_TITLE = "RealtimeSubtitle"
        const val DEFAULT_BOTTOM_SPACING_DP = 48
        const val FONT_SIZE_STEP = 2
        const val MATCH_PARENT = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP_CONTENT = LinearLayout.LayoutParams.WRAP_CONTENT

        fun Context.pixels(dp: Int) = (dp * resources.displayMetrics.density).roundToInt()

        fun roundedBackground(color: Int, radiusDp: Int) = GradientDrawable().apply {
            cornerRadius = radiusDp.toFloat()
            setColor(color)
        }
    }
}
