package com.subtitleedit.util.asr

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.subtitleedit.util.SettingsManager
import java.io.Closeable
import java.io.File

/** File descriptors must outlive every native model and VAD using their /proc paths. */
internal class AsrModelFiles(
    val context: Context,
    private val contentResolver: ContentResolver,
    val encoderPath: String,
    private val decoderPath: String,
    private val joinerPath: String,
    private val tokensPath: String,
) : Closeable {
    val settings get() = SettingsManager.getInstance(context)
    private val modelFileDescriptors = mutableListOf<ParcelFileDescriptor>()

    fun encoder(): String = resolveModelPath(encoderPath, "encoder.int8.onnx") ?: throw Exception("无法读取 encoder文件")
    fun decoder(): String = resolveModelPath(decoderPath, "decoder.int8.onnx") ?: throw Exception("无法读取 decoder 文件")
    fun joiner(): String = resolveModelPath(joinerPath, "joiner.int8.onnx") ?: throw Exception("无法读取 joiner 文件")
    fun tokens(): String = resolveModelPath(tokensPath, "tokens.txt") ?: throw Exception("无法读取 tokens 文件")
    fun model(name: String): String = resolveModelPath(encoderPath, name) ?: throw Exception("无法读取模型文件")
    fun convFrontend(): String = resolveModelPath(joinerPath, "conv_frontend.onnx")
        ?: throw Exception("无法读取 Qwen3-ASR conv_frontend 文件")
    fun tokenizerDirectory(): String = resolveModelDirectory(tokensPath)
        ?: throw Exception("无法读取 Qwen3-ASR tokenizer 文件夹")

    /**
     * 优先将 URI 作为 Linux 文件描述符路径交给原生引擎，避免复制模型。
     * 个别内容提供方不支持文件描述符时，才退回到原有缓存方式。
     */
    fun resolveModelPath(uriString: String, fileName: String): String? {
        val uri = Uri.parse(uriString)
        if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            val file = File(uri.path ?: uriString)
            return file.takeIf { it.exists() && it.isFile }?.absolutePath
        }

        try {
            val descriptor = contentResolver.openFileDescriptor(uri, "r")
            if (descriptor != null) {
                modelFileDescriptors.add(descriptor)
                val directPath = "/proc/self/fd/${descriptor.fd}"
                Log.d(ASR_TAG, "直接使用模型文件描述符: $fileName")
                return directPath
            }
        } catch (e: Exception) {
            Log.w(ASR_TAG, "无法直接打开模型 $fileName，将使用缓存", e)
        }

        return copyUriToCache(uri, fileName)?.absolutePath
    }

    private fun resolveModelDirectory(uriString: String): String? {
        val uri = Uri.parse(uriString)
        if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
            val directory = File(uri.path ?: uriString)
            return directory.takeIf { it.isDirectory }?.absolutePath
        }
        return null
    }

    /** 仅用于不支持文件描述符的内容提供方。 */
    private fun copyUriToCache(uri: Uri, fileName: String): File? {
        return try {
            val cacheFile = File(context.cacheDir, fileName)

            contentResolver.openInputStream(uri)?.use { input ->
                cacheFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }

            if (cacheFile.exists()) {
                Log.d(ASR_TAG, "文件复制成功: ${cacheFile.absolutePath} (${cacheFile.length()} bytes)")
                cacheFile
            } else {
                Log.e(ASR_TAG, "文件复制失败: 文件不存在")
                null
            }
        } catch (e: Exception) {
            Log.e(ASR_TAG, "复制文件失败: $fileName", e)
            null
        }
    }

    override fun close() {
        modelFileDescriptors.forEach { descriptor ->
            try {
                descriptor.close()
            } catch (e: Exception) {
                Log.w(ASR_TAG, "关闭模型文件描述符失败", e)
            }
        }
        modelFileDescriptors.clear()
    }
}
