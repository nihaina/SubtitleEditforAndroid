package com.subtitleedit.online

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R

@Composable
internal fun BrowserGlyph(icon: Int, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Icon(painterResource(icon), null, modifier.size(23.dp), tint = tint)
}

@Composable
internal fun BrowserButton(
    icon: Int, label: String, enabled: Boolean = true, modifier: Modifier = Modifier,
    rotation: Float = 0f, tint: Color = LocalContentColor.current, onClick: () -> Unit,
) {
    IconButton(onClick, modifier.semantics { contentDescription = label }, enabled = enabled) {
        BrowserGlyph(icon, Modifier.graphicsLayer { rotationZ = rotation },
            tint = if (enabled) tint else tint.copy(alpha = .32f))
    }
}

internal val ToolbarAction.icon get() = when (this) {
    ToolbarAction.HOME -> R.drawable.ic_browser_home
    ToolbarAction.BACK, ToolbarAction.FORWARD -> R.drawable.ic_back
    ToolbarAction.NEW -> R.drawable.ic_add
    ToolbarAction.SEARCH -> R.drawable.ic_browser_magnify
    ToolbarAction.FIND -> R.drawable.ic_browser_find
    ToolbarAction.BOOKMARKS -> R.drawable.ic_browser_bookmark
    ToolbarAction.HISTORY -> R.drawable.ic_history
    ToolbarAction.AUDIO -> R.drawable.ic_browser_wave
    ToolbarAction.RELOAD -> R.drawable.ic_browser_refresh
    ToolbarAction.SHARE -> R.drawable.ic_share
}

internal val ToolbarAction.rotation get() = if (this == ToolbarAction.FORWARD) 180f else 0f

private fun Modifier.swipeTabs(ui: BrowserUi): Modifier {
    if (!ui.options.swipeTabs) return this
    return pointerInput(ui) {
        var distance = 0f
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f },
            onDragEnd = {
                val threshold = 48.dp.toPx()
                if (distance > threshold) ui.tabs.adjacent(-1)
                if (distance < -threshold) ui.tabs.adjacent(1)
            },
            onHorizontalDrag = { change, dx -> change.consume(); distance += dx }
        )
    }
}

@Composable
internal fun HomeHeader(ui: BrowserUi) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BrowserButton(R.drawable.ic_back, "返回主界面", onClick = ui::exit)
        Text(if (ui.b.isPrivate) "无痕浏览" else "在线模式", Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium, maxLines = 1)
        AudioChip(ui, compact = false)
    }
}

@Composable
private fun AudioChip(ui: BrowserUi, compact: Boolean) {
    val b = ui.b
    val usb = b.route == OnlineRoute.USB
    val active = b.signal.output == "android-usb"
    val label = when {
        usb && active -> "USB 独占中"
        usb -> "USB 待连接"
        else -> b.route.label
    }
    val colors = MaterialTheme.colorScheme
    val foreground = when {
        active -> colors.tertiary
        b.route != OnlineRoute.WEB -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val chip = Modifier.testTag("online-output").semantics { contentDescription = "音频输出，$label" }
    if (compact) {
        IconButton({ ui.dialog = Popup.AUDIO }, chip) {
            Box(contentAlignment = Alignment.TopEnd) {
                BrowserGlyph(R.drawable.ic_browser_wave, Modifier.size(23.dp), foreground)
                if (active) Spacer(Modifier.size(7.dp).background(colors.tertiary, CircleShape))
            }
        }
    } else {
        Row(chip.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button) { ui.dialog = Popup.AUDIO }
            .padding(vertical = 6.dp, horizontal = 6.dp)
            .background(if (active) colors.tertiaryContainer else colors.surfaceContainerHigh, CircleShape)
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserGlyph(R.drawable.ic_browser_wave, Modifier.size(18.dp), foreground)
            Text(label, Modifier.padding(start = 7.dp), color = foreground,
                style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
internal fun AddressToolbar(ui: BrowserUi) {
    val b = ui.b
    val colors = MaterialTheme.colorScheme
    val compact = ui.options.compact
    Row(Modifier.fillMaxWidth().height(56.dp).swipeTabs(ui).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (!compact || b.media?.playing == true) BrowserButton(R.drawable.ic_browser_chevron,
            "收起在线模式", rotation = 90f, onClick = ui::exit)
        Row(Modifier.weight(1f).padding(start = if (compact) 6.dp else 0.dp)
            .height(42.dp).clip(CircleShape).background(colors.surfaceContainerHigh),
            verticalAlignment = Alignment.CenterVertically) {
            BrowserButton(if (b.isPrivate) R.drawable.ic_browser_private else R.drawable.ic_browser_equalizer,
                "网站信息与显示方式", modifier = Modifier.size(42.dp)) { ui.dialog = Popup.SITE }
            Box(Modifier.weight(1f).fillMaxHeight().testTag("online-address").combinedClickable(
                role = Role.Button, onClick = { ui.show(Panel.ADDRESS) },
                onLongClick = { ui.dialog = Popup.ADDRESS_ACTIONS }, onLongClickLabel = "地址栏操作"),
                contentAlignment = Alignment.CenterStart) {
                Text(OnlineNavigation.display(b.url), Modifier.padding(end = 6.dp),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!compact) ReloadButton(ui)
        }
        AudioChip(ui, compact = true)
        if (compact) {
            if (b.media?.playing != true) BrowserButton(R.drawable.ic_add, "新建标签页") { ui.newTab() }
            TabCount(ui)
            MenuButton(ui)
        }
    }
}

@Composable
private fun ReloadButton(ui: BrowserUi) {
    val loading = ui.b.progress in 1..99
    BrowserButton(if (loading) R.drawable.ic_close else R.drawable.ic_browser_refresh,
        if (loading) "停止加载" else "刷新", modifier = Modifier.size(42.dp)) {
        ui.menu = false
        ui.b.reloadOrStop()
    }
}

@Composable
internal fun BottomToolbar(ui: BrowserUi) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().height(58.dp).swipeTabs(ui).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
            ui.options.buttons.forEach { action ->
                val enabled = when (action) {
                    ToolbarAction.BACK -> ui.b.hasPrevious
                    ToolbarAction.FORWARD -> ui.b.canForward
                    ToolbarAction.RELOAD, ToolbarAction.FIND -> !ui.b.atHome
                    ToolbarAction.SHARE -> ui.isPage
                    else -> true
                }
                val icon = if (action == ToolbarAction.RELOAD && ui.b.progress in 1..99)
                    R.drawable.ic_close else action.icon
                val navigate = action == ToolbarAction.BACK || action == ToolbarAction.FORWARD
                val newPrivate = action == ToolbarAction.NEW && ui.tabs.supportsPrivate
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp))
                    .combinedClickable(enabled = enabled, role = Role.Button,
                        onLongClick = when {
                            newPrivate -> ({ ui.newTab(isPrivate = true) })
                            navigate -> ({ ui.dialog = Popup.NAVIGATION })
                            action == ToolbarAction.HOME -> ({ ui.show(Panel.SETTINGS) })
                            else -> null
                        },
                        onLongClickLabel = when {
                            newPrivate -> "新建无痕标签页"
                            navigate -> "标签页导航记录"
                            action == ToolbarAction.HOME -> "浏览器设置"
                            else -> null
                        },
                        onClick = { ui.action(action) })
                    .semantics { contentDescription = action.label }, contentAlignment = Alignment.Center) {
                    Box(if (action == ToolbarAction.NEW) Modifier.size(43.dp, 40.dp)
                        .background(colors.primaryContainer, RoundedCornerShape(14.dp)) else Modifier,
                        contentAlignment = Alignment.Center) {
                        BrowserGlyph(icon, Modifier.size(if (action == ToolbarAction.NEW) 26.dp else 23.dp)
                            .graphicsLayer { rotationZ = action.rotation },
                            if (!enabled) colors.onSurface.copy(alpha = .3f)
                            else if (action == ToolbarAction.NEW) colors.onPrimaryContainer else colors.onSurface)
                    }
                }
            }
            TabCount(ui)
            MenuButton(ui)
        }
    }
}

@Composable
internal fun TabGlyph(count: Int) {
    Box(Modifier.size(22.dp).border(1.9.dp, LocalContentColor.current, RoundedCornerShape(5.dp)),
        contentAlignment = Alignment.Center) {
        Text(if (count > 99) "99+" else count.toString(), fontSize = if (count > 9) 9.sp else 12.sp,
            fontWeight = FontWeight.Bold, lineHeight = 13.sp)
    }
}

@Composable
private fun TabCount(ui: BrowserUi) {
    val count = ui.tabs.group.size
    Box {
        Box(Modifier.size(48.dp).testTag("online-tabs").clip(CircleShape)
            .combinedClickable(role = Role.Button, onClick = { ui.show(Panel.TABS) },
                onLongClick = { ui.tabsMenu = true }, onLongClickLabel = "标签页操作")
            .semantics { contentDescription = "切换标签页，$count 个" }, contentAlignment = Alignment.Center) {
            TabGlyph(count)
        }
        DropdownMenu(ui.tabsMenu, { ui.tabsMenu = false }) {
            MenuRow(R.drawable.ic_add, "新建标签页") { ui.newTab() }
            if (ui.tabs.supportsPrivate) MenuRow(R.drawable.ic_browser_private, "新建无痕标签页") { ui.newTab(true) }
            MenuRow(R.drawable.ic_close, "关闭当前标签页") {
                ui.tabsMenu = false
                ui.closeTab(ui.b.tab)
            }
        }
    }
}

@Composable
internal fun MenuRow(icon: Int, label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { BrowserGlyph(icon, Modifier.size(21.dp)) }, onClick = onClick)
}

@Composable
private fun MenuButton(ui: BrowserUi) {
    val b = ui.b
    Box {
        BrowserButton(R.drawable.ic_more_vertical, "更多选项", modifier = Modifier.testTag("online-menu")) {
            ui.menu = true
        }
        DropdownMenu(ui.menu, { ui.menu = false }, modifier = Modifier.width(268.dp),
            shape = RoundedCornerShape(22.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            fun select(block: () -> Unit) {
                ui.menu = false
                block()
            }
            if (!b.atHome) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    BrowserButton(R.drawable.ic_back, "后退") { select { b.back() } }
                    BrowserButton(R.drawable.ic_back, "前进", b.canForward, rotation = 180f) {
                        select { b.view?.goForward() }
                    }
                    val saved = ui.data.bookmarks.any { it.url == b.url }
                    BrowserButton(if (saved) R.drawable.ic_browser_bookmarked else R.drawable.ic_browser_bookmark,
                        if (saved) "修改书签" else "添加书签", ui.isPage,
                        tint = if (saved) MaterialTheme.colorScheme.primary else LocalContentColor.current) {
                        select { ui.bookmark() }
                    }
                    BrowserButton(R.drawable.ic_share, "分享", ui.isPage) { select { ui.share(b.url) } }
                    ReloadButton(ui)
                }
                HorizontalDivider()
            }
            if (!b.atHome && (ui.options.compact || ToolbarAction.HOME !in ui.options.buttons)) {
                MenuRow(R.drawable.ic_browser_home, "主页") { select { b.goHome() } }
            }
            MenuRow(R.drawable.ic_add, "新建标签页") { ui.newTab(false) }
            if (ui.tabs.supportsPrivate) MenuRow(R.drawable.ic_browser_private, "新建无痕标签页") { ui.newTab(true) }
            HorizontalDivider()
            MenuRow(R.drawable.ic_history, "历史记录") { ui.show(Panel.HISTORY) }
            MenuRow(R.drawable.ic_browser_bookmark, "书签") { ui.show(Panel.BOOKMARKS) }
            MenuRow(R.drawable.ic_download, "下载内容") {
                select { ui.launch(android.content.Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) }
            }
            if (!b.atHome) {
                HorizontalDivider()
                MenuRow(R.drawable.ic_browser_find, "在网页中查找") { ui.action(ToolbarAction.FIND) }
                if (ui.isPage) {
                    MenuRow(R.drawable.ic_browser_home, "添加到主页") { ui.edit(Popup.SHORTCUT, b.page) }
                    MenuRow(R.drawable.ic_browser_desktop, "网站显示方式 · ${b.mode.label}") { select { ui.dialog = Popup.SITE } }
                    if (OnlineNavigation.origin(b.url) == "https://y.qq.com") {
                        MenuRow(R.drawable.ic_music_note, "打开 QQ 音乐播放器") { ui.open(OnlineNavigation.QQ_PLAYER) }
                    }
                    MenuRow(R.drawable.ic_open_in_new, "在外部浏览器打开") { select { ui.external(b.url) } }
                }
            } else {
                MenuRow(R.drawable.ic_browser_home, "添加快捷方式") { ui.edit(Popup.SHORTCUT, null) }
            }
            HorizontalDivider()
            MenuRow(R.drawable.ic_browser_wave, "音频输出") { ui.action(ToolbarAction.AUDIO) }
            MenuRow(R.drawable.ic_settings, "设置") { ui.show(Panel.SETTINGS) }
            MenuRow(R.drawable.ic_browser_exit, "收起在线模式") { select { ui.exit() } }
        }
    }
}
