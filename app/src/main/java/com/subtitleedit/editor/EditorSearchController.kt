package com.subtitleedit.editor

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.subtitleedit.R
import com.subtitleedit.adapter.SubtitleAdapter
import com.subtitleedit.model.SubtitleEntry
import com.subtitleedit.usecase.SearchReplaceSubtitleUseCase
import com.subtitleedit.util.OverwritingToast
import com.subtitleedit.util.SearchReplaceEngine
import com.subtitleedit.util.SearchReplaceOps
import com.subtitleedit.util.SearchResultRetention
import com.subtitleedit.util.SearchTextMatcher
import com.subtitleedit.util.TimeUtils

internal data class EditorSearchState(
    val visible: Boolean = false,
    val query: String = "",
    val replacement: String = "",
    val matchCase: Boolean = false,
    val wholeWord: Boolean = false,
    val resultText: String = ""
)

/** Only text, options and a position survive recreation. Matches belong to the active document. */
internal data class EditorSearchSnapshot(val state: EditorSearchState, val position: Int?)

/** Coordinates the editor search bar without owning the editor document. */
internal class EditorSearchController(
    private val context: Context,
    private val document: EditorDocumentViews,
    private val subtitleAdapter: SubtitleAdapter,
    private val isSourceViewMode: () -> Boolean,
    private val ignoreSourceChanges: () -> Boolean,
    private val entries: () -> List<SubtitleEntry>,
    private val replaceSourceContent: (String) -> Unit,
    private val applyEntryUpdates: (List<SearchReplaceOps.TextUpdate>) -> Int,
    private val confirmReplaceAll: (matchCount: Int, onConfirm: () -> Unit) -> Unit,
    private val showMessage: (String) -> Unit
) {
    private val engine = SearchReplaceEngine()
    private val searchReplaceSubtitle = SearchReplaceSubtitleUseCase()
    private var listResultEntries: List<SubtitleEntry> = emptyList()
    private var searchedEntries: List<SubtitleEntry>? = null
    private var searchedEntryCount = 0
    private var listMatcher: ListMatcher? = null
    var state by mutableStateOf(EditorSearchState())
        private set
    var focusRequest by mutableIntStateOf(0)
        private set
    private val matchCase get() = state.matchCase
    private val wholeWord get() = state.wholeWord
    private var applyingSourceReplacement = false
    private var applyingEntryReplacement = false

    private companion object {
        // 单字符搜索可能命中数万处；只为有限数量的结果设置 Span，避免搜索本身耗尽内存。
        const val MAX_SOURCE_HIGHLIGHT_SPANS = 250
    }

    init {
        bindSourceChanges()
        updateResultCount()
    }

    fun snapshot() = EditorSearchSnapshot(state, engine.currentResultPositionOrNull())

    fun restore(snapshot: EditorSearchSnapshot) {
        state = snapshot.state
        engine.setQueryIfChanged(state.query)
        when {
            !state.visible || state.query.isEmpty() -> updateResultCount()
            isSourceViewMode() -> searchInSourceView(snapshot.position, announce = false, scrollToCurrent = false)
            else -> searchInListView(snapshot.position, announce = false, scrollToCurrent = false)
        }
    }

    fun show() {
        clearSearchState()
        state = state.copy(visible = true, query = "", replacement = "")
        focusRequest++
    }

    fun hide() {
        state = state.copy(visible = false, query = "", replacement = "")
        clearSearchState()
    }

    fun onEditorModeChanged() {
        if (!state.visible || engine.query.isEmpty()) {
            clearHighlights()
            return
        }
        performSearch(announce = false)
    }

    fun onDocumentChanged(changedPositions: List<Int>? = null) {
        if (applyingEntryReplacement || !state.visible || engine.query.isEmpty()) return
        if (!isSourceViewMode() && changedPositions != null && updateListResults(changedPositions)) return
        performSearch(
            announce = false,
            scrollToCurrent = false,
            retainCurrentListResult = true
        )
    }

    /** Field-only edits keep positions stable. Recheck just those rows, retaining all other matches. */
    private fun updateListResults(changedPositions: List<Int>): Boolean {
        val current = entries()
        val matcher = listMatcher ?: return false
        if (current !== searchedEntries || current.size != searchedEntryCount) return false
        var updatedResults: MutableList<Int>? = null
        for (position in changedPositions) {
            val entry = current.getOrNull(position) ?: return false
            val oldIndex = engine.results.binarySearch(position)
            val matches = matcher.matches(entry)
            if (matches == (oldIndex >= 0) &&
                (oldIndex < 0 || listResultEntries[oldIndex] === entry)) continue

            val results = updatedResults ?: engine.results.toMutableList().also { updatedResults = it }
            val index = results.binarySearch(position)
            if (matches && index < 0) results.add(-index - 1, position)
            else if (!matches && index >= 0) results.removeAt(index)
        }
        // Normal timing MOVE events leave membership unchanged: no result copies, count or highlight refresh.
        val results = updatedResults ?: return true
        val resultEntries = results.map { current[it] }
        val retainedIndex = SearchResultRetention.preferredIndex(listResultEntries, engine.currentIndex, resultEntries)
        engine.setResults(results, preferredIndex = retainedIndex)
        listResultEntries = resultEntries
        updateResultCount()
        highlightCurrentListResult()
        return true
    }

    /** 在源码视图切换前丢弃搜索结果和高亮，避免旧 Spannable 继续保留大文本。 */
    fun clearSourceWorkForTransition() {
        applyingSourceReplacement = false
        engine.clearResults()
        clearListSearch()
        clearSourceHighlights()
        updateResultCount()
    }

    fun updateQuery(query: String) {
        if (!engine.setQueryIfChanged(query)) return
        state = state.copy(query = query)
        if (query.isEmpty()) {
            engine.clearResults()
            clearListSearch()
            clearHighlights()
            updateResultCount()
        } else {
            performSearch()
        }
    }

    fun updateReplacement(value: String) {
        state = state.copy(replacement = value)
    }

    fun search() = performSearch()

    fun toggleMatchCase() {
        state = state.copy(matchCase = !matchCase)
        showMessage(context.getString(R.string.search_match_case_status, optionStateText(matchCase)))
        refreshSearchAfterOptionChanged()
    }

    fun toggleWholeWord() {
        state = state.copy(wholeWord = !wholeWord)
        showMessage(context.getString(R.string.search_whole_word_status, optionStateText(wholeWord)))
        refreshSearchAfterOptionChanged()
    }

    private fun bindSourceChanges() {
        document.source.addOnDocumentChangedListener {
            if (!applyingSourceReplacement && !ignoreSourceChanges() && isSourceViewMode() &&
                state.visible && engine.query.isNotEmpty()
            ) {
                searchInSourceView(announce = false, scrollToCurrent = false)
            }
        }
    }

    fun replaceOne() {
        if (!engine.hasSearchContext()) {
            showMessage("请先搜索内容")
            return
        }
        if (isSourceViewMode()) replaceOneInSourceView() else replaceOneInListView()
    }

    private fun replaceOneInSourceView() {
        val content = document.source.getDocumentText()
        val position = engine.currentResultPositionOrNull()
        val query = engine.query
        if (
            position == null ||
            !SearchTextMatcher.isMatchAt(content, position, query, matchCase, wholeWord)
        ) {
            searchInSourceView(announce = false)
            showMessage("当前匹配项已变化，请重试")
            return
        }

        val newContent = searchReplaceSubtitle.replaceInContentAt(
            content = content,
            start = position,
            queryLength = query.length,
            replacement = state.replacement
        ) ?: return
        if (newContent == content) {
            moveToNext()
            return
        }

        applyingSourceReplacement = true
        try {
            replaceSourceContent(newContent)
        } finally {
            applyingSourceReplacement = false
        }
        searchInSourceView(preferredResultPosition = position, announce = false, scrollToCurrent = false)
        showMessage("已替换 1 处")
    }

    private fun replaceOneInListView() {
        val currentIndex = engine.currentIndex
        val position = engine.currentResultPositionOrNull()
        val entry = position?.let { entries().getOrNull(it) }
        if (position == null || entry == null) {
            showMessage("没有可替换的匹配项")
            return
        }

        val newText = searchReplaceSubtitle.replaceFirstText(
            originalText = entry.text,
            query = engine.query,
            replacement = state.replacement,
            matchCase = matchCase,
            wholeWord = wholeWord
        )
        if (newText == null) {
            showMessage("当前项的文本中没有可替换内容")
            moveToNext()
            return
        }

        val removedCount: Int
        applyingEntryReplacement = true
        try {
            removedCount = applyEntryUpdates(listOf(SearchReplaceOps.TextUpdate(position, newText)))
        } finally {
            applyingEntryReplacement = false
        }
        searchInListView(
            preferredResultPosition = position,
            preferredIndex = currentIndex,
            announce = false,
            scrollToCurrent = false
        )
        showMessage(
            if (removedCount > 0) "替换后文本为空，已删除该条字幕" else "已替换 1 处"
        )
    }

    fun replaceAll() {
        val query = engine.query
        if (query.isEmpty()) {
            showMessage("请先搜索内容")
            return
        }
        if (isSourceViewMode()) replaceAllInSourceView(query) else replaceAllInListView(query)
    }

    private fun replaceAllInSourceView(query: String) {
        val content = document.source.getDocumentText()
        val result = searchReplaceSubtitle.replaceAllInContent(
            content = content,
            query = query,
            replacement = state.replacement,
            matchCase = matchCase,
            wholeWord = wholeWord
        )
        if (result.matchCount == 0 || result.newContent == content) {
            showMessage("没有找到可替换的内容")
            return
        }

        confirmReplaceAll(result.matchCount) {
            applyingSourceReplacement = true
            try {
                replaceSourceContent(result.newContent)
            } finally {
                applyingSourceReplacement = false
            }
            clearSearchInputAfterReplace()
            showMessage("已替换 ${result.matchCount} 处")
        }
    }

    private fun replaceAllInListView(query: String) {
        val (updates, matchCount) = searchReplaceSubtitle.prepareEntryUpdates(
            entries = entries(),
            query = query,
            replacement = state.replacement,
            matchCase = matchCase,
            wholeWord = wholeWord
        )
        if (updates.isEmpty() || matchCount == 0) {
            showMessage("没有找到可替换的内容")
            return
        }

        confirmReplaceAll(matchCount) {
            val removedCount: Int
            applyingEntryReplacement = true
            try {
                removedCount = applyEntryUpdates(updates)
            } finally {
                applyingEntryReplacement = false
            }
            clearSearchInputAfterReplace()
            showMessage(
                if (removedCount > 0) {
                    "已替换 $matchCount 处，删除 $removedCount 条空字幕"
                } else {
                    "已替换 $matchCount 处"
                }
            )
        }
    }

    private fun performSearch(
        announce: Boolean = true,
        scrollToCurrent: Boolean = true,
        retainCurrentListResult: Boolean = false
    ) {
        if (isSourceViewMode()) {
            searchInSourceView(announce = announce, scrollToCurrent = scrollToCurrent)
        } else {
            searchInListView(
                announce = announce,
                scrollToCurrent = scrollToCurrent,
                retainCurrentResult = retainCurrentListResult
            )
        }
    }

    private fun searchInSourceView(
        preferredResultPosition: Int? = null,
        announce: Boolean = true,
        scrollToCurrent: Boolean = true
    ) {
        val content = document.source.getDocumentText()
        clearListSearch()
        if (engine.query.isEmpty() || content.isEmpty()) {
            engine.clearResults()
            clearSourceHighlights()
            updateResultCount()
            return
        }
        engine.setResults(
            newResults = engine.findMatchesInText(content, matchCase, wholeWord),
            preferredResultValue = preferredResultPosition
        )
        updateResultCount()
        if (announce) announceResults()
        highlightSourceResults(content.length, scrollToCurrent)
    }

    private fun searchInListView(
        preferredResultPosition: Int? = null,
        preferredIndex: Int? = null,
        announce: Boolean = true,
        scrollToCurrent: Boolean = true,
        retainCurrentResult: Boolean = false
    ) {
        val query = engine.query
        if (query.isEmpty()) {
            engine.clearResults()
            clearListSearch()
            subtitleAdapter.clearSearchHighlight()
            updateResultCount()
            return
        }
        val current = entries()
        val matcher = ListMatcher(query, matchCase, wholeWord)
        val previousResultEntries = listResultEntries
        val previousIndex = engine.currentIndex
        val results = ArrayList<Int>()
        val newResultEntries = ArrayList<SubtitleEntry>()
        current.forEachIndexed { index, entry ->
            if (matcher.matches(entry)) {
                results.add(index)
                newResultEntries.add(entry)
            }
        }
        val retainedIndex = if (
            retainCurrentResult &&
            preferredResultPosition == null &&
            preferredIndex == null
        ) {
            SearchResultRetention.preferredIndex(
                previousResults = previousResultEntries,
                previousIndex = previousIndex,
                newResults = newResultEntries
            )
        } else {
            null
        }
        engine.setResults(results, preferredResultPosition, preferredIndex ?: retainedIndex)
        listResultEntries = newResultEntries
        searchedEntries = current
        searchedEntryCount = current.size
        listMatcher = matcher
        updateResultCount()
        if (announce) announceResults()
        if (scrollToCurrent) {
            scrollToCurrentResult()
        } else {
            highlightCurrentListResult()
        }
    }

    /** A literal query outside the displayed timestamp alphabet can only match subtitle text. */
    private class ListMatcher(private val query: String, matchCase: Boolean, wholeWord: Boolean) {
        private val searchTime = query.all { it in '0'..'9' || it == ':' || it == '.' || it == '-' }
        private val matcher = if (!wholeWord && (matchCase || searchTime)) null
            else SearchTextMatcher.literalRegex(query, matchCase, wholeWord)?.toPattern()?.matcher("")

        private fun contains(text: String) = matcher?.reset(text)?.find() ?: text.contains(query)

        fun matches(entry: SubtitleEntry): Boolean = contains(entry.text) ||
            (searchTime && contains(TimeUtils.formatForDisplay(entry.startTime)))
    }

    private fun highlightSourceResults(contentLength: Int, scrollToCurrent: Boolean) {
        val query = engine.query
        if (query.isEmpty() || engine.results.isEmpty()) {
            clearSourceHighlights()
            return
        }

        val current = engine.currentResultPositionOrNull()
        val positions = LinkedHashSet<Int>().apply {
            addAll(engine.results.take(MAX_SOURCE_HIGHLIGHT_SPANS))
            current?.let(::add)
        }
        document.source.setSearchHighlights(
            positions.map { start ->
                com.subtitleedit.view.SourceEditorView.Highlight(
                    start = start,
                    end = (start + query.length).coerceAtMost(contentLength),
                    current = start == current
                )
            }
        )
        if (scrollToCurrent) current?.let(::scrollSourceViewToOffset)
    }

    private fun clearSourceHighlights() {
        document.source.clearSearchHighlights()
    }

    private fun clearHighlights() {
        clearSourceHighlights()
        subtitleAdapter.clearSearchHighlight()
    }

    private fun scrollSourceViewToOffset(offset: Int) {
        document.source.scrollToDocumentOffset(offset)
    }

    fun moveToPrevious() {
        if (engine.moveToPrevious() == null) return
        updateResultCount()
        announceResults()
        scrollToCurrentResult()
    }

    fun moveToNext() {
        if (engine.moveToNext() == null) return
        updateResultCount()
        announceResults()
        scrollToCurrentResult()
    }

    private fun scrollToCurrentResult() {
        val position = engine.currentResultPositionOrNull() ?: return
        if (isSourceViewMode()) {
            highlightSourceResults(document.source.getDocumentText().length, scrollToCurrent = true)
        } else {
            document.list.scrollToPosition(position)
            subtitleAdapter.highlightSearchResult(
                position,
                engine.query,
                matchCase,
                wholeWord
            )
        }
    }

    private fun highlightCurrentListResult() {
        val position = engine.currentResultPositionOrNull()
        if (position == null) {
            subtitleAdapter.clearSearchHighlight()
        } else {
            subtitleAdapter.highlightSearchResult(
                position,
                engine.query,
                matchCase,
                wholeWord
            )
        }
    }

    private fun refreshSearchAfterOptionChanged() {
        if (engine.query.isEmpty()) return
        if (isSourceViewMode()) {
            searchInSourceView(
                preferredResultPosition = engine.currentResultPositionOrNull(),
                announce = false,
                scrollToCurrent = false
            )
        } else {
            performSearch(
                announce = false,
                scrollToCurrent = false,
                retainCurrentListResult = true
            )
        }
    }

    private fun optionStateText(enabled: Boolean): String = context.getString(
        if (enabled) R.string.search_option_on else R.string.search_option_off
    )

    private fun updateResultCount() {
        val current = if (engine.currentIndex in engine.results.indices) {
            engine.currentIndex + 1
        } else {
            0
        }
        state = state.copy(
            resultText = context.getString(R.string.search_result_position, current, engine.results.size)
        )
    }

    private fun announceResults() {
        if (engine.results.isEmpty()) {
            OverwritingToast.makeText(
                context,
                context.getString(R.string.search_no_results),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            OverwritingToast.makeText(
                context,
                context.getString(
                    R.string.search_result_count,
                    engine.results.size,
                    engine.currentIndex + 1
                ),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun clearSearchInputAfterReplace() {
        clearSearchState()
        state = state.copy(query = "")
    }

    private fun clearSearchState() {
        engine.clearAll()
        clearListSearch()
        clearHighlights()
        updateResultCount()
    }

    private fun clearListSearch() {
        listResultEntries = emptyList()
        searchedEntries = null
        listMatcher = null
        searchedEntryCount = 0
    }
}
