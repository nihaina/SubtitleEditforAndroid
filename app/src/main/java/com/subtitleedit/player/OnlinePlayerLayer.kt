package com.subtitleedit.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.subtitleedit.R
import com.subtitleedit.online.*
import kotlin.math.roundToInt

/** The audio-mode sheet and dock share transport components with file playback.
 * Only the document owns the clock, video frame and list of playable media.
 */
@Composable
internal fun OnlinePlayerLayer(
    session: MainOnlineSession,
    state: PlayerUiState,
    progress: Float,
    travel: Float,
    sheetTop: Float,
) {
    val b = session.browser ?: return
    if (progress > 0f) Box(Modifier.fillMaxSize().testTag("online-player")
        .graphicsLayer {
            alpha = ((progress - .25f) / .75f).coerceIn(0f, 1f)
            translationY = (1f - progress) * travel * .55f
        }.background(PlayerColors.pageGradient).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BrowserButton(R.drawable.ic_browser_chevron, "收起播放器", rotation = 90f, onClick = session::collapse)
                Text("在线模式", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                BrowserButton(R.drawable.ic_online, "返回网页", onClick = session::show)
                BrowserButton(R.drawable.ic_close, "停止在线播放", onClick = session::stop)
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val landscape = maxWidth > maxHeight
                val artwork: @Composable (Modifier) -> Unit = { modifier ->
                    Box(modifier.padding(14.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp))
                            .then(if (state.isVideo) Modifier.background(Color.Black) else Modifier)
                            .onGloballyPositioned {
                                if (session.expanded && progress >= .995f && state.isVideo) session.videoBounds = it.boundsInRoot()
                            }, contentAlignment = Alignment.Center) {
                            if (state.isVideo) {
                                TextButton(onClick = session::show) { Text("返回网页查看视频", color = Color.White) }
                            } else OnlineArtwork(b, Modifier.sizeIn(maxWidth = 280.dp, maxHeight = 280.dp)
                                .aspectRatio(1f).clickable(onClick = session::show))
                        }
                    }
                }
                if (landscape) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        artwork(Modifier.weight(1f).fillMaxHeight())
                        OnlineControls(session, b, state, Modifier.weight(1.1f), true)
                    }
                } else {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        artwork(Modifier.weight(1f).fillMaxWidth())
                        OnlineControls(session, b, state, Modifier.fillMaxWidth().padding(bottom = 22.dp), false)
                    }
                }
            }
        }
    }
    if (progress < .34f) {
        val alpha = (1f - progress * 3f).coerceIn(0f, 1f)
        Box(Modifier.offset { IntOffset(0, sheetTop.roundToInt()) }.fillMaxWidth().height(72.dp)) {
            OnlineArtwork(b, Modifier.align(Alignment.CenterStart).padding(start = 16.dp).size(49.dp)
                .graphicsLayer { this.alpha = alpha })
            PlayerMiniBar(state, session::expand, b::togglePlay, { session.skip(-15000) }, { session.skip(15000) },
                contentAlpha = alpha, onlineSource = session.source)
        }
    }
}

@Composable
private fun OnlineArtwork(b: OnlineBrowser, modifier: Modifier) {
    val icon = b.tab.icon?.takeUnless { b.isPrivate }
    Box(modifier.clip(CircleShape).background(PlayerColors.accentBrush), contentAlignment = Alignment.Center) {
        if (icon == null) BrowserGlyph(if (b.isPrivate) R.drawable.ic_browser_private else R.drawable.ic_browser_wave,
            Modifier.fillMaxSize(.55f), MaterialTheme.colorScheme.onPrimary)
        else Box(Modifier.fillMaxSize(.78f).clip(CircleShape).background(PlayerColors.Surface),
            contentAlignment = Alignment.Center) {
            Image(icon.asImageBitmap(), null, Modifier.fillMaxSize(.62f))
        }
    }
}

@Composable
private fun OnlineControls(
    session: MainOnlineSession,
    browser: OnlineBrowser,
    state: PlayerUiState,
    modifier: Modifier,
    compact: Boolean,
) {
    var preview by remember(state.currentTrack?.queueEntryId) { mutableStateOf<Long?>(null) }
    var volume by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(false) }
    val seek = state.durationMs > 0
    Column(modifier.padding(horizontal = 14.dp).widthIn(max = 680.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(state.currentTrack?.name.orEmpty(), maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
        Text(session.source, Modifier.padding(top = 5.dp), color = PlayerColors.OnDarkVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        if (!compact) Spacer(Modifier.height(20.dp))
        if (seek) PlayerSeekBar(state.copy(seekPreviewMs = preview), { preview = it }, {
            preview = null
            browser.seek(it)
        }, onSeekCancelled = { preview = null })
        else Text("直播 · ${formatPlaybackTime(state.positionMs)}", Modifier.padding(vertical = 10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            PlayerTransportIcon(R.drawable.ic_history, R.string.player_seek_back, seek) { session.skip(-15000) }
            PlayerPlayButton(state.playing, video = false, tag = "player-play", onClick = browser::togglePlay)
            PlayerTransportIcon(R.drawable.ic_seek_back, R.string.player_seek_forward, seek) { session.skip(15000) }
        }
        Row(Modifier.fillMaxWidth().padding(top = if (compact) 6.dp else 22.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { speed = true }) { Text("${state.speed}×") }
            TextButton(onClick = { volume = true }) {
                BrowserGlyph(R.drawable.ic_browser_wave, Modifier.size(18.dp))
                Text(browser.route.label, Modifier.padding(start = 6.dp))
            }
            BrowserButton(R.drawable.ic_browser_refresh, "从头播放", enabled = seek) {
                browser.seek(0L)
                if (!state.playing) browser.play()
            }
        }
        if (browser.route != OnlineRoute.WEB && (!browser.signal.hasSignal || browser.signal.failed)) {
            Text(browser.signal.message, color = PlayerColors.OnDarkVariant, style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    if (volume) AudioDialog(browser, beforeRouteChange = session::show) { volume = false }
    if (speed) OptionsDialog("播放速度", state.speed, listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f),
        { "$it×" }, { speed = false }, browser::speed)
}
