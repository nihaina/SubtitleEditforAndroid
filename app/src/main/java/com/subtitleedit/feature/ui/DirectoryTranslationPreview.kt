package com.subtitleedit.feature.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.translation.DirectoryNamePreviewer
import com.subtitleedit.translation.DirectoryTranslationEntry
import com.subtitleedit.translation.DirectoryTranslationResult
import com.subtitleedit.translation.GemmaCaptionEngine
import com.subtitleedit.translation.OnlinePageTranslation
import com.subtitleedit.translation.QuickTranslationDeployment
import com.subtitleedit.util.SettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Stable
internal class DirectoryTranslationPreviewState {
    private val names = mutableStateMapOf<String, String>()
    val translatedNames: Map<String, String> get() = names
    var request by mutableStateOf<Any?>(null)
        private set
    private var runningRequest by mutableStateOf<Any?>(null)
    val enabled: Boolean get() = request != null
    val running: Boolean get() = runningRequest != null
    var result by mutableStateOf<DirectoryTranslationResult?>(null)
    var local by mutableStateOf(false)

    fun setPreviewEnabled(value: Boolean) {
        request = if (value) Any() else null
        runningRequest = null
        names.clear()
        result = null
    }

    fun beginRequest(): Any = Any().also { token ->
        names.clear()
        result = null
        runningRequest = token
    }

    fun isCurrent(token: Any): Boolean = runningRequest === token

    fun showName(token: Any, path: String, name: String) {
        if (isCurrent(token)) names[path] = name
    }

    fun finishRequest(token: Any) {
        if (isCurrent(token)) runningRequest = null
    }
}

internal fun MainActivityScreenState.canTranslateDirectory(): Boolean = currentDirectory != null &&
    !isDirectoryLoading && !isDirectoryNavigationPending && !isSearchExpanded && !isSearchInProgress

@Composable
internal fun rememberDirectoryTranslationPreview(
    state: MainActivityScreenState,
    pageVisible: Boolean,
): DirectoryTranslationPreviewState {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val previewer = remember { DirectoryNamePreviewer() }
    val directoryPath = state.currentDirectory?.absolutePath?.takeIf {
        pageVisible && state.selectedTopLevelItem == R.id.nav_directory && !state.isSearchExpanded
    }
    val preview = remember(directoryPath) { DirectoryTranslationPreviewState() }
    val request = preview.request
    val entriesKey = if (request != null && directoryPath != null && state.canTranslateDirectory()) {
        BrowserFileRefreshKey(state.files)
    } else null
    val systemLocale = if (request != null) remember(configuration) { OnlinePageTranslation.systemLocale() } else null

    LaunchedEffect(preview, request, entriesKey, systemLocale) {
        if (entriesKey == null || systemLocale == null || request !== preview.request) return@LaunchedEffect
        val token = preview.beginRequest()
        try {
            val options = SettingsManager.getInstance(context).getPageTranslationOptions()
            preview.local = options.engine is GemmaCaptionEngine
            val sessionId = if (preview.local) QuickTranslationDeployment.shared.session() else null
            val entries = withContext(Dispatchers.IO) {
                state.files.map { file ->
                    val path = file.absolutePath
                    DirectoryTranslationEntry(path, file.name, state.fileMetadata[path]?.isDirectory ?: file.isDirectory)
                }
            }
            val result = OnlinePageTranslation.openPreview(context, options, systemLocale, sessionId).use { session ->
                previewer.preview(entries, session.plan, session) { path, name ->
                    preview.showName(token, path, name)
                }
            }
            if (!preview.isCurrent(token)) return@LaunchedEffect
            val hasTranslations = preview.translatedNames.isNotEmpty()
            if (!hasTranslations) preview.setPreviewEnabled(false)
            preview.result = result
            val message = when {
                result.issue?.needsSettings == true -> null
                result.issue != null -> result.issue.message
                result.hasFailures -> R.string.page_translation_preview_failed
                !hasTranslations -> R.string.page_translation_no_changes
                else -> null
            }
            message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (preview.isCurrent(token)) {
                preview.setPreviewEnabled(false)
                Toast.makeText(context, R.string.page_translation_preview_failed, Toast.LENGTH_SHORT).show()
            }
        } finally {
            preview.finishRequest(token)
        }
    }

    return preview
}

@Composable
internal fun DirectoryTranslationStatus(
    preview: DirectoryTranslationPreviewState,
    isActive: Boolean,
    onOpenSettings: () -> Unit,
) {
    val hasTranslations by remember(preview) { derivedStateOf { preview.translatedNames.isNotEmpty() } }
    val issue = preview.result?.issue
    if (issue?.needsSettings == true) {
        Text(
            text = stringResource(issue.message) + " " + stringResource(R.string.page_translation_open_settings),
            modifier = Modifier.fillMaxWidth().clickable(enabled = isActive, role = Role.Button) {
                preview.setPreviewEnabled(false)
                onOpenSettings()
            }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    if (!hasTranslations) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(if (preview.local) R.string.page_translation_gemma_attribution
                else R.string.page_translation_attribution),
            modifier = Modifier.weight(1f).padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
internal fun DirectoryTranslationButton(preview: DirectoryTranslationPreviewState, enabled: Boolean) {
    val colors = IconButtonDefaults.iconToggleButtonColors()
    val description = stringResource(when {
        preview.enabled -> R.string.page_translation_show_original
        else -> R.string.page_translation_show_preview
    })
    IconToggleButton(
        checked = preview.enabled,
        onCheckedChange = preview::setPreviewEnabled,
        enabled = enabled,
        colors = colors.copy(
            disabledContentColor = if (preview.enabled) colors.checkedContentColor else colors.contentColor,
        ),
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        val icon = if (preview.enabled) R.drawable.ic_page_translation_active else R.drawable.ic_page_translation
        Icon(painterResource(icon), contentDescription = null)
    }
}
