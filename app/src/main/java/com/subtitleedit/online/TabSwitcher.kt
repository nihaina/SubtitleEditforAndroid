package com.subtitleedit.online

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subtitleedit.R

@Composable
internal fun TabSwitcher(ui: BrowserUi) {
    val tabs = ui.tabs
    val list = ui.options.tabList
    val private = ui.menuPrivate
    val pages = tabs.all.filter { it.isPrivate == private }
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(58.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BrowserButton(R.drawable.ic_back, "返回浏览器", onClick = ui::back)
            Text("标签页", Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.titleLarge)
            BrowserButton(if (list) R.drawable.ic_browser_grid else R.drawable.ic_view_compact,
                if (list) "切换为网格" else "切换为列表") { ui.configure(ui.options.copy(tabList = !list)) }
            Box {
                BrowserButton(R.drawable.ic_more_vertical, "标签页选项") { expanded = true }
                DropdownMenu(expanded, { expanded = false }) {
                    if (tabs.canReopen) MenuRow(R.drawable.ic_history, "重新打开已关闭的标签页") {
                        expanded = false
                        tabs.reopen()
                        ui.show(Panel.PAGE)
                    }
                    if (pages.isNotEmpty()) MenuRow(R.drawable.ic_close, "关闭全部标签页") {
                        expanded = false
                        ui.dialog = Popup.CLOSE_TABS
                    }
                    MenuRow(R.drawable.ic_settings, "标签页设置") {
                        expanded = false
                        ui.show(Panel.SETTINGS)
                    }
                }
            }
        }
        if (tabs.supportsPrivate) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                .background(colors.surfaceContainerHigh, CircleShape).padding(4.dp)) {
                listOf(false, true).forEach { incognito ->
                    val selected = private == incognito
                    val count = tabs.all.count { it.isPrivate == incognito }
                    Row(Modifier.weight(1f).height(42.dp).clip(CircleShape)
                        .then(if (selected) Modifier.background(colors.surfaceContainerLowest) else Modifier)
                        .clickable { ui.menuPrivate = incognito }, horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        if (incognito) BrowserGlyph(R.drawable.ic_browser_private, Modifier.size(20.dp))
                        Text((if (incognito) "无痕" else "普通") + "  $count", Modifier.padding(start = 5.dp),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) colors.primary else colors.onSurfaceVariant)
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (pages.isEmpty()) {
                Text(if (private) "没有打开的无痕标签页" else "没有打开的标签页", color = colors.onSurfaceVariant)
            } else {
                LazyVerticalGrid(if (list) GridCells.Fixed(1) else GridCells.Adaptive(145.dp),
                    modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(pages, key = { it.id }) { tab -> TabItem(ui, tab, list) }
                }
            }
        }
        FilledTonalButton({ ui.newTab(private) }, Modifier.align(Alignment.CenterHorizontally)
            .padding(bottom = 14.dp).heightIn(min = 48.dp)) {
            BrowserGlyph(R.drawable.ic_add)
            Text(if (private) "新建无痕标签页" else "新建标签页", Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun TabItem(ui: BrowserUi, tab: BrowserTab, list: Boolean) {
    val selected = tab === ui.b.tab
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.clip(shape).testTag("online-tab-${tab.id}")
        .background(if (selected) colors.primaryContainer else colors.surfaceContainerLowest)
        .then(if (selected) Modifier.border(2.dp, colors.primary, shape) else Modifier)
        .clickable { ui.tabs.select(tab); ui.show(Panel.PAGE) }) {
        Row(Modifier.fillMaxWidth().height(if (list) 68.dp else 48.dp).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val icon = tab.icon
            when {
                tab.isPrivate -> BrowserGlyph(R.drawable.ic_browser_private, Modifier.size(20.dp))
                icon != null -> Image(icon.asImageBitmap(), null, Modifier.size(20.dp))
                tab.url.isEmpty() -> WaveMark(21.dp)
                else -> SiteBadge(tab.page, 22.dp)
            }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(tab.label, style = if (list) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (list && tab.url.isNotEmpty()) Text(OnlineNavigation.display(tab.url), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            BrowserButton(R.drawable.ic_close, "关闭${tab.label}") { ui.closeTab(tab) }
        }
        if (!list) {
            Box(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp).fillMaxWidth()
                .aspectRatio(.95f).clip(RoundedCornerShape(13.dp)).background(colors.surface),
                contentAlignment = Alignment.Center) {
                val preview = tab.preview
                when {
                    tab.isPrivate -> BrowserGlyph(R.drawable.ic_browser_private, Modifier.size(40.dp), colors.primary)
                    preview != null -> Image(preview.asImageBitmap(), null, Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                    tab.url.isNotEmpty() -> SiteBadge(tab.page, 54.dp)
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        WaveMark(32.dp)
                        Spacer(Modifier.height(10.dp))
                        Spacer(Modifier.fillMaxWidth(.78f).height(14.dp).background(colors.surfaceContainerHigh, CircleShape))
                    }
                }
            }
        }
    }
}
