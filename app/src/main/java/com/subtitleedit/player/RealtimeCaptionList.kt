package com.subtitleedit.player

import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.subtitleedit.util.realtime.RealtimeCaption

/** Expanded history. The last row is revised in place until VAD finishes the utterance. */
internal class RealtimeCaptionList(
    context: Context,
    private val lines: List<RealtimeCaption>,
    private val onTap: () -> Unit,
    private val onFollowingChanged: (Boolean) -> Unit,
) : RecyclerView(context) {
    private val manager = LinearLayoutManager(context).apply { stackFromEnd = true }
    private var options = RealtimeSubtitleOptions()
    private var touching = false
    var following = true
        private set(value) {
            if (field == value) return
            field = value
            onFollowingChanged(value)
        }

    private class Holder(val caption: PlayerOverlayCaptionView) : ViewHolder(caption)
    private val rows = object : Adapter<Holder>() {
        override fun getItemCount() = lines.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(PlayerOverlayCaptionView(context, compact = true, followLatest = true).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.captionPixels(5)
                }
                setOnClickListener { onTap() }
            })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.caption.applyStyle(options.captionStyle())
            holder.caption.setCaption(lines[position].display(options.translation.enabled, options.translation.bilingual), null)
        }
    }

    init {
        layoutManager = manager
        adapter = rows
        itemAnimator = null
        isVerticalScrollBarEnabled = true
        addOnScrollListener(object : OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0 && (touching || scrollState != SCROLL_STATE_IDLE)) following = !canScrollVertically(1)
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == SCROLL_STATE_IDLE && !touching) following = !canScrollVertically(1)
            }
        })
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touching = true
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            touching = false
            if (following && scrollState == SCROLL_STATE_IDLE) followLatest()
        }
        return handled
    }

    fun followLatest() {
        stopScroll()
        following = true
        if (lines.isNotEmpty()) manager.scrollToPositionWithOffset(lines.lastIndex, 0)
    }

    fun applyOptions(value: RealtimeSubtitleOptions) {
        if (options == value) return
        options = value
        rows.notifyItemRangeChanged(0, lines.size)
        if (following && !touching) followLatest()
    }

    fun update(position: Int, previousCount: Int) {
        when {
            lines.size > previousCount -> rows.notifyItemInserted(position)
            lines.size < previousCount -> rows.notifyItemRemoved(position)
            else -> rows.notifyItemChanged(position)
        }
        if (following && !touching && scrollState == SCROLL_STATE_IDLE) followLatest()
    }
}

internal fun RealtimeSubtitleOptions.captionStyle() = PlayerFloatingSubtitleStyle(
    fontSize = fontSize,
    leftMarginPercent = 0,
    backgroundColorArgb = Color.TRANSPARENT,
    outlineColorArgb = if (opacity < 40) 0x99000000.toInt() else Color.TRANSPARENT,
)
