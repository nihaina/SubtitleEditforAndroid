package com.subtitleedit.translation

import com.subtitleedit.util.TxtTranslationSegmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class TextDocumentTranslationResult(
    val text: String,
    val missingModels: Set<PageTranslationModel> = emptySet(),
    val hasFailures: Boolean = false,
    private val boundaries: List<TextTranslationBoundary> = emptyList(),
) {
    fun translatedOffset(sourceOffset: Int): Int {
        if (boundaries.isEmpty()) return sourceOffset.coerceIn(0, text.length)
        val offset = sourceOffset.coerceIn(0, boundaries.last().sourceOffset)
        val index = boundaries.binarySearchBy(offset, selector = TextTranslationBoundary::sourceOffset)
        if (index >= 0) return boundaries[index].outputOffset
        val start = boundaries[-index - 2]
        val end = boundaries[-index - 1]
        // A translation can reflow text within a chunk. Keep the corresponding place in the chunk.
        return start.outputOffset + ((offset - start.sourceOffset).toLong() *
            (end.outputOffset - start.outputOffset) / (end.sourceOffset - start.sourceOffset)).toInt()
    }
}

internal data class TextTranslationBoundary(val sourceOffset: Int, val outputOffset: Int)

internal class TextDocumentPreviewer {
    suspend fun preview(
        text: String,
        plan: PageTranslationPlan,
        session: PageTranslationSession,
        wordStart: (String, Int) -> Int,
    ): TextDocumentTranslationResult {
        currentCoroutineContext().ensureActive()
        if (plan.options.source == plan.options.target) return TextDocumentTranslationResult(text)

        val segments = TxtTranslationSegmenter.split(text, wordStart = wordStart)
        val missingModels = linkedSetOf<PageTranslationModel>()
        val missingBySource = mutableMapOf<PageTranslationLanguage, Set<PageTranslationModel>>()
        val pendingOriginals = mutableListOf<TxtTranslationSegmenter.Segment>()
        val pendingTranslations = mutableListOf<String>()
        val boundaries = mutableListOf(TextTranslationBoundary(0, 0))
        var output: StringBuilder? = null
        var sourceOffset = 0
        var hasFailures = false

        fun recordBoundary(input: Int, output: Int) {
            if (input > boundaries.last().sourceOffset) boundaries += TextTranslationBoundary(input, output)
        }

        fun StringBuilder.appendTranslations() {
            if (pendingTranslations.isEmpty()) return
            val outputStart = length
            var inputStart = sourceOffset - pendingOriginals.sumOf { it.text.length }
            append(TxtTranslationSegmenter.merge(pendingTranslations, pendingOriginals) { index, translatedStart ->
                recordBoundary(inputStart, outputStart + translatedStart)
                inputStart += pendingOriginals[index].text.length
            })
            pendingOriginals.clear()
            pendingTranslations.clear()
        }

        fun append(segment: TxtTranslationSegmenter.Segment, translated: String?) {
            if (translated != null) {
                if (output == null) output = StringBuilder(text.length).append(text, 0, sourceOffset)
                pendingOriginals += segment
                pendingTranslations += translated
            } else {
                // Merging an untranslated run could insert spaces into the original text.
                output?.apply {
                    appendTranslations()
                    recordBoundary(sourceOffset, length)
                    append(segment.text)
                }
            }
            sourceOffset += segment.text.length
        }

        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            val original = segment.text
            val language = try {
                val source = if (original.codePoints().anyMatch(Character::isLetter)) {
                    plan.options.source ?: session.identifyLanguage(original)
                } else null
                val route = source?.let(plan::route)
                if (source != null && !route.isNullOrEmpty()) {
                    val missing = missingBySource.getOrPut(source) { session.missingModels(route) }
                    if (missing.isEmpty()) {
                        source
                    } else {
                        missingModels += missing
                        null
                    }
                } else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                hasFailures = true
                null
            }
            if (language == null) {
                append(segment, null)
                continue
            }
            for (chunk in FoxletTextChunker.split(original, language.toLocale())) {
                currentCoroutineContext().ensureActive()
                val input = chunk.text.trim()
                val translated = if (input.codePoints().anyMatch(Character::isLetter)) {
                    try {
                        session.translateDocumentChunk(input, language).trim().also { check(it.isNotEmpty()) }
                            .takeUnless { it == input }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        hasFailures = true
                        null
                    }
                } else null
                append(chunk, translated)
            }
        }

        currentCoroutineContext().ensureActive()
        val translatedText = output?.apply { appendTranslations() }?.toString() ?: text
        recordBoundary(text.length, translatedText.length)
        return TextDocumentTranslationResult(
            translatedText, missingModels, hasFailures, if (translatedText == text) emptyList() else boundaries
        )
    }
}
