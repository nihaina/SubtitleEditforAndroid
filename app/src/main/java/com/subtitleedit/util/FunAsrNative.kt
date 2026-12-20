package com.subtitleedit.util

import android.util.Log
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

/** Intermediate variants are for paired measurements against the Kotlin implementation. */
internal enum class FunAsrMode { KOTLIN, JNI, PREFILL, CACHE, FULL }

internal class FunAsrTrace {
    var encoderNs = 0L
    var prefillNs = 0L
    var decodeNs = 0L
    var ctcNs = 0L
    val generated = mutableListOf<IntArray>()
}

internal class FunAsrCancellation(private val cancelled: () -> Boolean) {
    fun check() {
        if (cancelled()) throw CancellationException("用户取消")
    }
}

internal object FunAsrNative {
    init {
        System.loadLibrary("onnxruntime")
        System.loadLibrary("subtitleedit_funasr")
    }
    external fun open(directory: ByteArray, threads: Int, graph: ByteArray?, binary: ByteBuffer?, pad: Float): Long
    external fun patched(engine: Long): Boolean
    external fun lane(engine: Long, reuse: Boolean): Long
    external fun reusing(lane: Long): Boolean
    external fun encode(lane: Long, features: FloatArray, cancel: FunAsrCancellation): Long
    external fun generate(segment: Long, ids: LongArray, offset: Int, cancel: FunAsrCancellation, times: LongArray?): IntArray
    external fun ctc(segment: Long): Int
    external fun copyCtc(segment: Long): FloatArray
    external fun greedy(segment: Long, cancel: FunAsrCancellation): IntArray
    external fun align(segment: Long, targets: IntArray, cancel: FunAsrCancellation): IntArray
    external fun end(segment: Long)
    external fun releaseLane(lane: Long)
    external fun close(engine: Long)
}

/** Owned by one recognition task. The coordinator joins both callers before close. */
internal class FunAsrEngine private constructor(private var engine: Long, val mode: FunAsrMode) : Closeable {
    private val lanes = LongArray(2)
    val patched get() = FunAsrNative.patched(engine)
    fun reusing(index: Int) = FunAsrNative.reusing(lanes[index])

    fun prepareSecondLane(): Boolean {
        if (lanes[1] != 0L) return true
        return try {
            lanes[1] = FunAsrNative.lane(engine, mode >= FunAsrMode.CACHE)
            true
        } catch (e: Exception) {
            Log.w(TAG, "双路并行初始化失败，继续单路识别", e)
            false
        }
    }

    fun encodeAhead(index: Int, features: FloatArray, cancel: FunAsrCancellation) =
        FunAsrNative.encode(lanes[index], features, cancel)

    fun <T> withSegment(index: Int, features: FloatArray, cancel: FunAsrCancellation, block: (Long) -> T): T {
        val segment = FunAsrNative.encode(lanes[index], features, cancel)
        return try {
            block(segment)
        } finally {
            FunAsrNative.end(segment)
        }
    }

    override fun close() {
        if (engine == 0L) return
        lanes.forEach { FunAsrNative.releaseLane(it) }
        lanes.fill(0L)
        FunAsrNative.close(engine)
        engine = 0L
    }

    companion object {
        private const val TAG = "FunASR"
        fun create(
            directory: File, threads: Int, mode: FunAsrMode, npu: FunAsrNpuContext? = null,
        ): FunAsrEngine? {
            if (mode == FunAsrMode.KOTLIN) return null
            val graph = if (mode >= FunAsrMode.PREFILL) {
                try {
                    FunAsrPrefill.load(File(directory, "qwen3_prefill.int8.onnx"))
                } catch (e: Exception) {
                    Log.w(TAG, "无法应用 Prefill 优化，使用原始计算图", e)
                    null
                }
            } else null
            return try {
                val engine = FunAsrNative.open(
                    directory.absolutePath.encodeToByteArray(), threads, graph, npu?.bytes, npu?.option?.paddingBias ?: 0f
                )
                val owner = FunAsrEngine(engine, mode)
                try {
                    owner.lanes[0] = FunAsrNative.lane(engine, mode >= FunAsrMode.CACHE)
                    owner
                } catch (failure: Throwable) {
                    owner.close()
                    throw failure
                }
            } catch (e: LinkageError) {
                if (npu != null) throw e
                Log.w(TAG, "原生库不可用，使用 Kotlin 解码", e)
                null
            } catch (e: Exception) {
                if (npu != null) throw e
                Log.w(TAG, "原生解码初始化失败，使用 Kotlin 解码", e)
                null
            }
        }
    }
}
