package com.subtitleedit.adapter

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.subtitleedit.R
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.util.SearchTextMatcher
import com.subtitleedit.util.SubtitleTimeConflict
import com.subtitleedit.util.TimeUtils
import com.subtitleedit.view.SubtitleTextView
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 字幕列表适配器
 * 支持点击编辑、长按菜单、多选功能
 * 
 * 使用 SubtitleEntry 对象本身（而非 position）来跟踪选中状态，
 * 这样在数据变化时选中状态不会错位
 */
class SubtitleAdapter(
    private val onItemClick: (SubtitleEntry, Int) -> Unit,
    private val onItemLongClick: (SubtitleEntry, Int) -> Unit,
    private val onTimeClick: (SubtitleEntry, Int, Boolean) -> Unit, // isStartTime
    private val onTextClick: (SubtitleEntry, Int) -> Unit,
    private val onJumpToTimeClick: (SubtitleEntry, Int) -> Unit, // 跳转到字幕时间
    private val onSetTimeClick: (SubtitleEntry, Int) -> Unit, // 设置字幕时间为当前进度
    private var hasPlayableMedia: Boolean = false,
    private val onSelectionChanged: (() -> Unit)? = null, // 选中状态变化回调
    private val onFormatMetadataClick: ((SubtitleEntry, Int) -> Unit)? = null
) : ListAdapter<SubtitleEntry, SubtitleAdapter.SubtitleViewHolder>(SubtitleDiffCallback()) {

    fun setHasPlayableMedia(value: Boolean) {
        if (hasPlayableMedia == value) return
        hasPlayableMedia = value
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    // 使用对象引用跟踪选中状态，而非 data class 的可变字段哈希值。
    // 翻译、转录或编辑文本后，条目仍保持原有选中状态。
    private val selectedEntries: MutableSet<SubtitleEntry> =
        Collections.newSetFromMap(IdentityHashMap())

    internal var compactList = false
        set(value) {
            if (value == field) return
            field = value
            // A style change replaces the row hierarchy, not the document or selection.
            if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
        }

    internal var subtitleLines = 2
        set(value) {
            if (value == field) return
            field = value
            notifyAllItemsChanged(PAYLOAD_SUBTITLE_LINES)
        }

    internal var listTimeFontSizeSp = 12
        set(value) {
            if (value == field) return
            field = value
            notifyAllItemsChanged(PAYLOAD_APPEARANCE)
        }

    internal var listSubtitleFontSizeSp = 14
        set(value) {
            if (value == field) return
            field = value
            notifyAllItemsChanged(PAYLOAD_APPEARANCE)
        }

    internal var subtitleIndexRight = false
        set(value) {
            if (value == field) return
            field = value
            notifyAllItemsChanged(PAYLOAD_APPEARANCE)
        }

    internal var listShowTimestamps = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var listShowIndex = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var listShowJump = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var listShowSetTime = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var selectedShowTimestamps = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var selectedShowIndex = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var selectedShowJump = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var selectedShowSetTime = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    internal var actionButtonsHorizontal = true
        set(value) { if (value != field) { field = value; notifyAllItemsChanged(PAYLOAD_APPEARANCE) } }
    /** Timeline subtitle blocks use the selected-info layout without becoming list selections. */
    internal var selectedWaveformPositions: Set<Int> = emptySet()
        set(value) {
            val normalized = value.toSet()
            if (normalized == field) return
            field = normalized
            notifyAllItemsChanged(PAYLOAD_APPEARANCE)
        }

    override fun getItemViewType(position: Int): Int = if (compactList) TYPE_COMPACT else TYPE_CARD

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SubtitleViewHolder {
        val compact = viewType == TYPE_COMPACT
        val view = LayoutInflater.from(parent.context)
            .inflate(if (compact) R.layout.item_subtitle_compact else R.layout.item_subtitle, parent, false)
        return SubtitleViewHolder(view, compact)
    }

    override fun onBindViewHolder(holder: SubtitleViewHolder, position: Int) {
        val listSelected = isSelected(position)
        holder.bind(getItem(position), position, listSelected, listSelected || position in selectedWaveformPositions)
    }

    override fun onCurrentListChanged(previousList: MutableList<SubtitleEntry>, currentList: MutableList<SubtitleEntry>) {
        super.onCurrentListChanged(previousList, currentList)
        if (searchQuery.isEmpty()) return
        val previousId = previousList.getOrNull(searchHighlightPosition)?.stableId
        if (previousId == currentList.getOrNull(searchHighlightPosition)?.stableId) return
        // A remove/move may reuse a holder at the same search position without rebinding its text/background.
        val movedPosition = previousId?.let { id -> currentList.indexOfFirst { it.stableId == id } } ?: -1
        setOf(movedPosition, searchHighlightPosition).filter { it in currentList.indices }
            .forEach { notifyItemChanged(it, PAYLOAD_SEARCH_HIGHLIGHT) }
    }
    
    override fun onBindViewHolder(holder: SubtitleViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty() || payloads.any {
                it != PAYLOAD_PLAYING && it != PAYLOAD_SELECTION && it != PAYLOAD_TIME_CONFLICT &&
                    it != PAYLOAD_INDEX && it != PAYLOAD_SEARCH_HIGHLIGHT && it != PAYLOAD_SUBTITLE_LINES &&
                    it != PAYLOAD_APPEARANCE
            }) {
            onBindViewHolder(holder, position)
            return
        }
        if (PAYLOAD_TIME_CONFLICT in payloads) holder.bindTimeColors(currentList, position)
        if (PAYLOAD_INDEX in payloads) holder.bindIndex(getItem(position).index)
        if (PAYLOAD_SELECTION in payloads) {
            val listSelected = isSelected(position)
            holder.itemView.isSelected = listSelected
            holder.bindAppearance(listSelected || position in selectedWaveformPositions)
        }
        if (PAYLOAD_SEARCH_HIGHLIGHT in payloads) holder.bindSearchHighlight(getItem(position), position)
        else if (PAYLOAD_PLAYING in payloads || PAYLOAD_SELECTION in payloads) holder.bindBackground(position)
        if (PAYLOAD_SUBTITLE_LINES in payloads) holder.bindSubtitleLines()
        if (PAYLOAD_APPEARANCE in payloads) {
            val listSelected = isSelected(position)
            holder.bindAppearance(listSelected || position in selectedWaveformPositions)
        }
    }

    fun toggleSelection(position: Int) {
        val entry = getItem(position)
        if (isSelected(position)) {
            selectedEntries.remove(entry)
        } else {
            selectedEntries.add(entry)
        }
        // 使用 payload 强制刷新选中状态
        notifyItemChanged(position, PAYLOAD_SELECTION)
        // 通知选中状态变化
        onSelectionChanged?.invoke()
    }

    companion object {
        private const val TYPE_CARD = 0
        private const val TYPE_COMPACT = 1
        private const val PAYLOAD_SUBTITLE_LINES = "subtitle_lines"
        private const val PAYLOAD_APPEARANCE = "subtitle_appearance"
        const val PAYLOAD_SELECTION = "selection"
        const val PAYLOAD_PLAYING   = "playing"
        const val PAYLOAD_TIME_CONFLICT = "time_conflict"
        const val PAYLOAD_INDEX = "index"
        const val PAYLOAD_SEARCH_HIGHLIGHT = "search_highlight"
        private const val SELECTION_REFRESH_THRESHOLD = 200
    }

    private fun notifyAllItemsChanged(payload: Any? = null) {
        if (itemCount == 0) return
        if (payload == null) notifyItemRangeChanged(0, itemCount)
        else notifyItemRangeChanged(0, itemCount, payload)
    }

    fun isSelected(position: Int): Boolean {
        val entry = getItem(position)
        return selectedEntries.contains(entry)
    }

    fun getSelectedPositions(): Set<Int> {
        if (selectedEntries.isEmpty()) return emptySet()
        // 单次扫描当前列表。逐个对 selectedEntries 调用 indexOfFirst 会在全选大文件时退化为 O(n²)。
        return currentList.mapIndexedNotNullTo(mutableSetOf()) { index, entry ->
            index.takeIf { selectedEntries.contains(entry) }
        }
    }

    /** Single selections need no scan. Keep document order for bulk history descriptions. */
    fun selectedStableIds(): Set<Long> = when (selectedEntries.size) {
        0 -> emptySet()
        1 -> setOf(selectedEntries.first().stableId)
        else -> currentList.mapNotNullTo(linkedSetOf()) { row ->
            row.stableId.takeIf { row in selectedEntries }
        }
    }

    fun getSelectedEntries(): List<Pair<SubtitleEntry, Int>> {
        if (selectedEntries.isEmpty()) return emptyList()
        // 当前列表本身已经按字幕顺序排列，单次扫描即可得到有序结果。
        return currentList.mapIndexedNotNull { index, entry ->
            if (selectedEntries.contains(entry)) Pair(entry, index) else null
        }
    }

    fun clearSelection() {
        val positionsToNotify = getSelectedPositions()
        val selectedCount = selectedEntries.size
        selectedEntries.clear()
        if (selectedCount == 0) return
        if (selectedCount > SELECTION_REFRESH_THRESHOLD) {
            notifyAllItemsChanged(PAYLOAD_SELECTION)
        } else {
            positionsToNotify.forEach { position ->
                notifyItemChanged(position, PAYLOAD_SELECTION)
            }
        }
    }

    fun setSelectionByIndices(indices: Set<Int>) {
        val oldPositions = getSelectedPositions()
        selectedEntries.clear()
        indices.forEach { idx ->
            if (idx >= 0 && idx < currentList.size) {
                selectedEntries.add(currentList[idx])
            }
        }
        val changedCount = oldPositions.size + indices.size
        if (changedCount > SELECTION_REFRESH_THRESHOLD) {
            notifyAllItemsChanged(PAYLOAD_SELECTION)
        } else {
            // 刷新旧的和新的选中位置
            (oldPositions.asSequence() + indices.asSequence()).forEach { position ->
                if (position >= 0 && position < currentList.size) {
                    notifyItemChanged(position, PAYLOAD_SELECTION)
                }
            }
        }
    }

    fun setSelectionByStableIds(ids: Set<Long>) {
        if (ids.isEmpty()) return setSelectionByIndices(emptySet())
        setSelectionByIndices(
            currentList.mapIndexedNotNullTo(mutableSetOf()) { index, entry ->
                index.takeIf { entry.stableId in ids }
            }
        )
    }

    /** Selects or clears the complete list without allocating an index set. */
    fun setAllSelection(selected: Boolean) {
        if (selected) {
            currentList.forEach { selectedEntries.add(it) }
        } else {
            selectedEntries.clear()
        }
        notifyAllItemsChanged(PAYLOAD_SELECTION)
    }

    fun getSelectedCount(): Int {
        return selectedEntries.size
    }

    /**
     * 根据条目对象移除选中状态（用于删除操作后保持其他选中状态）
     */
    fun removeSelectionByEntry(entry: SubtitleEntry) {
        selectedEntries.remove(entry)
    }
    
    /**
     * 数据变化后刷新选中状态（重新计算位置）
     * 关键：使用 currentList 中的对象引用来更新 selectedEntries
     */
    fun refreshSelectionAfterDataChange() {
        // 保存当前选中的条目数据（用于匹配）
        val selectedData = selectedEntries.map { it.copy() }.toSet()
        selectedEntries.clear()
        
        // 从 currentList 中找到匹配的条目，使用 currentList 中的引用
        currentList.forEach { entry ->
            val entryData = entry.copy()
            if (selectedData.contains(entryData)) {
                selectedEntries.add(entry)
            }
        }
        
        notifyAllItemsChanged(PAYLOAD_SELECTION)
    }
    
    /**
     * 根据数据匹配重新同步选中状态
     * 用于在 submitList 后保持选中状态
     */
    fun syncSelectionWithCurrentList() {
        // 保存当前选中的条目数据（用于匹配）
        val selectedData = selectedEntries.map { 
            Triple(it.startTime, it.endTime, it.text) 
        }.toSet()
        selectedEntries.clear()
        
        // 从 currentList 中找到匹配的条目，使用 currentList 中的引用
        currentList.forEach { entry ->
            val key = Triple(entry.startTime, entry.endTime, entry.text)
            if (selectedData.contains(key)) {
                selectedEntries.add(entry)
            }
        }
        
        notifyAllItemsChanged(PAYLOAD_SELECTION)
    }

    /**
     * 强制刷新所有可见项（用于行数序列号实时更新）
     */
    fun refreshAllItems() {
        notifyAllItemsChanged()
    }

    /** Recheck attached rows against the live document, including edits made outside the list. */
    fun refreshVisibleTimeConflicts(recyclerView: RecyclerView, entries: List<SubtitleEntry>) {
        if (entries.size != itemCount) return
        for (childIndex in 0 until recyclerView.childCount) {
            val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(childIndex))
                as? SubtitleViewHolder ?: continue
            val position = holder.bindingAdapterPosition
            if (position !in currentList.indices ||
                currentList[position].stableId != entries[position].stableId
            ) continue
            holder.bindTimeColors(entries, position)
        }
    }
    
    // 搜索高亮相关
    private var searchHighlightPosition: Int = -1
    private var searchQuery: String = ""
    private var searchMatchCase: Boolean = false
    private var searchWholeWord: Boolean = false
    private var searchMatcher: Regex? = null
    
    // 当前播放的字幕位置（用于音频播放时高亮）
    private var currentPlayingPosition: Int = -1
    
    /**
     * 高亮显示搜索结果
     */
    fun highlightSearchResult(
        position: Int,
        query: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ) {
        if (searchHighlightPosition == position && searchQuery == query &&
            searchMatchCase == matchCase && searchWholeWord == wholeWord) return
        val previousPosition = searchHighlightPosition
        if (searchQuery != query || searchMatchCase != matchCase || searchWholeWord != wholeWord) {
            searchMatcher = SearchTextMatcher.literalRegex(query, matchCase, wholeWord)
        }
        searchHighlightPosition = position
        searchQuery = query
        searchMatchCase = matchCase
        searchWholeWord = wholeWord
        setOf(previousPosition, position).filter { it in 0 until itemCount }
            .forEach { notifyItemChanged(it, PAYLOAD_SEARCH_HIGHLIGHT) }
    }
    
    /**
     * 清除搜索高亮
     */
    fun clearSearchHighlight() {
        if (searchHighlightPosition == -1 && searchQuery.isEmpty()) return
        val previousPosition = searchHighlightPosition
        searchHighlightPosition = -1
        searchQuery = ""
        searchMatchCase = false
        searchWholeWord = false
        searchMatcher = null
        if (previousPosition in 0 until itemCount) notifyItemChanged(previousPosition, PAYLOAD_SEARCH_HIGHLIGHT)
    }
    
    /**
     * 高亮显示当前正在播放的字幕
     */
    fun highlightCurrentPlaying(position: Int) {
        val oldPosition = currentPlayingPosition
        if (oldPosition == position) return
        currentPlayingPosition = position
        if (oldPosition >= 0) notifyItemChanged(oldPosition, PAYLOAD_PLAYING)
        if (position >= 0)    notifyItemChanged(position,    PAYLOAD_PLAYING)
    }
    
    /**
     * 清除播放高亮
     */
    fun clearPlayingHighlight() {
        val oldPosition = currentPlayingPosition
        currentPlayingPosition = -1
        if (oldPosition >= 0) notifyItemChanged(oldPosition, PAYLOAD_PLAYING)
    }
    
    inner class SubtitleViewHolder(itemView: View, compact: Boolean) : RecyclerView.ViewHolder(itemView) {
        private val isCompact = compact
        private val tvIndex: TextView = itemView.findViewById(R.id.tvIndex)
        private val tvStartTime: TextView = itemView.findViewById(R.id.tvStartTime)
        private val tvEndTime: TextView = itemView.findViewById(R.id.tvEndTime)
        private val tvFormatMetadata: TextView = itemView.findViewById(R.id.tvFormatMetadata)
        private val tvSubtitleText: SubtitleTextView = itemView.findViewById(R.id.tvSubtitleText)
        private val timeRow: View = itemView.findViewById(R.id.subtitleTimeRow)
        private val timeSeparator: View = itemView.findViewById(R.id.tvTimeSeparator)
        private val actions: LinearLayout = itemView.findViewById(R.id.subtitleActions)
        private val btnJumpToTime: ImageView = itemView.findViewById(R.id.btnJumpToTime)
        private val btnSetTime: ImageView = itemView.findViewById(R.id.btnSetTime)
        // Capture the XML spacing before compact rows add the optional end index.
        private val actionGap = (actions.layoutParams as ViewGroup.MarginLayoutParams).let {
            if (isCompact) it.marginEnd else it.marginStart
        }

        init {
            // DiffUtil can move or replace a row without rebinding the holder. Look up both
            // the position and the entry when the user taps, and install listeners only once.
            itemView.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) toggleSelection(position)
            }
            itemView.setOnLongClickListener { withCurrentEntry(onItemLongClick) }
            if (compact) tvSubtitleText.setOnLongClickListener { withCurrentEntry(onItemLongClick) }
            tvFormatMetadata.setOnClickListener { onFormatMetadataClick?.let { withCurrentEntry(it) } }
            tvStartTime.setOnClickListener { withCurrentEntry { row, position -> onTimeClick(row, position, true) } }
            tvEndTime.setOnClickListener { withCurrentEntry { row, position -> onTimeClick(row, position, false) } }
            tvSubtitleText.setOnClickListener { withCurrentEntry(onTextClick) }
            btnJumpToTime.setOnClickListener { withCurrentEntry(onJumpToTimeClick) }
            btnSetTime.setOnClickListener { withCurrentEntry(onSetTimeClick) }
        }

        private inline fun withCurrentEntry(action: (SubtitleEntry, Int) -> Unit): Boolean {
            val position = bindingAdapterPosition
            val entry = currentList.getOrNull(position) ?: return false
            action(entry, position)
            return true
        }

        fun bindTimeColors(entries: List<SubtitleEntry>, position: Int) {
            val markers = SubtitleTimeConflict.markers(entries, position)
            val normalColor = ContextCompat.getColor(itemView.context, R.color.primary)
            val errorColor = ContextCompat.getColor(itemView.context, R.color.error)
            val startColor = if (markers.start) errorColor else normalColor
            val endColor = if (markers.end) errorColor else normalColor
            if (tvStartTime.currentTextColor != startColor) tvStartTime.setTextColor(startColor)
            if (tvEndTime.currentTextColor != endColor) tvEndTime.setTextColor(endColor)
        }

        fun bindIndex(index: Int) {
            tvIndex.text = String.format(Locale.getDefault(), "%d", index)
        }

        /** The selected outline or divider stays blue when playback or search owns the fill. */
        fun bindBackground(position: Int) {
            val row = itemView
            val context = row.context
            val background = when {
                position == searchHighlightPosition && searchQuery.isNotEmpty() -> context.getColor(R.color.primary_container)
                position == currentPlayingPosition -> context.getColor(R.color.playing_highlight)
                row.isSelected -> context.getColor(R.color.editor_subtitle_selected)
                else -> android.graphics.Color.TRANSPARENT
            }
            if (row is MaterialCardView) {
                // Preserve the card's MaterialShapeDrawable, including the rounded shadow outline.
                row.setCardBackgroundColor(background)
            } else {
                row.setBackgroundColor(background)
            }
        }

        fun bindSearchHighlight(entry: SubtitleEntry, position: Int) {
            bindBackground(position)
            // 保留字幕中的换行，由 TextView 的 maxLines 限制列表预览高度。
            val displayText = entry.text
            
            // 检查是否需要高亮搜索
            if (position == searchHighlightPosition && searchQuery.isNotEmpty()) {
                // 高亮文本中的搜索词
                val matchRange = searchMatcher?.find(displayText)?.range
                if (matchRange != null) {
                    val spannable = SpannableString(displayText)
                    spannable.setSpan(
                        BackgroundColorSpan(ContextCompat.getColor(itemView.context, R.color.inverse_primary)),
                        matchRange.first,
                        matchRange.last + 1,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    spannable.setSpan(
                        StyleSpan(Typeface.BOLD),
                        matchRange.first,
                        matchRange.last + 1,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    tvSubtitleText.text = spannable
                } else {
                    tvSubtitleText.text = displayText
                }
            } else {
                tvSubtitleText.text = displayText
            }
        }

        fun bindSubtitleLines() {
            if (tvSubtitleText.maxLines != subtitleLines) tvSubtitleText.maxLines = subtitleLines
        }

        private fun actionSpace(jump: Boolean, setTime: Boolean): Int {
            if (!jump && !setTime) return 0
            val jumpWidth = if (jump) btnJumpToTime.layoutParams.width else 0
            val setWidth = if (setTime) btnSetTime.layoutParams.width else 0
            return actionGap + if (actionButtonsHorizontal) jumpWidth + setWidth else maxOf(jumpWidth, setWidth)
        }

        fun bindAppearance(isSelected: Boolean) {
            tvStartTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, listTimeFontSizeSp.toFloat())
            tvEndTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, listTimeFontSizeSp.toFloat())
            tvSubtitleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, listSubtitleFontSizeSp.toFloat())
            val showTimestamps = if (isSelected) selectedShowTimestamps else listShowTimestamps
            val showIndex = if (isSelected) selectedShowIndex else listShowIndex
            val showJump = if (isSelected) selectedShowJump else listShowJump
            val showSetTime = if (isSelected) selectedShowSetTime else listShowSetTime
            val contentContainer = tvFormatMetadata.parent as? LinearLayout
            val timeContainer = timeRow as? LinearLayout
            val outerRow = contentContainer?.parent as? LinearLayout
            // In compact mode, hiding timestamps moves the subtitle text into the time row.
            // Keep that row's parent visible so the text does not disappear with the container.
            val compactTextInTimeRow = isCompact && !showTimestamps
            contentContainer?.visibility = if (showTimestamps || compactTextInTimeRow ||
                tvFormatMetadata.visibility == View.VISIBLE
            ) {
                View.VISIBLE
            } else {
                View.GONE
            }
            if (!showTimestamps && contentContainer != null) {
                if (isCompact && timeContainer != null) {
                    if (tvSubtitleText.parent !== timeContainer) {
                        contentContainer.removeView(tvSubtitleText)
                        timeContainer.addView(tvSubtitleText, timeContainer.indexOfChild(actions).coerceAtLeast(0))
                    }
                    tvSubtitleText.layoutParams = (tvSubtitleText.layoutParams as LinearLayout.LayoutParams).apply {
                        width = 0
                        height = LinearLayout.LayoutParams.WRAP_CONTENT
                        weight = 1f
                        topMargin = 0
                    }
                } else if (outerRow != null && tvSubtitleText.parent !== outerRow) {
                    contentContainer.removeView(tvSubtitleText)
                    outerRow.addView(tvSubtitleText, outerRow.indexOfChild(actions).coerceAtLeast(0))
                    tvSubtitleText.layoutParams = (tvSubtitleText.layoutParams as LinearLayout.LayoutParams).apply {
                        width = 0
                        height = LinearLayout.LayoutParams.WRAP_CONTENT
                        weight = 1f
                        marginStart = 8 * itemView.resources.displayMetrics.density.roundToInt()
                        topMargin = 0
                    }
                }
            } else if (showTimestamps && contentContainer != null && tvSubtitleText.parent !== contentContainer) {
                (tvSubtitleText.parent as? ViewGroup)?.removeView(tvSubtitleText)
                contentContainer.addView(tvSubtitleText)
                tvSubtitleText.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 4 * itemView.resources.displayMetrics.density.roundToInt() }
            } else if (showTimestamps && contentContainer != null) {
                (tvSubtitleText.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                    params.width = LinearLayout.LayoutParams.MATCH_PARENT
                    params.height = LinearLayout.LayoutParams.WRAP_CONTENT
                    params.weight = 0f
                    params.marginStart = 0
                    params.topMargin = 4 * itemView.resources.displayMetrics.density.roundToInt()
                    tvSubtitleText.layoutParams = params
                }
            }
            timeRow.visibility = if (showTimestamps || (isCompact && tvSubtitleText.parent === timeContainer)) View.VISIBLE else View.GONE
            timeSeparator.visibility = if (showTimestamps) View.VISIBLE else View.GONE
            tvStartTime.visibility = if (showTimestamps) View.VISIBLE else View.GONE
            tvEndTime.visibility = if (showTimestamps) View.VISIBLE else View.GONE
            tvIndex.visibility = if (showIndex) View.VISIBLE else View.GONE
            val jumpVisible = hasPlayableMedia && showJump
            val setTimeVisible = hasPlayableMedia && showSetTime
            btnJumpToTime.visibility = if (jumpVisible) View.VISIBLE else View.GONE
            btnSetTime.visibility = if (setTimeVisible) View.VISIBLE else View.GONE
            actions.visibility = if (jumpVisible || setTimeVisible) View.VISIBLE else View.GONE
            actions.orientation = if (actionButtonsHorizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            val actionReserve = actionSpace(jumpVisible, setTimeVisible)
            // Visible actions already narrow the label. Only exclude the space it gained by hiding buttons.
            tvSubtitleText.selectionInsetEndPx = actionSpace(jump = true, setTime = true) - actionReserve
            if (!isCompact) {
                (actions.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                    params.gravity = if (actionButtonsHorizontal) Gravity.TOP else Gravity.CENTER_VERTICAL
                    params.topMargin = 0
                    params.bottomMargin = 0
                    actions.layoutParams = params
                }
            }
            if (isCompact) {
                val minTimeSize = maxOf(6, listTimeFontSizeSp - 4)
                tvStartTime.setAutoSizeTextTypeUniformWithConfiguration(
                    minTimeSize, listTimeFontSizeSp, 1, TypedValue.COMPLEX_UNIT_SP
                )
                tvEndTime.setAutoSizeTextTypeUniformWithConfiguration(
                    minTimeSize, listTimeFontSizeSp, 1, TypedValue.COMPLEX_UNIT_SP
                )
                val index = tvIndex.layoutParams as? FrameLayout.LayoutParams
                if (index != null && contentContainer != null) {
                    val density = itemView.resources.displayMetrics.density
                    val indexWidth = (36 * density).roundToInt()
                    index.gravity = if (subtitleIndexRight) Gravity.END or Gravity.CENTER_VERTICAL
                        else Gravity.START or Gravity.CENTER_VERTICAL
                    index.marginEnd = 0
                    contentContainer.layoutParams = (contentContainer.layoutParams as FrameLayout.LayoutParams).apply {
                        marginStart = if (subtitleIndexRight || !showIndex) 0 else indexWidth
                        marginEnd = actionReserve + if (subtitleIndexRight && showIndex) indexWidth else 0
                    }
                    (actions.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                        params.gravity = Gravity.END or Gravity.TOP
                        params.marginEnd = actionGap + if (subtitleIndexRight && showIndex) indexWidth else 0
                        actions.layoutParams = params
                    }
                    contentContainer.requestLayout()
                }
            } else {
                val row = tvIndex.parent as? ViewGroup
                if (row != null) {
                    val current = row.indexOfChild(tvIndex)
                    val target = if (subtitleIndexRight) row.childCount - 1 else 0
                    if (current >= 0 && current != target) {
                        row.removeView(tvIndex)
                        row.addView(tvIndex, target.coerceIn(0, row.childCount))
                    }
                }
            }
        }

        fun bind(
            entry: SubtitleEntry,
            position: Int,
            isListSelected: Boolean,
            isAppearanceSelected: Boolean
        ) {
            bindIndex(entry.index)
            bindSubtitleLines()

            // 设置时间轴
            tvStartTime.text = TimeUtils.formatForInput(entry.startTime)
            tvEndTime.text = TimeUtils.formatForInput(entry.endTime)
            val formatMetadata = buildList {
                if (entry.cueIdentifier.isNotBlank()) add("ID: ${entry.cueIdentifier}")
                if (entry.cueSettings.isNotBlank()) add(entry.cueSettings)
            }.joinToString(" · ")
            tvFormatMetadata.text = formatMetadata
            tvFormatMetadata.visibility = if (formatMetadata.isBlank()) View.GONE else View.VISIBLE
            bindAppearance(isAppearanceSelected)
            bindTimeColors(currentList, position)

            // 根据是否为音频文件模式控制按钮显示
            itemView.isSelected = isListSelected
            bindSearchHighlight(entry, position)
        }
    }

    private class SubtitleDiffCallback : DiffUtil.ItemCallback<SubtitleEntry>() {
        override fun areItemsTheSame(oldItem: SubtitleEntry, newItem: SubtitleEntry): Boolean {
            return oldItem.stableId == newItem.stableId
        }

        override fun areContentsTheSame(oldItem: SubtitleEntry, newItem: SubtitleEntry): Boolean {
            return oldItem.index == newItem.index &&
                   oldItem.startTime == newItem.startTime &&
                   oldItem.endTime == newItem.endTime &&
                   oldItem.text == newItem.text &&
                   oldItem.cueIdentifier == newItem.cueIdentifier &&
                   oldItem.cueSettings == newItem.cueSettings
        }
    }
}
