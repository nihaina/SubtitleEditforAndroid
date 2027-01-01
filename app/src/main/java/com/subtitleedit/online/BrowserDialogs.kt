package com.subtitleedit.online

import android.app.DownloadManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.URLUtil
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subtitleedit.R

@Composable
internal fun BrowserDialogs(ui: BrowserUi) {
    val b = ui.b
    val dismiss = { ui.dialog = null; ui.editorPage = null }
    when (ui.dialog) {
        Popup.AUDIO -> AudioDialog(b, dismiss = dismiss)
        Popup.ADDRESS_ACTIONS -> AddressActions(ui, dismiss)
        Popup.NAVIGATION -> NavigationDialog(ui, dismiss)
        Popup.SITE -> SiteDialog(ui, dismiss)
        Popup.BOOKMARK, Popup.SHORTCUT -> PageEditor(ui, ui.editorPage, ui.dialog == Popup.SHORTCUT, dismiss)
        Popup.CLOSE_TABS -> AlertDialog(onDismissRequest = dismiss, title = {
            Text(if (ui.menuPrivate) "关闭全部无痕标签页？" else "关闭全部普通标签页？")
        }, text = { Text(if (ui.menuPrivate) "无痕网站数据也会清除。" else "这些标签页中的播放将停止，未保存的内容会丢失。") },
            confirmButton = { TextButton({
                ui.tabs.closeGroup(ui.menuPrivate)
                ui.show(Panel.PAGE)
            }) { Text("全部关闭") } },
            dismissButton = { TextButton(dismiss) { Text("取消") } })
        Popup.CLEAR -> DeleteDataDialog(ui, dismiss)
        null -> {
            ui.entryMenu?.let { ShortcutActions(ui, it) }
            b.link?.let { LinkActions(ui, it) }
            b.download?.let { DownloadDialog(ui, it) }
        }
    }
    if (b.clearing) {
        AlertDialog(onDismissRequest = {}, title = { Text("正在清除网站数据") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    }
}

@Composable
private fun SiteDialog(ui: BrowserUi, dismiss: () -> Unit) {
    val b = ui.b
    val site = b.siteKey
    var mode by remember(b.url) { mutableStateOf(b.mode) }
    var keep by remember(b.url) { mutableStateOf(!b.isPrivate && b.options.siteModes.containsKey(site)) }
    AlertDialog(onDismissRequest = dismiss, confirmButton = {
        TextButton({ b.changeMode(mode, keep); dismiss() }) { Text("完成") }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } },
        title = { Text(OnlineNavigation.display(b.url), maxLines = 2, overflow = TextOverflow.Ellipsis) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (ui.isPage) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("HTTPS", color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        BrowserButton(R.drawable.ic_content_copy, "复制网址") { ui.copy(b.url); dismiss() }
                        BrowserButton(R.drawable.ic_share, "分享网址") { ui.share(b.url); dismiss() }
                    }
                    Text(b.url, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                }
                Text("网站显示方式", color = MaterialTheme.colorScheme.primary)
                Column(Modifier.selectableGroup()) {
                    SiteMode.entries.forEach { choice ->
                        OptionLine(choice.label, mode == choice) { mode = choice }
                    }
                }
                if (!b.isPrivate && site != null) DataCheck("记住此网站的选择", keep) { keep = it }
                Text("更改显示方式会重新加载网页。", style = MaterialTheme.typography.bodySmall)
            }
        })
}

@Composable
private fun PageEditor(ui: BrowserUi, original: WebPage?, shortcut: Boolean, dismiss: () -> Unit) {
    val list = if (shortcut) ui.data.shortcuts else ui.data.bookmarks
    val saved = list.firstOrNull { it.url == original?.url }
    val item = saved ?: original
    var name by remember { mutableStateOf(item?.name.orEmpty()) }
    var raw by remember { mutableStateOf(item?.url.orEmpty()) }
    val target = OnlineNavigation.resolve(raw, allowSearch = false)?.takeIf(OnlineNavigation::publicAddress)
    val duplicate = target != saved?.url && list.any { it.url == target }
    val type = if (shortcut) "快捷方式" else "书签"
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (saved != null) "修改$type" else "添加$type") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it.take(200) }, Modifier.fillMaxWidth().testTag("online-entry-name"),
                    label = { Text("名称") }, singleLine = true)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth().testTag("online-entry-url"),
                    label = { Text("网址") }, singleLine = true, isError = duplicate || (raw.isNotEmpty() && target == null),
                    supportingText = { Text(if (duplicate) "此网址已存在" else "仅支持 HTTPS 网址") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (ui.b.isPrivate) Text("保存的$type 会保留在普通浏览中。", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = {
            TextButton(onClick = {
                if (target != null) {
                    val page = WebPage(target, name.trim().ifEmpty { OnlineNavigation.display(target) })
                    if (shortcut) ui.data.shortcut(page, saved?.url) else ui.data.bookmark(page, saved?.url)
                    dismiss()
                    ui.message("已保存$type")
                }
            }, enabled = !duplicate && target != null) { Text("保存") }
        }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun ShortcutActions(ui: BrowserUi, page: WebPage) {
    val dismiss = { ui.entryMenu = null }
    val items = ui.data.shortcuts
    val index = items.indexOf(page)
    fun move(to: Int) {
        ui.data.updateShortcuts(items.toMutableList().apply { add(to, removeAt(index)) })
        dismiss()
    }
    AlertDialog(onDismissRequest = dismiss, title = { PageSummary(page) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ActionLine(R.drawable.ic_browser_new_tab, "在新标签页中打开") { ui.newTab(address = page.url) }
            ActionLine(R.drawable.ic_rename, "修改快捷方式") { dismiss(); ui.edit(Popup.SHORTCUT, page) }
            if (index > 0) ActionLine(R.drawable.ic_back, "向前移动") { move(index - 1) }
            if (index in 0 until items.lastIndex) ActionLine(R.drawable.ic_arrow_right, "向后移动") { move(index + 1) }
            ActionLine(R.drawable.ic_delete_normal, "移除") {
                ui.data.updateShortcuts(items - page)
                dismiss()
                ui.message("已移除快捷方式", "撤消") {
                    val latest = ui.data.shortcuts
                    if (latest.none { it.url == page.url }) ui.data.updateShortcuts(latest.toMutableList().apply {
                        add(index.coerceIn(0, size), page)
                    })
                }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun LinkActions(ui: BrowserUi, url: String) {
    val dismiss = { ui.b.link = null }
    AlertDialog(onDismissRequest = dismiss, title = {
        Text(url, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ActionLine(R.drawable.ic_browser_new_tab, "在新标签页中打开") { ui.newTab(address = url) }
            if (!ui.b.isPrivate && ui.tabs.supportsPrivate) {
                ActionLine(R.drawable.ic_browser_private, "在无痕标签页中打开") { ui.newTab(true, url) }
            }
            ActionLine(R.drawable.ic_content_copy, "复制链接") { ui.copy(url); dismiss() }
            ActionLine(R.drawable.ic_browser_bookmark, "添加书签") {
                ui.edit(Popup.BOOKMARK, WebPage(url, "")); dismiss()
            }
            ActionLine(R.drawable.ic_share, "分享链接") { ui.share(url); dismiss() }
            ActionLine(R.drawable.ic_open_in_new, "在外部浏览器打开") { ui.external(url); dismiss() }
        }
    }, confirmButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun ActionLine(icon: Int, title: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(onClick = click),
        verticalAlignment = Alignment.CenterVertically) {
        BrowserGlyph(icon)
        Text(title, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun DeleteDataDialog(ui: BrowserUi, dismiss: () -> Unit) {
    var history by remember { mutableStateOf(true) }
    var sites by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("删除浏览数据？") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("仅影响本应用的普通浏览，保留书签、快捷方式和已下载的文件。")
            DataCheck("浏览历史记录", history) { history = it }
            DataCheck("Cookie 和网站数据", sites) { sites = it }
            if (sites) Text("将关闭全部普通标签页，网站需要重新登录，网页缓存也会清除。", color = MaterialTheme.colorScheme.error)
            DataCheck("缓存的图片和文件", cache || sites, !sites) { cache = it }
        }
    }, confirmButton = {
        TextButton({
            ui.b.clearData(history, sites, cache) { ui.message("已删除所选浏览数据") }
            dismiss()
        }, enabled = history || sites || cache) { Text("删除数据") }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun DataCheck(title: String, value: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(value, enabled, Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, null, enabled = enabled)
        Text(title, Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun DownloadDialog(ui: BrowserUi, file: BrowserDownload) {
    val dismiss = { ui.b.download = null }
    val context = LocalContext.current
    val filename = remember(file) {
        URLUtil.guessFileName(file.url, file.disposition, file.mime).filterNot { it.isISOControl() || it in "/\\" }
            .trim('.',' ').take(80).ifBlank { "download" }
    }
    val system = Build.VERSION.SDK_INT >= 29
    AlertDialog(onDismissRequest = dismiss, title = { Text("下载文件？") }, text = {
        Column {
            Text(filename, style = MaterialTheme.typography.bodyLarge)
            Text(OnlineNavigation.display(file.url), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (file.size > 0) Text(android.text.format.Formatter.formatFileSize(context, file.size))
            Text(if (system) "仅将链接交给系统下载管理器，不附带网站 Cookie。下载记录和文件将保留。"
                else "将把链接交给外部浏览器处理。", Modifier.padding(top = 12.dp))
        }
    }, confirmButton = {
        TextButton({
            dismiss()
            if (system) {
                val request = DownloadManager.Request(Uri.parse(file.url))
                    .setTitle(filename)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                runCatching {
                    request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                    requireNotNull(context.getSystemService(DownloadManager::class.java)).enqueue(request)
                }.onSuccess { ui.message("已交给系统下载") }.onFailure { ui.message("无法开始下载") }
            } else ui.external(file.url)
        }) { Text(if (system) "下载" else "打开") }
    }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun AddressActions(ui: BrowserUi, dismiss: () -> Unit) {
    val url = ui.b.url
    val bottom = ui.options.addressBottom
    AlertDialog(onDismissRequest = dismiss, title = { Text("地址栏") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ActionLine(R.drawable.ic_rename, "修改网址") { ui.show(Panel.ADDRESS) }
            if (ui.isPage) {
                ActionLine(R.drawable.ic_content_copy, "复制网址") { ui.copy(url); dismiss() }
                ActionLine(R.drawable.ic_share, "分享网页") { ui.share(url); dismiss() }
            }
            ActionLine(R.drawable.ic_browser_appearance, if (bottom) "将地址栏移到顶部" else "将地址栏移到底部") {
                ui.configure(ui.options.copy(addressBottom = !bottom))
                dismiss()
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun NavigationDialog(ui: BrowserUi, dismiss: () -> Unit) {
    val entries = remember { ui.b.view?.copyBackForwardList() }
    AlertDialog(onDismissRequest = dismiss, title = { Text("当前标签页") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (entries != null) {
                for (index in entries.size - 1 downTo 0) {
                    val item = entries.getItemAtIndex(index)
                    if (OnlineNavigation.origin(item.url) == null) continue
                    val page = WebPage(item.url, item.title.orEmpty())
                    Row(Modifier.fillMaxWidth().clickable {
                        ui.b.moveInHistory(index, item.url)
                        dismiss()
                    }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        PageSummary(page, Modifier.weight(1f))
                        if (index == entries.currentIndex) BrowserGlyph(R.drawable.ic_check, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            } else {
                ui.b.tab.beforeHome?.let { page ->
                    PageSummary(page, Modifier.clickable { ui.b.back(); dismiss() }.padding(vertical = 8.dp))
                }
            }
            if (!ui.b.isPrivate) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                ActionLine(R.drawable.ic_history, "查看全部历史记录") { ui.show(Panel.HISTORY) }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
}
