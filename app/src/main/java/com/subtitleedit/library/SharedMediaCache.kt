package com.subtitleedit.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.os.ParcelFileDescriptor
import com.subtitleedit.MediaConvertMetadata
import com.subtitleedit.MediaConvertMetadataField
import com.subtitleedit.MediaTagAudioRepository
import com.subtitleedit.model.BrowserFileMetadata
import com.subtitleedit.nativebridge.DirectoryImageDecoder
import com.subtitleedit.util.AudioStreamBitrateReader
import com.subtitleedit.util.FfprobeMediaInformation
import com.subtitleedit.util.FileTypePolicy
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.MediaAudioQuality
import com.subtitleedit.util.MediaTechnicalDetails
import java.io.File
import java.util.Locale

internal data class SharedMediaMetadata(val tags: MediaConvertMetadata, val durationMs: Long)
internal data class SharedMediaPreview(val bitmap: Bitmap?, val durationMs: Long)
private data class SoftwareMediaTags(
    val value: MediaConvertMetadata = MediaConvertMetadata(),
    val supported: Boolean = false,
    val technical: Lazy<MediaTechnicalDetails?>? = null,
    val completeTechnical: Lazy<MediaTechnicalDetails?>? = technical,
)

/** Application-wide media data; directory previews and library scans enrich the same version. */
internal object SharedMediaCache {
    private val matroskaExtensions = setOf("mkv", "mka", "webm")
    private val cache = IncrementalMediaCache(
        emptyTags = SoftwareMediaTags(),
        load = ::loadMissingFields,
        artworkWeight = Bitmap::getByteCount
    )

    fun read(metadata: BrowserFileMetadata, cacheDirectory: File? = null): SharedMediaMetadata {
        if (!metadata.isRegularFile) return SharedMediaMetadata(MediaConvertMetadata(), 0L)
        val data = cache.get(metadata, needDuration = true, needTags = true)
        // Matroska's Segment Info title and FFmpeg's ALBUM_ARTIST are outside
        // TagLib's normalized property map even when it recognizes the container.
        val needsProbe = !data.tags.supported || metadata.file.extension.lowercase(Locale.ROOT) in matroskaExtensions
        val tags = if (needsProbe && cacheDirectory != null) {
            softwareDetails(metadata, cacheDirectory)?.takeIf { it.supported }?.value ?: data.tags.value
        } else data.tags.value
        return SharedMediaMetadata(tags, data.durationMs)
    }

    fun duration(metadata: BrowserFileMetadata): Long = if (metadata.isRegularFile) {
        cache.get(metadata, needDuration = true).durationMs
    } else 0L

    fun preview(metadata: BrowserFileMetadata, targetSize: Int, allowVideoFrame: Boolean = true): SharedMediaPreview {
        if (!metadata.isRegularFile) return SharedMediaPreview(null, 0L)
        val data = cache.get(metadata, needDuration = true,
            artwork = MediaArtworkRequest(targetSize.coerceIn(1, 2048), allowVideoFrame))
        return SharedMediaPreview(data.artwork, data.durationMs)
    }

    fun peekPreview(metadata: BrowserFileMetadata, targetSize: Int, allowVideoFrame: Boolean = true): SharedMediaPreview? =
        cache.peekPreview(metadata, MediaArtworkRequest(targetSize.coerceIn(1, 2048), allowVideoFrame))
            ?.let { SharedMediaPreview(it.artwork, it.durationMs) }

    fun artwork(
        metadata: BrowserFileMetadata,
        targetSize: Int,
        allowVideoFrame: Boolean = true,
        squareCrop: Boolean = false
    ): Bitmap? {
        if (!metadata.isRegularFile) return null
        return cache.get(metadata,
            artwork = MediaArtworkRequest(targetSize.coerceIn(1, 2048), allowVideoFrame, squareCrop)).artwork
    }

    fun readInfo(metadata: BrowserFileMetadata, cacheDirectory: File?): SharedMediaMetadata {
        val snapshot = read(metadata, cacheDirectory)
        if (!metadata.isRegularFile || !FileTypePolicy.isVideo(metadata.file) || cacheDirectory == null) return snapshot
        val videoTags = softwareDetails(metadata, cacheDirectory)?.takeIf { it.supported }?.value ?: return snapshot
        val fields = MediaConvertMetadata.audioFields + MediaConvertMetadataField.AUTHOR
        val tags = fields.fold(snapshot.tags) { current, field ->
            val value = videoTags.value(field)
            if (value.isBlank()) current else current.withValue(field, value)
        }.copy(editedFields = emptySet())
        return snapshot.copy(tags = tags)
    }

    fun technicalDetails(metadata: BrowserFileMetadata, cacheDirectory: File?): MediaTechnicalDetails? {
        val isVideo = FileTypePolicy.isVideo(metadata.file)
        if (!metadata.isRegularFile || (!isVideo && !FileUtils.isAudioFile(metadata.file))) return null
        if (cacheDirectory == null) return MediaTechnicalDetails.fromPlatform(metadata.file, isVideo)
        return softwareDetails(metadata, cacheDirectory)?.completeTechnical?.value
    }

    fun audioQuality(metadata: BrowserFileMetadata, cacheDirectory: File): MediaAudioQuality? {
        if (!metadata.isRegularFile ||
            (!FileUtils.isAudioFile(metadata.file) && !FileTypePolicy.isVideo(metadata.file))) return null
        val details = softwareDetails(metadata, cacheDirectory) ?: return null
        // Reuse a measured bitrate if another consumer already requested it.
        val complete = details.completeTechnical?.takeIf { it.isInitialized() }
        return (complete ?: details.technical)?.value?.audioQuality()
    }

    private fun softwareDetails(metadata: BrowserFileMetadata, cacheDirectory: File): SoftwareMediaTags? =
        cache.details(metadata) {
            runCatching {
                val info = withProbeInput(metadata.file) { input ->
                    FfprobeMediaInformation.read(input, cacheDirectory)
                }
                val primaryVideo = info.getStreams().firstOrNull { stream ->
                    stream.getType() == "video" &&
                        stream.getAllProperties()?.optJSONObject("disposition")?.optInt("attached_pic", 0) != 1
                }
                val primaryAudio = info.getStreams().firstOrNull { it.getType() == "audio" }
                val sources = listOfNotNull(info.getTags(), primaryVideo?.getTags(), primaryAudio?.getTags())
                val tags = MediaConvertMetadata.fromTags { key ->
                    sources.firstNotNullOfOrNull { tags ->
                        tags.keys().asSequence().firstOrNull { it.equals(key, ignoreCase = true) }
                            ?.let { tags.optString(it).takeIf { value -> value.isNotBlank() && !value.equals("null", true) } }
                    }
                }
                val technical = MediaTechnicalDetails.fromProbe(metadata.file, info, primaryAudio, primaryVideo)
                val audioIndex = primaryAudio?.getIndex()
                val audioDuration = primaryAudio?.getAllProperties()?.optString("duration")?.toDoubleOrNull()
                // Library tag reads defer audio packet scans until a technical detail is requested.
                SoftwareMediaTags(tags, supported = true, technical = lazyOf(technical), completeTechnical = lazy {
                    technical.withAudioBitrateFallback {
                        if (audioIndex == null) return@withAudioBitrateFallback null
                        runCatching {
                            withProbeInput(metadata.file) { input ->
                                AudioStreamBitrateReader.read(input, cacheDirectory, audioIndex, audioDuration)
                            }
                        }.getOrNull()
                    }
                })
            }.getOrElse {
                SoftwareMediaTags(technical = lazy {
                    runCatching {
                        MediaTechnicalDetails.fromPlatform(metadata.file, FileTypePolicy.isVideo(metadata.file))
                    }.getOrNull()
                })
            }
        }

    private fun <T> withProbeInput(file: File, read: (String) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            read("/proc/self/fd/${descriptor.fd}")
        }

    fun invalidate(path: String) = cache.invalidate(path)
    fun clear() = cache.clear()
    fun seedDuration(metadata: BrowserFileMetadata, durationMs: Long) = cache.seedDuration(metadata, durationMs)

    private fun loadMissingFields(
        metadata: BrowserFileMetadata,
        missing: MissingMediaFields,
        knownCover: ByteArray?
    ): LoadedMediaFields<SoftwareMediaTags, Bitmap> {
        val file = metadata.file
        val isVideo = FileTypePolicy.isVideo(file)
        var retriever: MediaMetadataRetriever? = null
        var retrieverAttempted = false
        fun source(): MediaMetadataRetriever? {
            if (!retrieverAttempted) {
                retrieverAttempted = true
                val opened = MediaMetadataRetriever()
                retriever = try {
                    opened.setDataSource(file.absolutePath)
                    opened
                } catch (_: Exception) {
                    runCatching { opened.release() }
                    null
                }
            }
            return retriever
        }
        fun meta(key: Int): String = runCatching { source()?.extractMetadata(key)?.trim() }
            .getOrNull()?.takeUnless { it.equals("<unknown>", true) || it.equals("null", true) }.orEmpty()
        return try {
            val duration = if (missing.duration) meta(MediaMetadataRetriever.METADATA_KEY_DURATION)
                .toLongOrNull()?.coerceAtLeast(0L) ?: 0L else 0L
            val tags = if (missing.tags) {
                // TagLib also handles MP4/MOV/ASF video tags. Supported empty fields are
                // authoritative; never refill cleared values through the platform extractor.
                val native = runCatching { MediaTagAudioRepository.readMetadata(file) }.getOrNull()
                SoftwareMediaTags(native ?: MediaConvertMetadata(), supported = native != null)
            } else null
            val cover = if (missing.cover) {
                SoftwareMediaCoverReader.read(file)
            } else knownCover
            val artwork = missing.artwork?.let { request ->
                if (cover != null) {
                    val square = if (request.squareCrop) {
                        runCatching { DirectoryImageDecoder.decodeSquareThumbnail(cover, request.size) }.getOrNull()
                    } else null
                    square ?: runCatching { decodeSampled(cover, request.size) }.getOrNull()
                } else if (isVideo && request.allowVideoFrame) {
                    runCatching {
                        val frame = if (Build.VERSION.SDK_INT >= 27) {
                            source()?.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                request.size, request.size)
                        } else source()?.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        frame?.let { ThumbnailUtils.extractThumbnail(it, request.size, request.size,
                            ThumbnailUtils.OPTIONS_RECYCLE_INPUT) }
                    }.getOrNull()
                } else null
            }
            LoadedMediaFields(duration, tags, cover, artwork)
        } finally {
            runCatching { retriever?.release() }
        }
    }

    private fun decodeSampled(data: ByteArray, size: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }
}
