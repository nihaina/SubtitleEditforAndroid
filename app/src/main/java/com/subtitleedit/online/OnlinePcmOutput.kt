package com.subtitleedit.online

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.subtitleedit.mpv.MPVLib
import com.subtitleedit.player.PlayerPreferences
import com.subtitleedit.player.PlayerDacVolume
import com.subtitleedit.player.PlayerUsbAudio
import com.subtitleedit.player.PlayerUsbDiagnostics
import com.subtitleedit.player.UsbRouteChange
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal enum class OnlineRoute(val label: String) {
    WEB("网页原声"), MPV("mpv 系统输出"), USB("USB 独占")
}

internal enum class AudioRequestState(val code: String, val message: String, val warning: Boolean = false) {
    NORMAL("", ""),
    CHECKING("checking", "正在检查跨域媒体的音频信号"),
    RETRYING("retrying", "检测到跨域静音，正在匿名重试"),
    ANONYMOUS("anonymous", "已使用匿名请求"),
    ORIGINAL("cors", "跨域媒体未授权网页取音", true),
    RESTORING("restoring", "匿名请求失败，正在恢复网页请求"),
    RESTORED("restored", "已恢复网页请求，音频可能仍受跨域限制", true),
    FAILED("cors-error", "恢复网页请求后媒体加载失败", true),
}

internal data class OnlineSignal(
    val message: String = "等待网页播放",
    val sampleRate: Int = 0,
    val output: String = "",
    val blocks: Long = 0,
    val dropped: Long = 0,
    val hasSignal: Boolean = false,
    val hardwarePercent: Int? = null,
    val failed: Boolean = false,
    val request: AudioRequestState = AudioRequestState.NORMAL,
)

/** One active document, one raw stereo PCM pipe. No website-supplied URL or command reaches mpv. */
internal class OnlinePcmOutput(
    context: Context,
    private val route: OnlineRoute,
    private var gain: OnlineGain,
    private val pauseAtZero: () -> Unit,
    private val report: (OnlineSignal) -> Unit,
) : MPVLib.EventObserver, MPVLib.LogObserver, AutoCloseable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("OnlineAudio").apply { start() }
    val handler = Handler(thread.looper)
    private val lock = Any()
    private val usb: PlayerUsbAudio = PlayerUsbAudio(app, handler, lock) { change ->
        if (change == UsbRouteChange.DETACHED) fail("DAC 已断开，已停止输出")
        else if (usbReady()) openPlayer()
        else if (change == UsbRouteChange.PERMISSION_RESULT) fail("未获得 USB 访问权限")
    }
    @Volatile private var closed = false
    @Volatile private var suspended = false
    private var failed = false
    private var created = false
    private var rate = 0
    private var readEnd: ParcelFileDescriptor? = null
    private var writeEnd: ParcelFileDescriptor? = null
    private val pending = ArrayDeque<ByteArray>()
    private val retryWrite = Runnable {
        synchronized(lock) { if (!closed && !failed && !suspended) drain() }
    }
    private var stalledSince = 0L
    private var blocks = 0L
    private var dropped = 0L
    private var lastReport = 0L
    private var signal = false
    private var output = ""
    private var message = "等待网页播放"
    private val dac = PlayerDacVolume()
    private var startBlocks = 0L
    private var active = false
    @Volatile private var epoch = 0L
    private var request = AudioRequestState.NORMAL

    private fun publish() {
        lastReport = SystemClock.elapsedRealtime()
        val snapshot = OnlineSignal(message, rate, output, blocks, dropped, signal, dac.confirmedPercent, failed, request)
        val expected = epoch
        main.post { if (!closed && !suspended && expected == epoch) report(snapshot) }
    }

    private fun usbReady() = usb.descriptor != null

    private fun runOnAudioThread(block: () -> Unit) {
        val expected = epoch
        if (closed || suspended) return
        handler.post {
            synchronized(lock) {
                if (!closed && !failed && !suspended && expected == epoch) block()
            }
        }
    }

    private fun applyGain() {
        MPVLib.setPropertyDouble("volume", gain.mpv(route, dac.confirmedPercent))
    }

    fun adjustDac(change: (Int) -> Int) = runOnAudioThread {
        if (created && output == "android-usb") dac.adjust(gain.mode, change)
    }

    fun updateGain(value: OnlineGain) = runOnAudioThread {
        val old = gain
        gain = value
        if (old.mode != value.mode) {
            dac.reset()
            publish()
        }
        if (created && value != old) applyGain()
        if (created && output == "android-usb" && gain.muted) {
            if (PlayerUsbDiagnostics.hardwareVolumeSupported.value == null) {
                // Silent diagnostics must never adjust a physical DAC or the phone volume.
                val actual = MPVLib.getPropertyDouble("ao-volume")?.takeIf { it.isFinite() }
                PlayerUsbDiagnostics.setHardwareVolumeSupported(actual != null)
                PlayerUsbDiagnostics.record("DAC volume readback (silent test): ${actual ?: "unavailable"}")
            }
        } else if (created && output == "android-usb") {
            dac.poll(gain.mode, gain.volume.percent) { before, now ->
                applyGain()
                if (before != null && now == 0 && PlayerPreferences.getInstance(app).pauseAtZeroVolume) {
                    val expected = epoch
                    main.post { if (!closed && !suspended && epoch == expected) pauseAtZero() }
                }
                publish()
            }
        }
    }

    // Called by the private message port on the audio handler. Keep untrusted format input bounded.
    fun control(event: String): Unit = synchronized(lock) {
        if (closed || failed || suspended) return
        val update = AudioRequestState.entries.firstOrNull { it.code == event && it != AudioRequestState.NORMAL }
        if (update != null) {
            request = update
            if (route != OnlineRoute.USB || created || update.warning) message = update.message
            publish()
            return
        }
        when (event) {
            "idle" -> {
                active = false
                if (request != AudioRequestState.RESTORING && request != AudioRequestState.RETRYING &&
                    request != AudioRequestState.FAILED) message = "已暂停"
            }
            "playing" -> {
                active = true
                startBlocks = blocks
                request = AudioRequestState.NORMAL
                signal = false
                message = when {
                    route != OnlineRoute.USB || created -> "等待音频信号"
                    usb.awaitingPermission -> "等待 USB 授权"
                    else -> "等待 USB DAC"
                }
            }
            "unsupported" -> message = "无法接入此播放器，请切换网页原声"
            "blocked" -> message = "请在网页上点击播放"
            "protected" -> message = "网页使用了受保护的媒体"
            else -> {
                if (rate != 0 || !event.startsWith("rate:")) return
                val hz = event.substringAfter(':').toIntOrNull() ?: return
                if (hz !in setOf(22050, 24000, 32000, 44100, 48000, 88200, 96000, 176400, 192000)) {
                    return fail("不支持该采样率")
                }
                rate = hz
                if (route == OnlineRoute.USB) {
                    usb.start()
                    if (!usbReady()) {
                        message = if (usb.awaitingPermission) "等待 USB 授权" else "等待连接 USB DAC"
                        publish()
                        return
                    }
                }
                openPlayer()
                return
            }
        }
        publish()
    }

    private fun openPlayer() {
        if (closed || suspended || failed || created || rate == 0) return
        try {
            val pipe = ParcelFileDescriptor.createPipe()
            readEnd = pipe[0]
            writeEnd = pipe[1]
            val fd = pipe[1].fileDescriptor
            Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
            check(MPVLib.create(app))
            created = true
            MPVLib.addObserver(this)
            MPVLib.addLogObserver(this)
            fun option(name: String, value: String) {
                check(MPVLib.setOptionString(name, value) >= 0) { "mpv option: $name" }
            }
            option("config", "no")
            option("idle", "yes")
            option("vo", "null")
            option("vid", "no")
            option("sub-auto", "no")
            option("access-references", "no")
            // mpv's rawaudio demuxer accumulates 1/8 s per packet. A streaming WAV
            // lets lavf read exactly one Web Audio block with no format probing.
            option("demuxer", "lavf")
            option("demuxer-lavf-format", "wav")
            option("demuxer-lavf-probe-info", "no")
            option("demuxer-lavf-buffersize", OnlinePcmFormat.BYTES.toString())
            option("demuxer-lavf-o", "ignore_length=1,max_size=${OnlinePcmFormat.BYTES}")
            option("stream-buffer-size", "4096")
            option("demuxer-readahead-secs", "0")
            option("cache", "no")
            option("cache-pause", "no")
            option("audio-buffer", "0")
            option("volume-max", "130")
            option("volume", gain.mpv(route, null).toString())
            option("audio-fallback-to-null", "no")
            if (route == OnlineRoute.USB) {
                val prefs = PlayerPreferences.getInstance(app)
                option("android-usb-fd", requireNotNull(usb.descriptor).toString())
                option("android-usb-depth", prefs.usbBitDepth.option)
                if (prefs.usbSampleRate.hz > 0) option("audio-samplerate", prefs.usbSampleRate.hz.toString())
                option("ao", "android-usb")
            } else {
                // The bundled AudioTrack driver writes a full 75–150 ms buffer
                // per call. OpenSL ES permits small callbacks for live PCM.
                option("opensles-buffer-size-in-ms", "36")
                option("opensles-frames-per-enqueue", (rate / 100).toString())
                option("ao", "opensles,audiotrack")
            }
            check(MPVLib.init() >= 0)
            MPVLib.observeProperty("current-ao", MPVLib.MpvFormat.STRING)
            val header = OnlinePcmFormat.wavHeader(rate)
            check(Os.write(fd, header, 0, header.size) == header.size)
            MPVLib.command(arrayOf("loadfile", "fd://" + pipe[0].fd, "replace"))
            message = "等待音频信号"
            publish()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start online PCM", e)
            fail("无法启动 mpv 音频输出")
        }
    }

    // One packet fits in PIPE_BUF. A nonblocking atomic write never leaves a partial frame.
    fun pcm(data: ByteArray): Unit = synchronized(lock) {
        if (closed || suspended || failed || writeEnd == null || data.size != OnlinePcmFormat.BYTES) return
        val samples = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        var peak = 0f
        while (samples.hasRemaining()) {
            val sample = samples.get()
            if (!sample.isFinite() || abs(sample) > 1f) return
            peak = maxOf(peak, abs(sample))
        }
        // Give short WebView bursts room to drain. Discard the oldest block on
        // prolonged stalls instead of replaying stale audio behind live video.
        if (pending.size >= 16) {
            pending.removeFirst()
            dropped++
        }
        pending.addLast(data)
        signal = signal || peak > 0.00001f
        if (pending.size == 1) drain()
        if (!failed && SystemClock.elapsedRealtime() - lastReport >= 500) {
            message = when {
                !active -> "已暂停"
                !signal && (request.warning || request == AudioRequestState.RETRYING ||
                    request == AudioRequestState.RESTORING) -> request.message
                !signal && (blocks - startBlocks) * OnlinePcmFormat.FRAMES > rate * 3 -> "仅收到静音，请检查跨域或媒体限制"
                !signal -> "等待音频信号"
                output.isEmpty() -> "正在打开输出设备"
                else -> "正在输出"
            }
            publish()
        }
    }

    private fun drain() {
        val fd = writeEnd?.fileDescriptor ?: return
        try {
            while (pending.isNotEmpty()) {
                val data = pending.first()
                if (Os.write(fd, data, 0, data.size) != data.size) return fail("音频数据写入中断")
                pending.removeFirst()
                blocks++
                stalledSince = 0L
            }
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EAGAIN) return fail("音频管道已断开")
            val now = SystemClock.elapsedRealtime()
            if (stalledSince == 0L) stalledSince = now
            if (now - stalledSince >= 3000) return fail("音频输出无响应")
            handler.postDelayed(retryWrite, 6L)
        }
    }

    override fun eventProperty(property: String, value: String) {
        if (property != "current-ao") return
        runOnAudioThread {
            if (route == OnlineRoute.USB && value != "android-usb") {
                fail("USB 独占失败，已停止输出")
            } else {
                output = value
                if (value == "android-usb") PlayerUsbDiagnostics.setActive(true)
                Log.i(TAG, "PCM $rate Hz, output=$output")
                publish()
            }
        }
    }

    override fun endFileError(error: Int, message: String) = runOnAudioThread { fail("mpv 无法播放此音频流") }

    override fun logMessage(prefix: String, level: Int, text: String) {
        if (prefix == "ao/android-usb") {
            PlayerUsbDiagnostics.record(text, failed = level <= 20)
            if (text.startsWith("USB direct output failed:")) runOnAudioThread { fail("USB 独占失败，已停止输出") }
        } else if (level <= 20) Log.w(TAG, "mpv $prefix: ${text.trim()}")
    }

    private fun fail(reason: String) {
        failed = true
        release()
        message = reason
        publish()
    }

    private fun release() {
        handler.removeCallbacks(retryWrite)
        pending.clear()
        // Send EOF before joining mpv: its demuxer can be waiting on the other end of the pipe.
        writeEnd?.close()
        writeEnd = null
        if (created) {
            MPVLib.removeObserver(this)
            MPVLib.removeLogObserver(this)
            MPVLib.destroy()
            created = false
            if (route == OnlineRoute.USB) PlayerUsbDiagnostics.setActive(false)
        }
        readEnd?.close()
        readEnd = null
        output = ""
        dac.reset()
        usb.close()
    }

    fun suspendOutput() {
        suspended = true
        synchronized(lock) {
            epoch++
            release()
            active = false
            failed = false
            signal = false
            request = AudioRequestState.NORMAL
            rate = 0
            blocks = 0
            dropped = 0
            stalledSince = 0
        }
    }

    fun resumeOutput() { suspended = false }

    override fun close() {
        closed = true
        synchronized(lock) { release() }
        thread.quitSafely()
    }

    private companion object {
        const val TAG = "OnlineAudio"
    }
}
