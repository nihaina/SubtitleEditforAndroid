package com.subtitleedit.util

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.sigpwned.chardet4j.Chardet
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.Character.UnicodeScript
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.UUID

// 延迟初始化，避免循环依赖
private var settingsManagerInstance: SettingsManager? = null

private fun getSettingsManager(context: Context): SettingsManager {
    if (settingsManagerInstance == null) {
        settingsManagerInstance = SettingsManager.getInstance(context)
    }
    return settingsManagerInstance!!
}

/**
 * 文件工具类
 */
object FileUtils {
    private const val MIN_CHARDET_SAMPLE_BYTES = 32
    private const val UTF8_MAX_BYTES_PER_CODE_POINT = 4
    private const val ENCODING_SAMPLE_BYTES = 64 * 1024
    private val subtitleNameSeparators = Regex("""[\p{P}\p{Z}\s+]+""")
    private val subtitleFeatureCredit = Regex("""[\[({【]\s*(?:feat(?:uring)?|ft)\.?\s+[^)\]}】]*[)\]}】]""")
    private val subtitleMetadataWord = Regex("""(?:feat(?:uring)?|ft|live|[0-9]{3,4}[pi]|[48]k|chs|cht)""")
    private val subtitleNameWord = Regex("""[\p{L}\p{M}\p{N}]+""")
    
    // 常见的字幕文件扩展名
    val SUBTITLE_EXTENSIONS = setOf("srt", "lrc", "ass", "ssa", "sub", "txt", "vtt")
    
    // 音频文件扩展名
    val AUDIO_EXTENSIONS = setOf("mp3", "wav", "flac", "aac", "ogg", "oga", "opus",
        "m4a", "m4b", "wma", "ape", "wv", "aif", "aiff")
    
    // 常见的编码方式 - 使用带显示名称的数据类
    data class EncodingInfo(
        val charset: Charset,
        val displayName: String,
        val isAuto: Boolean = false
    ) {
        /** Stable value used by settings state and choice dialogs. */
        val id: String
            get() = if (isAuto) SettingsManager.AUTO_ENCODING else charset.name()
    }
    
    // Extension-only callers should not initialize every charset during startup.
    val SUPPORTED_ENCODINGS by lazy {
        listOf(
            EncodingInfo(StandardCharsets.UTF_8, "自动", isAuto = true),
            EncodingInfo(StandardCharsets.UTF_8, "UTF-8"),
            EncodingInfo(StandardCharsets.UTF_16, "UTF-16"),
            EncodingInfo(StandardCharsets.ISO_8859_1, "ISO-8859-1"),
            EncodingInfo(Charset.forName("GBK"), "GBK"),
            EncodingInfo(Charset.forName("GB2312"), "GB2312"),
            EncodingInfo(Charset.forName("BIG5"), "BIG5 (繁体中文)"),
            EncodingInfo(Charset.forName("Shift_JIS"), "Shift_JIS (日文)"),
            EncodingInfo(Charset.forName("EUC-JP"), "EUC-JP (日文)"),
            EncodingInfo(Charset.forName("EUC-KR"), "EUC-KR (韩文)"),
            EncodingInfo(Charset.forName("windows-1252"), "Windows-1252 (西欧)")
        )
    }
    
    /**
     * 检测文件编码
     * 手动编码设置由调用方优先处理；自动模式使用 chardet4j，并用严格解码校验
     * 处理短字幕样本中统计结果不稳定的情况。
     */
    fun detectEncoding(file: File, context: Context? = null): Charset {
        // A manually selected encoding always wins. Automatic mode is represented by a
        // separate setting and falls through to byte-level detection below.
        if (context != null) {
            val settingsManager = getSettingsManager(context)
            if (!settingsManager.isDefaultEncodingAutomatic()) {
                return settingsManager.getDefaultEncoding()
            }
        }
        return runCatching {
            FileInputStream(file).use { detectEncoding(it) }
        }.getOrDefault(StandardCharsets.UTF_8)
    }

    /** Detect the encoding of a content URI without requiring a temporary local file. */
    fun detectEncoding(context: Context, uri: Uri): Charset = runCatching {
        context.contentResolver.openInputStream(uri)?.use { detectEncoding(it) }
            ?: StandardCharsets.UTF_8
    }.getOrDefault(StandardCharsets.UTF_8)

    private fun detectEncoding(input: InputStream): Charset {
        val bytes = input.readSample()
        val sampleWasTruncated = bytes.size == ENCODING_SAMPLE_BYTES + UTF8_MAX_BYTES_PER_CODE_POINT &&
            input.read() != -1
        return detectEncoding(bytes, sampleWasTruncated)
    }

    private fun detectEncoding(bytes: ByteArray, allowIncompleteUtf8AtEnd: Boolean = false): Charset {
        val detected = runCatching {
            Chardet.detectCharset(bytes).orElse(null)
        }.getOrNull()

        // A BOM is authoritative. chardet4j recognizes UTF-8/16/32 and other BOMs;
        // return that result before considering statistical candidates.
        if (detected != null && bytes.hasKnownBom()) return detected

        // UTF-16 files without a BOM still have a strong zero-byte pattern for ordinary
        // Latin and CJK text. Check this before UTF-8 because NUL bytes are legal UTF-8.
        if (bytes.size >= 4 && bytes.size % 2 == 0) {
            val evenZeroes = bytes.indices.step(2).count { bytes[it].toInt() == 0 }
            val oddZeroes = (1 until bytes.size step 2).count { bytes[it].toInt() == 0 }
            val threshold = bytes.size / 4
            if (oddZeroes >= threshold && oddZeroes > evenZeroes) return StandardCharsets.UTF_16LE
            if (evenZeroes >= threshold && evenZeroes > oddZeroes) return StandardCharsets.UTF_16BE
        }

        // UTF-8 is preferred for valid Unicode text. For legacy files, strict decoding
        // rejects malformed byte sequences before trying the common regional encodings.
        if (canDecode(bytes, StandardCharsets.UTF_8) ||
            (allowIncompleteUtf8AtEnd && isValidUtf8Prefix(bytes))
        ) {
            return StandardCharsets.UTF_8
        }

        // chardet4j handles BOMs and the ICU charset recognizers without pulling the
        // considerably larger ICU4J dependency into the application. Its result is a
        // candidate rather than a guarantee: very short CJK samples can have ambiguous
        // byte distributions, so compare it with strict-decoding candidates below.
        // chardet4j is most useful once there is enough text for its statistical model.
        // Keep the compatibility scorer for tiny subtitle snippets, where several legacy
        // encodings can decode the same bytes and no detector can be reliable.
        if (bytes.size >= MIN_CHARDET_SAMPLE_BYTES && detected != null &&
            decodeStrict(bytes, detected) != null
        ) {
            return detected
        }
        val candidates = legacyCandidates() + listOfNotNull(detected)
        return candidates.asSequence()
            .distinctBy { it.name() }
            .mapNotNull { charset ->
                decodeStrict(bytes, charset)?.let { text ->
                    charset to scoreDecodedText(text, charset.name())
                }
            }
            .maxByOrNull { it.second }
            ?.first
            ?: StandardCharsets.UTF_8
    }

    private fun ByteArray.hasKnownBom(): Boolean =
        startsWith(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())) ||
            startsWith(byteArrayOf(0xFE.toByte(), 0xFF.toByte())) ||
            startsWith(byteArrayOf(0xFF.toByte(), 0xFE.toByte())) ||
            startsWith(byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())) ||
            startsWith(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00))

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun canDecode(bytes: ByteArray, charset: Charset): Boolean =
        decodeStrict(bytes, charset) != null

    private fun isValidUtf8Prefix(bytes: ByteArray): Boolean = runCatching {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes), CharBuffer.allocate(bytes.size), false).isUnderflow
    }.getOrDefault(false)

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    private fun legacyCandidates(): List<Charset> = listOf(
        Charset.forName("GBK"),
        Charset.forName("GB2312"),
        Charset.forName("BIG5"),
        Charset.forName("Shift_JIS"),
        Charset.forName("EUC-JP"),
        Charset.forName("EUC-KR"),
        Charset.forName("windows-1252"),
        Charset.forName("ISO-8859-1")
    )

    private fun scoreDecodedText(text: String, encodingName: String): Int {
        val normalizedName = encodingName.uppercase()
        val controls = text.count { it.isISOControl() && it !in "\r\n\t" }
        val letters = text.count { it.isLetter() }
        val cjk = text.count { it in '\u3400'..'\u9fff' }
        val kana = text.count { it in '\u3040'..'\u30ff' }
        val hangul = text.count { it in '\uac00'..'\ud7af' }
        val scriptBonus = when {
            normalizedName.contains("SHIFT_JIS") || normalizedName.contains("EUC-JP") -> kana * 20
            normalizedName == "EUC-KR" -> hangul * 12
            normalizedName == "GBK" || normalizedName == "GB2312" || normalizedName == "BIG5" -> cjk * 6
            else -> 0
        }
        // Give common Chinese encodings a small prior. Other multibyte decoders can produce
        // plausible CJK/Hangul characters from GBK bytes, so script counts alone are not enough.
        val prior = when (normalizedName) {
            "GBK" -> 24
            "GB2312" -> 20
            "BIG5" -> 16
            "SHIFT_JIS", "EUC-JP" -> 16
            else -> 8
        }
        return letters * 2 + cjk * 4 + kana * 4 + hangul * 4 + scriptBonus + prior - controls * 20
    }

    private fun InputStream.readSample(maxBytes: Int = ENCODING_SAMPLE_BYTES): ByteArray {
        // Read a few bytes beyond the detector window so a UTF-8 code point split at
        // the nominal boundary is still complete when strict UTF-8 validation runs.
        val sample = ByteArray(maxBytes + UTF8_MAX_BYTES_PER_CODE_POINT)
        var offset = 0
        while (offset < sample.size) {
            val count = read(sample, offset, sample.size - offset)
            if (count <= 0) break
            offset += count
        }
        return if (offset == sample.size) sample else sample.copyOf(offset)
    }
    
    /**
     * 读取文件内容
     */
    fun readFile(file: File, charset: Charset? = null, context: Context? = null): String {
        val encoding = charset ?: detectEncoding(file, context)
        return FileInputStream(file).use { fis ->
            fis.bufferedReader(encoding).readText()
        }
    }
    
    /**
     * 读取 URI 内容
     */
    fun readUri(context: Context, uri: Uri, charset: Charset? = null): String {
        return context.contentResolver.openInputStream(uri)?.use { inputStream ->
            if (charset != null) {
                inputStream.bufferedReader(charset).readText()
            } else {
                // A null charset means automatic detection. Decode the same bytes that were
                // inspected so content providers with one-shot streams are handled safely.
                val bytes = inputStream.readBytes()
                String(bytes, detectEncoding(bytes))
            }
        } ?: ""
    }
    
    /**
     * 写入文件
     */
    fun writeFile(file: File, content: String, charset: Charset = StandardCharsets.UTF_8) {
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("无法创建文件目录")
        }
        val temporary = File(
            parent ?: throw IOException("文件目录无效"),
            ".${file.name}.${UUID.randomUUID()}.tmp"
        )
        try {
            FileOutputStream(temporary).use { fos ->
                fos.write(content.toByteArray(charset))
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temporary.delete()
        }
    }
    
    /**
     * 检查是否为字幕文件
     */
    fun isSubtitleFile(file: File): Boolean {
        val extension = file.extension.lowercase()
        return extension in SUBTITLE_EXTENSIONS
    }
    
    /**
     * 检查是否为音频文件
     */
    fun isAudioFile(file: File): Boolean {
        val extension = file.extension.lowercase()
        return extension in AUDIO_EXTENSIONS
    }
    
    /**
     * 获取音频文件对应的可能字幕文件名
     */
    fun getPossibleSubtitleFiles(audioFile: File): List<File> {
        val directory = audioFile.parentFile ?: return emptyList()
        val baseName = audioFile.nameWithoutExtension
        
        // 可能的字幕扩展名
        val subtitleExts = listOf("srt", "lrc", "ass", "ssa", "sub", "vtt", "txt")
        
        // 查找同名字幕文件
        val possibleFiles = mutableListOf<File>()
        for (ext in subtitleExts) {
            val subtitleFile = File(directory, "$baseName.$ext")
            if (subtitleFile.exists()) {
                possibleFiles.add(subtitleFile)
            }
        }
        
        return possibleFiles
    }

    /** Only exact stems qualify for automatic pairing. Keep the actual extension and its case. */
    internal fun getPossibleMediaFiles(subtitleFile: File, includeVideo: Boolean = true): List<File> {
        if (!isSubtitleFile(subtitleFile)) return emptyList()
        val directory = subtitleFile.parentFile ?: return emptyList()
        val stem = subtitleFile.nameWithoutExtension
        return directory.listDirectoryEntries().orEmpty()
            .filter { file ->
                file.nameWithoutExtension == stem &&
                    (isAudioFile(file) || (includeVideo && FileTypePolicy.isVideo(file))) &&
                    directoryReadOrNull { file.isFile && file.canRead() } == true
            }
            .sortedBy { it.name.lowercase() }
    }

    /** Finds same-directory subtitle files with at least 50% filename similarity. */
    internal fun findSimilarSubtitleFiles(mediaFile: File): List<File> {
        val directory = mediaFile.parentFile ?: return emptyList()
        val mediaStem = normalizedSubtitleStem(mediaFile)
        if (mediaStem.isEmpty()) return emptyList()
        val mediaTitle = subtitleMatchTitle(mediaStem)
        val mediaCharacters = mediaTitle.codePoints().toArray()
        val mediaTokens = subtitleNameTokens(mediaTitle)

        return directory.listDirectoryEntries().orEmpty().asSequence()
            .filter { it != mediaFile && isSubtitleFile(it) && it.isFile }
            .mapNotNull { file ->
                val stem = normalizedSubtitleStem(file)
                val similarity = if (stem == mediaStem) {
                    1.0
                } else {
                    val title = subtitleMatchTitle(stem)
                    maxOf(
                        subtitleCharacterSimilarity(mediaCharacters, title.codePoints().toArray()),
                        subtitleTokenSimilarity(mediaTokens, subtitleNameTokens(title))
                    )
                }
                if (similarity >= 0.50) {
                    val exactName = file.nameWithoutExtension == mediaFile.nameWithoutExtension
                    val normalizedExact = stem == mediaStem
                    Triple(file, similarity, (if (exactName) 2 else 0) + (if (normalizedExact) 1 else 0))
                } else null
            }
            .sortedWith(
                compareByDescending<Triple<File, Double, Int>> { it.second }
                    .thenByDescending { it.third }
                    .thenBy { it.first.name }
            )
            .map { it.first }
            .toList()
    }

    private fun normalizedSubtitleStem(file: File): String =
        Normalizer.normalize(file.nameWithoutExtension, Normalizer.Form.NFKC).lowercase()

    // Credits and common labels should not contribute to either similarity score.
    private fun subtitleMatchTitle(stem: String): String =
        stem.replace(subtitleFeatureCredit, " ")
            .split(subtitleNameSeparators)
            .filter { it.isNotEmpty() && !subtitleMetadataWord.matches(it) }
            .joinToString(" ")

    private fun subtitleNameTokens(title: String): Set<String> = buildSet {
        for (word in subtitleNameWord.findAll(title)) {
            val characters = word.value.codePoints().toArray()
            var start = 0
            while (start < characters.size) {
                val cjk = isCjkSubtitleCharacter(characters[start])
                var end = start + 1
                while (end < characters.size && isCjkSubtitleCharacter(characters[end]) == cjk) end++
                if (cjk) {
                    for (offset in start until (end - 1)) {
                        add(String(characters, offset, 2))
                    }
                } else {
                    add(String(characters, start, end - start))
                }
                start = end
            }
        }
    }

    private fun isCjkSubtitleCharacter(codePoint: Int): Boolean = when (UnicodeScript.of(codePoint)) {
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL -> true
        else -> false
    }

    private fun subtitleTokenSimilarity(first: Set<String>, second: Set<String>): Double {
        val tokenCount = first.size + second.size
        if (tokenCount == 0) return 0.0
        return 2.0 * first.count { it in second } / tokenCount
    }

    private fun subtitleCharacterSimilarity(first: IntArray, second: IntArray): Double {
        val maxLength = maxOf(first.size, second.size)
        // The length difference alone can only rule out the character score.
        if (maxLength == 0 || maxLength - minOf(first.size, second.size) > maxLength / 2) return 0.0
        return 1.0 - levenshteinDistance(first, second).toDouble() / maxLength
    }

    private fun levenshteinDistance(first: IntArray, second: IntArray): Int {
        val distances = IntArray(second.size + 1) { it }
        for (i in first.indices) {
            var diagonal = distances[0]
            distances[0] = i + 1
            for (j in second.indices) {
                val above = distances[j + 1]
                val substitutionCost = if (first[i] == second[j]) 0 else 1
                distances[j + 1] = minOf(above + 1, distances[j] + 1, diagonal + substitutionCost)
                diagonal = above
            }
        }
        return distances.last()
    }
    
    /**
     * 获取文件扩展名
     */
    fun getExtension(file: File): String {
        return file.extension.lowercase()
    }
    
    /**
     * 获取不带扩展的文件名
     */
    fun getFileNameWithoutExtension(file: File): String {
        return file.nameWithoutExtension
    }
    
    /**
     * 获取公共下载目录
     */
    fun getDownloadDirectory(): File {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    }
    
    /**
     * 列出目录中的所有字幕文件
     */
    fun listSubtitleFiles(directory: File): List<File> {
        if (!directory.exists() || !directory.isDirectory) {
            return emptyList()
        }
        
        return directory.listDirectoryEntries()?.filter { file ->
            file.isFile && isSubtitleFile(file)
        }?.sortedBy { it.name } ?: emptyList()
    }
    
    /**
     * 获取所有可访问的字幕文件目录
     */
    fun getAccessibleSubtitleDirectories(): List<File> {
        val directories = mutableListOf<File>()
        
        // 下载目录
        val downloadDir = getDownloadDirectory()
        if (downloadDir.exists() && downloadDir.isDirectory) {
            directories.add(downloadDir)
        }
        
        // 内部存储根目录
        val internalStorage = Environment.getExternalStorageDirectory()
        if (internalStorage.exists() && internalStorage.isDirectory) {
            directories.add(internalStorage)
        }
        
        // Movies 目录
        val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        if (moviesDir.exists() && moviesDir.isDirectory) {
            directories.add(moviesDir)
        }
        
        return directories
    }
    
    /**
     * 创建备份文件
     */
    fun createBackup(originalFile: File): File {
        val timestamp = System.currentTimeMillis()
        val backupFile = File(
            originalFile.parent,
            "${originalFile.nameWithoutExtension}_backup_${timestamp}.${originalFile.extension}"
        )
        originalFile.copyTo(backupFile)
        return backupFile
    }
    
    /**
     * 删除文件
     */
    fun deleteFile(file: File): Boolean {
        return file.exists() && file.delete()
    }
    
    /**
     * 获取文件大小 (格式化)
     */
    fun formatFileSize(size: Long): String {
        return when {
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "${size / 1024} KB"
            size < 1024 * 1024 * 1024 -> "${size / (1024 * 1024)} MB"
            else -> "${size / (1024 * 1024 * 1024)} GB"
        }
    }
}
