package com.subtitleedit.util

/** Use recognized spellings only. Numeric values are comparison keys, never generated text. */
internal object FunAsrNanoNumbers {
    private val arabic = Regex("[0-9０-９]+")
    private val readings = mapOf(
        "ゼロ" to '零', "レイ" to '零', "イチ" to '一', "ニ" to '二', "サン" to '三',
        "ヨン" to '四', "ゴ" to '五', "ロク" to '六', "ナナ" to '七', "ハチ" to '八',
        "キュウ" to '九', "ジュウ" to '十', "ヒャク" to '百', "セン" to '千',
        "〇" to '零', "两" to '二', "兩" to '二', "萬" to '万', "亿" to '億',
    )
    private const val KANJI = "[〇零一二三四五六七八九十百千万萬亿億兆两兩]"
    private val atom = Regex(readings.keys.joinToString("|") + "|$KANJI")
    private val numberInSpeech = Regex("(?:$KANJI|ゼロ|ぜろ)+")
    private val isolatedKana = Regex("(?<![\\p{L}\\p{N}])(?:${atom.pattern})+(?![\\p{L}\\p{N}])")
    private const val DIGITS = "零一二三四五六七八九"

    fun supports(language: String?): Boolean = when (language?.trim()?.lowercase()) {
        null, "", "auto", "自动检测", "中文", "日语", "zh", "ja", "chinese", "japanese" -> true
        else -> false
    }

    private data class Reading(val text: String, val key: String)

    // In prose, さん may be an honorific and に a particle. Only use ambiguous kana in isolation.
    private fun extract(text: String, count: Int): List<Reading>? {
        val katakana = buildString {
            for (c in text) append(if (c in 'ぁ'..'ゖ') c + ('ア' - 'あ') else c)
        }
        val ranges = numberInSpeech.findAll(text).map { it.range }.toMutableList()
        for (match in isolatedKana.findAll(katakana)) {
            ranges.removeAll { it.first >= match.range.first && it.last <= match.range.last }
            ranges += match.range
        }
        if (ranges.size != count) return null
        return ranges.sortedBy { it.first }.map { range ->
            val symbols = atom.replace(katakana.substring(range)) { readings[it.value]?.toString() ?: it.value }
            Reading(text.substring(range), key(symbols) ?: return null)
        }
    }

    private fun key(value: String): String? {
        fun digits(s: String) = buildString { for (c in s) append(DIGITS.indexOf(c)) }
        if (value.all { it in DIGITS }) return digits(value)
        // 十九 is 19. In 十九八 there are two consecutive digits after 十, as in 10, 9, 8.
        if (value.startsWith('十') && value.length >= 3 && value.drop(1).all { it in DIGITS }) {
            return "10" + digits(value.drop(1))
        }
        var total = 0L
        var section = 0
        var digit = 0
        var lastSmall = 10000
        var lastLarge = Long.MAX_VALUE
        for (c in value) {
            when (c) {
                in DIGITS -> {
                    if (digit != 0) return null
                    digit = DIGITS.indexOf(c)
                }
                '十', '百', '千' -> {
                    val unit = when (c) { '十' -> 10; '百' -> 100; else -> 1000 }
                    if (unit >= lastSmall) return null
                    section += maxOf(1, digit) * unit
                    lastSmall = unit
                    digit = 0
                }
                '万', '億', '兆' -> {
                    val unit = when (c) { '万' -> 10000L; '億' -> 100000000L; else -> 1000000000000L }
                    if (unit >= lastLarge || section + digit == 0) return null
                    total += (section + digit) * unit
                    lastLarge = unit
                    lastSmall = 10000
                    section = 0
                    digit = 0
                }
                else -> return null
            }
        }
        return (total + section + digit).toString()
    }

    fun <T> align(text: String, greedy: () -> String, retry: () -> String, align: (String) -> T): T {
        val slots = arabic.findAll(text).toList()
        if (slots.isEmpty()) return align(text)
        val expected = slots.map { slot -> slot.value.map { it.digitToInt() }.joinToString("") }
        val direct = FunAsrNanoRecovery.attempt({}) { extract(greedy(), slots.size) }
        val selected = expected.mapIndexed { i, key -> direct?.get(i)?.takeIf { it.key == key } }.toMutableList()
        if (selected.any { it == null }) {
            val second = FunAsrNanoRecovery.attempt({}) {
                val raw = retry()
                if (FunAsrNanoRecovery.withoutRepeatLoop(raw) == null) extract(raw, slots.size) else null
            }
            if (second != null) for (i in slots.indices) {
                val candidate = second[i]
                if (selected[i] == null && (candidate.key == expected[i] || candidate.key == direct?.get(i)?.key)) {
                    selected[i] = candidate
                }
            }
        }
        if (selected.all { it == null }) return align(text)
        var index = 0
        val restored = arabic.replace(text) { selected[index++]?.text ?: it.value }
        return FunAsrNanoRecovery.attempt({}) { align(restored) } ?: align(text)
    }
}
