package com.subtitleedit.online

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subtitleedit.R

@Composable
internal fun AudioCompatibilityRow(
    browser: OnlineBrowser,
    beforeReload: () -> Unit,
) {
    val site = browser.currentAudioSite ?: return
    var editing by remember(site, browser.isPrivate) { mutableStateOf(false) }
    val choice = browser.siteCompatibility
    Row(Modifier.fillMaxWidth().testTag("online-audio-policy")
        .clickable(role = Role.Button) { editing = true }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("跨域音频", style = MaterialTheme.typography.bodyLarge)
            Text(if (choice == null) "跟随默认 · ${browser.compatibility.label}" else choice.label,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        BrowserGlyph(R.drawable.ic_browser_chevron, Modifier.size(19.dp))
    }
    if (editing) CompatibilityDialog(browser, site, beforeReload) { editing = false }
}

@Composable
internal fun CompatibilityDialog(
    browser: OnlineBrowser,
    site: String?,
    beforeReload: () -> Unit = {},
    dismiss: () -> Unit,
) {
    val initial = if (site == null) browser.options.compatibility else browser.audioSites[site]
    var choice by remember(site, initial) { mutableStateOf(initial) }
    val applies = if (site == null) browser.siteCompatibility == null else browser.currentAudioSite == site
    val reload = browser.route != OnlineRoute.WEB && browser.view != null && applies &&
        (choice ?: browser.options.compatibility) != browser.compatibility
    AlertDialog(onDismissRequest = dismiss, title = {
        Text(if (site == null) "默认跨域音频策略" else "此网站的跨域音频")
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (site != null) {
                Text(OnlineNavigation.display(site), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (browser.isPrivate) Text("仅本次无痕浏览有效", style = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.selectableGroup()) {
                if (site != null) OptionLine("跟随默认 · ${browser.options.compatibility.label}", choice == null) { choice = null }
                AudioCompatibility.entries.forEach { item ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .selectable(choice == item, role = Role.RadioButton) { choice = item }
                        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(choice == item, onClick = null)
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(item.label, style = MaterialTheme.typography.bodyLarge)
                            Text(item.help, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (!browser.hasEarlyAudioHook) Text("当前 WebView 只支持网页加载后的检测。", style = MaterialTheme.typography.bodySmall)
            if (reload) Text("应用后将刷新当前网页。", color = MaterialTheme.colorScheme.primary)
        }
    }, confirmButton = {
        TextButton({
            if (choice != initial) {
                if (reload) beforeReload()
                if (site == null) browser.configure(browser.options.copy(compatibility = requireNotNull(choice)))
                else browser.setSiteCompatibility(site, choice)
            }
            dismiss()
        }, modifier = Modifier.testTag("online-save-audio-policy")) { Text(if (reload) "应用并刷新" else "应用") }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
internal fun CompatibilitySettings(browser: OnlineBrowser) {
    var defaults by remember { mutableStateOf(false) }
    var selectedSite by remember { mutableStateOf<String?>(null) }
    val current = browser.currentAudioSite
    SettingsSection("跨域音频") {
        Setting("默认策略", browser.options.compatibility.label, R.drawable.ic_browser_equalizer) { defaults = true }
        if (current != null) Setting("当前网站", OnlineNavigation.display(current) + " · " +
            (browser.siteCompatibility?.label ?: "跟随默认")) { selectedSite = current }
        for ((site, policy) in browser.audioSites) {
            if (site != current) Setting(OnlineNavigation.display(site), policy.label) { selectedSite = site }
        }
    }
    SettingsNote(if (browser.isPrivate) "无痕网站的选择在关闭最后一个无痕标签页时清除。默认策略会保存。"
        else "仅影响 mpv 和 USB 独占。匿名加载失败时恢复网页请求，输出设备保持不变。选择「跟随默认」可移除单站设置。")
    if (defaults) CompatibilityDialog(browser, null) { defaults = false }
    selectedSite?.let { site -> CompatibilityDialog(browser, site) { selectedSite = null } }
}
