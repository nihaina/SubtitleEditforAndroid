package com.subtitleedit

import android.media.AudioManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.subtitleedit.online.OnlineBrowser
import com.subtitleedit.online.OnlineNavigation
import com.subtitleedit.online.OnlineRoute
import com.subtitleedit.online.SiteMode
import com.subtitleedit.player.PlayerUsbDeviceMonitor
import com.subtitleedit.player.usbLabel
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import kotlin.math.roundToInt

class OnlineBrowserActivity : AppComposeActivity() {
    internal lateinit var browser: OnlineBrowser
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        browser = OnlineBrowser(this)
        setContent {
            SubtitleEditComposeTheme {
                BrowserScreen(browser, ::finish)
            }
        }
    }

    override fun onDestroy() {
        browser.close()
        super.onDestroy()
    }
}

@Composable
private fun BrowserScreen(browser: OnlineBrowser, exit: () -> Unit) {
    val web = browser.view
    var showAudio by remember { mutableStateOf(false) }
    val audio = { showAudio = true }
    BackHandler(enabled = web != null) { browser.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            if (web == null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrowserIcon(R.drawable.ic_back, "返回主界面", onClick = exit)
                    Text("在线模式", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    AudioPill(browser, audio)
                }
                BrowserHome(browser)
            } else {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrowserIcon(R.drawable.ic_close, "关闭在线模式", onClick = exit)
                    AddressBar(browser, Modifier.weight(1f), home = false)
                    BrowserIcon(R.drawable.ic_settings_restore, "刷新") { web.reload() }
                    SiteMenu(browser)
                }
                if (browser.progress in 1..99) {
                    LinearProgressIndicator(progress = { browser.progress / 100f }, modifier = Modifier.fillMaxWidth())
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
                    browser.error?.let { reason ->
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text("无法打开网页", style = MaterialTheme.typography.titleLarge)
                                Text(reason, Modifier.padding(vertical = 12.dp))
                                Button(onClick = { browser.open(browser.url) }) { Text("重试") }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    BrowserIcon(R.drawable.ic_back, "后退", onClick = browser::back)
                    BrowserIcon(R.drawable.ic_back, "前进", browser.canForward, mirror = true) { web.goForward() }
                    TextButton(onClick = browser::close) { Text("主页") }
                    Spacer(Modifier.weight(1f))
                    AudioPill(browser, audio)
                }
            }
        }
    }
    if (showAudio) AudioDialog(browser) { showAudio = false }
}

@Composable
private fun SiteMenu(browser: OnlineBrowser) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        BrowserIcon(R.drawable.ic_more_vertical, "网站显示方式") { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SiteMode.entries.forEach { mode ->
                DropdownMenuItem(text = { Text(mode.label) },
                    leadingIcon = { RadioButton(selected = browser.mode == mode, onClick = null) },
                    onClick = {
                        expanded = false
                        browser.changeMode(mode)
                    })
            }
            if (OnlineNavigation.origin(browser.url) == "https://y.qq.com") {
                HorizontalDivider()
                DropdownMenuItem(text = { Text("打开 QQ 音乐播放器") }, onClick = {
                    expanded = false
                    browser.open(OnlineNavigation.QQ_PLAYER)
                })
            }
        }
    }
}

@Composable
private fun BrowserIcon(icon: Int, label: String, enabled: Boolean = true, mirror: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(icon), label, Modifier.graphicsLayer { scaleX = if (mirror) -1f else 1f })
    }
}

private data class Shortcut(val name: String, val glyph: String, val color: Color, val url: String)

private val shortcuts = listOf(
    Shortcut("网易云音乐", "云", Color(0xffe14d53), OnlineNavigation.NETEASE),
    Shortcut("QQ 音乐", "Q", Color(0xff009c76), OnlineNavigation.QQ),
    Shortcut("哔哩哔哩", "哔", Color(0xffe26693), OnlineNavigation.BILIBILI),
    Shortcut("YouTube", "▶", Color(0xffe23d36), "https://m.youtube.com/"),
)

@Composable
private fun BrowserHome(browser: OnlineBrowser) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val top = (maxHeight * 0.19f).coerceAtMost(165.dp)
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(top))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                Canvas(Modifier.size(44.dp)) {
                    drawCircle(colors.primary)
                    listOf(.18f, .38f, .59f, .33f, .16f).forEachIndexed { index, height ->
                        val x = size.width * (.24f + index * .13f)
                        drawLine(colors.onPrimary, Offset(x, center.y * (1 - height)), Offset(x, center.y * (1 + height)),
                            strokeWidth = size.width * .065f, cap = StrokeCap.Round)
                    }
                }
                Text("TsumugiSub", fontSize = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp)
            }
            Spacer(Modifier.height(32.dp))
            AddressBar(browser, Modifier.fillMaxWidth(), home = true)
            Spacer(Modifier.height(32.dp))
            Row(Modifier.fillMaxWidth()) {
                shortcuts.forEach { shortcut ->
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { browser.open(shortcut.url) }
                        .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(50.dp).background(shortcut.color.copy(alpha = .12f), CircleShape),
                            contentAlignment = Alignment.Center) {
                            Text(shortcut.glyph, color = shortcut.color, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        }
                        Spacer(Modifier.height(9.dp))
                        Text(shortcut.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(38.dp))
            OutlinedButton(onClick = { browser.open(OnlineNavigation.TEST_URL) }, Modifier.testTag("online-sound-check")) {
                Icon(painterResource(R.drawable.ic_music_note), null, Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("音频测试")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun AddressBar(browser: OnlineBrowser, modifier: Modifier, home: Boolean) {
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val address = browser.url
    val display = when {
        address == OnlineNavigation.TEST_URL -> "本地音频测试"
        else -> OnlineNavigation.origin(address)?.removePrefix("https://").orEmpty()
    }
    val submit = {
        val url = OnlineNavigation.resolve(text)
        if (url == null) Toast.makeText(context, "请输入 HTTPS 网址或搜索词", Toast.LENGTH_SHORT).show()
        else {
            focus.clearFocus()
            browser.open(url)
        }
    }
    TextField(
        value = if (editing) text else display,
        onValueChange = { text = it },
        modifier = modifier.testTag("online-address").onFocusChanged {
            if (!editing && it.isFocused) text = if (home || address == OnlineNavigation.TEST_URL) "" else address
            editing = it.isFocused
        },
        placeholder = { Text("搜索或输入网址", maxLines = 1) },
        leadingIcon = { Icon(painterResource(if (home) R.drawable.ic_search else R.drawable.ic_online), null,
            Modifier.size(21.dp)) },
        trailingIcon = if (editing && text.isNotEmpty()) {
            { BrowserIcon(R.drawable.ic_close, "清空") { text = "" } }
        } else null,
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { submit() })
    )
}

@Composable
private fun AudioPill(browser: OnlineBrowser, onClick: () -> Unit) {
    val signal = browser.signal
    val label = when {
        browser.route == OnlineRoute.USB && signal.output != "android-usb" -> "USB · 待连接"
        browser.route == OnlineRoute.USB -> "USB · 独占中"
        else -> browser.route.label
    }
    FilledTonalButton(onClick = onClick, modifier = Modifier.testTag("online-output"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)) {
        Icon(painterResource(R.drawable.ic_music_note), null, Modifier.size(17.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, maxLines = 1)
    }
}

@Composable
private fun AudioDialog(browser: OnlineBrowser, dismiss: () -> Unit) {
    val context = LocalContext.current
    val devices by remember { PlayerUsbDeviceMonitor.get(context) }.devices.collectAsState()
    val signal = browser.signal
    AlertDialog(onDismissRequest = dismiss, title = { Text("音频输出") }, confirmButton = {
        TextButton(onClick = dismiss) { Text("完成") }
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
            OnlineRoute.entries.forEach { option ->
                val selected = browser.route == option
                val enabled = option == OnlineRoute.WEB || browser.supportsCapture
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).selectable(selected, enabled = enabled,
                    role = Role.RadioButton, onClick = { browser.select(option) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected, onClick = null, enabled = enabled)
                    Spacer(Modifier.width(14.dp))
                    Text(option.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            val note = when {
                !browser.supportsCapture -> "当前系统 WebView 缺少音频接管接口，请更新后重试。"
                browser.route == OnlineRoute.WEB -> "由网页直接播放。切换至 mpv 或 USB 时会刷新页面，尝试通过 JS 接管网页媒体。"
                else -> "JS 接管为实验功能，切换输出会刷新网页。跨域或受保护的内容可能无声。"
            }
            Text(note, style = MaterialTheme.typography.bodySmall)
            if (browser.route != OnlineRoute.WEB) {
                if (browser.route == OnlineRoute.USB) {
                    Text(devices.firstOrNull()?.usbLabel() ?: "未连接 USB DAC", Modifier.padding(top = 12.dp))
                    Text("仅使用 USB，断开后停止输出", style = MaterialTheme.typography.bodySmall)
                }
                Text("mpv 音量　${browser.volume}%", Modifier.padding(top = 14.dp))
                Slider(value = browser.volume.toFloat(), onValueChange = { browser.changeVolume(it.roundToInt()) },
                    valueRange = 0f..100f)
                Text(signal.message, color = MaterialTheme.colorScheme.primary)
                if (signal.sampleRate != 0) {
                    Text("网页 PCM  ${signal.sampleRate} Hz · 立体声\n输出  ${signal.output.ifEmpty { "—" }}\n收到 ${signal.blocks} 包 · 丢弃 ${signal.dropped} 包",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp))
                }
            }
        }
    })
}
