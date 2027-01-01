package com.subtitleedit.online

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.subtitleedit.player.PlayerUsbDeviceMonitor
import com.subtitleedit.player.PlayerHardwareVolumeBar
import com.subtitleedit.player.usbLabel
import kotlin.math.roundToInt

@Composable
internal fun AudioDialog(browser: OnlineBrowser, beforeRouteChange: () -> Unit = {}, dismiss: () -> Unit) {
    val context = LocalContext.current
    val devices by remember { PlayerUsbDeviceMonitor.get(context) }.devices.collectAsState()
    val signal = browser.signal
    AlertDialog(onDismissRequest = dismiss, title = { Text("音频输出") }, confirmButton = {
        TextButton(onClick = dismiss) { Text("完成") }
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()
            .onPreviewKeyEvent { browser.volume.handle(it.nativeKeyEvent) }) {
            OnlineRoute.entries.forEach { option ->
                val selected = browser.route == option
                val enabled = option == OnlineRoute.WEB || (browser.options.script && browser.supportsCapture)
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).selectable(selected, enabled = enabled,
                    role = Role.RadioButton, onClick = {
                        if (!selected) {
                            beforeRouteChange()
                            browser.select(option)
                        }
                    }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected, onClick = null, enabled = enabled)
                    Spacer(Modifier.width(14.dp))
                    Text(option.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
            if (browser.route != OnlineRoute.WEB && browser.currentAudioSite != null) {
                HorizontalDivider(Modifier.padding(top = 4.dp))
                AudioCompatibilityRow(browser, beforeRouteChange)
            }
            HorizontalDivider(Modifier.padding(bottom = 10.dp))
            val note = when {
                !browser.options.script -> "JavaScript 已关闭，网页音频接管不可用。"
                !browser.supportsCapture -> "当前系统 WebView 缺少音频接管接口，请更新后重试。"
                browser.route == OnlineRoute.WEB -> "由网页直接播放。切换至 mpv 或 USB 时会刷新页面，尝试通过 JS 接管网页媒体。"
                else -> "切换输出会刷新网页。受保护或未授权的音源可能无声。"
            }
            Text(note, style = MaterialTheme.typography.bodySmall)
            if (browser.route != OnlineRoute.WEB) {
                if (browser.route == OnlineRoute.USB) {
                    Text(devices.firstOrNull()?.usbLabel() ?: "未连接 USB DAC", Modifier.padding(top = 12.dp))
                    Text("仅使用 USB，断开后停止输出", style = MaterialTheme.typography.bodySmall)
                }
                OnlineVolumeControls(browser.volume, Modifier.padding(top = 14.dp))
                Text(signal.message, color = if (signal.failed || !signal.hasSignal && signal.request.warning)
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                if (signal.request.warning && !signal.hasSignal) {
                    Text("可手动切回网页原声。USB 独占不会自动切换输出。",
                        style = MaterialTheme.typography.bodySmall)
                } else if (signal.request == AudioRequestState.ANONYMOUS && signal.hasSignal) {
                    Text("匿名加载已取得音频信号", style = MaterialTheme.typography.bodySmall)
                }
                if (signal.sampleRate != 0) {
                    Text("网页 PCM  ${signal.sampleRate} Hz · 立体声\n输出  ${signal.output.ifEmpty { "—" }}\n收到 ${signal.blocks} 包 · 丢弃 ${signal.dropped} 包",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp))
                }
            }
        }
    })
}

@Composable
internal fun OnlineVolumeControls(volume: OnlineVolume, modifier: Modifier = Modifier) {
    var boost by remember(volume.percent >= 100, volume.limit) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Text("${volume.label}　${volume.percent}%", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("online-volume-level"))
        if (!volume.fixed) {
            Slider(value = volume.percent.coerceAtMost(100).toFloat(), onValueChange = { volume.set(it.roundToInt()) },
                valueRange = 0f..100f)
        }
        if (volume.limit > 100) {
            if (volume.percent < 100) {
                Text("手机媒体音量达到 100% 后可启用软件增益。", style = MaterialTheme.typography.bodySmall)
            } else if (boost || volume.percent > 100) {
                Text("软件增益可能造成失真，请谨慎调节。", style = MaterialTheme.typography.bodySmall)
                Slider(volume.percent.coerceAtLeast(100).toFloat(), { volume.set(it.roundToInt()) },
                    valueRange = 100f..200f)
            } else TextButton({ boost = true }) { Text("显示软件增益控制") }
        }
    }
}

@Composable
internal fun OnlineHardwareBar(browser: OnlineBrowser) {
    val volume = browser.volume
    val level = volume.hardware ?: return
    PlayerHardwareVolumeBar(volume.showingBar, level, browser.media?.video == true, volume::set, volume::showBar)
}
