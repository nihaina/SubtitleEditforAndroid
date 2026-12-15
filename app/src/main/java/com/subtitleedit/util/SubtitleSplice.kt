package com.subtitleedit.util

/** One disjoint replacement, expressed in both the original and final list coordinates. */
internal data class SubtitleSplice(
    val oldStart: Int,
    val removed: Int,
    val newStart: Int,
    val inserted: Int
) {
    val oldEnd get() = oldStart + removed
    val newEnd get() = newStart + inserted
}
