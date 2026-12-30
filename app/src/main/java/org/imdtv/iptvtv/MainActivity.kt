package org.imdtv.iptvtv

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import org.imdtv.iptvtv.ui.rootBack
import org.imdtv.iptvtv.ui.RootBack
import org.imdtv.iptvtv.ui.setContentAfterLogo
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import android.os.Bundle
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import org.imdtv.iptvtv.data.settings.AutoFrameRateMode
import org.imdtv.iptvtv.player.PlaybackContentKind
import org.imdtv.iptvtv.player.PlaybackPurpose
import kotlin.math.abs
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeOf
import org.imdtv.iptvtv.ui.theme.LocalGlassBackdrop
import org.imdtv.iptvtv.ui.theme.glassBackdrop
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import org.imdtv.iptvtv.ui.live.LocalSharedVideoLayout
import org.imdtv.iptvtv.ui.live.SharedVideoHost
import org.imdtv.iptvtv.ui.live.SharedVideoLayout
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.ui.AppViewModel
import org.imdtv.iptvtv.ui.PlayerScreen
import org.imdtv.iptvtv.ui.ProviderFormScreen
import org.imdtv.iptvtv.ui.Screen
import org.imdtv.iptvtv.ui.Tab
import org.imdtv.iptvtv.ui.TopNav
import org.imdtv.iptvtv.ui.live.LiveGuideScreen
import org.imdtv.iptvtv.ui.live.PlusGuideScreen
import org.imdtv.iptvtv.ui.retro.RetroMenuScreen
import org.imdtv.iptvtv.ui.retro.RetroGuideScreen
import org.imdtv.iptvtv.ui.xcube.XcubeCard
import org.imdtv.iptvtv.ui.xcube.bladeCard
import org.imdtv.iptvtv.ui.xcube.XcubeFrame
import org.imdtv.iptvtv.ui.xcube.XcubeLive
import org.imdtv.iptvtv.ui.xcube.XcubeVod
import org.imdtv.iptvtv.ui.xmb.XmbScreen
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.vod.VodDetailScreen
import org.imdtv.iptvtv.ui.vod.VodHomeScreen
import org.imdtv.iptvtv.ui.vod.VodViewModel
import org.imdtv.iptvtv.ui.settings.SettingsScreen
import org.imdtv.iptvtv.ui.settings.SettingsViewModel
import org.imdtv.iptvtv.work.CatalogueSyncWorker
import org.imdtv.iptvtv.data.settings.RemoteAction
import org.imdtv.iptvtv.data.settings.RemoteCapture
import org.imdtv.iptvtv.data.settings.RemoteKeyPresses
import org.imdtv.iptvtv.data.settings.activeRemoteButtons
import org.imdtv.iptvtv.data.settings.assignableKey

class MainActivity : ComponentActivity() {
    private var opening = org.imdtv.iptvtv.ui.Opening(false)
    private var openingSkipKey: Int? = null
    private var openingSkipTouch = false
    private companion object { var opened = false }
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(org.imdtv.iptvtv.ui.AppLanguage.wrap(newBase))
        org.imdtv.iptvtv.ui.namesLocale = resources.configuration.locales[0].let { if (it.language == "en") java.util.Locale.UK else it }
    }

    private val app: AppViewModel by viewModels()
    private val live: LiveViewModel by viewModels()
    private val vod: VodViewModel by viewModels()
    private val settingsVm: SettingsViewModel by viewModels()
    private val searchVm: org.imdtv.iptvtv.ui.search.SearchViewModel by viewModels()
    private val homeVm: org.imdtv.iptvtv.ui.home.HomeViewModel by viewModels()
    private val platformVm: org.imdtv.iptvtv.ui.vod.VodPlatformViewModel by viewModels()
    private val sportsVm: org.imdtv.iptvtv.ui.sports.SportsViewModel by viewModels()
    private var reminderSwitchJob: Job? = null
    private var remoteActionHandler: ((RemoteAction) -> Unit)? = null

    private fun remoteInputBlocked(): Boolean = !hasWindowFocus() ||
        !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
        org.imdtv.iptvtv.ui.PromptVisibility.modalCount > 0 ||
        org.imdtv.iptvtv.ui.PromptVisibility.reminderVisible ||
        org.imdtv.iptvtv.ui.PromptVisibility.textInputFocused ||
        (application as IptvApp).container.parental.request.value != null ||
        currentFocus?.onCheckIsTextEditor() == true ||
        androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (openingSkipKey == event.keyCode) {
            if (event.action == android.view.KeyEvent.ACTION_UP) openingSkipKey = null
            return true
        }
        if (opening.visible && (!event.isSystem || event.keyCode == android.view.KeyEvent.KEYCODE_BACK)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                openingSkipKey = event.keyCode
                opening.finish()
            }
            return true
        }
        // Drain only presses we accepted, including their release after opening a PIN prompt or changing tabs.
        if (RemoteKeyPresses.consume(event)) return true
        if (event.action != android.view.KeyEvent.ACTION_DOWN || event.repeatCount != 0 ||
            event.isCanceled || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed || remoteInputBlocked())
            return super.dispatchKeyEvent(event)
        val capture = RemoteCapture.listener
        if (capture != null) {
            if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                RemoteKeyPresses.accept(event)
                RemoteCapture.listener = null
                capture(-1)
                return true
            }
            if (!assignableKey(event.keyCode, app.settings.value.numberButtonsForChannels))
                return super.dispatchKeyEvent(event)
            RemoteKeyPresses.accept(event)
            RemoteCapture.listener = null
            capture(event.keyCode)
            return true
        }
        val action = activeRemoteButtons(app.settings.value)[event.keyCode]
        val handler = remoteActionHandler
        if (action != null && handler != null) {
            RemoteKeyPresses.accept(event)
            handler(action)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        org.imdtv.iptvtv.ui.AppLanguage.refresh(this)
        app.beforeSleepTimerStop = {
            live.suppressPreviewAfterSleepTimer()
            reminderSwitchJob?.cancel()
            reminderSwitchJob = null
            vod.clearSeriesPlayback()
        }
        app.onUserPlayback = live::resumeAfterUserAction
        app.beforeHomePlaybackStop = {
            reminderSwitchJob?.cancel()
            reminderSwitchJob = null
            live.stopForHome()
        }
        app.onSleepTimerBackground = {
            if (isTv(this) && !isFinishing && !isDestroyed) {
                // RecordingService keeps its own foreground service and wake lock, even during onStop().
                if (!moveTaskToBack(true)) {
                    startActivity(Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            }
        }
        vod.onPlayerTitleChanged = app::updatePlayerTitle
        lifecycleScope.launch {
            org.imdtv.iptvtv.ui.AppLanguage.pending.collect { tag ->
                if (tag != null) {
                    kotlinx.coroutines.delay(750)
                    org.imdtv.iptvtv.ui.AppLanguage.applyPending(this@MainActivity)
                }
            }
        }
        lifecycleScope.launch {
            app.stack.collect { stack ->
                val playerScreen = stack.lastOrNull() as? Screen.Player
                vod.setSeriesPlayerVisible(playerScreen != null && !playerScreen.live && playerScreen.recordingId == null && playerScreen.webRadioStation == null)
            }
        }
        // Phones and tablets (#60): Android 15 draws apps under the status bar, which sat over the top of every screen.
        // Full screen like a video app instead; a swipe from the edge shows the bars for a moment.
        if (!isTv(this)) runCatching { androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } }
        app.player.timeshiftDualAvailable = (application as IptvApp).container::timeshiftDualAvailable
        CatalogueSyncWorker.runOnLaunch(this)
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.collect { app.player.setTimeshiftSettings(it) }
        }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val container = (application as IptvApp).container
            // Refresh off the playback path; an unknown limit conservatively selects SINGLE.
            kotlinx.coroutines.flow.combine(container.providerRepository.activeProviderId,
                container.settings.settings.map {
                    it.timeshiftPreset != org.imdtv.iptvtv.data.settings.TimeshiftPreset.OFF &&
                        it.timeshiftConnectionMode == org.imdtv.iptvtv.data.settings.TimeshiftConnectionMode.AUTO
                }.distinctUntilChanged()) { id, enabled -> id.takeIf { enabled } }
                .distinctUntilChanged().collect { id -> if (id != null) container.refreshTimeshiftConnectionLimit(id) }
        }
        // Audio decoder (spec §4.4): the player rebuilds when idle, else from the next stream.
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.audioDecoder }.distinctUntilChanged()
                .collect { app.player.setAudioDecoder(it) }
        }
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.audioDelayMs to it.bufferSeconds }.distinctUntilChanged()
                .collect { (delay, buffer) -> app.player.audioDelayMs = delay; app.player.setBufferSeconds(buffer) }
        }
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { Triple(it.subtitlesOn, it.subtitleLanguage, it.liveSubtitlesOn) }.distinctUntilChanged()
                .collect { (on, language, live) -> app.player.setSubtitles(on, language, live) }
        }
        lifecycleScope.launch {
            (application as IptvApp).container.settings.settings.map { it.clock24h }.distinctUntilChanged()
                .collect { org.imdtv.iptvtv.ui.use24Hour = it }
        }
        opening = org.imdtv.iptvtv.ui.Opening(savedInstanceState == null && !opened)
        opened = true
        if (opening.playing) lifecycleScope.launch {
            val start = app.stack.first { it != listOf(Screen.Loading) }
            if (start.lastOrNull() is Screen.Player) opening.skip()
        }
        setContentAfterLogo(opening, prepare = {
            val start = app.stack.first { it != listOf(Screen.Loading) }
            if (start.lastOrNull() == Screen.Home) homeVm.prepareOpening(vod)
        }) {
            val themeId = app.settings.collectAsState().value.theme
            val themeColour = app.settings.collectAsState().value.themeColour
            val themeDark = app.settings.collectAsState().value.themeDark
            val density = androidx.compose.ui.platform.LocalDensity.current
            val conf = androidx.compose.ui.platform.LocalConfiguration.current
            val backdrop = if (themeId != ThemeId.LIQUID_GLASS) null else remember(conf.screenWidthDp, conf.screenHeightDp, themeColour, themeDark) {
                with(density) { glassBackdrop(this, androidx.compose.ui.geometry.Size(conf.screenWidthDp.dp.toPx(), conf.screenHeightDp.dp.toPx()), themeColour.liquid.map { org.imdtv.iptvtv.ui.theme.themeStop(it, themeDark) }, themeDark) }
            }
            // Every screen is a fixed 10-foot layout in dp: a box's larger system text size (font scale) made text overrun it
            // (guide hero over the timeline, user photo 2026-11-18), so text keeps its designed size.
            // The same goes for density: layouts are designed on a 960x540 dp canvas (1080p at 320 dpi); a box reporting a lower
            // dpi (ugoos SK4, issue #3) drew everything smaller and the guide stopped short of the right edge.
            val fit = minOf(conf.screenWidthDp / 960f, conf.screenHeightDp / 540f) * density.density
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(fit, 1f),
                LocalTheme provides remember(themeId, themeColour, themeDark) { themeOf(themeId, themeColour, themeDark) }, LocalGlassBackdrop provides backdrop,
                org.imdtv.iptvtv.ui.LocalShowNumbers provides app.settings.collectAsState().value.showChannelNumbers,
                org.imdtv.iptvtv.ui.LocalRailHoldJump provides app.settings.collectAsState().value.railHoldJump,
                org.imdtv.iptvtv.ui.LocalMarqueeEnabled provides app.settings.collectAsState().value.marqueeEnabled,
                org.imdtv.iptvtv.ui.LocalTitleScale provides app.settings.collectAsState().value.titleSize.scale,
                org.imdtv.iptvtv.ui.LocalVodTitleScale provides app.settings.collectAsState().value.vodTitleSize.scale) {
            val catchUp = app.settings.collectAsState().value.catchUpOn
            androidx.compose.runtime.SideEffect { org.imdtv.iptvtv.ui.catchUpOn = catchUp }
            MaterialTheme(colorScheme = darkColorScheme()) {
            // Celestial Glass and Liquid Glass: every TV Text in Inter (the website's font). Inside MaterialTheme, which
            // otherwise sets its own sans-serif text style over anything provided outside it.
            CompositionLocalProvider(androidx.tv.material3.LocalTextStyle provides androidx.tv.material3.LocalTextStyle.current.copy(
                fontFamily = if (org.imdtv.iptvtv.ui.theme.usesInter(themeId)) org.imdtv.iptvtv.ui.theme.Inter else androidx.tv.material3.LocalTextStyle.current.fontFamily)) {
                val stack by app.stack.collectAsState()
                val tab by app.tab.collectAsState()
                val grid by vod.gridCategory.collectAsState()
                val platformGrid by platformVm.gridKind.collectAsState()
                val top = stack.last()
                val settings by app.settings.collectAsState()
                val frameSession by app.player.frameRateSession.collectAsState()
                val catchUpPlaying = frameSession?.let { it.kind == PlaybackContentKind.CATCH_UP && !it.ended } == true
                val sharedFullScreen = top is Screen.Player && (top.live || top.catchUp) &&
                    top.recordingId == null && top.webRadioStation == null
                val sharedPreview = top == Screen.Live || top == Screen.Sports
                val sharedVideo = sharedPreview || sharedFullScreen
                val videoLayout = remember { SharedVideoLayout() }
                // Pings run only while shown and the app is in the foreground (collection stops below STARTED).
                val lastPing by remember(settings.showPing) { if (settings.showPing) org.imdtv.iptvtv.data.net.pings() else kotlinx.coroutines.flow.emptyFlow() }
                    .collectAsStateWithLifecycle(null)
                val pingMs = lastPing.takeIf { settings.showPing }
                val startChannel by app.startChannel.collectAsState()
                LaunchedEffect(startChannel) { startChannel?.let { live.startOn(it); app.startChannel.value = null } }
                val ordinaryNav = top == Screen.Apps || top == Screen.Home || top == Screen.Sports ||
                    (settings.theme != ThemeId.XCUBE_180 && settings.theme != ThemeId.CELESTIAL_RETRO && settings.theme != ThemeId.GAMESTATION &&
                        (top == Screen.Live || top == Screen.Vod || top == Screen.Search || top == Screen.Recordings || top is Screen.Settings))
                val topNavState = remember(top, tab, ordinaryNav) { org.imdtv.iptvtv.ui.TopNavState() }
                val alternativeMenuFocus = remember { FocusRequester() }
                val menuFocus = if (ordinaryNav) topNavState.selectedFocus else alternativeMenuFocus
                val homeEntry = remember { org.imdtv.iptvtv.ui.home.HomeFocusEntry() }
                val appsEntry = remember { org.imdtv.iptvtv.ui.AppsFocusEntry() }
                val screenFocus = remember { FocusRequester() }
                val reminderScope = androidx.compose.runtime.rememberCoroutineScope()
                val rootView = androidx.compose.ui.platform.LocalView.current
                val savedNativeFocus = remember { arrayOfNulls<android.view.View>(1) }
                var appsLauncherOpen by remember { mutableStateOf(false) }
                var appsFromPlayer by remember { mutableStateOf(false) }
                var webRadioOpen by remember { mutableStateOf(false) }
                var webRadioFromApps by remember { mutableStateOf(false) }
                var webRadioFromAppsScreen by remember { mutableStateOf(false) }
                var lastWebRadioStationId by remember { mutableStateOf<String?>(null) }
                val webRadioLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: java.util.Locale.getDefault()
                var webRadioCountry by remember {
                    mutableStateOf(org.imdtv.iptvtv.data.radio.prioritizedCountriesForLocale(webRadioLocale).firstOrNull()?.first.orEmpty())
                }
                var webRadioQuery by remember { mutableStateOf("") }
                var webRadioInterruptedChannel by remember { mutableStateOf<org.imdtv.iptvtv.data.db.ChannelEntity?>(null) }
                fun selectWebRadioStation(
                    next: org.imdtv.iptvtv.data.radio.WebRadioStation,
                    queue: List<org.imdtv.iptvtv.data.radio.WebRadioStation>,
                    currentList: List<org.imdtv.iptvtv.data.radio.WebRadioStation>,
                    source: org.imdtv.iptvtv.ui.RadioQueueSource,
                ) {
                    app.player.play(url = next.streamUrl, userAgent = "AstraFlow/1.0", vod = false, isRadio = true)
                    lastWebRadioStationId = next.id
                    app.updateWebRadioPlayer(next, queue, currentList, source)
                }
                fun closeWebRadio() {
                    if (webRadioFromApps) {
                        appsLauncherOpen = true
                        webRadioFromApps = false
                    }
                    if (webRadioFromAppsScreen) {
                        webRadioFromAppsScreen = false
                        topNavState.revealAndFocusTopNav()
                    }
                    webRadioOpen = false
                }
                fun returnFromWebRadioPlayer() {
                    webRadioOpen = true
                    if (!app.back()) {
                        webRadioOpen = false
                    }
                }
                LaunchedEffect(top, tab, webRadioOpen, appsLauncherOpen) {
                    if (top is Screen.Live && tab == Tab.LIVE && !webRadioOpen && !appsLauncherOpen && webRadioInterruptedChannel != null) {
                        val ch = webRadioInterruptedChannel
                        webRadioInterruptedChannel = null
                        live.resumeAfterUserAction()
                        if (ch != null) live.preview(ch, userInitiated = true)
                    }
                }
                var appsRestorePending by remember { mutableStateOf(false) }
                val appsButtonFocus = remember { FocusRequester() }
                val appsNativeFocus = remember { arrayOfNulls<android.view.View>(1) }
                LaunchedEffect(appsLauncherOpen, webRadioOpen) {
                    if (!appsLauncherOpen && !webRadioOpen && appsFromPlayer) {
                        appsFromPlayer = false
                    } else if (!appsLauncherOpen && !webRadioOpen && appsRestorePending) {
                        androidx.compose.runtime.withFrameNanos { }
                        appsRestorePending = false
                        val native = appsNativeFocus[0]
                        if (native?.isAttachedToWindow != true || !native.requestFocus()) {
                            if (!runCatching { screenFocus.restoreFocusedChild() }.getOrDefault(false))
                                runCatching { screenFocus.requestFocus() }
                        }
                        runCatching { appsButtonFocus.requestFocus() }
                    }
                }
                val reminderVisible = org.imdtv.iptvtv.ui.PromptVisibility.reminderVisible
                var menuFocused by remember { mutableStateOf(false) }
                var exitHint by remember { mutableStateOf(false) }
                LaunchedEffect(exitHint, menuFocused) {
                    if (!menuFocused) exitHint = false
                    if (exitHint) { delay(3_000); exitHint = false }
                }
                // The live guide with a channel playing (Retro: only inside its guide): where Back, hold Back and the timeout apply.
                val previewingId by live.previewingId.collectAsState()
                val inGuide = top == Screen.Live && tab == Tab.LIVE && (previewingId != null || catchUpPlaying) &&
                    (settings.theme != ThemeId.CELESTIAL_RETRO || live.retroGuideOpen)
                val guidePickerOpen by live.guidePickerOpen.collectAsState()
                val guideToFull = {
                    if (live.activeCatchUpChannel != null) app.playFullScreen(live.catchUpTitle, live = false)
                    else live.previewing?.let { playing ->
                        live.focused.value = playing; live.watched(playing)
                        app.playFullScreen(playing.displayName(live.strip.value), live = true)
                    }
                    Unit
                }
                val guideToMenu = { if (settings.theme == ThemeId.CELESTIAL_RETRO) live.retroGuideOpen = false else if (ordinaryNav) topNavState.revealAndFocusTopNav() else runCatching { menuFocus.requestFocus() }; Unit }
                // Uptime of the last key press, for the guide timeout; plain, so a key press doesn't recompose this screen.
                val lastKey = remember { longArrayOf(0) }
                // Hold Back: 1 = pressed, 2 = held (the other action done; its release must not also be a Back).
                val backHold = remember { IntArray(1) }
                LaunchedEffect(inGuide, settings.guideTimeoutMin, guidePickerOpen, reminderVisible, appsLauncherOpen, webRadioOpen) {
                    if (!inGuide || settings.guideTimeoutMin == 0 || guidePickerOpen || reminderVisible || appsLauncherOpen || webRadioOpen) return@LaunchedEffect
                    val timeout = settings.guideTimeoutMin * 60_000L
                    lastKey[0] = android.os.SystemClock.uptimeMillis()
                    while (true) {
                        val wait = lastKey[0] + timeout - android.os.SystemClock.uptimeMillis()
                        if (wait <= 0) { guideToFull(); break }
                        delay(wait)
                    }
                }
                BackHandler {
                    when {
                        webRadioOpen -> closeWebRadio()
                        appsLauncherOpen -> appsLauncherOpen = false
                        top == Screen.Home && reminderSwitchJob?.isActive == true -> {
                            reminderSwitchJob?.cancel()
                            reminderSwitchJob = null
                            live.stopForHome()
                            app.player.stop()
                        }
                        top is Screen.Player && top.webRadioStation != null -> returnFromWebRadioPlayer()
                        app.cancelMultiPick() -> Unit
                        // Back in the live guide opens the playing channel (menu focused keeps the usual Back).
                        inGuide && settings.backToFullScreen && !menuFocused -> guideToFull()
                        top is Screen.Platform && platformGrid != null -> platformVm.closeGrid()
                        top == Screen.Vod && grid != null && settings.theme != ThemeId.XCUBE_180 && settings.theme != ThemeId.GAMESTATION -> vod.closeCategory()
                        top == Screen.Live && live.retroGuideOpen && settings.theme == ThemeId.CELESTIAL_RETRO -> live.retroGuideOpen = false
                        ordinaryNav && !topNavState.expanded -> topNavState.revealAndFocusTopNav()
                        app.back() -> Unit
                        else -> when (rootBack(top, menuFocused, exitHint, settings.confirmExit)) {
                            RootBack.FOCUS_MENU -> if (ordinaryNav) topNavState.revealAndFocusTopNav() else runCatching { menuFocus.requestFocus() }
                            RootBack.SHOW_HINT -> exitHint = true
                            RootBack.EXIT -> finish()
                        }
                    }
                }
                val selectTab = { t: Tab ->
                    homeVm.resetFocusEntry()
                    if (t == Tab.MOVIES) vod.setKind(Kind.MOVIE)
                    if (t == Tab.SERIES) vod.setKind(Kind.SERIES)
                    if (t == Tab.LIVE) live.requestImmediateGuideStart()
                    app.selectTab(t)
                }
                androidx.compose.runtime.DisposableEffect(Unit) {
                    onDispose { remoteActionHandler = null }
                }
                androidx.compose.runtime.SideEffect {
                    remoteActionHandler = action@{ action ->
                        if (remoteInputBlocked() || top is Screen.Setup ||
                            top == Screen.MultiWatch) return@action
                        fun liveContext(): Boolean {
                            val current = app.stack.value.lastOrNull()
                            return current == Screen.Live || current is Screen.Player && current.live &&
                                current.recordingId == null && current.webRadioStation == null
                        }
                        fun navigate(target: Tab) {
                            if (target == Tab.RECORDINGS && !app.settings.value.recordingOn) return
                            reminderSwitchJob?.cancel(); reminderSwitchJob = null
                            appsLauncherOpen = false; appsFromPlayer = false; appsRestorePending = false
                            webRadioOpen = false; webRadioFromApps = false; webRadioFromAppsScreen = false
                            webRadioInterruptedChannel = null
                            live.cancelNumber()
                            if (target != Tab.SETTINGS) {
                                vod.clearSeriesPlayback()
                                if (target != Tab.LIVE || !liveContext()) {
                                    live.stopForHome()
                                    app.player.stop()
                                }
                            }
                            // The exact menu path also sets kind, Home focus and the immediate Live start.
                            selectTab(target)
                        }
                        when (action) {
                            RemoteAction.LAST_CHANNEL -> {
                                if (!liveContext()) navigate(Tab.LIVE)
                                val expected = app.stack.value
                                live.lastChannel { app.stack.value == expected &&
                                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && liveContext() }
                            }
                            RemoteAction.RECORD -> if (liveContext()) {
                                val expected = app.stack.value
                                live.recordFromRemote { app.stack.value == expected &&
                                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && liveContext() }
                            }
                            RemoteAction.LIVE_TV -> navigate(Tab.LIVE)
                            RemoteAction.HOME -> navigate(Tab.HOME)
                            RemoteAction.MOVIES -> navigate(Tab.MOVIES)
                            RemoteAction.SERIES -> navigate(Tab.SERIES)
                            RemoteAction.SEARCH -> navigate(Tab.SEARCH)
                            RemoteAction.RECORDINGS -> navigate(Tab.RECORDINGS)
                            RemoteAction.SETTINGS -> if (top !is Screen.Settings) navigate(Tab.SETTINGS)
                        }
                    }
                }
                val nav = @androidx.compose.runtime.Composable {
                    TopNav(if (top is Screen.Settings) Tab.SETTINGS else tab, onSelect = selectTab, Modifier.onFocusChanged { menuFocused = it.hasFocus }, menuFocus,
                        onDown = if (top == Screen.Home) ({ homeEntry.requestFocus() }) else if (top == Screen.Apps) ({ appsEntry.requestFocus() }) else null,
                        showClock = settings.showDateTime,
                        showDate = settings.showDate, pingMs = pingMs,
                        tabs = org.imdtv.iptvtv.ui.visibleTabs(settings.recordingOn, settings.sportsTab)
                            .let { tabs -> listOf(Tab.SEARCH) + tabs.filterNot { it == Tab.SEARCH } })
                }
                val themeId = LocalTheme.current.id
                // A channel from search: its category becomes the guide's, so zapping and Back behave as from the guide.
                val searchChannel = { ch: org.imdtv.iptvtv.data.db.ChannelEntity ->
                        live.clearSportsRow()
                    reminderSwitchJob?.cancel()
                    reminderSwitchJob = reminderScope.launch {
                        live.switchToReminderChannel(ch.id, leavePlayer = {
                            while (app.stack.value.last() is Screen.Player && app.leavePlayer()) Unit
                            app.leaveMulti()
                            selectTab(Tab.LIVE)
                        }, onReady = { ready ->
                            if (app.stack.value.last() == Screen.Live)
                                app.playFullScreen(ready.displayName(live.strip.value), live = true)
                        })
                    }
                }
                // Recording switched off while its tab is open: back to Live.
                LaunchedEffect(settings.recordingOn) { if (!settings.recordingOn && tab == Tab.RECORDINGS) selectTab(Tab.LIVE) }
                LaunchedEffect(settings.sportsTab) { if (!settings.sportsTab && tab == Tab.SPORTS) selectTab(Tab.LIVE) }
                val retroMenu = @androidx.compose.runtime.Composable { t: Tab ->
                    RetroMenuScreen(t, live, vod, selectTab,
                        recordings = if (settings.recordingOn) { { org.imdtv.iptvtv.recording.RecordingsScreen(null, app::playRecording, textColor = LocalTheme.current.colors.panel) } } else null,
                        onLiveCategory = { e -> live.select(e); live.retroGuideOpen = true },
                        onVodCategory = { c -> vod.gridCategory.value = c },
                        menuFocus = menuFocus, onMenuFocused = { menuFocused = it },
                        search = { org.imdtv.iptvtv.ui.search.SearchScreen(searchVm, {}, searchChannel, app::open, live = live, lists = true, textColor = LocalTheme.current.colors.panel) })
                }
                Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
                    lastKey[0] = android.os.SystemClock.uptimeMillis()
                    if (reminderVisible || appsLauncherOpen || webRadioOpen) return@onPreviewKeyEvent false
                    if (e.key != Key.Back) return@onPreviewKeyEvent false
                    when {
                        e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 -> { backHold[0] = 1; false }
                        e.type == KeyEventType.KeyDown -> {
                            if (backHold[0] == 1 && settings.holdBackOther && inGuide && !menuFocused) {
                                backHold[0] = 2
                                if (settings.backToFullScreen) guideToMenu() else guideToFull()
                            }
                            backHold[0] == 2
                        }
                        else -> (backHold[0] == 2).also { backHold[0] = 0 }
                    }
                }) {
                    // A catch-up programme picked in a guide menu opens with the movie controls (pause, seek).
                    androidx.compose.runtime.LaunchedEffect(live) { live.openCatchUp.collect { if (!live.sleepTimerStopped.value) app.playFullScreen(it, live = false) } }
                    androidx.compose.runtime.LaunchedEffect(live) { live.multiWatch.collect(app::addToMulti) }
                    app.resumeLive = { live.focused.value?.let(live::preview) }
                    val liveNavigationScope = androidx.compose.runtime.rememberCoroutineScope()
                    val full: (org.imdtv.iptvtv.data.db.ChannelEntity) -> Unit = { ch ->
                        reminderSwitchJob?.cancel()
                        live.clearHomeLiveRow()
                        live.clearSportsRow()
                        if (!app.takeMultiPick(ch)) {
                            if (live.activeCatchUpChannel?.id == ch.id) {
                                app.playFullScreen(live.catchUpTitle, live = false)
                            } else {
                                liveNavigationScope.launch {
                                    if (!live.isActivelyPlayingChannel(ch)) live.preview(ch, userInitiated = true)
                                    live.watched(ch)
                                    app.playFullScreen(ch.displayName(live.strip.value), live = true)
                                }
                            }
                        }
                    }
                    val sportsFull: (org.imdtv.iptvtv.data.db.ChannelEntity, org.imdtv.iptvtv.data.sports.Game?, org.imdtv.iptvtv.ui.sports.SportsRowContext?) -> Unit = { ch, game, row ->
                        live.clearHomeLiveRow()
                        live.clearSportsRow()
                        if (!app.takeMultiPick(ch)) {
                            reminderSwitchJob?.cancel()
                            val origin = app.stack.value
                            val fromHome = origin.lastOrNull() == Screen.Home ||
                                (origin.lastOrNull() as? Screen.SportsMatch)?.fromHome == true
                            reminderSwitchJob = reminderScope.launch {
                                var handedOff = false
                                live.startSportsChannel(ch, game, waitForReady = !fromHome,
                                    canContinue = { handedOff || app.stack.value == origin }) { ready ->
                                    handedOff = true
                                    live.activateSportsRow(row)
                                    app.playFullScreen(ready.displayName(live.strip.value), live = true)
                                }
                            }
                        }
                    }
                    val multiWatchHost = @androidx.compose.runtime.Composable {
                        val channels by app.multiChannels.collectAsState()
                        org.imdtv.iptvtv.ui.MultiWatchScreen(
                            channels, live, settings.multiPip, onPip = app::setMultiPip,
                            onMain = app::makeMultiMain,
                            onFull = { ch -> app.leaveMulti(); searchChannel(ch) },
                            onRemove = app::removeFromMulti,
                            onAdd = app::pickForMulti,
                        )
                    }
                    val homeLive: (org.imdtv.iptvtv.data.db.ChannelEntity, List<org.imdtv.iptvtv.data.db.ChannelEntity>) -> Unit = { ch, row ->
                        reminderSwitchJob?.cancel()
                        val origin = app.stack.value
                        reminderSwitchJob = reminderScope.launch {
                            var handedOff = false
                            live.startHomeLiveChannel(ch, row, canContinue = { handedOff || app.stack.value == origin }) { ready ->
                                handedOff = true
                                app.playFullScreen(ready.displayName(live.strip.value), live = true)
                            }
                        }
                    }
                    val screens = @androidx.compose.runtime.Composable { card: XcubeCard? ->
                    when (top) {
                        Screen.Home -> org.imdtv.iptvtv.ui.home.HomeScreen(homeVm, vod, nav, homeEntry, menuFocus, navHasFocus = menuFocused, logoSources = settings.logoOrder,
                            onOpen = app::open,
                            onLive = homeLive,
                            favouriteIds = live.favouriteIds.collectAsState().value, onToggleFavourite = live::toggleFavourite,
                            onSportLive = { ch, game ->
                                sportsFull(ch, game, null)
                            },
                            onMatch = app::openMatch, onPlatform = app::openPlatform)
                        is Screen.Platform -> org.imdtv.iptvtv.ui.vod.VodPlatformScreen(platformVm, top.platform, app::open)
                        Screen.Apps -> org.imdtv.iptvtv.ui.AppsScreen(nav, appsEntry, settings.pinnedAppPackages,
                            onTogglePin = { packageName -> settingsVm.update { current ->
                                current.copy(pinnedAppPackages = if (packageName in current.pinnedAppPackages)
                                    current.pinnedAppPackages - packageName else current.pinnedAppPackages + packageName)
                            } },
                            onOpenWebRadio = { webRadioFromAppsScreen = true; webRadioOpen = true })
                        Screen.Loading -> Unit
                        is Screen.Setup -> Box(Modifier.fillMaxSize().background(LocalTheme.current.colors.vodBg)) { ProviderFormScreen(app, top.editId) }
                        is Screen.Settings -> SettingsScreen(settingsVm, onAddPlaylist = app::addPlaylist, onEditPlaylist = app::editPlaylist,
                            onDeletePlaylist = app::deletePlaylist, onUsePlaylist = { live.resetForPlaylistSwitch(); app.usePlaylist(it) }, initialGroup = top.group, nav = if (ordinaryNav) nav else null)
                        Screen.Live, Screen.Vod -> if (themeId == ThemeId.GAMESTATION) {
                            XmbScreen(live, vod, full, app::open, app::openSettings, menuFocus, { menuFocused = it }, searchVm, searchChannel, app::playRecording, onHome = { selectTab(Tab.HOME) })
                        } else if (top == Screen.Live) when (themeId) {
                            ThemeId.CELESTIAL_PLUS -> PlusGuideScreen(live, nav, full, pingMs)
                            ThemeId.CELESTIAL_RETRO -> if (live.retroGuideOpen) RetroGuideScreen(live, full) else retroMenu(Tab.LIVE)
                            else -> if (card != null) XcubeLive(live, card, full) else LiveGuideScreen(live, nav, full, menuFocus, onSearchWatch = searchChannel)
                        }
                        else when {
                            card != null -> XcubeVod(vod, card, app::open, onUsePlaylist = { live.usePlaylistAt(it.providerId, null) })
                            themeId == ThemeId.CELESTIAL_RETRO && grid == null -> retroMenu(tab)
                            else -> VodHomeScreen(vod, nav, onOpen = app::open, twoRows = settings.vodTwoRows, onUsePlaylist = { live.usePlaylistAt(it.providerId, null) })
                        }
                        Screen.Search -> when {
                            card != null -> org.imdtv.iptvtv.ui.search.SearchScreen(searchVm, {}, searchChannel, app::open, live = live, lists = true,
                                fieldModifier = { typing -> Modifier.bladeCard(card, typing) }, openKeyboard = false)
                            themeId == ThemeId.CELESTIAL_RETRO -> retroMenu(Tab.SEARCH)
                            else -> org.imdtv.iptvtv.ui.search.SearchScreen(searchVm, nav, searchChannel, app::open, live = live)
                        }
                        Screen.Recordings -> when {
                            card != null -> org.imdtv.iptvtv.recording.RecordingsScreen(null, app::playRecording, Modifier.bladeCard(card))
                            themeId == ThemeId.CELESTIAL_RETRO -> retroMenu(Tab.RECORDINGS)
                            else -> org.imdtv.iptvtv.recording.RecordingsScreen(nav, app::playRecording)
                        }
                        // SportsHub (#26): one Glass layout for every theme for now; full size where the theme has no top nav.
                        Screen.Sports -> org.imdtv.iptvtv.ui.sports.SportsScreen(sportsVm, live, nav, { ch, row -> sportsVm.returning = true; sportsFull(ch, live.explicitSportsGame.value?.takeIf { it.first == ch.id || it.first == ch.mergedInto }?.second, row) }, { g -> sportsVm.returning = true; app.openMatch(g) })
                        is Screen.SportsMatch -> org.imdtv.iptvtv.ui.sports.MatchScreen(sportsVm, live, top.game) { ch, game ->
                            sportsFull(ch, game, null)
                        }
                        Screen.MultiWatch -> multiWatchHost()
                        is Screen.Detail -> VodDetailScreen(vod, top.item, onPlay = { url, title, episode, startMs ->
                            val external = settings.externalPlayer && (org.imdtv.iptvtv.player.canOpenExternally(url) ||
                                url.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY) || org.imdtv.iptvtv.data.source.isStalkerLink(url))
                            live.resumeAfterUserAction()
                            vod.play(url, top.item, episode, startMs,
                                external = title.takeIf { external })
                            if (!external) app.playFullScreen(title, live = false)
                        }, onOpen = app::open)
                        // keyed: live → catch-up (Restart) swaps one Player for another here, and PlayerScreen's live-only state calls must not be reused
                        is Screen.Player -> androidx.compose.runtime.key(stack.size, top.live, top.recordingId, if (top.webRadioStation != null) "webradio-session" else null) { PlayerScreen(app.player, top.title, live.takeIf { top.live }, onGuide = { if (top.webRadioStation != null) returnFromWebRadioPlayer() else app.back() }, showClock = settings.playerClock == org.imdtv.iptvtv.data.settings.PlayerClock.ALL ||
                            settings.playerClock == org.imdtv.iptvtv.data.settings.PlayerClock.LIVE && top.live, aspect = settings.videoAspect,
                            onBackToLive = if (top.catchUp && live.activeCatchUpChannel != null) ({
                                live.backToLive()?.let { ch -> app.replacePlayerWithLive(live.displayName(ch)) }
                            }) else null,
                            recordingId = top.recordingId, webRadioStation = top.webRadioStation, onRecordingProgress = app::saveRecordingProgress,
                            webRadioQueue = top.webRadioQueue, webRadioCurrentList = top.webRadioCurrentList,
                            webRadioQueueSource = top.webRadioQueueSource, onWebRadioSelect = ::selectWebRadioStation,
                            currentSettings = settings, updateSettings = settingsVm::update,
                            onOpenApps = { appsFromPlayer = true; appsLauncherOpen = true },
                            externalOverlayOpen = appsLauncherOpen || webRadioOpen, sharedVideo = sharedFullScreen,
                            sleepTimer = app.sleepTimer.collectAsState().value,
                            onSleepTimerCancel = app::cancelSleepTimer, onSleepTimerMinutes = app::setSleepTimerMinutes,
                            onSleepTimerEndOfProgram = app::setSleepTimerEndOfProgram,
                            // Plus, Retro and Gamestation show their categories with the guide already.
                            onCategories = { if (themeId == ThemeId.ASTRA_AUTUMN || themeId == ThemeId.ASTRA_SAGE || themeId == ThemeId.ASTRA_CINEMA || themeId == ThemeId.CELESTIAL_GLASS || themeId == ThemeId.LIQUID_GLASS || themeId == ThemeId.XCUBE_180) live.openRail = true; app.back() },
                            onSettings = { app.openSettings(org.imdtv.iptvtv.ui.settings.SettingsGroup.PLAYLISTS) }, vod = vod.takeIf { !top.live && top.recordingId == null && top.webRadioStation == null }) }
                    }
                    }
                    // Xcube 180: Live, Movies, Series and Settings are blades inside one frame (spec §6A.7).
                    if (sharedVideo) SharedVideoHost(app.player, videoLayout, sharedFullScreen, settings.videoAspect)
                    CompositionLocalProvider(org.imdtv.iptvtv.ui.LocalTopNavState provides topNavState.takeIf { ordinaryNav }, LocalSharedVideoLayout provides videoLayout.takeIf { sharedVideo }) {
                    Box(Modifier.fillMaxSize().focusRequester(screenFocus).focusGroup().graphicsLayer {
                        // Preview clears its rectangle in this UI layer; masks, text and menus stay above video.
                        compositingStrategy = if (sharedPreview) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    }) {
                    if (themeId == ThemeId.XCUBE_180 && (top == Screen.Live || top == Screen.Vod || top == Screen.Search || top == Screen.Recordings || top is Screen.Settings)) {
                        XcubeFrame(if (top is Screen.Settings) Tab.SETTINGS else tab, onBlade = selectTab, cardFocus = menuFocus,
                            onCardFocused = { menuFocused = it }, tabs = org.imdtv.iptvtv.ui.visibleTabs(settings.recordingOn)) { card -> screens(card) }
                    } else screens(null)
                    }
                    }
                    // Connection questions and recording notices, over every screen.
                    org.imdtv.iptvtv.recording.PromptHost((application as IptvApp).container.recordings) {
                        if ((app.stack.value.last() as? Screen.Player)?.live == true) app.back()
                    }
                    org.imdtv.iptvtv.ui.live.NumberEntryBox(live)
                    org.imdtv.iptvtv.ui.live.ReminderPrompt(live,
                        Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
                        saveFocus = {
                            savedNativeFocus[0] = rootView.findFocus()?.takeIf { it !== rootView }
                            runCatching { screenFocus.saveFocusedChild() }
                        },
                        restoreFocus = {
                            val native = savedNativeFocus[0]
                            if (native?.isAttachedToWindow != true || !native.requestFocus()) {
                                if (!runCatching { screenFocus.restoreFocusedChild() }.getOrDefault(false))
                                    runCatching { screenFocus.requestFocus() }
                            }
                        },
                        onWatch = { channelId ->
                            reminderSwitchJob?.cancel()
                            reminderSwitchJob = reminderScope.launch {
                                live.switchToReminderChannel(channelId, leavePlayer = {
                                    while (app.stack.value.last() is Screen.Player && app.leavePlayer()) Unit
                                    app.leaveMulti()
                                    selectTab(Tab.LIVE)
                                }, onReady = { ch ->
                                    if (app.stack.value.last() == Screen.Live)
                                        app.playFullScreen(ch.displayName(live.strip.value), live = true)
                                })
                            }
                        })
                    val updates = (application as IptvApp).container
                    LaunchedEffect(Unit) {
                        kotlinx.coroutines.withTimeoutOrNull(20_000) { updates.updater.checkWhatsNew() }
                        kotlinx.coroutines.withTimeoutOrNull(20_000) { updates.updater.check() }
                    }
                    org.imdtv.iptvtv.data.update.UpdatePrompt(updates.updater, updates.background)
                    org.imdtv.iptvtv.data.update.WhatsNewPrompt(updates.updater)
                    LaunchedEffect(settings.sportsReminders, settings.sportsTeams, settings.sportsLeagues) {
                        sportsVm.dueGame.value = null
                        if (settings.sportsReminders) sportsVm.watchReminders()
                    }
                    org.imdtv.iptvtv.ui.sports.GameReminderPrompt(sportsVm, live, onWatch = { ch ->
                        while (app.stack.value.last() is Screen.Player && app.back()) Unit
                        selectTab(Tab.LIVE); searchChannel(ch)
                    }, onMatch = app::openMatch)
                    org.imdtv.iptvtv.ui.settings.PairingPrompt((application as IptvApp).container.sync)
                    org.imdtv.iptvtv.ui.ParentalPrompt((application as IptvApp).container.parental, settings)
                    if (appsLauncherOpen) org.imdtv.iptvtv.ui.AppsLauncherDialog(
                        pinnedAppPackages = settings.pinnedAppPackages,
                        onTogglePin = { packageName ->
                            settingsVm.update { current ->
                                current.copy(pinnedAppPackages = if (packageName in current.pinnedAppPackages)
                                    current.pinnedAppPackages - packageName else current.pinnedAppPackages + packageName)
                            }
                        },
                        onDismiss = { appsLauncherOpen = false },
                        onOpenWebRadio = { webRadioFromApps = true; webRadioOpen = true; appsLauncherOpen = false },
                    )
                    if (webRadioOpen) org.imdtv.iptvtv.ui.WebRadioOverlay(
                        client = updates.webRadio,
                        settings = settings,
                        updateSettings = settingsVm::update,
                        selectedCountry = webRadioCountry,
                        onSelectCountry = { webRadioCountry = it },
                        searchQuery = webRadioQuery,
                        onSearchQueryChange = { webRadioQuery = it },
                        initialFocusStationId = lastWebRadioStationId,
                        onDismiss = ::closeWebRadio,
                        onPlay = { station, queue, currentList, source ->
                            reminderSwitchJob?.cancel()
                            vod.clearSeriesPlayback()
                            if (webRadioInterruptedChannel == null) {
                                webRadioInterruptedChannel = live.focused.value
                            }
                            live.suppressPreviewAfterSleepTimer()
                            app.player.play(url = station.streamUrl, userAgent = "AstraFlow/1.0", vod = false, isRadio = true)
                            appsRestorePending = false
                            lastWebRadioStationId = station.id
                            webRadioOpen = false
                            app.playWebRadio(station, queue, currentList, source)
                        },
                    )
                    if (exitHint) org.imdtv.iptvtv.ui.InfoBar(
                        buildAnnotatedString {
                            val hint = androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_exit_hint, "\u0000")
                            val at = hint.indexOf('\u0000')
                            append(hint.substring(0, at))
                            withStyle(SpanStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold)) { append("↩") }
                            append(hint.substring(at + 1))
                        },
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp),
                    )
                }
            }
            }
            }
        }
    }

    private var frameRateJob: Job? = null
    private var requestedDisplayMode = 0

    private fun observeFrameRate() {
        frameRateJob?.cancel()
        val player = app.player
        frameRateJob = lifecycleScope.launch {
            combine(app.stack, app.settings, player.playbackOwner, player.frameRateSession) {
                    stack, settings, owner, session ->
                session?.takeIf {
                    (stack.lastOrNull() is Screen.Player || stack.lastOrNull() == Screen.Live &&
                        it.kind != PlaybackContentKind.VOD) && owner?.purpose == PlaybackPurpose.NORMAL &&
                        !it.ended && when (settings.autoFrameRateMode) {
                            AutoFrameRateMode.OFF -> false
                            AutoFrameRateMode.VOD_ONLY -> it.kind == PlaybackContentKind.VOD
                            AutoFrameRateMode.ALL -> true
                        }
                } to (stack.lastOrNull() is Screen.Player)
            }.distinctUntilChanged().collectLatest { (session, fullScreen) ->
                if (session == null) {
                    requestDisplayMode(0)
                    return@collectLatest
                }
                // Guide return retains the running session's HDMI mode; it must not reset or initiate a switch.
                if (!fullScreen) return@collectLatest
                // Keep the previous request while a replacement stream produces its first stable format.
                val fps = session.fps ?: return@collectLatest
                if (!session.rendered) return@collectLatest
                delay(session.stableSinceMs + 2_000L - SystemClock.elapsedRealtime())
                val display = window.decorView.display ?: return@collectLatest
                val current = display.mode
                fun deviation(rate: Float) = minOf(abs(rate - fps), abs(rate - 2 * fps))
                // Accept fractional broadcast rates on their nominal integer modes (e.g. 59.94 / 60).
                val target = if (deviation(current.refreshRate) <= current.refreshRate * 0.0011) current
                    else display.supportedModes.filter {
                        it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
                    }.minByOrNull { deviation(it.refreshRate) } ?: return@collectLatest
                if (target.modeId != current.modeId || requestedDisplayMode != 0) requestDisplayMode(target.modeId)
            }
        }
    }

    private fun requestDisplayMode(id: Int) {
        if (id == requestedDisplayMode) return
        val attributes = window.attributes
        if (id != 0 || attributes.preferredDisplayModeId == requestedDisplayMode) {
            attributes.preferredDisplayModeId = id
            window.attributes = attributes
        }
        requestedDisplayMode = id
    }

    override fun onStop() {
        opening.skip()
        RemoteCapture.listener?.let { cancel -> RemoteCapture.listener = null; cancel(-1) }
        RemoteKeyPresses.clear()
        app.cancelSleepTimer()
        frameRateJob?.cancel()
        requestDisplayMode(0)
        (application as IptvApp).container.let { it.sync.onBackground(it.saveProgressForSync()) }
        super.onStop()
        // Release only playback; RecordingService owns recording connections and locks independently.
        live.onAppBackground()
        app.player.toBackground()
        (application as IptvApp).container.parental.relock() // "Until the app closes"
    }

    // The app chooser only pauses us. Restore the stream immediately when it is cancelled.
    override fun onResume() {
        super.onResume()
        if (app.stack.value.lastOrNull() != Screen.MultiWatch) {
            val screens = app.stack.value
            app.player.toForeground(
                allowLive = screens.any { it == Screen.Live || it is Screen.Player },
                allowVod = screens.any { it is Screen.Player })
        }
        observeFrameRate()
    }

    override fun onStart() {
        super.onStart()
        live.onAppForeground()
        (application as IptvApp).container.sync.onForeground()
        org.imdtv.iptvtv.work.EpgRefreshWorker.runOverdue(this)
    }

    override fun onDestroy() {
        live.onAppBackground()
        app.player.toBackground()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (openingSkipTouch) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) openingSkipTouch = false
            return true
        }
        if (opening.visible) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                openingSkipTouch = true
                opening.finish()
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }
}

internal fun isTv(c: android.content.Context) =
    (c.getSystemService(android.content.Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION

