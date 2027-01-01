package com.subtitleedit.online

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.isSystemInDarkTheme
import com.subtitleedit.ui.theme.SubtitleEditComposeTheme
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.subtitleedit.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal enum class Panel {
    PAGE, ADDRESS, TABS, BOOKMARKS, HISTORY, SETTINGS, TOOLBAR, PRIVACY, SITES, AUDIO
}

internal enum class Popup {
    AUDIO, SITE, BOOKMARK, SHORTCUT, CLOSE_TABS, CLEAR, ADDRESS_ACTIONS, NAVIGATION
}

internal class BrowserUi(
    val browser: OnlineBrowser,
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val focus: FocusManager,
    private val onExit: () -> Unit,
) {
    val snacks = SnackbarHostState()
    var panel by mutableStateOf(Panel.PAGE)
    var dialog by mutableStateOf<Popup?>(null)
    var editorPage by mutableStateOf<WebPage?>(null)
    var finding by mutableStateOf(false)
    var findText by mutableStateOf("")
    var menu by mutableStateOf(false)
    var tabsMenu by mutableStateOf(false)
    var menuPrivate by mutableStateOf(false)
    var searchText by mutableStateOf("")
    var entryMenu by mutableStateOf<WebPage?>(null)
    val b get() = browser
    val data get() = browser.data
    val options get() = browser.options
    val tabs get() = browser.tabs
    val isPage get() = OnlineNavigation.publicAddress(b.url)

    fun configure(next: BrowserOptions) = b.configure(next)

    fun show(target: Panel) {
        focus.clearFocus(force = true)
        dialog = null
        editorPage = null
        entryMenu = null
        browser.link = null
        menu = false
        tabsMenu = false
        if (finding) stopFind()
        if (target == Panel.TABS) {
            menuPrivate = b.isPrivate
            tabs.capture()
        }
        searchText = if (target == Panel.ADDRESS && isPage) b.url else ""
        panel = target
    }

    fun newTab(isPrivate: Boolean = b.isPrivate, address: String? = null) {
        show(Panel.PAGE)
        tabs.newTab(isPrivate, address, fromLink = address != null)
    }

    fun closeTab(tab: BrowserTab) {
        val reopen = !tab.isPrivate && OnlineNavigation.publicAddress(tab.url)
        tabs.remove(tab)
        if (tabs.all.none { it.isPrivate == menuPrivate }) menuPrivate = b.isPrivate
        if (reopen) message("标签页已关闭", "撤消") {
            tabs.reopen()
            show(Panel.PAGE)
        }
    }

    fun stopFind() {
        focus.clearFocus(force = true)
        finding = false
        findText = ""
        b.find("")
    }

    fun back(system: Boolean = false) {
        when {
            b.fullScreen != null -> b.exitFullScreen()
            panel in listOf(Panel.TOOLBAR, Panel.PRIVACY, Panel.SITES, Panel.AUDIO) -> show(Panel.SETTINGS)
            panel != Panel.PAGE -> show(Panel.PAGE)
            finding -> stopFind()
            system && !b.atHome && b.view?.canGoBack() != true && b.tab.opener == null -> exit()
            !b.atHome || b.tab.beforeHome != null -> b.back()
            tabs.all.size > 1 || b.isPrivate -> closeTab(b.tab)
            else -> exit()
        }
    }

    fun exit() {
        show(Panel.PAGE)
        onExit()
    }

    fun openUsbSettings() = launch(Intent(activity, com.subtitleedit.ui.settings.PlayerUsbSettingsActivity::class.java))

    fun open(address: String) {
        show(Panel.PAGE)
        b.open(address)
    }

    fun edit(which: Popup, page: WebPage?) {
        menu = false
        editorPage = page
        dialog = which
    }

    fun bookmark() {
        val old = data.bookmarks.find { it.url == b.url }
        if (old != null) edit(Popup.BOOKMARK, old)
        else if (b.isPrivate) edit(Popup.BOOKMARK, b.page)
        else {
            val saved = b.page
            data.bookmark(saved)
            message("已添加书签", "修改") { edit(Popup.BOOKMARK, saved) }
        }
    }

    fun action(action: ToolbarAction) {
        menu = false
        when (action) {
            ToolbarAction.HOME -> b.goHome()
            ToolbarAction.BACK -> back()
            ToolbarAction.FORWARD -> b.view?.goForward()
            ToolbarAction.NEW -> newTab()
            ToolbarAction.SEARCH -> show(Panel.ADDRESS)
            ToolbarAction.BOOKMARKS -> show(Panel.BOOKMARKS)
            ToolbarAction.HISTORY -> show(Panel.HISTORY)
            ToolbarAction.FIND -> {
                focus.clearFocus(force = true)
                finding = true
            }
            ToolbarAction.AUDIO -> dialog = Popup.AUDIO
            ToolbarAction.RELOAD -> b.reloadOrStop()
            ToolbarAction.SHARE -> share(b.url)
        }
    }

    fun message(text: String, label: String? = null, action: () -> Unit = {}) {
        scope.launch {
            snacks.currentSnackbarData?.dismiss()
            val result = snacks.showSnackbar(text, label, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) action()
        }
    }

    fun copy(url: String) {
        activity.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("网址", url))
        if (android.os.Build.VERSION.SDK_INT < 33) message("已复制网址")
    }

    fun share(url: String) {
        if (OnlineNavigation.publicAddress(url)) launch(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "分享链接"))
    }

    fun external(url: String) {
        if (OnlineNavigation.publicAddress(url)) launch(Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE))
    }

    fun launch(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(activity, "没有可用的应用", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, "无法打开此链接", Toast.LENGTH_SHORT).show()
        }
    }
}

/** Keep the same attached WebView when changing between browser and player. */
@Composable
internal fun OnlineWorkspace(activity: Activity, session: MainOnlineSession, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        content()
        val browser = session.browser ?: return@Box
        val visible = session.visible
        val bounds = session.videoBounds?.takeIf { session.expanded && browser.staged && !visible }
        val dark = browser.isPrivate || when (browser.options.theme) {
            BrowserTheme.SYSTEM -> isSystemInDarkTheme()
            BrowserTheme.LIGHT -> false
            BrowserTheme.DARK -> true
        }
        DisposableEffect(visible, dark) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            val previousStatus = controller.isAppearanceLightStatusBars
            val previousNavigation = controller.isAppearanceLightNavigationBars
            if (visible) {
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
            onDispose {
                if (visible) {
                    controller.isAppearanceLightStatusBars = previousStatus
                    controller.isAppearanceLightNavigationBars = previousNavigation
                }
            }
        }
        val density = LocalDensity.current
        val layout = when {
            visible -> Modifier.fillMaxSize()
            bounds != null -> Modifier.offset { IntOffset(bounds.left.toInt(), bounds.top.toInt()) }
                .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
            else -> Modifier.fillMaxSize().zIndex(-1f).graphicsLayer { alpha = 0f }.clearAndSetSemantics {}
        }
        Box(layout) {
            SubtitleEditComposeTheme(darkTheme = dark) {
                BrowserScreen(activity, browser, visible, session::hide)
            }
        }
        if (visible || browser.volume.hardware != null) OnlineHardwareBar(browser)
    }
}

@Composable
internal fun BrowserScreen(
    activity: Activity,
    browser: OnlineBrowser,
    visible: Boolean = true,
    onExit: () -> Unit = activity::finish,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val ui = remember(browser) { BrowserUi(browser, activity, scope, focus, onExit) }
    val secure = (visible || browser.staged) && (browser.isPrivate || (ui.panel == Panel.TABS && ui.menuPrivate))
    DisposableEffect(secure, activity) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = secure && (activity.window.attributes.flags and flag) == 0
        if (added) activity.window.addFlags(flag)
        onDispose { if (added) activity.window.clearFlags(flag) }
    }
    BackHandler(enabled = visible) { ui.back(system = true) }
    LaunchedEffect(visible, browser.view) {
        browser.view?.let {
            it.importantForAccessibility = if (visible) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!visible) it.clearFocus()
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(if (visible) Modifier.safeDrawingPadding().imePadding() else Modifier)) {
            BrowserContent(ui, visible)
            if (visible && ui.panel != Panel.PAGE) {
                Surface(Modifier.fillMaxSize()) {
                    when (ui.panel) {
                        Panel.ADDRESS -> AddressEditor(ui)
                        Panel.TABS -> TabSwitcher(ui)
                        Panel.BOOKMARKS, Panel.HISTORY -> PageLibrary(ui)
                        else -> BrowserSettings(ui)
                    }
                }
            }
            if (visible) {
                SnackbarHost(ui.snacks, Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = if (ui.panel == Panel.PAGE) 62.dp else 6.dp))
                BrowserDialogs(ui)
            }
        }
        if (visible) browser.fullScreen?.let { custom ->
            DisposableEffect(custom) {
                val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                val oldBehavior = bars.systemBarsBehavior
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
                onDispose {
                    bars.systemBarsBehavior = oldBehavior
                    bars.show(WindowInsetsCompat.Type.systemBars())
                }
            }
            AndroidView({ custom }, Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black))
        }
    }
}

@Composable
private fun BrowserContent(ui: BrowserUi, visible: Boolean) {
    val b = ui.b
    val web = b.view
    val bottom = ui.options.addressBottom
    val compact = ui.options.compact
    Column(Modifier.fillMaxSize()) {
        if (visible) {
            if (ui.finding) FindToolbar(ui)
            else if (b.atHome) HomeHeader(ui)
            else if (!bottom) AddressToolbar(ui)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (b.atHome && visible) BrowserHome(ui)
            if (web != null) key(web) {
                AndroidView(factory = { web }, modifier = Modifier.fillMaxSize().testTag("online-web"))
            }
            if (visible) b.error?.let { reason ->
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(26.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        BrowserGlyph(R.drawable.ic_online, Modifier.size(48.dp))
                        Spacer(Modifier.height(18.dp))
                        Text("无法打开网页", style = MaterialTheme.typography.titleLarge)
                        Text(OnlineNavigation.display(b.url), Modifier.padding(top = 8.dp))
                        Text(reason, Modifier.padding(vertical = 12.dp), textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = b::reloadOrStop) { Text("重新加载") }
                        TextButton(onClick = b::close) { Text("返回主页") }
                    }
                }
            }
            if (visible && !b.atHome && b.progress in 1..99) {
                LinearProgressIndicator(progress = { b.progress / 100f },
                    modifier = Modifier.align(if (bottom) Alignment.BottomCenter else Alignment.TopCenter)
                        .fillMaxWidth().height(2.dp))
            }
        }
        if (visible && !ui.finding) {
            if (!b.atHome && bottom) AddressToolbar(ui)
            if (b.atHome || !compact) BottomToolbar(ui)
        }
    }
}
