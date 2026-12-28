package com.subtitleedit.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class DirectoryTranslationEntry(val path: String, val name: String, val isDirectory: Boolean)

internal interface PageTranslationSession {
    val issue: PageTranslationIssue? get() = null
    suspend fun identifyLanguage(text: String): PageTranslationLanguage?
    suspend fun translate(text: String, source: PageTranslationLanguage): String
    suspend fun translateDocumentChunk(text: String, source: PageTranslationLanguage): String = translate(text, source)
}

internal data class DirectoryTranslationResult(
    val hasFailures: Boolean = false,
    val issue: PageTranslationIssue? = null,
)

internal class DirectoryNamePreviewer(private val cacheSize: Int = 1024) {
    private data class CacheKey(val plan: PageTranslationPlan, val stem: String)
    private data class CachedName(val source: PageTranslationLanguage?, val translation: String? = null)

    private val cache = object : LinkedHashMap<CacheKey, CachedName>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CachedName>?): Boolean =
            size > cacheSize
    }

    suspend fun preview(
        entries: List<DirectoryTranslationEntry>,
        plan: PageTranslationPlan,
        session: PageTranslationSession,
        onTranslated: (path: String, name: String) -> Unit,
    ): DirectoryTranslationResult {
        if (plan.options.source == plan.options.target) return DirectoryTranslationResult()
        var hasFailures = false
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            if (session.issue != null) break
            val prefix = entry.name.takeWhile { it == '.' }
            val name = entry.name.drop(prefix.length)
            val extensionStart = if (entry.isDirectory) -1 else name.lastIndexOf('.')
            val stem = if (extensionStart > 0) name.substring(0, extensionStart) else name
            if (!stem.codePoints().anyMatch(Character::isLetter)) continue

            val key = CacheKey(plan, stem)
            val translated = try {
                val cached = cache[key] ?: CachedName(plan.options.source ?: session.identifyLanguage(stem)).also {
                    cache[key] = it
                }
                val source = cached.source ?: continue
                if (!plan.canTranslate(source)) continue
                cached.translation ?: session.translate(stem, source).trim().also {
                    if (session.issue != null) return DirectoryTranslationResult(true, session.issue)
                    check(it.isNotEmpty())
                    cache[key] = cached.copy(translation = it)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                hasFailures = true
                continue
            }
            if (translated != stem) {
                currentCoroutineContext().ensureActive()
                onTranslated(entry.path, prefix + translated + name.substring(stem.length))
            }
        }
        return DirectoryTranslationResult(hasFailures || session.issue != null, session.issue)
    }
}
