package com.subtitleedit.feature.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R
import com.subtitleedit.model.FileBrowserViewMode
import com.subtitleedit.ui.components.StatusBadge
import com.subtitleedit.ui.theme.AppMotion
import com.subtitleedit.util.FileUtils
import com.subtitleedit.util.MediaAudioQuality
import java.text.SimpleDateFormat
import java.util.Date

/** Metadata from a filesystem or archive index; rendering never reads a File. */
internal data class BrowserFileEntry(
    val name: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
    val modifiedTimeMillis: Long? = null,
    val itemCount: Int? = null,
    val displayName: String = name,
    val isParentDirectory: Boolean = false
)

private data class BrowserFileDetails(
    val name: String,
    val summary: String,
    val duration: String,
    val modifiedTime: String,
    val extension: String
)

@Composable
internal fun BrowserFileItem(
    entry: BrowserFileEntry,
    viewMode: FileBrowserViewMode,
    modifier: Modifier = Modifier,
    interactionModifier: Modifier = Modifier,
    preview: MainFilePreview? = null,
    loadingDuration: Boolean = false,
    restricted: Boolean = false,
    isSelected: Boolean = false,
    alpha: Float = 1f,
    directoryPageStyle: Boolean = false,
    summaryOverride: String? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    horizontalContentPadding: Dp? = null,
    showFullFileName: Boolean = false,
    audioQuality: MediaAudioQuality? = null,
) {
    val locale = LocalLocale.current.platformLocale
    val modifiedTime = remember(entry.modifiedTimeMillis, locale) {
        entry.modifiedTimeMillis?.let { SimpleDateFormat("yyyy-MM-dd", locale).format(Date(it)) }.orEmpty()
    }
    val count = entry.itemCount
    val summary = summaryOverride ?: when {
        entry.isParentDirectory -> ""
        !entry.isDirectory && entry.size >= 0L -> FileUtils.formatFileSize(entry.size)
        !entry.isDirectory -> stringResource(R.string.file_size_unknown)
        count == null || count < 0 -> ""
        count == 0 -> stringResource(R.string.directory_empty)
        else -> stringResource(R.string.directory_item_count, count)
    }
    val details = BrowserFileDetails(
        name = entry.displayName,
        summary = summary,
        duration = preview?.mediaDuration.orEmpty(),
        modifiedTime = if (entry.isParentDirectory) "" else modifiedTime,
        extension = if (entry.isDirectory) "" else entry.name.substringAfterLast('.', "").uppercase(locale)
    )
    val quality = audioQuality?.takeIf { !entry.isDirectory && !loadingDuration && details.duration.isNotEmpty() }
    Box(modifier.browserFileItemContainer(viewMode, isSelected, alpha, directoryPageStyle).then(interactionModifier)) {
        when (viewMode) {
            FileBrowserViewMode.DETAILED -> DetailedFileRowContent(entry, preview, details, restricted, loadingDuration,
                isSelected, directoryPageStyle, supportingContent, horizontalContentPadding, showFullFileName, quality)
            FileBrowserViewMode.COMPACT -> CompactFileRowContent(entry, preview, details, restricted, isSelected,
                directoryPageStyle, horizontalContentPadding, showFullFileName, quality)
            FileBrowserViewMode.GRID -> GridFileItemContent(entry, preview, details, restricted, isSelected,
                directoryPageStyle, showFullFileName, quality)
        }
    }
}

@Composable
private fun Modifier.browserFileItemContainer(
    viewMode: FileBrowserViewMode = FileBrowserViewMode.DETAILED,
    isSelected: Boolean = false,
    alpha: Float = 1f,
    directoryPageStyle: Boolean = false
): Modifier {
    val containerColor by animateColorAsState(
        targetValue = when {
            isSelected -> MaterialTheme.colorScheme.primaryContainer
            viewMode == FileBrowserViewMode.GRID -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> Color.Transparent
        },
        animationSpec = AppMotion.state(),
        label = "file-row-container"
    )
    val itemShape = RoundedCornerShape(when (viewMode) {
        FileBrowserViewMode.DETAILED -> if (directoryPageStyle) 16.dp else 12.dp
        FileBrowserViewMode.COMPACT -> if (directoryPageStyle) 16.dp else 8.dp
        FileBrowserViewMode.GRID -> 16.dp
    })
    return if (!directoryPageStyle) {
        fillMaxWidth()
            .padding(horizontal = if (viewMode == FileBrowserViewMode.GRID) 0.dp else 8.dp)
            .alpha(alpha)
            .clip(itemShape)
            .background(containerColor)
    } else if (viewMode == FileBrowserViewMode.GRID) {
        fillMaxWidth()
            .alpha(alpha)
            .clip(itemShape)
            .background(containerColor)
    } else {
        fillMaxWidth()
            .alpha(alpha)
            .background(containerColor)
    }
}

internal val DetailedFileIconSize = 42.dp

@Composable
private fun DetailedFileRowContent(
    entry: BrowserFileEntry,
    preview: MainFilePreview?,
    details: BrowserFileDetails,
    restricted: Boolean,
    loadingDuration: Boolean,
    isSelected: Boolean,
    directoryPageStyle: Boolean,
    supportingContent: (@Composable () -> Unit)?,
    horizontalContentPadding: Dp?,
    showFullFileName: Boolean,
    audioQuality: MediaAudioQuality?,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = horizontalContentPadding ?: if (directoryPageStyle) 16.dp else 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BrowserFileIcon(entry.name, entry.isDirectory, DetailedFileIconSize, preview?.bitmap, restricted)
        Column(Modifier.weight(1f).padding(start = 12.dp, end = if (showFullFileName) 0.dp else 8.dp)) {
            FileItemTitle(details.name, restricted, MaterialTheme.typography.bodyLarge, showFullFileName = showFullFileName)
            if (!entry.isParentDirectory) {
                if (showFullFileName) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        DetailedFileSummary(details, loadingDuration, Modifier.weight(1f), audioQuality)
                        FileTypeBadge(details.extension, directoryPageStyle)
                        FileModifiedTime(details.modifiedTime, Modifier.padding(start = 6.dp))
                    }
                } else {
                    DetailedFileSummary(details, loadingDuration, Modifier.padding(top = 4.dp), audioQuality)
                }
            }
            supportingContent?.invoke()
        }
        if (!showFullFileName) {
            Column(if (directoryPageStyle) Modifier.widthIn(max = 112.dp) else Modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(if (directoryPageStyle) 2.dp else 4.dp)) {
                FileTypeBadge(details.extension, directoryPageStyle)
                if (details.extension.isEmpty() && entry.isDirectory && !entry.isParentDirectory) Spacer(Modifier.height(24.dp))
                FileModifiedTime(details.modifiedTime)
            }
        }
        if (directoryPageStyle && isSelected) SelectionMark(Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun DetailedFileSummary(
    details: BrowserFileDetails,
    loadingDuration: Boolean,
    modifier: Modifier,
    audioQuality: MediaAudioQuality?,
) {
    if (audioQuality != null) {
        DetailedFileSummaryWithQuality(details, audioQuality, modifier)
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        DetailedFileSize(details.summary)
        if (loadingDuration || details.duration.isNotEmpty()) {
            Text(if (loadingDuration) "00:00" else details.duration,
                modifier = Modifier.padding(start = 12.dp).width(72.dp).alpha(if (loadingDuration) 0f else 1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1)
        }
    }
}

@Composable
private fun DetailedFileSize(summary: String) {
    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun DetailedFileSummaryWithQuality(details: BrowserFileDetails, quality: MediaAudioQuality, modifier: Modifier) {
    Layout(modifier = modifier, content = {
        DetailedFileSize(details.summary)
        Text(details.duration, Modifier.widthIn(min = 36.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
        AudioQualityBadge(quality)
    }) { (size, time, badge), constraints ->
        val limits = constraints.copy(minWidth = 0, minHeight = 0)
        val duration = time.measure(limits)
        val sizeGap = 12.dp.roundToPx()
        val badgeGap = 8.dp.roundToPx()
        val badgeRoom = (limits.maxWidth - duration.width - badgeGap).coerceAtLeast(0)
        // Give the duration and complete badge priority over the size. Skip the badge
        // if the metadata column cannot fit it even with the size omitted.
        val marker = badge.takeIf { it.maxIntrinsicWidth(limits.maxHeight) <= badgeRoom }
            ?.measure(limits.copy(maxWidth = badgeRoom))
        val trailingWidth = duration.width + (marker?.let { it.width + badgeGap } ?: 0)
        val fileSize = size.measure(limits.copy(maxWidth = (limits.maxWidth - trailingWidth - sizeGap).coerceAtLeast(0)))
        val durationStart = if (fileSize.width > 0) fileSize.width + sizeGap else 0
        val width = (durationStart + trailingWidth).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = maxOf(fileSize.height, duration.height, marker?.height ?: 0, constraints.minHeight)
        layout(width, height) {
            if (fileSize.width > 0) fileSize.placeRelative(0, (height - fileSize.height) / 2)
            duration.placeRelative(durationStart, (height - duration.height) / 2)
            marker?.placeRelative(durationStart + duration.width + badgeGap, (height - marker.height) / 2)
        }
    }
}

@Composable
private fun AudioQualityBadge(quality: MediaAudioQuality, underlay: Color = Color.Transparent) {
    val colors = MaterialTheme.colorScheme
    val (label, description) = when (quality) {
        MediaAudioQuality.HQ -> "HQ" to R.string.media_audio_quality_hq
        MediaAudioQuality.SQ -> "SQ" to R.string.media_audio_quality_sq
        MediaAudioQuality.HI_RES -> "Hi-Res" to R.string.media_audio_quality_hi_res
    }
    val (background, border, foreground) = when (quality) {
        MediaAudioQuality.HQ -> Triple(colors.surfaceVariant.copy(alpha = 0.35f), colors.outline.copy(alpha = 0.65f), colors.onSurfaceVariant)
        MediaAudioQuality.SQ -> Triple(colors.primaryContainer.copy(alpha = 0.40f), colors.primary.copy(alpha = 0.65f), colors.primary)
        MediaAudioQuality.HI_RES -> Triple(colors.tertiaryContainer.copy(alpha = 0.45f), colors.tertiary.copy(alpha = 0.75f), colors.tertiary)
    }
    val accessibilityLabel = stringResource(description)
    val shape = RoundedCornerShape(4.dp)
    Box(Modifier.heightIn(min = 16.dp).background(background.compositeOver(underlay), shape).border(1.dp, border, shape)
        .padding(horizontal = 4.dp, vertical = 1.dp).clearAndSetSemantics { contentDescription = accessibilityLabel },
        contentAlignment = Alignment.Center) {
        Text(label, color = foreground, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp,
            lineHeight = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun FileModifiedTime(modifiedTime: String, modifier: Modifier = Modifier) {
    if (modifiedTime.isNotEmpty()) {
        Text(modifiedTime, modifier = modifier, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun FileTypeBadge(extension: String, directoryPageStyle: Boolean) {
    if (extension.isNotEmpty()) {
        if (directoryPageStyle) FileExtensionBadge(extension) else StatusBadge(extension)
    }
}

@Composable
private fun FileExtensionBadge(extension: String) {
    Text(
        extension,
        modifier = Modifier.widthIn(max = 80.dp).clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun SelectionMark(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(18.dp).clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center
    ) {
        Icon(painterResource(R.drawable.ic_check), contentDescription = null,
            modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
private fun BrowserFileIcon(
    name: String,
    isDirectory: Boolean,
    size: Dp,
    bitmap: Bitmap? = null,
    restricted: Boolean = false
) {
    Box(
        modifier = Modifier.size(size).alpha(if (name.startsWith(".") && name != "..") 0.5f else 1f),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.file_name),
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(size * 0.15f)),
                contentScale = if (!isDirectory && name.endsWith(".apk", ignoreCase = true)) ContentScale.Fit else ContentScale.Crop
            )
        } else {
            Icon(
                painter = painterResource(MainFilePreviewLoader.iconResource(name, isDirectory)),
                contentDescription = stringResource(R.string.file_name),
                modifier = Modifier.fillMaxSize(),
                tint = if (restricted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
            )
        }
    }
}

@Composable
private fun FileItemTitle(name: String, restricted: Boolean, style: TextStyle, lines: Int = 1, showFullFileName: Boolean = false) {
    Text(name, style = style, color = if (restricted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        minLines = lines, maxLines = if (showFullFileName) Int.MAX_VALUE else lines,
        overflow = when {
            showFullFileName -> TextOverflow.Clip
            lines > 1 -> TextOverflow.Ellipsis
            else -> TextOverflow.MiddleEllipsis
        })
}

@Composable
private fun CompactFileRowContent(
    entry: BrowserFileEntry,
    preview: MainFilePreview?,
    details: BrowserFileDetails,
    restricted: Boolean,
    isSelected: Boolean,
    directoryPageStyle: Boolean,
    horizontalContentPadding: Dp?,
    showFullFileName: Boolean,
    audioQuality: MediaAudioQuality?,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = horizontalContentPadding ?: if (directoryPageStyle) 16.dp else 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        BrowserFileIcon(entry.name, entry.isDirectory, 30.dp, preview?.bitmap, restricted)
        Box(Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)) {
            FileItemTitle(details.name, restricted, MaterialTheme.typography.bodyMedium, showFullFileName = showFullFileName)
        }
        if (details.summary.isNotEmpty()) {
            Text(details.summary, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f), maxLines = 1)
            Spacer(Modifier.width(6.dp))
        }
        if (audioQuality != null) {
            AudioQualityBadge(audioQuality)
            Spacer(Modifier.width(6.dp))
        }
        FileTypeBadge(details.extension, directoryPageStyle)
        if (directoryPageStyle && isSelected) SelectionMark(Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun GridFileItemContent(
    entry: BrowserFileEntry,
    preview: MainFilePreview?,
    details: BrowserFileDetails,
    restricted: Boolean,
    isSelected: Boolean,
    directoryPageStyle: Boolean,
    showFullFileName: Boolean,
    audioQuality: MediaAudioQuality?,
) {
    Column(Modifier.fillMaxWidth().padding(4.dp)) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (preview?.bitmap != null && !entry.name.endsWith(".apk", true)) {
                Image(preview.bitmap.asImageBitmap(), null,
                    Modifier.fillMaxSize().alpha(if (entry.name.startsWith(".")) 0.5f else 1f), contentScale = ContentScale.Crop)
            } else {
                BrowserFilePreviewIcon(entry.name, entry.isDirectory, preview?.bitmap, restricted, size = 64.dp)
            }
            GridFileMetadata(
                left = details.modifiedTime,
                right = details.extension,
                directoryPageStyle = directoryPageStyle,
                modifier = Modifier.align(Alignment.TopStart)
            )
            GridFileMetadata(
                left = if (entry.isDirectory) "" else details.summary,
                right = if (entry.isDirectory) details.summary else details.duration,
                directoryPageStyle = directoryPageStyle,
                modifier = Modifier.align(Alignment.BottomStart),
                audioQuality = audioQuality
            )
        }
        Spacer(Modifier.height(4.dp))
        if (directoryPageStyle) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                FileItemTitle(details.name, restricted, MaterialTheme.typography.bodySmall, lines = 2, showFullFileName = showFullFileName)
            }
            if (isSelected) SelectionMark(Modifier.padding(start = 4.dp))
        } else {
            FileItemTitle(details.name, restricted, MaterialTheme.typography.bodySmall, lines = 2, showFullFileName = showFullFileName)
        }
    }
}

@Composable
private fun GridFileMetadata(
    left: String,
    right: String,
    directoryPageStyle: Boolean,
    modifier: Modifier = Modifier,
    audioQuality: MediaAudioQuality? = null,
) {
    if (left.isEmpty() && right.isEmpty()) return
    val textStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 14.sp)
    Row(
        modifier = modifier.fillMaxWidth().background(Color.Black.copy(alpha = if (directoryPageStyle) 0.52f else 0.6f))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(left, modifier = Modifier.weight(1f), style = textStyle, color = Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (right.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(right, style = textStyle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (audioQuality != null) AudioQualityBadge(audioQuality, underlay = MaterialTheme.colorScheme.surface)
            }
        }
    }
}

/** Preserves the icon scale and APK padding used by the grid and rename rows. */
@Composable
internal fun BrowserFilePreviewIcon(
    name: String,
    isDirectory: Boolean,
    bitmap: Bitmap?,
    restricted: Boolean,
    size: Dp = 48.dp
) {
    val isApk = name.endsWith(".apk", ignoreCase = true)
    Box(
        modifier = Modifier.size(size).alpha(if (name.startsWith(".") && name != "..") 0.5f else 1f),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.file_name),
                modifier = if (isApk) Modifier.fillMaxSize().padding(6.dp) else Modifier.fillMaxSize(),
                contentScale = if (isApk) ContentScale.Fit else ContentScale.Crop
            )
        } else {
            Icon(
                painter = painterResource(MainFilePreviewLoader.iconResource(name, isDirectory)),
                contentDescription = stringResource(R.string.file_name),
                modifier = Modifier.size(size * 0.6f),
                tint = if (restricted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
            )
        }
    }
}
