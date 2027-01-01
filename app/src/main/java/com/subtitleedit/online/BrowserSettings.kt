package com.subtitleedit.online

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.subtitleedit.R

@Composable
internal fun BrowserSettings(ui: BrowserUi) {
    val title = when (ui.panel) {
        Panel.TOOLBAR -> "地址栏和工具栏"
        Panel.PRIVACY -> "隐私和安全"
        Panel.SITES -> "网站设置"
        Panel.AUDIO -> "音频和播放"
        else -> "浏览器设置"
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surfaceContainerLow), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserButton(R.drawable.ic_back, "返回", onClick = ui::back)
            Text(title, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleLarge)
        }
        key(ui.panel) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp).padding(bottom = 24.dp)) {
                when (ui.panel) {
                    Panel.TOOLBAR -> ToolbarSettings(ui)
                    Panel.PRIVACY -> PrivacySettings(ui)
                    Panel.SITES -> SiteSettings(ui)
                    Panel.AUDIO -> PlaybackSettings(ui)
                    else -> GeneralSettings(ui)
                }
            }
        }
    }
}

@Composable
private fun GeneralSettings(ui: BrowserUi) {
    val options = ui.options
    var editHome by remember { mutableStateOf(false) }
    var resetLinks by remember { mutableStateOf(false) }
    SettingsSection("我的浏览器") {
        OptionsRow("搜索引擎", options.engine, SearchEngine.entries, { it.label }, R.drawable.ic_browser_magnify) {
            ui.configure(options.copy(engine = it))
        }
        Setting("主页", if (options.home.isBlank()) "新标签页" else OnlineNavigation.display(options.home),
            R.drawable.ic_browser_home, onClick = { editHome = true })
        if (ui.data.shortcuts != defaultShortcuts) Setting("还原主页快捷方式", "恢复初始的四个网站",
            R.drawable.ic_browser_refresh, onClick = { resetLinks = true })
        Setting("地址栏和工具栏", (if (options.addressBottom) "底部" else "顶部") +
            if (options.compact) " · 精简" else " · 完整", R.drawable.ic_browser_appearance,
            onClick = { ui.show(Panel.TOOLBAR) })
        OptionsRow("主题", options.theme, BrowserTheme.entries, { it.label }, R.drawable.ic_theme_moon) {
            ui.configure(options.copy(theme = it))
        }
    }
    SettingsSection("标签页") {
        OptionsRow("标签页视图", options.tabList, listOf(false, true), { if (it) "列表" else "网格" },
            R.drawable.ic_browser_grid) { ui.configure(options.copy(tabList = it)) }
        SwitchSetting("用新标签页打开新窗口", options.newWindows, "仅响应主动点按的网页链接") {
            ui.configure(options.copy(newWindows = it))
        }
        SwitchSetting("重新打开上次的标签页", options.restoreTabs, if (options.clearOnExit)
            "退出时清除历史记录已开启" else "仅保存普通网页地址和标题", enabled = !options.clearOnExit) {
            ui.configure(options.copy(restoreTabs = it))
        }
    }
    SettingsSection("偏好和工具") {
        Setting("音频和播放", options.audio.label, R.drawable.ic_browser_wave, onClick = { ui.show(Panel.AUDIO) })
        Setting("网站设置", "显示方式、文字缩放、JavaScript", R.drawable.ic_browser_equalizer,
            onClick = { ui.show(Panel.SITES) })
        Setting("隐私和安全", "历史记录、Cookie、删除浏览数据", R.drawable.ic_browser_privacy,
            onClick = { ui.show(Panel.PRIVACY) })
    }
    if (resetLinks) {
        AlertDialog(onDismissRequest = { resetLinks = false }, title = { Text("还原主页快捷方式？") },
            text = { Text("将替换当前的快捷方式，已保存的书签不受影响。") },
            dismissButton = { TextButton({ resetLinks = false }) { Text("取消") } },
            confirmButton = { TextButton({
                ui.data.updateShortcuts(defaultShortcuts)
                resetLinks = false
            }) { Text("还原") } })
    }
    if (editHome) {
        var value by remember { mutableStateOf(options.home) }
        val link = OnlineNavigation.resolve(value, allowSearch = false)?.takeIf(OnlineNavigation::publicAddress)
        AlertDialog(onDismissRequest = { editHome = false }, title = { Text("主页") }, text = {
            Column {
                Text("点按工具栏的主页按钮时打开", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(value, { value = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("新标签页") }, label = { Text("网址") },
                    isError = value.isNotBlank() && link == null, supportingText = { Text("留空使用新标签页，仅支持 HTTPS") })
                if (ui.isPage && !ui.b.isPrivate) TextButton({ value = ui.b.url }) { Text("使用当前网页") }
            }
        }, confirmButton = {
            TextButton({ ui.configure(options.copy(home = link.orEmpty())); editHome = false },
                enabled = value.isBlank() || link != null) { Text("保存") }
        }, dismissButton = { TextButton({ editHome = false }) { Text("取消") } })
    }
}

@Composable
private fun ToolbarSettings(ui: BrowserUi) {
    val options = ui.options
    var slot by remember { mutableIntStateOf(-1) }
    SettingsSection("布局") {
        OptionsRow("地址栏位置", options.addressBottom, listOf(false, true), { if (it) "底部" else "顶部" }) {
            ui.configure(options.copy(addressBottom = it))
        }
        SwitchSetting("精简地址栏", options.compact, "浏览网页时只显示一行，保留音频、加号、标签和菜单") {
            ui.configure(options.copy(compact = it))
        }
        SwitchSetting("左右滑动切换标签页", options.swipeTabs, "在地址栏或底部工具栏上滑动") {
            ui.configure(options.copy(swipeTabs = it))
        }
    }
    SettingsSection("工具栏快捷方式") {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            options.buttons.forEachIndexed { index, action ->
                BrowserButton(action.icon, "自定义第 ${index + 1} 个按钮", rotation = action.rotation,
                    tint = MaterialTheme.colorScheme.primary) { slot = index }
            }
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { TabGlyph(1) }
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { BrowserGlyph(R.drawable.ic_more_vertical) }
        }
        options.buttons.forEachIndexed { index, action ->
            Setting("第 ${index + 1} 个按钮", action.label, onClick = { slot = index })
        }
        TextButton(onClick = { ui.configure(options.copy(buttons = defaultButtons)) },
            modifier = Modifier.padding(horizontal = 8.dp), enabled = options.buttons != defaultButtons) {
            Text("重置快捷方式")
        }
    }
    if (slot >= 0) OptionsDialog("选择快捷方式", options.buttons[slot], ToolbarAction.entries, { it.label },
        onDismiss = { slot = -1 }) { ui.configure(options.withButton(slot, it)) }
}

@Composable
private fun PrivacySettings(ui: BrowserUi) {
    val options = ui.options
    SettingsSection("浏览数据") {
        SwitchSetting("保存浏览历史", options.history, "最多保留最近 ${PageLists.MAX_HISTORY} 个不同的网页") {
            ui.configure(options.copy(history = it))
        }
        SwitchSetting("退出时清除历史记录", options.clearOnExit, "退出在线模式后删除历史记录，并关闭标签恢复") {
            ui.configure(options.copy(clearOnExit = it, restoreTabs = options.restoreTabs && !it))
        }
        Setting("删除浏览数据", "历史记录、Cookie 和网站数据、缓存", R.drawable.ic_delete_normal,
            onClick = { ui.dialog = Popup.CLEAR })
    }
    SettingsSection("网站权限") {
        SwitchSetting("允许第三方 Cookie", options.thirdPartyCookies, "部分嵌入式登录需要此选项。无痕标签始终阻止") {
            ui.configure(options.copy(thirdPartyCookies = it))
        }
        Setting("仅使用 HTTPS", "网页不能直接唤起外部应用", R.drawable.ic_browser_privacy)
        Setting("无痕标签页", if (ui.tabs.supportsPrivate) "独立网站数据，关闭所有无痕标签时清除" else "当前系统 WebView 不支持独立数据",
            R.drawable.ic_browser_private)
    }
}

@Composable
private fun SiteSettings(ui: BrowserUi) {
    val options = ui.options
    SettingsSection("网页显示") {
        OptionsRow("默认显示方式", options.mode, SiteMode.entries, { it.label }) { ui.configure(options.copy(mode = it)) }
        PercentSetting("文字缩放", options.textZoom, 50f..200f, 14) { ui.configure(options.copy(textZoom = it)) }
        if (ui.b.supportsDarkPages) SwitchSetting("网页深色化", options.darkPages, "允许 WebView 在深色模式下调整不支持深色主题的网页") {
            ui.configure(options.copy(darkPages = it))
        }
    }
    SettingsSection("内容") {
        SwitchSetting("加载图片", options.images) { ui.configure(options.copy(images = it)) }
        SwitchSetting("JavaScript", options.script, "关闭后部分网站及 mpv、USB 接管将无法使用") {
            ui.configure(options.copy(script = it))
        }
    }
    if (options.siteModes.isNotEmpty()) SettingsSection("单独设置的网站") {
        options.siteModes.forEach { (origin, mode) ->
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(OnlineNavigation.display(origin), style = MaterialTheme.typography.bodyLarge)
                    Text(mode.label, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                }
                BrowserButton(R.drawable.ic_close, "移除 ${OnlineNavigation.display(origin)} 的设置") {
                    ui.configure(options.copy(siteModes = options.siteModes - origin))
                }
            }
        }
    }
    SettingsNote("自动选择会为网易云音乐和 QQ 音乐请求电脑版。切换显示方式、图片或 JavaScript 会重新加载当前网页。")
}

@Composable
private fun PlaybackSettings(ui: BrowserUi) {
    val options = ui.options
    SettingsSection("进入在线模式时") {
        val choices = if (ui.b.supportsCapture && options.script) OnlineRoute.entries else listOf(OnlineRoute.WEB)
        OptionsRow("默认音频输出", options.audio, choices, { it.label }) { ui.configure(options.copy(audio = it)) }
        Setting("USB 音量控制", "与音声模式共用 DAC 硬件、软件或固定输出设置", R.drawable.ic_player_volume) {
            ui.openUsbSettings()
        }
    }
    CompatibilitySettings(ui.b)
    SettingsSection("本次浏览") {
        Setting("当前音频输出", ui.b.route.label, R.drawable.ic_browser_wave, onClick = { ui.dialog = Popup.AUDIO })
        Setting("左右声道测试", "在新标签页中打开", R.drawable.ic_music_note, onClick = {
            ui.newTab(address = OnlineNavigation.TEST_URL)
        })
    }
    SettingsNote("播放时点下箭头收起在线模式，可在音声播放器中继续控制。切换标签页会停止原页面的声音。USB 独占断开后停止输出。")
}
