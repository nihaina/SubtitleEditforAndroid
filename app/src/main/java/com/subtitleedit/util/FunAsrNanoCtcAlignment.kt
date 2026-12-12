package com.subtitleedit.util

import java.nio.FloatBuffer
import java.util.concurrent.CancellationException

/** CTC Viterbi alignment shared by the complete and Sherpa ASR paths. */
internal object FunAsrNanoCtcAlignment {
    private const val CTC_BLANK = 60_514
    private const val CTC_CLASSES = FunAsrNanoRecognizer.CTC_CLASSES

    fun align(
        text: String,
        targets: List<FunAsrNanoCtcTokenizer.Token>,
        logits: FloatBuffer,
        frameCount: Int,
        sampleCount: Int,
        isCancelled: () -> Boolean = { false },
    ): List<FunAsrNanoRecognizer.TokenSpan> {
        if (targets.isEmpty()) {
            return emptyList()
        }

        val stateCount = targets.size * 2 + 1
        val minimumFrames = targets.size +
            (1 until targets.size).count { targets[it].id == targets[it - 1].id }
        require(frameCount >= minimumFrames) { "音频过短，无法对齐识别文本" }
        require(logits.remaining() >= frameCount * CTC_CLASSES) { "Fun-ASR-Nano CTC logits 长度无效" }

        val states = IntArray(stateCount) { if (it % 2 == 0) CTC_BLANK else targets[it / 2].id }
        var scores = DoubleArray(stateCount) { Double.NEGATIVE_INFINITY }
        scores[0] = logits.get(CTC_BLANK).toDouble()
        scores[1] = logits.get(states[1]).toDouble()
        val backpointers = Array(frameCount) { IntArray(stateCount) { -1 } }

        for (frame in 1 until frameCount) {
            checkCancelled(isCancelled)
            val next = DoubleArray(stateCount) { Double.NEGATIVE_INFINITY }
            for (state in 0 until stateCount) {
                var best = scores[state]
                var source = state
                if (state > 0 && scores[state - 1] > best) {
                    best = scores[state - 1]
                    source = state - 1
                }
                if (
                    state > 1 && states[state] != CTC_BLANK &&
                    states[state] != states[state - 2] && scores[state - 2] > best
                ) {
                    best = scores[state - 2]
                    source = state - 2
                }
                if (best.isFinite()) {
                    next[state] = best + logits.get(frame * CTC_CLASSES + states[state])
                    backpointers[frame][state] = source
                }
            }
            scores = next
        }

        var state = if (scores[stateCount - 2] > scores[stateCount - 1]) {
            stateCount - 2
        } else {
            stateCount - 1
        }
        require(scores[state].isFinite()) { "无法对齐识别文本" }
        val path = IntArray(frameCount)
        for (frame in frameCount - 1 downTo 0) {
            checkCancelled(isCancelled)
            path[frame] = state
            if (frame > 0) state = backpointers[frame][state]
        }

        val starts = IntArray(targets.size) { -1 }
        val ends = IntArray(targets.size) { -1 }
        path.forEachIndexed { frame, position ->
            if (position % 2 == 1) {
                val index = position / 2
                if (starts[index] < 0) starts[index] = frame
                ends[index] = frame + 1
            }
        }
        require(starts.all { it >= 0 }) { "CTC 未为每个 token 分配帧" }

        return funAsrNanoBuildTokenSpans(text, targets, starts, ends, sampleCount)
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("用户取消")
    }
}
