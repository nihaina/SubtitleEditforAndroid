package com.subtitleedit.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.text.Layout
import android.util.TypedValue
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView
import com.subtitleedit.util.realtime.RealtimeCaption
import kotlin.math.roundToInt

/** Keep each language's line breaks and visible tail independent of the other. */
internal class RealtimeBilingualCaptionView(context: Context, compact: Boolean) : LinearLayout(context) {
    private val original = Lines(context, compact)
    private val translation = Lines(context, compact)

    init {
        orientation = VERTICAL
        addView(original, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(translation, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.captionPixels(9)
        })
    }

    // A new source line grows upwards, a new translation line grows downwards.
    // Keep their gap still so that revising one cannot move the other.
    val anchorY: Float
        get() = if (translation.visibility == VISIBLE) {
            (measuredHeight + original.measuredHeight - translation.measuredHeight) / 2f
        } else measuredHeight / 2f

    fun bind(line: RealtimeCaption, options: RealtimeSubtitleOptions) {
        original.bind(line.original, options, line.pending)
        val translated = line.translated?.takeUnless { it == line.original }.orEmpty()
        // Reserve space for the first translation without painting an empty black strip.
        translation.visibility = if (line.pending || translated.isNotBlank()) VISIBLE else GONE
        translation.bind(translated, options, line.pending)
    }

    private class Lines(context: Context, private val compact: Boolean) : AppCompatTextView(context) {
        private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val radius = context.captionPixels(6).toFloat()
        private val gap = context.captionPixels(4)
        private var firstLine = 0
        private var stripHeight = 0
        private var pending = false
        private var tail: Shader? = null

        init {
            includeFontPadding = false
            setTextColor(Color.WHITE)
            setPadding(context.captionPixels(5), 0, context.captionPixels(5), 0)
            // Avoid rebalancing earlier lines whenever the recognizer appends a word.
            breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }

        fun bind(value: String, options: RealtimeSubtitleOptions, pending: Boolean) {
            val size = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, options.fontSize.toFloat(), resources.displayMetrics,
            )
            if (backgroundPaint.color != options.backgroundColor) {
                backgroundPaint.color = options.backgroundColor
                setShadowLayer(if (options.opacity < 40) context.captionPixels(2).toFloat() else 0f, 0f, 0f, Color.BLACK)
                invalidate()
            }
            val textChanged = text.toString() != value
            if (textSize == size && !textChanged && this.pending == pending) return
            this.pending = pending
            if (textSize != size) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            if (textChanged) text = value
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val layout = layout ?: return
            firstLine = if (compact) (layout.lineCount - 2).coerceAtLeast(0) else 0
            val count = layout.lineCount - firstLine
            stripHeight = maxOf((textSize * 1.4f).roundToInt(), paint.fontMetricsInt.let { it.descent - it.ascent })
            setMeasuredDimension(measuredWidth, resolveSize(count * stripHeight + (count - 1) * gap, heightMeasureSpec))

            val last = layout.lineCount - 1
            val right = layout.getLineRight(last)
            val left = layout.getLineLeft(last)
            tail = if (pending && right - left > 3 * textSize) {
                val end = if (layout.getParagraphDirection(last) < 0) left else right
                val start = end - layout.getParagraphDirection(last) * 1.5f * textSize
                LinearGradient(start, 0f, end, 0f, Color.WHITE, 0x77FFFFFF, Shader.TileMode.CLAMP)
            } else null
        }

        override fun onDraw(canvas: Canvas) {
            if (text.isEmpty()) return
            val layout = layout ?: return
            paint.color = currentTextColor
            for (line in firstLine until layout.lineCount) {
                val y = (line - firstLine) * (stripHeight + gap)
                val top = layout.getLineTop(line)
                val bottom = layout.getLineBottom(line)
                canvas.drawRoundRect(0f, y.toFloat(), width.toFloat(), (y + stripHeight).toFloat(),
                    radius, radius, backgroundPaint)
                val saved = canvas.save()
                canvas.translate(paddingLeft.toFloat(), y + (stripHeight - (bottom - top)) / 2f - top)
                canvas.clipRect(0, top, layout.width, bottom)
                paint.shader = if (line == layout.lineCount - 1) tail else null
                layout.draw(canvas)
                canvas.restoreToCount(saved)
            }
            paint.shader = null
        }
    }
}
