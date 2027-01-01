package com.subtitleedit.online

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun PageLibrary(ui: BrowserUi) {
    val bookmarks = ui.panel == Panel.BOOKMARKS
    val pages = if (bookmarks) ui.data.bookmarks else ui.data.visits
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val visible = remember(pages, query) { pages.filter { it.matches(query.trim()) } }
    val colors = MaterialTheme.colorScheme
    val format = remember { SimpleDateFormat("M月d日 HH:mm", Locale.CHINESE) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 6.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserButton(R.drawable.ic_back, "返回") {
                if (searching) { query = ""; searching = false } else ui.back()
            }
            if (searching) {
                val focus = remember { FocusRequester() }
                TextField(query, { query = it }, Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text(if (bookmarks) "搜索书签" else "搜索历史记录") },
                    shape = CircleShape, singleLine = true,
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
                LaunchedEffect(Unit) { focus.requestFocus() }
                BrowserButton(R.drawable.ic_close, "清除搜索") { query = "" }
            } else {
                Text(if (bookmarks) "书签" else "历史记录", Modifier.weight(1f).padding(start = 6.dp),
                    style = MaterialTheme.typography.titleLarge)
                BrowserButton(R.drawable.ic_browser_magnify, "搜索") { searching = true }
                if (bookmarks) BrowserButton(R.drawable.ic_add, "新建书签") { ui.edit(Popup.BOOKMARK, null) }
            }
        }
        if (!bookmarks && !searching) {
            TextButton({ ui.dialog = Popup.CLEAR }, Modifier.padding(horizontal = 12.dp)) { Text("删除浏览数据") }
        }
        if (visible.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                BrowserGlyph(if (bookmarks) R.drawable.ic_browser_bookmark else R.drawable.ic_history,
                    Modifier.size(50.dp), colors.primary)
                Text(when {
                    query.isNotEmpty() -> "没有找到匹配的网站"
                    bookmarks -> "还没有书签"
                    !ui.options.history -> "已暂停保存浏览历史"
                    else -> "暂无浏览历史"
                }, Modifier.padding(top = 14.dp), color = colors.onSurfaceVariant)
            }
        } else LazyColumn(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
            items(visible, key = { it.url }) { page ->
                Row(Modifier.fillMaxWidth().clickable { ui.open(page.url) }.padding(start = 10.dp, top = 11.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val domain = OnlineNavigation.display(page.url)
                    PageSummary(page, Modifier.weight(1f), if (bookmarks) domain else "$domain · ${format.format(Date(page.time))}")
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        BrowserButton(R.drawable.ic_more_vertical, "管理${page.name}") { expanded = true }
                        DropdownMenu(expanded, { expanded = false }) {
                            MenuRow(R.drawable.ic_browser_new_tab, "在新标签页中打开") {
                                expanded = false
                                ui.newTab(address = page.url)
                            }
                            MenuRow(R.drawable.ic_content_copy, "复制网址") { expanded = false; ui.copy(page.url) }
                            MenuRow(R.drawable.ic_share, "分享") { expanded = false; ui.share(page.url) }
                            if (bookmarks) MenuRow(R.drawable.ic_rename, "修改书签") {
                                expanded = false; ui.edit(Popup.BOOKMARK, page)
                            } else MenuRow(R.drawable.ic_browser_bookmark, "添加书签") {
                                expanded = false; ui.data.bookmark(page); ui.message("已添加书签")
                            }
                            MenuRow(R.drawable.ic_delete_normal, "删除") {
                                expanded = false
                                if (bookmarks) {
                                    ui.data.removeBookmark(page.url)
                                    ui.message("已删除书签", "撤消") { ui.data.bookmark(page) }
                                } else ui.data.removeVisit(page.url)
                            }
                        }
                    }
                }
            }
        }
    }
}
