package org.imdtv.iptvtv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import org.imdtv.iptvtv.ui.vod.VodViewModel
import org.imdtv.iptvtv.ui.vod.SeriesOverlayState
import org.imdtv.iptvtv.ui.vod.NextEpisodePrompt
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.ui.live.SportsZapInfo
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.ThemeColors
import org.imdtv.iptvtv.ui.theme.themeBackground
import org.imdtv.iptvtv.ui.theme.glass
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.subtitles.*
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import org.imdtv.iptvtv.data.settings.delta
import org.imdtv.iptvtv.ui.hasCatchUp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import org.imdtv.iptvtv.data.settings.VideoAspect
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.AutoFrameRateMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.radio.WebRadioStation
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.player.PlayerManager
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.live.LiveOverlay
import org.imdtv.iptvtv.ui.live.LiveChannelListOverlay
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.live.TimeshiftOnlyOverlay

private val OK = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

private enum class LiveOverlayMode { HIDDEN, NORMAL_OSD, TIMESHIFT_ONLY, INFO_READ_OSD, CHANNEL_LIST }

/** Full-screen playback. Live ([liveVm] set) adds the info overlay and Up/Down (or Left/Right) zapping. */
@Composable
fun PlayerScreen(player: PlayerManager, title: String, liveVm: LiveViewModel? = null, onGuide: () -> Unit = {}, showClock: Boolean = false,
                 onBackToLive: (() -> Unit)? = null,
                 aspect: VideoAspect = VideoAspect.AUTO, onCategories: () -> Unit = onGuide, onSettings: () -> Unit = {}, vod: VodViewModel? = null,
                 webRadioStation: org.imdtv.iptvtv.data.radio.WebRadioStation? = null,
                 webRadioQueue: List<WebRadioStation> = emptyList(),
                 webRadioCurrentList: List<WebRadioStation> = emptyList(),
                 webRadioQueueSource: RadioQueueSource = RadioQueueSource.CURRENT,
                 onWebRadioSelect: (WebRadioStation, List<WebRadioStation>, List<WebRadioStation>, RadioQueueSource) -> Unit = { _, _, _, _ -> },
                 recordingId: Long? = null, onRecordingProgress: (Long, Long, Long) -> Unit = { _, _, _ -> },
                 sleepTimer: SleepTimerState = SleepTimerState(), onSleepTimerCancel: () -> Unit = {},
                 onSleepTimerMinutes: (Int) -> Unit = {},
                 onSleepTimerEndOfProgram: (org.imdtv.iptvtv.data.repo.GuideProgramme) -> Unit = {},
                 currentSettings: AppSettings, updateSettings: ((AppSettings) -> AppSettings) -> Unit,
                 onOpenApps: () -> Unit = {}, externalOverlayOpen: Boolean = false, sharedVideo: Boolean = false) {
    val live = liveVm != null
    val radioMode = !live && webRadioStation != null
    val radioQueue = remember(webRadioQueue) { webRadioQueue.distinctBy { it.id } }
    val radioIndex = radioQueue.indexOfFirst { it.id == webRadioStation?.id }
    var radioListOpen by remember { mutableStateOf(false) }
    var radioTab by remember { mutableStateOf(webRadioQueueSource) }
    val radioKeys = remember { FocusRequester() }
    val radioHeldKeys = remember { mutableSetOf<Int>() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val exoPlayer = player.player
    val reportRecordingProgress by androidx.compose.runtime.rememberUpdatedState(onRecordingProgress)
    LaunchedEffect(recordingId) {
        val id = recordingId ?: return@LaunchedEffect
        while (true) {
            delay(15_000)
            reportRecordingProgress(id, player.player.currentPosition, player.player.duration)
        }
    }
    DisposableEffect(recordingId, exoPlayer) {
        val id = recordingId
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && id != null)
                    reportRecordingProgress(id, exoPlayer.currentPosition, exoPlayer.duration)
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }
    val searchContext by player.subtitleSearchContext.collectAsState()
    var onlineOpen by remember { mutableStateOf(false) }
    var sleepOpen by remember { mutableStateOf(false) }
    var settingsButton by remember { mutableStateOf<android.widget.ImageButton?>(null) }
    var subtitleButton by remember { mutableStateOf<android.widget.ImageButton?>(null) }
    var hasSelectedSubtitle by remember { mutableStateOf(false) }
    var vodSettingsOpen by remember { mutableStateOf(false) }
    var vodAudioDelayOpen by remember { mutableStateOf(false) }
    var vodAudioTrackOpen by remember { mutableStateOf(false) }
    var returnSettingsFocus by remember { mutableStateOf(false) }
    val stremioPlayback = vod?.stremioPlayback?.collectAsState()?.value
    val sourcePlayingUrl by player.playingUrl.collectAsState()
    val sourceOwner by player.playbackOwner.collectAsState()
    val hasStremioPlayback = stremioPlayback != null && sourcePlayingUrl == stremioPlayback.streamUrl &&
        sourceOwner?.providerId == stremioPlayback.item.providerId &&
        sourceOwner?.purpose == org.imdtv.iptvtv.player.PlaybackPurpose.NORMAL
    var sourceButton by remember { mutableStateOf<android.widget.ImageButton?>(null) }
    var vodSourceOpen by remember { mutableStateOf(false) }
    var sourceLoading by remember { mutableStateOf(false) }
    var sourceLinks by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var returnSourceFocus by remember { mutableStateOf(false) }
    val sourceTitle = stringResource(R.string.vod_switch_source)
    fun closeSources() { returnSourceFocus = true; vodSourceOpen = false }
    LaunchedEffect(vodSourceOpen, stremioPlayback?.generation, hasStremioPlayback) {
        if (!vodSourceOpen) return@LaunchedEffect
        val generation = stremioPlayback?.generation
        if (!hasStremioPlayback || generation == null) { closeSources(); return@LaunchedEffect }
        sourceLoading = true
        sourceLinks = emptyList()
        val links = vod?.activeSourceChoices(generation).orEmpty()
        sourceLoading = false
        if (links.none { it.second != stremioPlayback.streamUrl }) {
            android.widget.Toast.makeText(context, R.string.vod_no_other_sources, android.widget.Toast.LENGTH_SHORT).show()
            closeSources()
        } else sourceLinks = links
    }
    val vodMenuOpen = vodSettingsOpen || vodAudioDelayOpen || vodAudioTrackOpen || vodSourceOpen
    val radioInputBlocked = externalOverlayOpen || onlineOpen || sleepOpen || vodMenuOpen ||
        PromptVisibility.reminderVisible || PromptVisibility.modalCount > 0
    LaunchedEffect(radioMode, radioListOpen, radioInputBlocked) {
        if (radioInputBlocked) radioHeldKeys.clear()
        if (radioMode && !radioListOpen && !radioInputBlocked) {
            withFrameNanos { }
            radioKeys.requestFocus()
        }
    }
    BackHandler(enabled = radioMode && radioListOpen && !radioInputBlocked) { radioListOpen = false }
    var playbackSpeed by remember(exoPlayer) { mutableStateOf(exoPlayer.playbackParameters.speed) }
    var audioTracks by remember(exoPlayer) { mutableStateOf(player.audioTrackOptions()) }
    DisposableEffect(exoPlayer) {
        hasSelectedSubtitle = exoPlayer.currentTracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.isSelected }
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                audioTracks = player.audioTrackOptions()
                hasSelectedSubtitle = tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT && it.isSelected }
            }
            override fun onPlaybackParametersChanged(parameters: androidx.media3.common.PlaybackParameters) {
                playbackSpeed = parameters.speed
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }
    var returnSleepFocus by remember { mutableStateOf(false) }
    var sleepButton by remember { mutableStateOf<android.widget.ImageButton?>(null) }
    val sleepLabel = sleepTimerLabel(sleepTimer)
    DisposableEffect(player, vod, onlineOpen, sleepOpen, vodMenuOpen) {
        player.seriesPromptsBlocked = onlineOpen || sleepOpen || vodMenuOpen
        vod?.setDialogOpen(onlineOpen || sleepOpen || vodMenuOpen)
        onDispose { player.seriesPromptsBlocked = false; vod?.setDialogOpen(false) }
    }
    var returnOnlineFocus by remember { mutableStateOf(false) }
    var controller by remember { mutableStateOf<PlayerView?>(null) }
    var onlineButton by remember { mutableStateOf<android.widget.ImageButton?>(null) }
    val onlineSubtitle by player.onlineSubtitle.collectAsState()
    val series = vod?.seriesOverlayState?.collectAsState()?.value ?: SeriesOverlayState()
    var controlsVisible by remember { mutableStateOf(false) }
    val playbackSession by player.frameRateSession.collectAsState()
    val backToLiveVisible = controlsVisible &&
        playbackSession?.kind == org.imdtv.iptvtv.player.PlaybackContentKind.CATCH_UP &&
        playbackSession?.ended == false && onBackToLive != null
    val backToLiveFocus = remember { FocusRequester() }
    var backToLiveFocused by remember { mutableStateOf(false) }
    var backToLiveReturnFocus by remember { mutableStateOf<android.view.View?>(null) }
    LaunchedEffect(backToLiveVisible) {
        if (!backToLiveVisible && backToLiveFocused) {
            backToLiveFocused = false
            if (!onlineOpen && !sleepOpen && !vodMenuOpen && !externalOverlayOpen && !PromptVisibility.reminderVisible)
                controller?.requestFocus()
        }
    }
    var pillFocused by remember { mutableStateOf(false) }
    var mainPillFocused by remember { mutableStateOf(false) }
    var dismissPillFocused by remember { mutableStateOf(false) }
    var introHidden by remember(searchContext?.generation) { mutableStateOf(false) }
    var introInteraction by remember { mutableLongStateOf(0L) }
    val pillFocus = remember { FocusRequester() }
    val nextPrompt = series.nextEpisodePrompt
    val pillVisible = !live && !onlineOpen && !sleepOpen && !vodMenuOpen && (nextPrompt != null || (series.introSkipPrompt && !introHidden))
    val introTimerMayHide by androidx.compose.runtime.rememberUpdatedState(pillVisible && nextPrompt == null && !pillFocused)
    // Native controller callbacks must always see the latest Compose focus/dialog state.
    val currentPreserveFocus by androidx.compose.runtime.rememberUpdatedState {
        (pillVisible && pillFocused) || onlineOpen || sleepOpen || vodMenuOpen
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vod, lifecycle) {
        vod?.setSeriesPlayerVisible(true)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) vod?.clearSeriesPlayback()
            else if (event == androidx.lifecycle.Lifecycle.Event.ON_START) vod?.setSeriesPlayerVisible(true)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vod?.clearSeriesPlayback()
        }
    }
    LaunchedEffect(series.introSkipPrompt) {
        if (!series.introSkipPrompt) introHidden = false
    }
    LaunchedEffect(controlsVisible) {
        if (controlsVisible && series.introSkipPrompt) { introHidden = false; introInteraction++ }
    }
    LaunchedEffect(pillVisible, pillFocused, nextPrompt != null, introInteraction) {
        if (pillVisible && nextPrompt == null && !pillFocused) {
            delay(10_000)
            if (introTimerMayHide) introHidden = true
        }
    }
    LaunchedEffect(pillVisible, nextPrompt?.episode?.remoteId) {
        if (pillVisible && nextPrompt != null && !PromptVisibility.reminderVisible) {
            repeat(3) {
                withFrameNanos { }
                val requested = try {
                    pillFocus.requestFocus()
                } catch (_: IllegalStateException) {
                    false
                }
                if (requested) return@LaunchedEffect
                delay(50)
            }
        }
    }
    LaunchedEffect(pillVisible, nextPrompt?.episode?.remoteId) {
        if (vod != null && !live && !pillVisible && (pillFocused || controller?.hasFocus() == false)) {
            pillFocused = false
            if (!onlineOpen && !sleepOpen && !vodMenuOpen && !PromptVisibility.reminderVisible) controller?.requestFocus()
        }
    }
    fun dismissFocusedPill() {
        if (nextPrompt != null) vod?.dismissNextEpisode() else introHidden = true
        pillFocused = false
        controller?.requestFocus()
    }
    BackHandler(enabled = pillVisible && pillFocused) {
        dismissFocusedPill()
    }
    val onlineTitle = stringResource(R.string.vod_os_title)
    val theme = LocalTheme.current.colors
    val isLiquidGlass = LocalTheme.current.id == ThemeId.LIQUID_GLASS
    val currentTheme by androidx.compose.runtime.rememberUpdatedState(theme)
    val currentIsLiquidGlass by androidx.compose.runtime.rememberUpdatedState(isLiquidGlass)
    val currentSleepActive by androidx.compose.runtime.rememberUpdatedState(sleepTimer.active)
    val currentOnlineActive by androidx.compose.runtime.rememberUpdatedState(onlineSubtitle != null)
    val currentHasSelectedSubtitle by androidx.compose.runtime.rememberUpdatedState(hasSelectedSubtitle)
    val currentVodMenuOpen by androidx.compose.runtime.rememberUpdatedState(vodMenuOpen)
    LaunchedEffect(searchContext?.generation) { onlineOpen = false }
    DisposableEffect(onlineOpen, sleepOpen, vodMenuOpen, controller) {
        val view = controller
        val timeout = view?.controllerShowTimeoutMs ?: 5000
        if (onlineOpen || sleepOpen || vodMenuOpen) {
            view?.controllerAutoShow = false
            if (vodSourceOpen) {
                view?.controllerShowTimeoutMs = 0
                view?.showController()
            } else view?.hideController()
        }
        onDispose {
            view?.controllerShowTimeoutMs = timeout
            view?.controllerAutoShow = true
        }
    }
    LaunchedEffect(onlineOpen) {
        if (!onlineOpen && !sleepOpen && returnOnlineFocus) {
            withFrameNanos { }
            if (PromptVisibility.reminderVisible) { returnOnlineFocus = false; return@LaunchedEffect }
            controller?.controllerAutoShow = true
            controller?.showController()
            if (onlineButton?.visibility == android.view.View.VISIBLE) onlineButton?.requestFocus() else controller?.requestFocus()
            returnOnlineFocus = false
        }
    }
    LaunchedEffect(sleepOpen) {
        if (!sleepOpen && returnSleepFocus) {
            withFrameNanos { }
            if (PromptVisibility.reminderVisible) { returnSleepFocus = false; return@LaunchedEffect }
            controller?.controllerAutoShow = true
            controller?.showController()
            sleepButton?.requestFocus() ?: controller?.requestFocus()
            returnSleepFocus = false
        }
    }
    fun closeSleep() { returnSleepFocus = true; sleepOpen = false }
    fun closeOnline() { returnOnlineFocus = true; onlineOpen = false }
    LaunchedEffect(vodSourceOpen, returnSourceFocus) {
        if (!vodSourceOpen && returnSourceFocus) {
            withFrameNanos { }
            returnSourceFocus = false
            if (!PromptVisibility.reminderVisible) {
                controller?.controllerAutoShow = true
                controller?.showController()
                if (sourceButton?.visibility == android.view.View.VISIBLE) sourceButton?.requestFocus()
                else controller?.requestFocus()
            }
        }
    }
    fun closeVodSettings() {
        returnSettingsFocus = true
        vodSettingsOpen = false
        vodAudioDelayOpen = false
        vodAudioTrackOpen = false
    }
    LaunchedEffect(vodMenuOpen, returnSettingsFocus) {
        if (!vodMenuOpen && returnSettingsFocus) {
            withFrameNanos { }
            returnSettingsFocus = false
            if (!PromptVisibility.reminderVisible) {
                controller?.controllerAutoShow = true
                controller?.showController()
                settingsButton?.requestFocus() ?: controller?.requestFocus()
            }
        }
    }
    val zapLeftRight = liveVm?.settings?.collectAsState()?.value?.zapLeftRight == true
    val dpadKeys = liveVm?.settings?.collectAsState()?.value?.dpadKeys.orEmpty()
    val dpad = remember(dpadKeys) { org.imdtv.iptvtv.data.settings.parseDpadKeys(dpadKeys) }
    val focused = liveVm?.focused?.collectAsState()?.value
    val name = focused?.displayName(liveVm.strip.collectAsState().value) ?: title
    // Kept with the channel it is for: a stream that fails inside play() reports before a zap's effects run.
    var failure by remember { mutableStateOf<Pair<Long?, String>?>(null) }
    LaunchedEffect(webRadioStation?.id) { if (radioMode) failure = null }
    val shownName by androidx.compose.runtime.rememberUpdatedState(if (live) name else title) // the zapped-to channel, not the first
    // The view model's value, not the composed one: a zap sets it, then plays, before the next recomposition.
    LaunchedEffect(Unit) { player.errors.collect { failure = liveVm?.focused?.value?.id to context.getString(R.string.live_err_cant_play, shownName, org.imdtv.iptvtv.player.playErrorText(context, it)) } }
    val error = failure?.takeIf { it.first == focused?.id }?.second
    val buffering by player.buffering.collectAsState()
    val playingUrl by player.playingUrl.collectAsState()
    val icyTitle by player.icyTitle.collectAsState()
    val audioOnly by player.audioOnly.collectAsState()
    val isPlaying by player.isPlaying.collectAsState()
    val currentChannelIsRadio = liveVm?.currentChannelIsRadio?.collectAsState()?.value == true
    val logoSource = liveVm?.logoSource?.collectAsState()?.value.orEmpty()
    val renderedFirstFrame by player.renderedFirstFrame.collectAsState()
    val lockedChannel = liveVm?.lockedChannel?.collectAsState()?.value
    var delayedSpinner by remember(playingUrl) { mutableStateOf(false) }
    LaunchedEffect(live, playingUrl, buffering, renderedFirstFrame, lockedChannel, error) {
        delayedSpinner = false
        if (buffering && error == null && lockedChannel == null) {
            if (live && playingUrl != null && !renderedFirstFrame) delay(900L)
            delayedSpinner = true
        }
    }

    var overlayMode by remember { mutableStateOf(LiveOverlayMode.HIDDEN) }
    DisposableEffect(liveVm) { onDispose { liveVm?.clearHomeLiveRow(); liveVm?.clearSportsRow() } }
    val sportsZapGame = liveVm?.sportsZapInfo?.collectAsState()?.value
    var sportsInfoVisible by remember { mutableStateOf(false) }
    LaunchedEffect(sportsZapGame) {
        sportsInfoVisible = sportsZapGame != null
        if (sportsInfoVisible) { delay(3000); sportsInfoVisible = false }
    }
    var lastKey by remember { mutableLongStateOf(0L) }
    val timeshift by player.timeshiftUiState.collectAsState()
    var autoHidePaused by remember { mutableStateOf(false) }
    val keys = remember { FocusRequester() }
    var externalOverlayWasOpen by remember { mutableStateOf(externalOverlayOpen) }
    LaunchedEffect(externalOverlayOpen) {
        val restoreFocus = externalOverlayWasOpen && !externalOverlayOpen
        externalOverlayWasOpen = externalOverlayOpen
        if (restoreFocus && liveVm != null) {
            withFrameNanos { }
            runCatching { keys.requestFocus() }
        }
    }
    val leftHeld = remember { BooleanArray(1) }
    var infoReadOpenedKey by remember { mutableStateOf<Key?>(null) }
    var infoReadDismissKey by remember { mutableStateOf<Key?>(null) }
    var initialEntry by remember { mutableStateOf<org.imdtv.iptvtv.data.repo.RailEntry?>(null) }
    val channelListHeldKeys = remember { mutableSetOf<Int>() }
    val seriesPillHeldKeys = remember { mutableSetOf<Int>() }
    fun openChannelList() {
        initialEntry = liveVm?.entry?.value
        liveVm?.cancelNumber()
        leftHeld[0] = false
        autoHidePaused = false
        overlayMode = LiveOverlayMode.CHANNEL_LIST
    }
    fun closeChannelList() {
        initialEntry?.let { liveVm?.select(it) }
        overlayMode = LiveOverlayMode.HIDDEN
    }
    BackHandler(enabled = overlayMode != LiveOverlayMode.HIDDEN) {
        if (overlayMode == LiveOverlayMode.CHANNEL_LIST) closeChannelList()
        else overlayMode = LiveOverlayMode.HIDDEN
    }
    LaunchedEffect(overlayMode, lastKey, autoHidePaused, timeshift.isPaused, timeshift.isPreparing, PromptVisibility.reminderVisible) {
        if (PromptVisibility.reminderVisible) return@LaunchedEffect
        if (overlayMode == LiveOverlayMode.CHANNEL_LIST) return@LaunchedEffect
        if (overlayMode != LiveOverlayMode.HIDDEN) {
            // A focused timeshift control must not keep running playback out of full screen.
            if (!autoHidePaused && !timeshift.isPaused && !timeshift.isPreparing) {
                delay(if (overlayMode == LiveOverlayMode.INFO_READ_OSD) 15_000 else 5_000)
                overlayMode = LiveOverlayMode.HIDDEN
            }
        } else if (live) { withFrameNanos { }; runCatching { keys.requestFocus() } }
    }

    Box(
        Modifier.fillMaxSize().then(if (sharedVideo) Modifier else Modifier.background(Color.Black))
            .onPreviewKeyEvent { event ->
                if (radioMode) {
                    if (radioInputBlocked) return@onPreviewKeyEvent false
                    val code = event.nativeKeyEvent.keyCode
                    if (code in radioHeldKeys) {
                        if (event.type == KeyEventType.KeyUp) radioHeldKeys.remove(code)
                        return@onPreviewKeyEvent true
                    }
                    if (event.key == Key.Menu || (!radioListOpen && event.key in OK)) {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            radioHeldKeys.add(code)
                            if (!radioListOpen) radioTab = webRadioQueueSource
                            radioListOpen = !radioListOpen
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (!radioListOpen) {
                        val delta = when (event.key) {
                            Key.DirectionUp, Key.ChannelDown -> -1
                            Key.DirectionDown, Key.ChannelUp -> 1
                            else -> 0
                        }
                        if (delta != 0) {
                            if (event.type == KeyEventType.KeyDown && radioQueue.isNotEmpty()) {
                                val index = if (radioIndex < 0) {
                                    if (delta > 0) 0 else radioQueue.lastIndex
                                } else (radioIndex + delta + radioQueue.size) % radioQueue.size
                                val next = radioQueue[index]
                                if (next.id != webRadioStation?.id)
                                    onWebRadioSelect(next, radioQueue, webRadioCurrentList, webRadioQueueSource)
                            }
                            return@onPreviewKeyEvent true
                        }
                    }
                    return@onPreviewKeyEvent false
                }
                val seriesKeyCode = event.nativeKeyEvent.keyCode
                if (seriesKeyCode in seriesPillHeldKeys) {
                    if (event.type == KeyEventType.KeyUp) seriesPillHeldKeys.remove(seriesKeyCode)
                    return@onPreviewKeyEvent true
                }
                val seekbar = controller?.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_progress)
                if (backToLiveVisible && !backToLiveFocused && !onlineOpen && !sleepOpen && !vodMenuOpen &&
                    !externalOverlayOpen && !PromptVisibility.reminderVisible && event.key == Key.DirectionUp) {
                    val nativeFocus = controller?.findFocus()
                    val bottomBar = controller?.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_bottom_bar)
                    val inBottomBar = generateSequence(nativeFocus) { it.parent as? android.view.View }.any { it === bottomBar }
                    if (inBottomBar) {
                        if (event.type == KeyEventType.KeyDown) {
                            backToLiveReturnFocus = nativeFocus
                            runCatching { backToLiveFocus.requestFocus() }
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                if (!live && !onlineOpen && !sleepOpen && !pillFocused && pillVisible && nextPrompt != null &&
                    event.key == Key.DirectionRight && controller?.hasFocus() != true &&
                    seekbar?.hasFocus() != true && seekbar?.isPressed != true) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        vod?.playNextEpisode(autoCompleted = false)
                    }
                    return@onPreviewKeyEvent true
                }
                if (pillVisible && pillFocused && event.key in OK) {
                    if (event.type == KeyEventType.KeyDown) {
                        seriesPillHeldKeys.add(seriesKeyCode)
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            if (dismissPillFocused) vod?.dismissNextEpisode()
                            else if (mainPillFocused) {
                                if (nextPrompt != null) vod?.playNextEpisode(autoCompleted = false)
                                else vod?.skipIntro()
                            }
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                if (pillFocused && nextPrompt != null) {
                    when (event.key) {
                        Key.DirectionDown, Key.Back -> {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                dismissFocusedPill()
                            }
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                if (!live && !onlineOpen && !sleepOpen && !pillFocused && pillVisible &&
                    (event.key == Key.DirectionDown || (!controlsVisible && event.key == Key.DirectionRight))) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        runCatching { pillFocus.requestFocus() }
                    }
                    return@onPreviewKeyEvent true
                }
                if (pillFocused && event.type == KeyEventType.KeyDown) introInteraction++
                // Preview runs before child controls consume D-pad/OK, restarting the idle timer.
                lastKey = System.nanoTime()
                val code = event.nativeKeyEvent.keyCode
                // Keep ownership of the whole opening/closing press, even after the overlay disappears.
                if (live && code in channelListHeldKeys) {
                    if (event.type == KeyEventType.KeyUp) channelListHeldKeys.remove(code)
                    return@onPreviewKeyEvent true
                }
                if (live && overlayMode == LiveOverlayMode.HIDDEN && event.key == Key.Menu) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        channelListHeldKeys.add(code)
                        openChannelList()
                    }
                    return@onPreviewKeyEvent true
                }
                if (live && overlayMode == LiveOverlayMode.CHANNEL_LIST) {
                    if (event.key == Key.Back || event.key == Key.Menu) {
                        if (event.type == KeyEventType.KeyDown) {
                            channelListHeldKeys.add(code)
                            closeChannelList()
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (event.key == Key.ChannelUp || event.key == Key.ChannelDown ||
                        code in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 ||
                        code in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9) {
                        return@onPreviewKeyEvent true
                    }
                    if (code in setOf(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
                            android.view.KeyEvent.KEYCODE_MEDIA_REWIND, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            channelListHeldKeys.add(code)
                            closeChannelList()
                            when (code) {
                                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> player.togglePause()
                                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> player.setTimeshiftPaused(false)
                                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> player.setTimeshiftPaused(true)
                                android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> player.seekRelativeMs(-10_000)
                                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> player.seekRelativeMs(10_000)
                            }
                            overlayMode = LiveOverlayMode.TIMESHIFT_ONLY
                        }
                        return@onPreviewKeyEvent true
                    }
                    // Let the list own its navigation; never run numberKey or background zapping here.
                    return@onPreviewKeyEvent false
                }
                if (live && infoReadDismissKey == event.key) {
                    if (event.type == KeyEventType.KeyUp) infoReadDismissKey = null
                    return@onPreviewKeyEvent true
                }
                if (live && overlayMode == LiveOverlayMode.INFO_READ_OSD &&
                    (event.key == Key.DirectionRight || event.key == infoReadOpenedKey || event.key == Key.Back)) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        overlayMode = LiveOverlayMode.HIDDEN
                        infoReadDismissKey = event.key
                    }
                    return@onPreviewKeyEvent true
                }
                if (live && playbackSession?.kind == org.imdtv.iptvtv.player.PlaybackContentKind.LIVE &&
                    (timeshift.isActive || timeshift.isPreparing) && code in setOf(
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                    android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                    if (event.type == KeyEventType.KeyDown && (event.nativeKeyEvent.repeatCount == 0 ||
                        code == android.view.KeyEvent.KEYCODE_MEDIA_REWIND || code == android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                        when (code) {
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                                player.togglePause()
                                overlayMode = LiveOverlayMode.NORMAL_OSD
                            }
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                player.setTimeshiftPaused(false)
                                overlayMode = LiveOverlayMode.NORMAL_OSD
                            }
                            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                                player.setTimeshiftPaused(true)
                                overlayMode = LiveOverlayMode.NORMAL_OSD
                            }
                            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                                player.seekRelativeMs(-10_000)
                                overlayMode = LiveOverlayMode.TIMESHIFT_ONLY
                            }
                            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                                player.seekRelativeMs(10_000)
                                overlayMode = LiveOverlayMode.TIMESHIFT_ONLY
                            }
                        }
                    }
                    true
                } else liveVm?.numberKey(event, true) == true
            },
    ) {
        // 16:9 / 4:3: the view is boxed to that shape and the picture stretched to fill it; Fill zooms and crops.
        val box = when (aspect) { VideoAspect.WIDE -> 16f / 9; VideoAspect.STANDARD -> 4f / 3; else -> null }
        AndroidView(
            factory = { ctx -> (if (sharedVideo) android.view.LayoutInflater.from(ctx)
                .inflate(R.layout.player_controls_only, null, false) as PlayerView else PlayerView(ctx)).also {
                it.setKeepContentOnPlayerReset(true)
                it.useController = !live && !radioMode
                if (!live && !radioMode) { insetControls(it); it.setShowSubtitleButton(true); keepFocusWhenControlsHide(it, preserveFocus = { currentPreserveFocus() }, onVisibilityChanged = { visible ->
                    controlsVisible = visible
                    // This pill disappears with the controls; allow native focus restoration.
                    if (!visible) backToLiveFocused = false
                }) } // shown beside the cog only when the file has subtitles
                controller = it
                // The common video host already renders subtitles; this view owns controls only.
                if (sharedVideo) it.subtitleView?.visibility = android.view.View.GONE
                if (!live && !radioMode) {
                    val subtitleBtn = it.findViewById<android.widget.ImageButton>(androidx.media3.ui.R.id.exo_subtitle)
                    subtitleButton = subtitleBtn
                    subtitleBtn?.apply {
                        styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused = isFocused, active = currentHasSelectedSubtitle)
                        setOnFocusChangeListener { _, focused ->
                            styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused, currentHasSelectedSubtitle)
                        }
                    }
                    val settingsBtn = it.findViewById<android.widget.ImageButton>(androidx.media3.ui.R.id.exo_settings)
                    settingsButton = settingsBtn
                    settingsBtn?.apply {
                        styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused = isFocused, active = currentVodMenuOpen)
                        setOnFocusChangeListener { _, focused ->
                            styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused, currentVodMenuOpen)
                        }
                    }
                    settingsBtn?.setOnClickListener {
                        player.seriesPromptsBlocked = true
                        vod?.setDialogOpen(true)
                        controller?.controllerAutoShow = false
                        controller?.hideController()
                        audioTracks = player.audioTrackOptions()
                        vodSettingsOpen = true
                    }
                    val bar = it.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_basic_controls)
                    val density = ctx.resources.displayMetrics.density
                    val size48 = (48 * density + 0.5f).toInt()
                    val margin2 = (2 * density + 0.5f).toInt()
                    sourceButton = android.widget.ImageButton(ctx).apply {
                        setImageResource(R.drawable.ic_cat_folder)
                        contentDescription = sourceTitle; isFocusable = true
                        setOnFocusChangeListener { _, focused ->
                            styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused, vodSourceOpen)
                        }
                        setOnClickListener {
                            player.seriesPromptsBlocked = true
                            vod?.setDialogOpen(true)
                            sourceLoading = true
                            vodSourceOpen = true
                        }
                    }.also { button -> bar?.addView(button, 0, android.widget.LinearLayout.LayoutParams(size48, size48).apply {
                        marginStart = margin2; marginEnd = margin2
                    }) }
                    sleepButton = android.widget.ImageButton(ctx).apply {
                        setImageResource(R.drawable.ic_sleep_timer)
                        contentDescription = sleepLabel; isFocusable = true
                        setOnFocusChangeListener { _, focused ->
                            styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused, currentSleepActive)
                        }
                        setOnClickListener {
                            player.seriesPromptsBlocked = true
                            vod?.setDialogOpen(true)
                            sleepOpen = true
                        }
                    }.also { button -> bar?.addView(button, 0, android.widget.LinearLayout.LayoutParams(size48, size48).apply {
                        marginStart = margin2; marginEnd = margin2
                    }) }
                    onlineButton = android.widget.ImageButton(ctx).apply {
                        setImageResource(R.drawable.ic_online_subtitles)
                        contentDescription = onlineTitle; isFocusable = true
                        setOnFocusChangeListener { _, focused ->
                            styleVodIconButton(this, currentTheme, currentIsLiquidGlass, focused, currentOnlineActive)
                        }
                        setOnClickListener { vod?.setDialogOpen(true); onlineOpen = true }
                    }.also { button -> bar?.addView(button, 0, android.widget.LinearLayout.LayoutParams(size48, size48).apply {
                        marginStart = margin2; marginEnd = margin2
                    }) }
                }
                if (sharedVideo) it.player = exoPlayer else player.attach(it, fullScreen = true)
                if (live || radioMode) {
                    it.isFocusable = false
                    it.isFocusableInTouchMode = false
                    it.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                } else it.requestFocus()
            } },
            update = {
                sourceButton?.apply {
                    contentDescription = sourceTitle
                    visibility = if (hasStremioPlayback) android.view.View.VISIBLE else android.view.View.GONE
                    styleVodIconButton(this, theme, isLiquidGlass, focused = isFocused, active = vodSourceOpen)
                }
                subtitleButton?.apply {
                    styleVodIconButton(this, theme, isLiquidGlass, focused = isFocused, active = currentHasSelectedSubtitle)
                }
                settingsButton?.apply {
                    styleVodIconButton(this, theme, isLiquidGlass, focused = isFocused, active = vodSettingsOpen || vodAudioDelayOpen || vodAudioTrackOpen)
                }
                sleepButton?.apply {
                    contentDescription = sleepLabel
                    visibility = android.view.View.VISIBLE
                    styleVodIconButton(this, theme, isLiquidGlass, focused = isFocused, active = sleepTimer.active)
                }
                onlineButton?.apply {
                    contentDescription = onlineTitle
                    visibility = if (searchContext != null) android.view.View.VISIBLE else android.view.View.GONE
                    styleVodIconButton(this, theme, isLiquidGlass, focused = isFocused, active = onlineSubtitle != null)
                }
                it.resizeMode = when (aspect) {
                VideoAspect.AUTO -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                VideoAspect.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            } },
            onRelease = { if (sharedVideo) it.player = null else player.detach(it) },
            modifier = if (box == null) Modifier.fillMaxSize() else Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(box, matchHeightConstraintsFirst = true),
        )
        if (webRadioStation != null || (live && playingUrl != null && lockedChannel == null && (currentChannelIsRadio || audioOnly))) {
            RadioStageOverlay(liveVm?.previewing ?: focused, webRadioStation?.name ?: name, logoSource, icyTitle, isPlaying, webRadioStation?.logoUrl,
                queue = radioQueue, index = radioIndex, showHint = radioMode, station = webRadioStation)
        }
        if (radioMode) {
            Box(Modifier.fillMaxSize().focusRequester(radioKeys)
                .focusable(enabled = !radioListOpen && !radioInputBlocked))
        }
        if (radioMode && radioListOpen) {
            RadioQuickList(
                stationId = webRadioStation!!.id,
                favorites = remember(currentSettings.favoriteWebRadiosJson) { favoriteStations(currentSettings) },
                currentList = webRadioCurrentList,
                selectedTab = radioTab,
                onTab = { radioTab = it },
                inputBlocked = radioInputBlocked,
                onPick = { chosen, stations, keyCode ->
                    keyCode?.let { radioHeldKeys.add(it) }
                    onWebRadioSelect(chosen, stations, webRadioCurrentList, radioTab)
                    radioListOpen = false
                },
            )
        }
        if (backToLiveVisible) {
            val shape = RoundedCornerShape(50)
            val liquid = LocalTheme.current.id == ThemeId.LIQUID_GLASS
            val surface = if (liquid) theme.panel.copy(alpha = .82f) else
                androidx.compose.ui.graphics.lerp(theme.vodCard, Color.Black, .22f).copy(alpha = .96f)
            Box(Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 96.dp)
                .height(34.dp).widthIn(max = 200.dp)
                .focusRequester(backToLiveFocus)
                .onFocusChanged { backToLiveFocused = it.isFocused }
                .onPreviewKeyEvent { e ->
                    if (e.key == Key.DirectionDown) {
                        if (e.type == KeyEventType.KeyDown) {
                            controller?.showController()
                            val target = backToLiveReturnFocus
                            if (target?.isAttachedToWindow != true || !target.isShown || !target.requestFocus()) {
                                if (settingsButton?.requestFocus() != true) controller?.requestFocus()
                            }
                        }
                        true
                    } else false
                }
                .clip(shape).background(if (backToLiveFocused) theme.focus else surface, shape)
                .then(if (liquid) Modifier.glass(shape, smoked = true) else Modifier)
                .border(1.dp, if (backToLiveFocused) theme.accent else theme.accent.copy(alpha = .42f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClick = { onBackToLive?.invoke() })
                .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ts_live), fontSize = 11.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = if (backToLiveFocused) theme.onFocus else theme.text)
            }
        }
        if (vod != null && !live) {
            val bottom by animateDpAsState(if (controlsVisible) 96.dp else 32.dp, tween(220), label = "seriesPillBottom")
            AnimatedVisibility(
                visible = pillVisible,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = bottom),
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 4 },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 4 },
            ) {
                // Retain the last label through the exit animation, without leaving an actionable ghost.
                var displayedNext by remember { mutableStateOf(nextPrompt) }
                if (nextPrompt != null) displayedNext = nextPrompt
                SeriesHudPill(
                    next = displayedNext.takeIf { nextPrompt != null || !pillVisible },
                    enabled = pillVisible,
                    modifier = Modifier.onFocusChanged { pillFocused = it.hasFocus }.focusGroup()
                        .onPreviewKeyEvent { e ->
                            if (e.key == Key.DirectionUp || e.key == Key.DirectionLeft && nextPrompt == null) {
                                if (e.type == KeyEventType.KeyDown) {
                                    pillFocused = false
                                    controller?.showController()
                                    controller?.requestFocus()
                                }
                                true
                            } else false
                        },
                    focusRequester = pillFocus,
                    onMainFocusChanged = { mainPillFocused = it },
                    onDismissFocusChanged = { dismissPillFocused = it },
                    onPlay = { if (nextPrompt != null) vod.playNextEpisode(autoCompleted = false) else vod.skipIntro() },
                    onDismiss = vod::dismissNextEpisode,
                )
            }
        }
        if (sleepOpen) SleepTimerDialog(sleepTimer, onSleepTimerCancel, onSleepTimerMinutes, ::closeSleep)
        val vodMenuOffset = with(LocalDensity.current) { IntOffset(-48.dp.roundToPx(), -92.dp.roundToPx()) }
        if (!live && vodSettingsOpen && !vodAudioDelayOpen && !vodAudioTrackOpen) {
            val afrLabel = when (currentSettings.autoFrameRateMode) {
                AutoFrameRateMode.OFF -> stringResource(R.string.vod_settings_afr_off)
                AutoFrameRateMode.VOD_ONLY -> stringResource(R.string.vod_settings_afr_vod)
                AutoFrameRateMode.ALL -> stringResource(R.string.vod_settings_afr_all)
            }
            val delayLabel = if (currentSettings.audioDelayMs > 0) "+${currentSettings.audioDelayMs}" else "${currentSettings.audioDelayMs}"
            val selectedTrackLabel = audioTracks.firstOrNull { it.selected }?.label ?: stringResource(R.string.vod_settings_audio_track_auto)
            ContextMenu(stringResource(R.string.vod_settings_title), buildList {
                add(stringResource(R.string.vod_settings_aspect_fmt, stringResource(currentSettings.videoAspect.labelRes)) to {
                    updateSettings { it.copy(videoAspect = VideoAspect.entries[(it.videoAspect.ordinal + 1) % VideoAspect.entries.size]) }
                })
                add(stringResource(R.string.vod_settings_afr_fmt, afrLabel) to {
                    updateSettings { it.copy(autoFrameRateMode = AutoFrameRateMode.entries[(it.autoFrameRateMode.ordinal + 1) % AutoFrameRateMode.entries.size]) }
                })
                add(stringResource(R.string.vod_settings_audio_sync_fmt, delayLabel) to { vodAudioDelayOpen = true })
                add(stringResource(R.string.vod_settings_speed_fmt, playbackSpeed.toString()) to {
                    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                    exoPlayer.setPlaybackSpeed(speeds[(speeds.indexOf(playbackSpeed) + 1) % speeds.size])
                })
                if (audioTracks.isNotEmpty()) add(stringResource(R.string.vod_settings_audio_track_fmt, selectedTrackLabel) to { vodAudioTrackOpen = true })
                add(stringResource(R.string.vod_settings_external_player) to {
                    val req = player.currentStreamRequest()
                    closeVodSettings()
                    exoPlayer.pause()
                    if (req == null || !org.imdtv.iptvtv.player.openExternally(context, req, title, exoPlayer.currentPosition)) {
                        android.widget.Toast.makeText(context,
                            if (req == null) context.getString(R.string.vod_settings_no_stream) else context.getString(R.string.vod_settings_no_external_player),
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                })
            }, bottomEndOffset = vodMenuOffset, onDismiss = ::closeVodSettings)
        }
        if (!live && vodAudioDelayOpen) {
            fun changeDelay(delta: Int?) {
                val next = if (delta == null) 0 else (player.audioDelayMs.toLong() + delta)
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                player.applyGlobalAudioDelay(next)
                updateSettings { it.copy(audioDelayMs = next) }
            }
            ContextMenu(stringResource(R.string.vod_settings_audio_sync_fmt, (if (currentSettings.audioDelayMs > 0) "+" else "") + currentSettings.audioDelayMs), listOf(
                "−50 ms" to { changeDelay(-50) },
                "+50 ms" to { changeDelay(50) },
                stringResource(R.string.vod_settings_audio_sync_reset) to { changeDelay(null) },
            ), bottomEndOffset = vodMenuOffset, onDismiss = { vodAudioDelayOpen = false })
        }
        if (!live && vodSourceOpen) {
            androidx.compose.runtime.CompositionLocalProvider(LocalMenuAnchor provides null) {
                androidx.compose.runtime.key(sourceLoading) {
                    ContextMenu(sourceTitle, if (sourceLoading) listOf(
                        stringResource(R.string.vod_sources_loading) to { }
                    ) else sourceLinks.map { (label, url) ->
                        "${if (url == stremioPlayback?.streamUrl) "✓ " else ""}$label" to {
                            stremioPlayback?.let { vod?.switchSource(url, it.generation) }
                            closeSources()
                        }
                    }, focusIndex = if (sourceLoading) 0 else sourceLinks.indexOfFirst {
                        it.second == stremioPlayback?.streamUrl
                    }.coerceAtLeast(0), onDismiss = ::closeSources)
                }
            }
        }
        if (!live && vodAudioTrackOpen) {
            ContextMenu(stringResource(R.string.vod_settings_audio_track), audioTracks.map { option ->
                "${if (option.selected) "✓ " else ""}${option.label}" to {
                    option.apply()
                    audioTracks = player.audioTrackOptions()
                    vodAudioTrackOpen = false
                }
            }, focusIndex = audioTracks.indexOfFirst { it.selected }.coerceAtLeast(0),
                bottomEndOffset = vodMenuOffset,
                onDismiss = { vodAudioTrackOpen = false })
        }
        if (onlineOpen && searchContext != null) {
            OnlineSubtitleDialog(player, searchContext!!, onClose = ::closeOnline)
        }
        if (liveVm != null) {
            // Key target while the overlay is closed. OK opens on key-up, so the same press can't also click the TV guide card.
            // An arrow's action (#21): zaps repeat while held; the others act once, on the first press.
            fun arrow(k: org.imdtv.iptvtv.data.settings.Dpad, first: Boolean) {
                if (k == org.imdtv.iptvtv.data.settings.Dpad.UP && liveVm.zapHomeLiveRow(-1)) return
                if (k == org.imdtv.iptvtv.data.settings.Dpad.DOWN && liveVm.zapHomeLiveRow(1)) return
                if (k == org.imdtv.iptvtv.data.settings.Dpad.UP && liveVm.zapSportsRow(-1)) return
                if (k == org.imdtv.iptvtv.data.settings.Dpad.DOWN && liveVm.zapSportsRow(1)) return
                when (org.imdtv.iptvtv.data.settings.dpadAction(k, zapLeftRight, dpad)) {
                    org.imdtv.iptvtv.data.settings.DpadAction.CHANNEL_PREV -> { liveVm.clearSportsRow(); liveVm.zapBy(-1) }
                    org.imdtv.iptvtv.data.settings.DpadAction.CHANNEL_NEXT -> { liveVm.clearSportsRow(); liveVm.zapBy(1) }
                    org.imdtv.iptvtv.data.settings.DpadAction.WATCHED_BACK -> liveVm.toPreviousChannel(1)
                    org.imdtv.iptvtv.data.settings.DpadAction.WATCHED_FORWARD -> liveVm.toPreviousChannel(-1)
                    org.imdtv.iptvtv.data.settings.DpadAction.GUIDE -> if (first) onGuide()
                    org.imdtv.iptvtv.data.settings.DpadAction.CATEGORIES -> if (first) onCategories()
                    org.imdtv.iptvtv.data.settings.DpadAction.CHANNEL_LIST -> if (first) openChannelList()
                    org.imdtv.iptvtv.data.settings.DpadAction.APPS -> if (first) onOpenApps()
                    org.imdtv.iptvtv.data.settings.DpadAction.INFO -> if (first) overlayMode = LiveOverlayMode.NORMAL_OSD
                    org.imdtv.iptvtv.data.settings.DpadAction.INFO_READ_OSD ->
                        if (first && overlayMode == LiveOverlayMode.HIDDEN && !leftHeld[0]) {
                            overlayMode = LiveOverlayMode.INFO_READ_OSD
                            infoReadOpenedKey = when (k) {
                                org.imdtv.iptvtv.data.settings.Dpad.UP -> Key.DirectionUp
                                org.imdtv.iptvtv.data.settings.Dpad.DOWN -> Key.DirectionDown
                                org.imdtv.iptvtv.data.settings.Dpad.LEFT -> Key.DirectionLeft
                                org.imdtv.iptvtv.data.settings.Dpad.RIGHT -> Key.DirectionRight
                            }
                        }
                    org.imdtv.iptvtv.data.settings.DpadAction.SETTINGS -> if (first) onSettings()
                    org.imdtv.iptvtv.data.settings.DpadAction.MULTI_WATCH -> if (first) focused?.let { liveVm.multiWatch.tryEmit(it) }
                    else -> Unit
                }
            }
            Box(Modifier.fillMaxSize().focusRequester(keys).focusable().pointerInput(focused, overlayMode) {
                // Touch (#29): tap = OK (the overlay; again closes it), swipe = that arrow's action, long press on catch-up = hold Left.
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var last = down.position
                    fun moved() = (last - down.position).getDistance() > viewConfiguration.touchSlop
                    val lifted = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        do { val e = awaitPointerEvent(); e.changes.firstOrNull()?.let { last = it.position } } while (e.changes.any { it.pressed })
                        true
                    }
                    val long = lifted == null && !moved()
                    if (lifted == null) do { val e = awaitPointerEvent(); e.changes.firstOrNull()?.let { last = it.position } } while (e.changes.any { it.pressed })
                    val d = last - down.position
                    val swipe = 48.dp.toPx()
                    when {
                        overlayMode == LiveOverlayMode.CHANNEL_LIST -> closeChannelList()
                        long && focused?.hasCatchUp == true -> liveVm.jumpBack(focused)
                        overlayMode != LiveOverlayMode.HIDDEN -> overlayMode = LiveOverlayMode.HIDDEN
                        kotlin.math.abs(d.y) > swipe && kotlin.math.abs(d.y) > kotlin.math.abs(d.x) ->
                            arrow(if (d.y < 0) org.imdtv.iptvtv.data.settings.Dpad.UP else org.imdtv.iptvtv.data.settings.Dpad.DOWN, first = true)
                        kotlin.math.abs(d.x) > swipe -> arrow(if (d.x < 0) org.imdtv.iptvtv.data.settings.Dpad.LEFT else org.imdtv.iptvtv.data.settings.Dpad.RIGHT, first = true)
                        !moved() -> if (!liveVm.retryHomeLiveChannel()) liveVm.lockedChannel.value?.let { liveVm.preview(it, userInitiated = true) } ?: run { overlayMode = LiveOverlayMode.NORMAL_OSD }
                    }
                }
            }.onKeyEvent { e ->
                if (overlayMode != LiveOverlayMode.HIDDEN) return@onKeyEvent false
                val k = when (e.key) {
                    Key.DirectionUp -> org.imdtv.iptvtv.data.settings.Dpad.UP; Key.DirectionDown -> org.imdtv.iptvtv.data.settings.Dpad.DOWN
                    Key.DirectionLeft -> org.imdtv.iptvtv.data.settings.Dpad.LEFT; Key.DirectionRight -> org.imdtv.iptvtv.data.settings.Dpad.RIGHT
                    else -> null
                }
                when {
                    // A parental-locked channel: OK asks for the PIN again instead of opening the overlay.
                    e.key in OK -> { if (e.type == KeyEventType.KeyUp && !liveVm.retryHomeLiveChannel()) liveVm.lockedChannel.value?.let { liveVm.preview(it, userInitiated = true) } ?: run { overlayMode = LiveOverlayMode.NORMAL_OSD }; true }
                    // Catch-up channel: Left acts on key-up, and held it jumps 30 s back into catch-up of the programme on now.
                    e.key == Key.DirectionLeft && focused?.hasCatchUp == true -> {
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0) { if (!leftHeld[0]) { leftHeld[0] = true; liveVm.jumpBack(focused) } }
                        else if (e.type == KeyEventType.KeyUp) {
                            if (!leftHeld[0]) arrow(org.imdtv.iptvtv.data.settings.Dpad.LEFT, first = true)
                            leftHeld[0] = false
                        }
                        true
                    }
                    // By default one pair zaps and the other steps through the channels watched before (Playback Ã¢â‚¬Âº View Previous Channel With).
                    k != null -> {
                        if (e.type == KeyEventType.KeyDown) {
                            arrow(k, e.nativeKeyEvent.repeatCount == 0)
                            if (overlayMode == LiveOverlayMode.CHANNEL_LIST) channelListHeldKeys.add(e.nativeKeyEvent.keyCode)
                        }
                        true
                    }
                    // The remote's Channel Up/Down zap whatever the arrow setting (Up = next channel).
                    e.key == Key.ChannelUp || e.key == Key.ChannelDown -> { if (e.type == KeyEventType.KeyDown) { val direction = if (e.key == Key.ChannelUp) -1 else 1; if (!liveVm.zapHomeLiveRow(-direction) && !liveVm.zapSportsRow(direction)) liveVm.zapBy(-direction) }; true }
                    else -> false
                }
            })
            when (overlayMode) {
                LiveOverlayMode.HIDDEN -> Unit
                LiveOverlayMode.CHANNEL_LIST -> LiveChannelListOverlay(
                    vm = liveVm,
                    onPick = { channel, keyCode ->
                        keyCode?.let { channelListHeldKeys.add(it) }
                        liveVm.switchTo(channel)
                        overlayMode = LiveOverlayMode.HIDDEN
                    },
                )
                LiveOverlayMode.NORMAL_OSD -> LiveOverlay(
                    liveVm,
                    onGuide = onGuide,
                    onPick = { liveVm.switchTo(it); overlayMode = LiveOverlayMode.HIDDEN },
                    onTimeshift = { overlayMode = LiveOverlayMode.TIMESHIFT_ONLY },
                    onAutoHidePaused = { autoHidePaused = it },
                    sleepTimer = sleepTimer, onSleepTimerCancel = onSleepTimerCancel,
                    onSleepTimerMinutes = onSleepTimerMinutes, onSleepTimerEndOfProgram = onSleepTimerEndOfProgram,
                    onMultiWatch = { liveVm.multiWatch.tryEmit(it) },
                    onChannelList = { openChannelList() },
                )
                LiveOverlayMode.TIMESHIFT_ONLY -> TimeshiftOnlyOverlay(player)
                LiveOverlayMode.INFO_READ_OSD -> LiveOverlay(
                    liveVm,
                    onGuide = onGuide,
                    onPick = { liveVm.switchTo(it); overlayMode = LiveOverlayMode.HIDDEN },
                    onTimeshift = { overlayMode = LiveOverlayMode.TIMESHIFT_ONLY },
                    onAutoHidePaused = { autoHidePaused = it },
                    sleepTimer = sleepTimer, onSleepTimerCancel = onSleepTimerCancel,
                    onSleepTimerMinutes = onSleepTimerMinutes, onSleepTimerEndOfProgram = onSleepTimerEndOfProgram,
                    infoReadMode = true,
                )
            }
        }
        if (sportsInfoVisible && overlayMode == LiveOverlayMode.HIDDEN) sportsZapGame?.let { SportsZapInfo(it, liveVm?.settings?.collectAsState()?.value?.spoilerFree == true) }
        if (buffering && delayedSpinner && error == null && lockedChannel == null) Spinner(Modifier.align(Alignment.Center), size = 40.dp)
        if (showClock) PlayerClock(Modifier.align(Alignment.TopEnd).padding(top = 27.dp, end = 48.dp))
        error?.let {
            Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).background(Color(0xCC000000)).padding(24.dp))
        }
        liveVm?.lockedChannel?.collectAsState()?.value?.let { ch ->
            val app = liveVm.settings.collectAsState().value.unlockFor == org.imdtv.iptvtv.data.parental.UnlockFor.APP
            Text(androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_parental_locked, ch.displayName(liveVm.strip.collectAsState().value)) +
                (if (app) "\n" + androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_parental_locked_app) else "") +
                "\n" + androidx.compose.ui.res.stringResource(org.imdtv.iptvtv.R.string.live_parental_locked_ok),
                color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).background(Color(0xCC000000), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(24.dp))
        }
    }
}

/** One compact surface for both series prompts; only its two actions participate in focus traversal. */
@Composable
private fun SeriesHudPill(
    next: NextEpisodePrompt?, enabled: Boolean, modifier: Modifier, focusRequester: FocusRequester,
    onMainFocusChanged: (Boolean) -> Unit, onDismissFocusChanged: (Boolean) -> Unit,
    onPlay: () -> Unit, onDismiss: () -> Unit,
) {
    val colors = LocalTheme.current.colors
    val shape = RoundedCornerShape(50)
    var mainFocused by remember { mutableStateOf(false) }
    var cancelFocused by remember { mutableStateOf(false) }
    val skipLabel = stringResource(R.string.series_skip_intro_action)
    val nextLabel = stringResource(R.string.series_next_episode_action)
    val cancelLabel = stringResource(R.string.series_cancel_next_action)
    val episodeLabel = next?.episode?.let { ep ->
        String.format(java.util.Locale.ROOT, "S%02dE%02d", ep.season, ep.number) +
            ep.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
    }
    val liquid = LocalTheme.current.id == ThemeId.LIQUID_GLASS
    val surface = if (liquid) colors.panel.copy(alpha = .82f) else
        androidx.compose.ui.graphics.lerp(colors.vodCard, Color.Black, .22f).copy(alpha = .96f)
    Box(modifier.widthIn(max = 200.dp).height(34.dp)
        .clip(shape)
        .background(surface, shape)
        .then(if (liquid) Modifier.glass(shape, smoked = true) else Modifier)
        .border(1.dp, if (mainFocused || cancelFocused) colors.accent else colors.accent.copy(alpha = .42f), shape)) {
        Row(Modifier.fillMaxWidth().fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight()
                .focusRequester(focusRequester).onFocusChanged {
                    mainFocused = it.isFocused
                    onMainFocusChanged(it.isFocused)
                }
                .semantics { contentDescription = if (next == null) skipLabel else "$nextLabel, $episodeLabel, ${next.remainingSeconds}s" }
                .background(if (mainFocused) colors.focus else Color.Transparent)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled, onClick = onPlay)
                .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(episodeLabel ?: skipLabel, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (mainFocused) colors.onFocus else colors.text, modifier = Modifier.weight(1f))
                Text(next?.let { "${it.remainingSeconds}s" } ?: "›", fontSize = if (next == null) 17.sp else 12.sp,
                    color = if (mainFocused) colors.onFocus else colors.accent)
            }
            if (next != null) {
                Box(Modifier.width(28.dp).fillMaxHeight().onFocusChanged {
                    cancelFocused = it.isFocused
                    onDismissFocusChanged(it.isFocused)
                }
                    .semantics { contentDescription = cancelLabel }
                    .background(if (cancelFocused) colors.focus else Color.Transparent)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled, onClick = onDismiss),
                    contentAlignment = Alignment.Center) {
                    Text("✕", fontSize = 11.sp, color = if (cancelFocused) colors.onFocus else colors.muted)
                }
            }
        }
        if (next != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(next.progress.coerceIn(0f, 1f))
            .height(2.dp).background(colors.accent))
    }
}
/** Its own composable, so the minute tick recomposes only this Text. */
@Composable
private fun PlayerClock(modifier: Modifier) {
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { delay(60_000 - System.currentTimeMillis() % 60_000); value = System.currentTimeMillis() }
    }
    Text(clockTime(now), fontSize = 14.sp, color = Color.White,
        modifier = modifier.background(Color(0x99000000), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 4.dp))
}

private fun styleVodIconButton(
    button: android.widget.ImageButton,
    theme: ThemeColors,
    isLiquidGlass: Boolean,
    focused: Boolean,
    active: Boolean = false,
) {
    val density = button.resources.displayMetrics.density
    val size = (48 * density + 0.5f).toInt()
    button.updateLayoutParams<ViewGroup.LayoutParams> { width = size; height = size }
    val pad = (12 * density + 0.5f).toInt()
    button.setPadding(pad, pad, pad, pad)
    button.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
    button.backgroundTintList = null
    button.background = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        cornerRadius = 24f * density
        setColor(if (focused) theme.accent.toArgb() else if (isLiquidGlass) 0x8C0A0F1E.toInt() else theme.cell.toArgb())
        setStroke((density + 0.5f).toInt(), (if (focused || active) theme.accent else theme.outline).toArgb())
    }
    button.imageTintList = android.content.res.ColorStateList.valueOf(
        (if (focused) theme.onFocus else if (active) theme.accent else theme.text).toArgb()
    )
}

/** Moves the controller's bottom bar (cog, time) and time bar into the TV-safe area; the dark backdrop stays full-screen. */
private fun insetControls(view: PlayerView) {
    val d = view.resources.displayMetrics.density
    val side = (48 * d).toInt(); val bottom = (27 * d).toInt()
    listOf(androidx.media3.ui.R.id.exo_bottom_bar, androidx.media3.ui.R.id.exo_progress).forEach { id ->
        view.findViewById<android.view.View>(id)?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            leftMargin += side; rightMargin += side; bottomMargin += bottom
        }
    }
}

/** When the controls hide with focus on one of their buttons (subtitles, cog), Android drops focus and the D-pad goes
 *  nowhere; hand it back to the player view so the next key shows the controls again. */
fun keepFocusWhenControlsHide(view: PlayerView, preserveFocus: () -> Boolean = { false }, onVisibilityChanged: (Boolean) -> Unit = {}) {
    view.isFocusable = true
    view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
        val visible = v == android.view.View.VISIBLE
        onVisibilityChanged(visible)
        if (!visible && !view.isFocused && !preserveFocus() && !PromptVisibility.reminderVisible) view.requestFocus()
    })
}




@Composable
private fun OnlineSubtitleDialog(player: PlayerManager, search: SubtitleSearchContext, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val container = (context.applicationContext as org.imdtv.iptvtv.IptvApp).container
    val repository = container.onlineSubtitles
    val settings by container.settings.settings.collectAsState(initial = org.imdtv.iptvtv.data.settings.AppSettings())
    val active by player.onlineSubtitle.collectAsState()
    var query by remember(search.generation) { mutableStateOf(search.searchTitle) }
    var language by remember { mutableStateOf(settings.onlineSubtitleLanguage) }
    var results by remember { mutableStateOf<List<OnlineSubtitle>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var requestId by remember { mutableLongStateOf(0) }
    LaunchedEffect(settings.onlineSubtitleLanguage) { language = settings.onlineSubtitleLanguage }
    val scope = rememberCoroutineScope()
    val languageFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val resultFocus = remember { FocusRequester() }
    val resultList = androidx.compose.foundation.lazy.rememberLazyListState()
    var resultRevision by remember { mutableLongStateOf(0L) }
    var focusedResultRevision by remember { mutableLongStateOf(0L) }
    val muted = Color.White.copy(alpha = .68f)
    var delayMs by remember(active?.original) { mutableLongStateOf(active?.delayMs ?: 0) }
    val errorText = stringResource(R.string.vod_os_error)
    val staleText = stringResource(R.string.vod_os_stale)
    val loadedText = stringResource(R.string.vod_os_loaded)
    LaunchedEffect(resultRevision, busy) {
        if (resultRevision > focusedResultRevision && !busy) {
            focusedResultRevision = resultRevision
            if (!results.isNullOrEmpty()) {
                resultList.scrollToItem(0)
                withFrameNanos { }
                resultFocus.requestFocus()
            } else searchFocus.requestFocus()
        }
    }
    val delayStatus by player.subtitleDelayStatus.collectAsState()
    LaunchedEffect(active?.delayMs) { delayMs = active?.delayMs ?: 0 }
    fun changeDelay(value: Long) {
        delayMs = value
        player.setOnlineSubtitleDelay(repository, value)
    }
    fun perform(action: suspend () -> Unit) {
        val request = ++requestId
        job?.cancel()
        job = scope.launch {
            busy = true; status = null
            try { action() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: SubtitleHttpException) {
                if (player.acceptsSubtitleGeneration(search.generation)) status = context.getString(
                    if (e.code == 401 || e.code == 403) R.string.vod_os_auth_error else R.string.vod_os_http_error,
                    e.code, e.serverHint.ifBlank { errorText })
            }
            catch (_: Exception) { if (player.acceptsSubtitleGeneration(search.generation)) status = errorText }
            finally { if (request == requestId) busy = false }
        }
    }
    SubtitlePanel(stringResource(R.string.vod_os_title), onClose, wide = true, translucent = true) { entry ->
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SubtitleQuery(stringResource(R.string.vod_os_query), query, Modifier.fillMaxWidth().focusRequester(entry)) { query = it }
            var languageOpen by remember { mutableStateOf(false) }
            fun closeLanguages() { languageOpen = false; scope.launch { withFrameNanos { }; languageFocus.requestFocus() } }
            if (languageOpen) SubtitlePanel(stringResource(R.string.set_b_os_language), ::closeLanguages) { selected ->
                (listOf<String?>(null) + listOf("bs", "hr", "sr", "de", "en")).forEach { code ->
                    SubtitleAction(code?.uppercase(java.util.Locale.ROOT) ?: stringResource(R.string.set_b_os_auto),
                        if (code == language) Modifier.focusRequester(selected) else Modifier, selected = code == language) {
                        language = code; closeLanguages()
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SubtitleAction(stringResource(R.string.set_b_os_language) + ": " +
                    (language?.uppercase(java.util.Locale.ROOT) ?: stringResource(R.string.set_b_os_auto)),
                    Modifier.weight(1.2f).focusRequester(languageFocus)) { languageOpen = true }
                SubtitleAction(stringResource(R.string.vod_os_search), Modifier.weight(1f).focusRequester(searchFocus), !busy) {
                    perform {
                        if (!player.acceptsSubtitleGeneration(search.generation)) return@perform
                        val found = repository.search(search, settings.openSubtitlesApiKey, language,
                            query.trim().takeIf { it != search.searchTitle },
                            isCurrent = { player.acceptsSubtitleGeneration(search.generation) })
                        if (player.acceptsSubtitleGeneration(search.generation)) when (found) {
                            is SubtitleSearchResult.Matches -> { results = found.subtitles; resultRevision++; status = if (found.subtitles.isEmpty()) context.getString(R.string.vod_os_empty) else null }
                            is SubtitleSearchResult.SetupRequired -> { results = emptyList(); resultRevision++; status = context.getString(found.messageRes) }
                        }
                    }
                }
                SubtitleAction(stringResource(R.string.vod_os_play_pause), Modifier.weight(1f)) { player.player.playWhenReady = !player.player.playWhenReady }
            }
            if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner(size = 20.dp)
                Text(stringResource(R.string.vod_os_loading), color = muted, fontSize = 12.sp)
            }
            delayStatus?.let { Text(stringResource(it), color = muted, fontSize = 12.sp, maxLines = 2) }
            status?.let { Text(it, color = muted, fontSize = 12.sp, maxLines = 2) }
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(min = 120.dp, max = 210.dp), state = resultList, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(results.orEmpty(), key = { it.id }) { subtitle ->
                    val match = stringResource(when (subtitle.match) {
                        "hash" -> R.string.vod_os_match_hash
                        "id", "imdb" -> R.string.vod_os_match_id
                        else -> R.string.vod_os_match_title
                    })
                    val downloads = subtitle.downloadCount?.toString() ?: stringResource(R.string.vod_os_unknown)
                    SubtitleAction("[${subtitle.language.uppercase(java.util.Locale.ROOT)}] ${subtitle.label} ? " +
                        stringResource(R.string.vod_os_result, downloads, match),
                        modifier = Modifier.fillMaxWidth().then(if (subtitle.id == results?.firstOrNull()?.id) Modifier.focusRequester(resultFocus) else Modifier), enabled = !busy) {
                        if (!busy) perform {
                            val original = repository.download(subtitle, settings.openSubtitlesApiKey)
                            if (player.acceptsSubtitleGeneration(search.generation)) {
                                delayMs = 0
                                val cues = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OnlineSubtitleRepository.parseCues(original.readText(Charsets.UTF_8)) }
                                val factor = subtitleFactor(SubtitleFpsMode.AUTO, subtitle.fps, player.videoFps())
                                val transformed = repository.shiftedFile(original, 0, factor, SubtitleFpsMode.AUTO)
                                status = if (player.loadOnlineSubtitle(search.generation, original, transformed, subtitle.language, 0, subtitle.fps, SubtitleFpsMode.AUTO, factor, cues, repository)) loadedText else staleText
                            }
                        }
                    }
                }
            }
            if (active != null) {
                val current = active!!
                val formats by player.formats.collectAsState()
                val modeLabels = listOf(R.string.vod_os_fps_auto, R.string.vod_os_fps_normal, R.string.vod_os_fps_pal_film, R.string.vod_os_fps_film_pal)
                var syncOpen by remember(current.original) { mutableStateOf(false) }
                var cueIndex by remember(current.original) { mutableStateOf(0) }
                var syncError by remember { mutableStateOf(false) }
                val syncFocus = remember { FocusRequester() }
                fun closeSync() { syncOpen = false; scope.launch { withFrameNanos { }; syncFocus.requestFocus() } }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(-5000L, -500L).forEach { step ->
                        SubtitleAction(stringResource(R.string.vod_os_step, step / 1000.0), Modifier.weight(.8f)) {
                            changeDelay((delayMs + step).coerceIn(-600000L, 600000L))
                        }
                    }
                    Text(stringResource(R.string.vod_os_delay, delayMs / 1000.0), color = Color.White,
                        fontSize = 13.sp, maxLines = 2, modifier = Modifier.weight(1.1f))
                    listOf(500L, 5000L).forEach { step ->
                        SubtitleAction(stringResource(R.string.vod_os_step, step / 1000.0), Modifier.weight(.8f)) {
                            changeDelay((delayMs + step).coerceIn(-600000L, 600000L))
                        }
                    }
                    SubtitleAction(stringResource(modeLabels[current.fpsMode.ordinal]), Modifier.weight(1.4f), selected = true) {
                        player.setOnlineSubtitleDelay(repository, delayMs, SubtitleFpsMode.values()[(current.fpsMode.ordinal + 1) % 4])
                    }
                    SubtitleAction(stringResource(R.string.vod_os_sync), Modifier.weight(1.4f).focusRequester(syncFocus), current.cues.isNotEmpty()) {
                        cueIndex = current.cues.indexOfFirst { (it.startMs * current.factor).toLong() + current.delayMs >= player.player.currentPosition }
                            .let { if (it < 0) current.cues.lastIndex else it }
                        syncError = false; syncOpen = true
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SubtitleAction(stringResource(R.string.vod_os_timing_reset)) { changeDelay(0) }
                    Text(stringResource(R.string.vod_os_fps_detected,
                        current.fps?.let { String.format(java.util.Locale.ROOT, "%.3f", it) } ?: "?",
                        formats.frameRate?.let { String.format(java.util.Locale.ROOT, "%.3f", it) } ?: "?"), color = muted, fontSize = 12.sp)
                }
                if (syncOpen) SubtitlePanel(stringResource(R.string.vod_os_sync), ::closeSync, translucent = true) { first ->
                    Text(stringResource(R.string.set_b_os_timing_help), color = muted, maxLines = 3)
                    val cue = current.cues.getOrNull(cueIndex)
                    Text(stringResource(R.string.vod_os_cue, cueIndex + 1, current.cues.size), color = muted)
                    Text(cue?.text.orEmpty(), color = Color.White, maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SubtitleAction(stringResource(R.string.vod_os_previous_cue), Modifier.weight(1f), cueIndex > 0) { cueIndex--; syncError = false }
                        SubtitleAction(stringResource(R.string.vod_os_next_cue), Modifier.weight(1f), cueIndex < current.cues.lastIndex) { cueIndex++; syncError = false }
                    }
                    if (syncError) Text(stringResource(R.string.vod_os_sync_range), color = muted)
                    SubtitleAction(stringResource(R.string.vod_os_set_now), Modifier.focusRequester(first), enabled = cue != null) {
                        if (cue != null && player.syncOnlineSubtitle(repository, cue)) closeSync() else syncError = true
                    }
                }
            }
        }
    }
}





/** Compact in-player picker; playback and the player surface remain mounted. */
@Composable
private fun RadioQuickList(
    stationId: String,
    favorites: List<WebRadioStation>,
    currentList: List<WebRadioStation>,
    selectedTab: RadioQueueSource,
    onTab: (RadioQueueSource) -> Unit,
    inputBlocked: Boolean,
    onPick: (WebRadioStation, List<WebRadioStation>, Int?) -> Unit,
) {
    val colors = LocalTheme.current.colors
    val stations = remember(selectedTab, favorites, currentList) {
        (if (selectedTab == RadioQueueSource.FAVORITES) favorites else currentList).distinctBy { it.id }
    }
    val listState = rememberLazyListState()
    val stationFocus = remember { FocusRequester() }
    val tabFocus = remember { FocusRequester() }
    val targetIndex = stations.indexOfFirst { it.id == stationId }.coerceAtLeast(0)
    LaunchedEffect(selectedTab, stations, inputBlocked) {
        if (!inputBlocked) {
            if (stations.isNotEmpty()) {
                listState.scrollToItem(targetIndex)
                androidx.compose.runtime.snapshotFlow {
                    listState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }
                }.first { it }
            }
            withFrameNanos { }
            if (stations.isEmpty()) tabFocus.requestFocus() else stationFocus.requestFocus()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(480.dp).heightIn(max = 430.dp).background(colors.panel, RoundedCornerShape(20.dp))
            .border(1.dp, colors.outline, RoundedCornerShape(20.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.webradio_quick_list_title), color = colors.text, fontSize = 22.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RadioQueueSource.entries.forEach { tab ->
                    FocusBox(onClick = { onTab(tab) }, modifier =
                        (if (tab == selectedTab) Modifier.focusRequester(tabFocus) else Modifier)) { focused ->
                        Text(stringResource(if (tab == RadioQueueSource.FAVORITES) R.string.webradio_tab_favorites else R.string.webradio_tab_current),
                            color = if (focused) colors.onFocus else colors.text, fontSize = 14.sp,
                            modifier = Modifier.background(if (focused) colors.focus else colors.cell, RoundedCornerShape(10.dp))
                                .border(1.dp, if (tab == selectedTab) colors.accent else colors.outline, RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                }
            }
            if (stations.isEmpty()) Text(stringResource(R.string.webradio_empty), color = colors.muted)
            LazyColumn(state = listState, modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(3.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(stations, key = { it.id }) { station ->
                    FocusBox(onClick = { if (!inputBlocked) onPick(station, stations, null) }, modifier =
                        (if (station.id == stations[targetIndex].id) Modifier.focusRequester(stationFocus) else Modifier)
                            .onPreviewKeyEvent { event ->
                                if (!inputBlocked && event.key in OK) {
                                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0)
                                        onPick(station, stations, event.nativeKeyEvent.keyCode)
                                    true
                                } else false
                            }) { focused ->
                        Row(Modifier.fillMaxWidth().background(if (focused) colors.focus else colors.cell, RoundedCornerShape(10.dp))
                            .padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            WebRadioLogo(station.logoUrl, Modifier.size(36.dp))
                            Text(station.name, color = if (focused) colors.onFocus else colors.text,
                                fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (station.id == stationId) Text("\u266b", color = if (focused) colors.onFocus else colors.accent)
                        }
                    }
                }
            }
        }
    }
}

/** Purely visual: the player's existing key handling and OSD retain focus. */
@Composable
private fun RadioStageOverlay(
    channel: org.imdtv.iptvtv.data.db.ChannelEntity?,
    name: String,
    logoSource: List<org.imdtv.iptvtv.data.settings.LogoKind>,
    icyTitle: String?,
    isPlaying: Boolean,
    logoUrl: String? = null,
    queue: List<WebRadioStation> = emptyList(),
    index: Int = -1,
    showHint: Boolean = false,
    station: WebRadioStation? = null,
) {
    val colors = LocalTheme.current.colors
    val liquidGlass = LocalTheme.current.id == ThemeId.LIQUID_GLASS
    val shape = RoundedCornerShape(28.dp)
    val pulse = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "radioStudio")
        val breathing by transition.animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ), label = "radioBreathing",
        )
        breathing
    } else 0f
    Box(Modifier.fillMaxSize().background(colors.panel).background(
        Brush.radialGradient(listOf(
            colors.accent.copy(alpha = if (isPlaying) 0.16f else 0.06f), Color.Transparent,
        )),
    ), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(horizontal = 24.dp, vertical = 16.dp).widthIn(max = 560.dp).fillMaxWidth()
                .background(colors.cell, shape)
                .then(if (liquidGlass) Modifier.glass(shape, smoked = true) else Modifier)
                .border(1.dp, colors.outline, shape).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.background(colors.panel.copy(alpha = 0.65f), RoundedCornerShape(50))
                    .border(1.dp, colors.outline, RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).background(if (isPlaying) colors.accent else colors.muted, CircleShape))
                Text("ON AIR", color = colors.muted, fontSize = 10.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
            Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(132.dp).border(1.5.dp,
                    colors.accent.copy(alpha = if (isPlaying) 0.10f + pulse * 0.12f else 0.08f), CircleShape))
                Box(Modifier.size(112.dp).border(1.5.dp,
                    colors.accent.copy(alpha = if (isPlaying) 0.18f + pulse * 0.20f else 0.12f), CircleShape))
                if (channel != null) ChannelLogo(channel, logoSource, Modifier.size(88.dp), fallback = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("\u266b", color = colors.accent, fontSize = 44.sp)
                    }
                })
                else WebRadioLogo(logoUrl, Modifier.size(88.dp))
            }
            Text(name, color = colors.text, fontSize = 24.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Row(Modifier.height(34.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(16) { bar ->
                    val distance = minOf(bar, 15 - bar)
                    val envelope = (distance + 1) / 8f
                    val wave = (kotlin.math.sin(pulse * kotlin.math.PI * 2 + distance * 0.55).toFloat() + 1f) / 2f
                    val height = if (isPlaying) (6f + 28f * envelope * (0.3f + 0.7f * wave)).dp else 6.dp
                    Box(Modifier.width(4.dp).height(height).background(
                        if (distance % 2 == 0) colors.accent else colors.accent.copy(alpha = 0.72f),
                        RoundedCornerShape(3.dp),
                    ))
                }
            }
            Text(icyTitle ?: stringResource(R.string.radio_live_fallback), color = colors.text, fontSize = 17.sp, maxLines = 2,
                modifier = Modifier.background(colors.panel.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .border(1.dp, colors.outline, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (station != null) {
                val badges = listOfNotNull(
                    station.countryName.ifBlank { station.countryCode }.trim().takeIf { it.isNotEmpty() },
                    "${station.bitrate} kbps".takeIf { station.bitrate > 0 },
                    station.tags.split(',').firstOrNull()?.trim()?.takeIf { it.isNotEmpty() },
                )
                if (badges.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    badges.forEach { badge ->
                        Text(badge, color = colors.muted, fontSize = 11.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                                .background(colors.panel.copy(alpha = 0.5f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
            }
            if (queue.size > 1 && index in queue.indices) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${index + 1} / ${queue.size}", color = colors.muted, fontSize = 14.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("‹ ${queue[(index - 1 + queue.size) % queue.size].name}", modifier = Modifier.weight(1f),
                            color = colors.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${queue[(index + 1) % queue.size].name} ›", modifier = Modifier.weight(1f),
                            color = colors.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
            if (showHint) Text(stringResource(R.string.webradio_stage_hint), color = colors.muted.copy(alpha = .7f),
                fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
