package com.subtitleedit.online

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subtitleedit.R

@Composable
internal fun BrowserHome(ui: BrowserUi) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val height = maxHeight
        val columns = if (maxWidth > 510.dp) 5 else 4
        val small = height < 410.dp
        val pages = ui.data.shortcuts
        Column(Modifier.widthIn(max = 590.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(if (small) 12.dp else (height * .22f).coerceAtMost(152.dp)))
            if (ui.b.isPrivate) {
                BrowserGlyph(R.drawable.ic_browser_private, Modifier.size(50.dp), colors.primary)
                Text("你已进入无痕模式", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                    WaveMark(if (small) 36.dp else 46.dp)
                    Text("TsumugiSub", maxLines = 1, fontSize = if (small) 25.sp else 31.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp)
                }
            }
            Spacer(Modifier.height(if (small) 15.dp else 30.dp))
            Row(Modifier.fillMaxWidth().height(56.dp).testTag("online-address").clip(CircleShape)
                .background(colors.surfaceContainerHigh).clickable(role = Role.Button) { ui.show(Panel.ADDRESS) }
                .padding(horizontal = 19.dp), verticalAlignment = Alignment.CenterVertically) {
                BrowserGlyph(R.drawable.ic_browser_magnify, tint = colors.onSurfaceVariant)
                Text("用${ui.options.engine.label}搜索或输入网址", modifier = Modifier.padding(start = 13.dp),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(if (small) 10.dp else 23.dp))
            if (ui.b.isPrivate) {
                Text("无痕标签页共用独立的网站数据，关闭最后一个无痕标签页时清除。不会记录浏览历史，下载和主动保存的书签会保留。",
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Text("网站、网络管理员和网络服务商仍可能看到你的活动。", Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            } else {
                pages.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { page ->
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                .combinedClickable(role = Role.Button, onClick = { ui.open(page.url) },
                                    onLongClick = { ui.entryMenu = page }, onLongClickLabel = "管理快捷方式")
                                .padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                SiteBadge(page, 50.dp)
                                Spacer(Modifier.height(10.dp))
                                Text(page.name, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (pages.isEmpty()) {
                    TextButton(onClick = { ui.edit(Popup.SHORTCUT, null) }) { Text("添加快捷方式") }
                }
            }
            Spacer(Modifier.height(if (small) 8.dp else 24.dp))
            OutlinedButton(onClick = { ui.open(OnlineNavigation.TEST_URL) }, modifier = Modifier.testTag("online-sound-check")) {
                BrowserGlyph(R.drawable.ic_browser_wave, Modifier.size(17.dp))
                Text("音频测试", Modifier.padding(start = 8.dp))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun WaveMark(size: Dp) {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.size(size)) {
        drawCircle(colors.primary)
        listOf(.18f, .38f, .59f, .33f, .16f).forEachIndexed { index, height ->
            val x = this.size.width * (.24f + index * .13f)
            drawLine(colors.onPrimary, Offset(x, center.y * (1 - height)), Offset(x, center.y * (1 + height)),
                strokeWidth = this.size.width * .065f, cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun SiteBadge(page: WebPage, size: Dp = 40.dp) {
    val colors = MaterialTheme.colorScheme
    val (glyph, color) = when (OnlineNavigation.display(page.url)) {
        "music.163.com", "y.music.163.com" -> "云" to Color(0xffe14d53)
        "y.qq.com" -> "Q" to Color(0xff009c76)
        "www.bilibili.com", "m.bilibili.com" -> "哔" to Color(0xffe26693)
        "m.youtube.com", "www.youtube.com" -> "▶" to Color(0xffe23d36)
        else -> page.name.take(1).uppercase() to colors.primary
    }
    Box(Modifier.size(size).background(color.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
        Text(glyph, color = color, fontWeight = FontWeight.Bold, fontSize = (size.value * .43f).sp, maxLines = 1)
    }
}

@Composable
internal fun AddressEditor(ui: BrowserUi) {
    val initial = ui.searchText
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var invalid by remember { mutableStateOf(false) }
    val term = text.text.trim()
    val target = OnlineNavigation.resolve(term, ui.options.engine)
    val direct = OnlineNavigation.resolve(term, allowSearch = false)
    fun submit() {
        if (target != null) ui.open(target) else invalid = true
    }
    val request = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val current = ui.b.page
    val visits = if (ui.b.isPrivate) emptyList() else ui.data.visits
    val pages = remember(term, ui.data.bookmarks, visits, ui.data.shortcuts) {
        (ui.data.bookmarks + visits + ui.data.shortcuts).asSequence()
            .filter { it.url != current.url && (term == initial || it.matches(term)) }
            .distinctBy { it.url }.take(10).toList()
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 10.dp, top = 5.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BrowserButton(R.drawable.ic_back, "取消输入", onClick = ui::back)
            Row(Modifier.weight(1f).height(48.dp).background(colors.surfaceContainerHigh, CircleShape)
                .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(value = text, onValueChange = { text = it; invalid = false },
                    singleLine = true, cursorBrush = SolidColor(colors.primary),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    modifier = Modifier.weight(1f).testTag("online-edit-address").focusRequester(request)
                        .semantics { contentDescription = "搜索或输入网址" },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    decorationBox = { field ->
                        if (text.text.isEmpty()) Text("搜索或输入网址", color = colors.onSurfaceVariant, maxLines = 1)
                        field()
                    })
                if (text.text.isNotEmpty()) BrowserButton(R.drawable.ic_close, "清空") {
                    text = TextFieldValue()
                    invalid = false
                }
            }
        }
        if (invalid) Text("请输入 HTTPS 网址或搜索词", Modifier.padding(horizontal = 18.dp), color = colors.error)
        LazyColumn(Modifier.weight(1f)) {
            if (ui.isPage && (term == initial || term.isEmpty())) {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        PageSummary(current, Modifier.weight(1f).clickable { ui.back() })
                        BrowserButton(R.drawable.ic_content_copy, "复制网址") { ui.copy(current.url) }
                        BrowserButton(R.drawable.ic_share, "分享网页") { ui.share(current.url) }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                }
            }
            if (term.isNotEmpty() && term != initial && target != null) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { submit() }.padding(horizontal = 18.dp, vertical = 17.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        BrowserGlyph(if (direct == null) R.drawable.ic_browser_magnify else R.drawable.ic_online)
                        Text(if (direct != null) direct else "${ui.options.engine.label}搜索  $term",
                            Modifier.weight(1f).padding(horizontal = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BrowserGlyph(R.drawable.ic_browser_return)
                    }
                }
            }
            items(pages, key = { it.url }) { page ->
                Row(Modifier.fillMaxWidth().clickable { ui.open(page.url) }.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PageSummary(page, Modifier.weight(1f))
                    BrowserButton(R.drawable.ic_back, "填入地址栏", rotation = 45f) {
                        text = TextFieldValue(page.url, TextRange(page.url.length))
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { request.requestFocus() }
}

@Composable
internal fun PageSummary(page: WebPage, modifier: Modifier = Modifier, subtitle: String = OnlineNavigation.display(page.url)) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        SiteBadge(page)
        Column(Modifier.padding(start = 13.dp).weight(1f)) {
            Text(page.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FindToolbar(ui: BrowserUi) {
    val request = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        BrowserButton(R.drawable.ic_back, "结束查找", onClick = ui::stopFind)
        BasicTextField(ui.findText, { value -> ui.findText = value; ui.b.find(value) },
            Modifier.weight(1f).focusRequester(request).testTag("online-find"),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { ui.b.view?.findNext(true) }),
            decorationBox = { field ->
                if (ui.findText.isEmpty()) Text("在网页中查找", maxLines = 1, color = colors.onSurfaceVariant)
                field()
            })
        Text(ui.b.findResult, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        BrowserButton(R.drawable.ic_browser_chevron, "上一个", rotation = -90f) { ui.b.view?.findNext(false) }
        BrowserButton(R.drawable.ic_browser_chevron, "下一个", rotation = 90f) { ui.b.view?.findNext(true) }
    }
    LaunchedEffect(Unit) { request.requestFocus() }
}
