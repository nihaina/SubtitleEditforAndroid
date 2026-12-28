package com.subtitleedit.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.ImageButton
import android.widget.TextView
import com.subtitleedit.R

internal fun Context.realtimeBackground(color: Int, radiusDp: Int) = GradientDrawable().apply {
    cornerRadius = captionPixels(radiusDp).toFloat()
    setColor(color)
}

/** The painted circles are smaller than their touch targets. */
internal class RealtimeSubtitleControls(private val context: Context) {
    val header = FrameLayout(context)
    val footer = FrameLayout(context)
    val divider = View(context).apply { setBackgroundColor(0x44FFFFFF) }
    private val handle = View(context)
    private var highContrast = false
    val collapse = icon(R.drawable.ic_realtime_collapse, R.string.realtime_subtitle_collapse)
    val font = icon(R.drawable.ic_realtime_font, R.string.realtime_subtitle_preferences)
    val language = TextView(context).apply {
        contentDescription = context.getString(R.string.realtime_subtitle_language_settings)
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(Color.WHITE)
        isSingleLine = true
        setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        background = pill(0x20FFFFFF, 8)
        setPadding(0, 0, 0, 0)
    }
    val latest = TextView(context).apply {
        setText(R.string.realtime_subtitle_latest)
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(Color.WHITE)
        background = pill(0x66000000, 5)
        visibility = View.GONE
    }
    val stop = icon(R.drawable.ic_stop, R.string.realtime_subtitle_stop, stop = true)

    init {
        header.addView(collapse, LayoutParams(dp(36), dp(40), Gravity.START).apply { marginStart = dp(2) })
        header.addView(font, LayoutParams(dp(36), dp(40), Gravity.START).apply { marginStart = dp(38) })
        handle.background = context.realtimeBackground(0x77FFFFFF, 2)
        header.addView(handle, LayoutParams(dp(36), dp(4), Gravity.CENTER))
        header.addView(language, LayoutParams(dp(80), dp(40), Gravity.END).apply { marginEnd = dp(8) })
        footer.addView(latest, LayoutParams(dp(92), dp(44), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = dp(12)
        })
        footer.addView(stop, LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(12)
        })
    }

    fun setContrast(transparentPanel: Boolean) {
        if (highContrast == transparentPanel) return
        highContrast = transparentPanel
        val buttonColor = if (transparentPanel) 0xAA000000.toInt() else 0x20FFFFFF
        collapse.background = pill(buttonColor, 8, 6)
        font.background = pill(buttonColor, 8, 6)
        language.background = pill(buttonColor, 8)
        handle.background = context.realtimeBackground(if (transparentPanel) 0x88000000.toInt() else 0x77FFFFFF, 2)
    }

    private fun icon(drawable: Int, description: Int, stop: Boolean = false) = ImageButton(context).apply {
        contentDescription = context.getString(description)
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(if (stop) Color.BLACK else Color.WHITE)
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        background = if (stop) pill(Color.WHITE, 4, 4) else pill(0x20FFFFFF, 8, 6)
        val horizontal = dp(if (stop) 12 else 10)
        setPadding(horizontal, dp(12), horizontal, dp(12))
    }

    private fun pill(color: Int, vertical: Int, horizontal: Int = 0) = InsetDrawable(
        RippleDrawable(
            ColorStateList.valueOf(if (color == Color.WHITE) 0x33000000 else 0x44FFFFFF),
            context.realtimeBackground(color, 20),
            null,
        ),
        dp(horizontal), dp(vertical), dp(horizontal), dp(vertical),
    )

    private fun dp(value: Int) = context.captionPixels(value)
}
