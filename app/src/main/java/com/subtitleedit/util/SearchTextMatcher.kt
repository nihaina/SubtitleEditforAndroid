package com.subtitleedit.util

object SearchTextMatcher {
    private const val WORD_CHARACTERS = "\\p{L}\\p{M}\\p{N}_"

    fun contains(
        content: String,
        query: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): Boolean = firstMatchRange(content, query, matchCase, wholeWord) != null

    fun firstMatchRange(
        content: String,
        query: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): IntRange? = literalRegex(query, matchCase, wholeWord)?.find(content)?.range

    fun isMatchAt(
        content: String,
        start: Int,
        query: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): Boolean {
        if (start !in content.indices) return false
        return literalRegex(query, matchCase, wholeWord)
            ?.find(content, start)
            ?.range
            ?.first == start
    }

    fun findMatchStarts(
        content: String,
        query: String,
        matchCase: Boolean = false,
        wholeWord: Boolean = false
    ): List<Int> {
        if (content.isEmpty()) return emptyList()
        // Rebinding a Matcher to the full source for every hit is costly on Android.
        // A zero-width lookahead preserves overlaps such as both occurrences of "aa" in "aaa".
        val regex = literalRegex(query, matchCase, wholeWord, overlapping = query.length > 1)
            ?: return emptyList()
        val matcher = regex.toPattern().matcher(content)
        var starts = IntArray(64)
        var count = 0
        while (matcher.find()) {
            if (count == starts.size) starts = starts.copyOf(count * 2)
            starts[count++] = matcher.start()
        }
        return if (count == 0) emptyList() else starts.copyOf(count).asList()
    }

    internal fun literalRegex(
        query: String,
        matchCase: Boolean,
        wholeWord: Boolean,
        overlapping: Boolean = false
    ): Regex? {
        if (query.isEmpty()) return null
        val literal = Regex.escape(query)
        val pattern = if (wholeWord) {
            "(?<![$WORD_CHARACTERS])$literal(?![$WORD_CHARACTERS])"
        } else {
            literal
        }
        val options = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
        return Regex(if (overlapping) "(?=$pattern)" else pattern, options)
    }
}
