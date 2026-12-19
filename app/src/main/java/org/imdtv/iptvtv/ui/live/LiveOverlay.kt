package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.safeMarquee
import androidx.activity.compose.BackHandler
import org.imdtv.iptvtv.ui.hasCatchUp
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.ui.theme.glass
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.ui.theme.LocalTheme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import org.imdtv.iptvtv.data.sports.Fetched
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.Match
import org.imdtv.iptvtv.data.sports.spoilerFree
import androidx.tv.material3.Text
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.ui.ChannelLogo
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.player.badges
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.clockTime

/** Live programme information at the top; settings, Timeshift and recently watched channels at the bottom. */
@Composable
fun LiveOverlay(
    vm: LiveViewModel,
    onGuide: () -> Unit,
    onPick: (ChannelEntity) -> Unit,
    onTimeshift: () -> Unit,
    onAutoHidePaused: (Boolean) -> Unit = {},
    infoReadMode: Boolean = false,
    onMultiWatch: ((ChannelEntity) -> Unit)? = null,
    onChannelList: () -> Unit = {},
    sleepTimer: org.imdtv.iptvtv.ui.SleepTimerState = org.imdtv.iptvtv.ui.SleepTimerState(),
    onSleepTimerCancel: () -> Unit = {},
    onSleepTimerMinutes: (Int) -> Unit = {},
    onSleepTimerEndOfProgram: (GuideProgramme) -> Unit = {},
) {
    val entry by vm.entry.collectAsState()
    val now by vm.now.collectAsState()
    val focused by vm.focused.collectAsState()
    val playbackChannel by vm.playbackChannel.collectAsState()
    val playbackProgrammes by vm.playbackProgrammes.collectAsState()
    val channels by vm.channels.collectAsState()
    val programmes by vm.programmes.collectAsState()
    val recents by vm.recents.collectAsState()
    val recentProgs by vm.recentProgrammes.collectAsState()
    val strip by vm.strip.collectAsState()
    val logoSource by vm.logoSource.collectAsState()
    val formats by vm.player.formats.collectAsState()
    val timeshift by vm.player.timeshiftUiState.collectAsState()
    val settings by vm.settings.collectAsState()
    val liveSports by vm.liveSportsMatches.collectAsState()
    val explicitGame by vm.explicitSportsGame.collectAsState()
    val colors = LocalTheme.current.colors
    var quickSwitcherOpen by remember { mutableStateOf(false) }
    var matchPanelOpen by remember { mutableStateOf(false) }
    val matchInfoFocus = remember { FocusRequester() }
    var returnMatchInfoFocus by remember { mutableStateOf(false) }
    LaunchedEffect(vm) { vm.refreshLiveMatchesIfStale() }
    BackHandler(enabled = quickSwitcherOpen) { quickSwitcherOpen = false }
    val channel = playbackChannel ?: channels.find { it.id == focused?.id } ?: focused
    val currentLiveGame = remember(liveSports, explicitGame, channel?.id, channel?.mergedInto) {
        channel?.let { ch ->
            explicitGame?.takeIf { it.first == ch.id || it.first == ch.mergedInto }?.second
                ?: liveSports.matches.firstOrNull {
                    it.game.state == GameState.IN && (
                        it.onTv.ch.id == ch.id ||
                            (ch.mergedInto != null && it.onTv.ch.id == ch.mergedInto) ||
                            it.onTv.ch.mergedInto == ch.id
                        )
                }?.game
        }
    }
    LaunchedEffect(channel?.id, currentLiveGame == null) { matchPanelOpen = false }
    LaunchedEffect(matchPanelOpen, returnMatchInfoFocus) {
        if (!matchPanelOpen && returnMatchInfoFocus) {
            withFrameNanos { }
            if (currentLiveGame != null) runCatching { matchInfoFocus.requestFocus() }
            returnMatchInfoFocus = false
        }
    }
    val ch = channel ?: return
    val progs = if (playbackProgrammes.first == ch.id) playbackProgrammes.second
        else programmes[ch.id] ?: recentProgs[ch.id].orEmpty()
    val cur = progs.firstOrNull { it.start <= now && now < it.stop }
    val restartProgramme = cur?.takeIf { it.start > 0 }
    val showRestart = settings.catchUpOn && ch.hasCatchUp && restartProgramme != null
    val showTimeshift = timeshift.isActive || timeshift.isPreparing
    val next = progs.firstOrNull { it.start >= (cur?.stop ?: now) }
    val progress = cur?.let { ((now - it.start).toFloat() / (it.stop - it.start)).coerceIn(0f, 1f) }

    val plus = LocalTheme.current.id == ThemeId.CELESTIAL_PLUS
    val small = true
    var sleepOpen by remember { mutableStateOf(false) }
    var returnSleepFocus by remember { mutableStateOf(false) }
    val sleepFocus = remember { FocusRequester() }
    fun closeSleep() { returnSleepFocus = true; sleepOpen = false }
    LaunchedEffect(sleepOpen) {
        if (!sleepOpen && returnSleepFocus) {
            withFrameNanos { }
            runCatching { sleepFocus.requestFocus() }
            returnSleepFocus = false
        }
    }
    val settingsFocus = remember { FocusRequester() }
    val restartFocus = remember { FocusRequester() }
    val timeshiftActionFocus = remember { FocusRequester() }
    val liveSportsFocus = remember { FocusRequester() }
    val firstRecentFocus = remember { FocusRequester() }
    var overlayHeightPx by remember { mutableStateOf(0) }
    var settingsButtonPosition by remember { mutableStateOf<androidx.compose.ui.unit.IntOffset?>(null) }
    val initialActionFocus = when {
        showRestart -> restartFocus
        showTimeshift -> timeshiftActionFocus
        else -> settingsFocus
    }
    val recentActionFocus = remember { FocusRequester() }
    val multiWatchFocus = remember { FocusRequester() }
    var recentOrigin by remember { mutableStateOf<FocusRequester?>(null) }
    val recentRowVisible = recentOrigin != null && recents.isNotEmpty() && !infoReadMode
    fun collapseRecents() {
        val target = when (recentOrigin) {
            restartFocus -> restartFocus.takeIf { showRestart }
            timeshiftActionFocus -> timeshiftActionFocus.takeIf { showTimeshift }
            liveSportsFocus -> liveSportsFocus.takeIf { liveSports.loaded }
            matchInfoFocus -> matchInfoFocus.takeIf { currentLiveGame != null }
            recentActionFocus -> recentActionFocus.takeIf { recents.isNotEmpty() }
            else -> recentOrigin
        } ?: settingsFocus
        recentOrigin = null
        if (!runCatching { target.requestFocus() }.getOrDefault(false))
            runCatching { settingsFocus.requestFocus() }
    }
    fun Modifier.recentAction(requester: FocusRequester) = focusRequester(requester).onPreviewKeyEvent { event ->
        if (event.key == Key.DirectionDown && event.type == KeyEventType.KeyDown && recents.isNotEmpty()) {
            recentOrigin = requester
            true
        } else false
    }
    BackHandler(enabled = recentRowVisible) { collapseRecents() }
    LaunchedEffect(recentRowVisible) {
        if (recentRowVisible) {
            withFrameNanos { }
            firstRecentFocus.requestFocus()
        } else if (recentOrigin != null) collapseRecents()
    }
    val infoCardFocus = remember { FocusRequester() }
    var infoCardHasFocus by remember { mutableStateOf(false) }
    val descriptionScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var initialFocusSet by remember { mutableStateOf(false) }
    val menus = remember(vm) { GuideState(vm, 0, androidx.compose.foundation.lazy.LazyListState(), false, previews = false) }
    // The player menu opens above the Settings button, not mid-screen (#28).
    val anchorX = if (small) 48.dp + (if (showRestart) 116.dp + 10.dp else 0.dp) +
        (if (showTimeshift) 88.dp + 10.dp else 0.dp) else 48.dp + 190.dp + 10.dp
    val anchor = with(androidx.compose.ui.platform.LocalDensity.current) {
        val settingsPosition = settingsButtonPosition
        androidx.compose.ui.unit.IntOffset(
            settingsPosition?.x ?: anchorX.roundToPx(),
            settingsPosition?.let { it.y - overlayHeightPx - 8.dp.roundToPx() }
                ?: -(ROW_BOTTOM + ACTION_HEIGHT + (if (recentRowVisible) ROW_HEIGHT + ACTION_SPACING else 0.dp) + 8.dp).roundToPx(),
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(org.imdtv.iptvtv.ui.LocalMenuAnchor provides anchor) { GuideMenus(vm, menus) }
    // Keys in a menu (a dialog) don't reach the full-screen timer: hold the overlay open while one shows.
    val menuOpen = menus.menu != null
    val actionOverlayOpen = menuOpen || sleepOpen || quickSwitcherOpen || matchPanelOpen
    val reminderVisible = org.imdtv.iptvtv.ui.PromptVisibility.reminderVisible
    LaunchedEffect(menuOpen, recentRowVisible, sleepOpen, reminderVisible, matchPanelOpen, quickSwitcherOpen) {
        onAutoHidePaused(menuOpen || recentRowVisible || sleepOpen || reminderVisible || matchPanelOpen || quickSwitcherOpen)
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onAutoHidePaused(false) } }
    LaunchedEffect(showRestart, showTimeshift, infoReadMode, reminderVisible) {
        if (initialFocusSet || infoReadMode || reminderVisible) return@LaunchedEffect
        withFrameNanos { }
        runCatching { initialActionFocus.requestFocus() }
        initialFocusSet = true
    }
    LaunchedEffect(infoReadMode) {
        if (infoReadMode && !reminderVisible) {
            withFrameNanos { }
            runCatching { infoCardFocus.requestFocus() }
        }
    }

    if (sleepOpen) org.imdtv.iptvtv.ui.SleepTimerDialog(
        sleepTimer, onSleepTimerCancel, onSleepTimerMinutes, ::closeSleep,
        programme = cur, onEndOfProgram = onSleepTimerEndOfProgram, bgAlpha = 0.84f,
    )
    Box(Modifier.fillMaxSize().onGloballyPositioned { overlayHeightPx = it.size.height }) {
        if (!infoReadMode) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x99000000), .18f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.45f to Color.Transparent, .75f to Color(0xD9000000), 1f to Color(0xF2000000))))
            Text(entry?.title.orEmpty(), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 28.dp))
        }
        Text(clockTime(now), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 48.dp, top = 26.dp))

        if (!actionOverlayOpen) Column(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(top = 64.dp)) {
            val liquid = LocalTheme.current.id == ThemeId.LIQUID_GLASS
            val cardShape = RoundedCornerShape(14.dp)
            val themeCardColor = lerp(colors.bg.first(), colors.cell, .18f).copy(alpha = 1f)
            val cardBackground = (if (themeCardColor.luminance() > .35f) {
                Color.Black.copy(alpha = .72f).compositeOver(themeCardColor)
            } else themeCardColor).copy(alpha = .92f)
            val cardModifier = Modifier
                .padding(horizontal = if (liquid) 36.dp else 48.dp)
                .clip(cardShape)
                .background(cardBackground, cardShape)
                .then(if (liquid) Modifier.glass(cardShape, smoked = true) else Modifier)
                .border(1.dp, colors.accent.copy(alpha = .40f), cardShape)
                .padding(12.dp)
                .then(if (infoReadMode) Modifier
                    .focusRequester(infoCardFocus)
                    .onFocusChanged { infoCardHasFocus = it.hasFocus }
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                            (event.key == androidx.compose.ui.input.key.Key.DirectionUp ||
                                event.key == androidx.compose.ui.input.key.Key.DirectionDown)) {
                            val amount = if (event.key == androidx.compose.ui.input.key.Key.DirectionUp) -56 else 56
                            scope.launch {
                                descriptionScroll.scrollTo(
                                    (descriptionScroll.value + amount).coerceIn(0, descriptionScroll.maxValue),
                                )
                            }
                            true
                        } else false
                    } else Modifier)
            Row(cardModifier, verticalAlignment = Alignment.Top) {
                Box(Modifier.size(84.dp, 60.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
                    ChannelLogo(ch, logoSource, Modifier.fillMaxSize().padding(6.dp), fontSize = 18.sp)
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(cur?.title ?: stringResource(R.string.live_no_guide_info), fontSize = 24.sp * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = FontWeight.SemiBold, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = infoReadMode && infoCardHasFocus))
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (cur != null && progress != null) {
                            Text("${clockTime(cur.start)} – ${clockTime(cur.stop)}", fontSize = 13.sp, color = Color.White)
                            Box(Modifier.size(if (plus) 200.dp else 120.dp, if (plus) 4.dp else 3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(if (plus) LocalTheme.current.colors.focus else Color.White))
                            }
                            Text(stringResource(R.string.live_overlay_min_left, ((cur.stop - now + 59_999) / 60_000).toInt()), fontSize = 13.sp, color = LocalTheme.current.colors.muted)
                        }
                    }
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val number = (ch.customNumber ?: ch.number)?.takeIf { org.imdtv.iptvtv.ui.LocalShowNumbers.current }?.let { "$it  " }.orEmpty()
                        Text(number + ch.displayName(strip), fontSize = 14.sp * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).safeMarquee(enabled = infoReadMode && infoCardHasFocus))
                        if (ch.hasCatchUp) CatchUpClock(LocalTheme.current.colors.accent)
                        badges(formats).forEach { b ->
                            Text(b, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                                modifier = Modifier.border(1.dp, Color(0xB3FFFFFF), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                    }
                    cur?.desc?.takeIf { it.isNotBlank() }?.let {
                        Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = Color(0xFFDDE3F0),
                            maxLines = if (infoReadMode) Int.MAX_VALUE else if (plus) 2 else 3,
                            overflow = if (infoReadMode) TextOverflow.Clip else TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp).fillMaxWidth(.75f)
                                .then(if (infoReadMode) Modifier.heightIn(max = 260.dp).verticalScroll(descriptionScroll) else Modifier))
                    }
                    next?.let {
                        Text(stringResource(R.string.live_overlay_next, clockTime(it.start), it.title), fontSize = 13.sp, color = LocalTheme.current.colors.muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        if (!infoReadMode && !plus) Box(Modifier.align(Alignment.BottomStart)
            .padding(bottom = ROW_BOTTOM + ACTION_HEIGHT + (if (recentRowVisible) ROW_HEIGHT + ACTION_SPACING else 0.dp) + 14.dp)
            .fillMaxWidth().height(2.dp).background(Color(0x33FFFFFF))) {
            if (progress != null) Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Color.White))
        }
        if (!infoReadMode) Column(
            Modifier.align(Alignment.BottomStart).padding(start = 48.dp, end = 48.dp, bottom = ROW_BOTTOM)
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(ACTION_SPACING),
        ) {
            val settingsMenu = { menus.menu = GuideMenu.Player(ch) }
            LazyRow(
                Modifier.fillMaxWidth().height(ACTION_HEIGHT),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (showRestart) {
                    item(key = "restart") {
                        OverlayActionPill(
                            label = stringResource(R.string.live_overlay_restart),
                            icon = Icons.Rounded.Replay,
                            modifier = Modifier.recentAction(restartFocus),
                            onClick = { restartProgramme?.let { vm.playCatchUp(ch, it) } },
                        )
                    }
                }
                if (showTimeshift) {
                    item(key = "timeshift") {
                        OverlayActionPill(
                            label = stringResource(R.string.ts_button),
                            icon = Icons.Rounded.History,
                            modifier = Modifier.recentAction(timeshiftActionFocus),
                            onClick = onTimeshift,
                        )
                    }
                }
                item(key = "settings") {
                    OverlayActionPill(
                        label = stringResource(R.string.live_overlay_settings),
                        iconRes = R.drawable.ic_tab_settings,
                        modifier = Modifier.onGloballyPositioned {
                            val position = it.positionInRoot()
                            settingsButtonPosition = androidx.compose.ui.unit.IntOffset(position.x.toInt(), position.y.toInt())
                        }.recentAction(settingsFocus),
                        onClick = settingsMenu,
                    )
                }
                item(key = "sleep-timer") {
                    OverlayActionPill(
                        label = if (sleepTimer.active) stringResource(R.string.sleep_timer_pill_active_fmt, sleepTimer.remainingMinutes)
                            else stringResource(R.string.sleep_timer_pill_label),
                        modifier = Modifier.recentAction(sleepFocus),
                        icon = Icons.Rounded.History,
                        onClick = { sleepOpen = true },
                    )
                }
                item(key = "multi-watch") {
                    OverlayActionPill(
                        label = "Multiview",
                        icon = Icons.Rounded.Add,
                        modifier = Modifier.recentAction(multiWatchFocus),
                        onClick = { onMultiWatch?.invoke(ch) },
                    )
                }
                if (liveSports.loaded) {
                    item(key = "live-sports") {
                        OverlayActionPill(
                            label = stringResource(R.string.sports_live_games_now),
                            icon = Icons.Rounded.SportsSoccer,
                            modifier = Modifier.recentAction(liveSportsFocus),
                            onClick = { quickSwitcherOpen = true },
                        )
                    }
                }
                if (currentLiveGame != null) {
                    item(key = "match-info") {
                        OverlayActionPill(
                            label = stringResource(R.string.sports_live_match_info),
                            icon = Icons.Rounded.SportsSoccer,
                            modifier = Modifier.recentAction(matchInfoFocus),
                            onClick = { matchPanelOpen = true },
                        )
                    }
                }
            }
            if (recentRowVisible) {
                LazyRow(
                    Modifier.fillMaxWidth().height(ROW_HEIGHT),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(recents.take(8), key = { _, recent -> recent.id }) { index, r ->
                        val rp = recentProgs[r.id].orEmpty().firstOrNull { it.start <= now && now < it.stop }
                        val focusModifier = Modifier.onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                collapseRecents()
                                true
                            } else false
                        }
                        OverlayCard(
                            onClick = { onPick(r) },
                            modifier = (if (index == 0) Modifier.focusRequester(firstRecentFocus) else Modifier)
                                .then(focusModifier),
                        ) { f -> RecentCard(r, r.displayName(strip), rp, f, logoSource) }
                    }
                }
            }
        }
        if (!infoReadMode && quickSwitcherOpen) {
            LiveSportsQuickSwitcher(
                matches = liveSports.matches,
                onPick = { onPick(it) },
            )
        }
        if (matchPanelOpen && currentLiveGame != null) {
            LiveMatchDetailPanel(currentLiveGame, vm, settings.spoilerFree) {
                returnMatchInfoFocus = true
                matchPanelOpen = false
            }
        }
    }
}

@Composable
private fun LiveMatchDetailPanel(game: Game, vm: LiveViewModel, spoilerFree: Boolean, onClose: () -> Unit) {
    val colors = LocalTheme.current.colors
    var loaded by remember(game.id, game.league.id) { mutableStateOf<Fetched<Match>?>(null) }
    var loading by remember(game.id, game.league.id) { mutableStateOf(true) }
    LaunchedEffect(vm, game.id, game.league.id) {
        while (isActive) {
            try {
                loaded = vm.loadLiveMatchDetails(game)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Retain the last successful snapshot until the next refresh.
            } finally {
                loading = false
            }
            delay(30_000)
        }
    }
    val shownMatch = if (spoilerFree) loaded?.value?.spoilerFree() else loaded?.value
    val shownGame = shownMatch?.game ?: if (spoilerFree) game.spoilerFree() else game
    val listState = rememberLazyListState()
    val listFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    Popup(alignment = Alignment.CenterEnd, onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        BackHandler(onBack = onClose)
        LaunchedEffect(Unit) {
            withFrameNanos { }
            listFocus.requestFocus()
        }
        Column(
            Modifier.width(440.dp).fillMaxHeight().background(colors.vodCard.copy(alpha = 0.85f)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.sports_live_match_info), color = colors.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(shownGame.home.name, modifier = Modifier.weight(1f), color = colors.text, fontSize = 17.sp)
                val score = if (!spoilerFree && !shownGame.home.score.isNullOrBlank() && !shownGame.away.score.isNullOrBlank())
                    "${shownGame.home.score} : ${shownGame.away.score}" else "VS"
                Text(score, color = colors.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(shownGame.away.name, modifier = Modifier.weight(1f), color = colors.text, fontSize = 17.sp, textAlign = TextAlign.End)
            }
            Text(shownGame.detail, color = colors.text.copy(alpha = .75f), fontSize = 14.sp)
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().focusRequester(listFocus)
                    .onPreviewKeyEvent { event ->
                        when (event.key) {
                            Key.DirectionUp, Key.DirectionDown -> {
                                if (event.type == KeyEventType.KeyDown) scope.launch {
                                    listState.scrollBy(if (event.key == Key.DirectionUp) -100f else 100f)
                                }
                                true
                            }
                            else -> false
                        }
                    }.focusable(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (spoilerFree) item {
                    Text(stringResource(R.string.sports_live_spoiler_hidden), color = colors.text.copy(alpha = .75f), fontSize = 13.sp)
                }
                shownMatch?.venue?.takeIf { it.isNotBlank() }?.let { venue ->
                    item { Text(venue, color = colors.text.copy(alpha = .75f), fontSize = 13.sp) }
                }
                val events = shownMatch?.events.orEmpty()
                if (events.isNotEmpty()) {
                    item { MatchPanelHeading(stringResource(R.string.sports_live_events)) }
                    itemsIndexed(events) { _, ev ->
                        Text("${ev.minute}  ${ev.kind}  ${ev.who.joinToString(", ")}", color = colors.text, fontSize = 14.sp)
                    }
                }
                val stats = shownMatch?.stats.orEmpty()
                if (stats.isNotEmpty()) {
                    item { MatchPanelHeading(stringResource(R.string.sports_live_stats)) }
                    itemsIndexed(stats) { _, stat ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stat.away, color = colors.text, fontSize = 14.sp)
                            Text(stat.label, modifier = Modifier.weight(1f), textAlign = TextAlign.Center, color = colors.text, fontSize = 14.sp)
                            Text(stat.home, color = colors.text, fontSize = 14.sp)
                        }
                    }
                }
                val teams = shownMatch?.teams.orEmpty().filter { it.starters.isNotEmpty() || it.subs.isNotEmpty() }
                if (teams.isNotEmpty()) {
                    item { MatchPanelHeading(stringResource(R.string.sports_live_lineups)) }
                    teams.forEach { team ->
                        item { Text(team.side.name, color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                        itemsIndexed(team.starters + team.subs) { _, player ->
                            Text(listOf(player.jersey, player.name, player.position).filter { it.isNotBlank() }.joinToString("  "), color = colors.text, fontSize = 14.sp)
                        }
                    }
                }
                if (events.isEmpty() && stats.isEmpty() && teams.isEmpty()) item {
                    if (loading) Text("…", color = colors.text, fontSize = 20.sp)
                    else Text(stringResource(R.string.sports_live_no_details), color = colors.text.copy(alpha = .75f), fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun MatchPanelHeading(text: String) {
    Text(text, color = LocalTheme.current.colors.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun LiveSportsQuickSwitcher(
    matches: List<org.imdtv.iptvtv.ui.sports.MatchedLiveGame>,
    onPick: (ChannelEntity) -> Unit,
) {
    val colors = LocalTheme.current.colors
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(matches) {
        if (matches.isNotEmpty()) {
            withFrameNanos { }
            runCatching { firstFocus.requestFocus() }
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
            .focusGroup(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth(.78f).fillMaxHeight(.82f)
                .clip(RoundedCornerShape(14.dp)).background(colors.panel.copy(alpha = minOf(colors.panel.alpha, 0.85f)))
                .border(1.dp, colors.accent.copy(alpha = .65f), RoundedCornerShape(14.dp))
                .padding(18.dp),
        ) {
            Text(stringResource(R.string.sports_live_games_now), fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = colors.accent, modifier = Modifier.padding(bottom = 12.dp))
            if (matches.isEmpty()) {
                Text(stringResource(R.string.sports_live_games_empty), fontSize = 16.sp, color = colors.muted)
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(matches, key = { index, match -> "${match.game.id}:${match.onTv.ch.id}:$index" }) { index, match ->
                        val game = match.game
                        val score = if (game.home.score != null || game.away.score != null)
                            "${game.home.score.orEmpty()} : ${game.away.score.orEmpty()}" else null
                        val teams = "${game.home.name} – ${game.away.name}"
                        val status = game.detail.takeIf { it.isNotBlank() } ?: stringResource(R.string.sports_live_now)
                        val accessibility = stringResource(R.string.sports_live_switch_to, teams, match.onTv.ch.name)
                        FocusBox(
                            onClick = { onPick(match.onTv.ch) },
                            modifier = (if (index == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                .fillMaxWidth().height(68.dp).semantics { contentDescription = accessibility },
                        ) { focused ->
                            Row(
                                Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                                    .background(if (focused) colors.focus else colors.cell)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(teams + (score?.let { "  $it" } ?: ""), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                        color = if (focused) colors.onFocus else colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
                                    Text(status, fontSize = 13.sp,
                                        color = if (focused) colors.onFocus.copy(alpha = .8f) else colors.muted, maxLines = 1)
                                }
                                Spacer(Modifier.width(14.dp))
                                Text(stringResource(R.string.sports_on_channel, match.onTv.ch.name), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                    color = if (focused) colors.onFocus else colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
                            }
                        }
                    }
                }
            }
        }
    }
}

private val ACTION_HEIGHT = 32.dp
private val ACTION_SPACING = 10.dp
private val ROW_HEIGHT = 78.dp
private val ROW_BOTTOM = 24.dp

@Composable
fun TimeshiftOnlyOverlay(player: org.imdtv.iptvtv.player.PlayerManager) {
    val state by player.timeshiftUiState.collectAsState()
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { primaryFocus.requestFocus() }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        TimeshiftRow(player, state, primaryFocus)
    }
}

@Composable
private fun OverlayActionPill(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconRes: Int? = null,
    onClick: () -> Unit,
) {
    val colors = LocalTheme.current.colors
    val shape = RoundedCornerShape(ACTION_HEIGHT / 2)
    FocusBox(onClick = onClick, modifier = modifier.width(122.dp).height(ACTION_HEIGHT)) { focused ->
        val liquid = LocalTheme.current.id == ThemeId.LIQUID_GLASS
        val foreground = if (focused) colors.onFocus else colors.text
        Row(
            Modifier.fillMaxSize().clip(shape)
                .then(
                    when {
                        focused -> Modifier.background(colors.accent)
                        liquid -> Modifier.glass(shape, smoked = true)
                        else -> Modifier.background(colors.cell)
                    },
                )
                .border(1.dp, if (focused) colors.accent else colors.outline, shape)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                androidx.tv.material3.Icon(icon, label, tint = foreground, modifier = Modifier.size(14.dp))
            }
            if (iconRes != null) {
                androidx.tv.material3.Icon(androidx.compose.ui.res.painterResource(iconRes), label,
                    tint = foreground, modifier = Modifier.size(14.dp))
            }
            Text(label, modifier = Modifier.weight(1f), color = foreground, fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun OverlayCard(onClick: () -> Unit, modifier: Modifier = Modifier, width: androidx.compose.ui.unit.Dp = 190.dp, content: @Composable (Boolean) -> Unit) {
    val colors = LocalTheme.current.colors
    FocusBox(onClick = onClick, modifier = modifier.width(width).fillMaxHeight()) { f ->
        val smoked = !f && LocalTheme.current.id == ThemeId.LIQUID_GLASS
        Box(Modifier.fillMaxSize().then(if (smoked) Modifier.glass(RoundedCornerShape(6.dp), smoked = true)
            else Modifier.clip(RoundedCornerShape(6.dp)).background(if (f) colors.focus else colors.cell))) { content(f) }
    }
}

@Composable
private fun RecentCard(ch: ChannelEntity, name: String, cur: GuideProgramme?, focused: Boolean, logoSource: List<LogoKind>) {
    val colors = LocalTheme.current.colors
    val fg = if (focused) colors.onFocus else colors.text
    Row(Modifier.fillMaxSize().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp, 34.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
            ChannelLogo(ch, logoSource, Modifier.fillMaxSize().padding(3.dp), fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(((ch.customNumber ?: ch.number)?.takeIf { org.imdtv.iptvtv.ui.LocalShowNumbers.current }?.let { "$it  " }.orEmpty()) + name, fontSize = 12.sp * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = FontWeight.SemiBold,
                color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
            Text(cur?.title ?: stringResource(R.string.live_no_guide_info), fontSize = 11.sp * org.imdtv.iptvtv.ui.LocalTitleScale.current, color = fg.copy(alpha = .75f), maxLines = if (focused) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
        }
    }
}

/** Compact transport row; arrow seeking is confined to the focusable timeline. */
@Composable
private fun TimeshiftRow(player: org.imdtv.iptvtv.player.PlayerManager,
    state: org.imdtv.iptvtv.player.timeshift.TimeshiftUiState, primaryFocus: FocusRequester) {
    val colors = LocalTheme.current.colors
    val liveFocus = primaryFocus
    val pauseFocus = remember { FocusRequester() }
    val back10Focus = remember { FocusRequester() }
    val forward10Focus = remember { FocusRequester() }
    val timelineFocus = remember { FocusRequester() }
    val shape = RoundedCornerShape(12.dp)
    // Keep even light Autumn surfaces dark, with only a hint of the theme's tint.
    val glass = lerp(lerp(Color(0xFF0E1118), colors.cell.copy(alpha = 1f), .08f),
        colors.accent.copy(alpha = 1f), .04f).copy(alpha = .58f)
    val muted = Color.White.copy(alpha = .68f)
    Column(Modifier.padding(horizontal = 48.dp, vertical = 2.dp).fillMaxWidth()
        .focusGroup()
        .background(glass, shape).border(1.dp, Color.White.copy(alpha = .14f), shape)
        .padding(horizontal = 10.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TimeshiftButton(stringResource(if (state.isPaused) R.string.ts_resume else R.string.ts_pause),
                Modifier.width(38.dp).focusProperties {
                    left = liveFocus
                    right = back10Focus
                    up = FocusRequester.Cancel
                    down = timelineFocus
                }, icon = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                focusRequester = pauseFocus) { player.togglePause() }
            TimeshiftButton(stringResource(R.string.ts_back10), Modifier.width(44.dp).focusProperties {
                left = pauseFocus
                right = forward10Focus
                up = FocusRequester.Cancel
                down = timelineFocus
            }, focusRequester = back10Focus) { player.seekRelativeMs(-10_000) }
            val label = stringResource(R.string.ts_timeline)
            val fraction = (state.positionMs.toFloat() / state.bufferDurationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
            TimeshiftControl(onClick = { player.togglePause() }, timeline = true, focusRequester = timelineFocus,
                modifier = Modifier.weight(1f).fillMaxHeight()
                .focusProperties {
                    up = liveFocus
                    down = FocusRequester.Cancel
                }
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress { value ->
                        player.seekRelativeMs((value.coerceIn(0f, 1f) * state.bufferDurationMs).toLong() - state.positionMs); true
                    }
                }
                .onPreviewKeyEvent { event ->
                    if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) {
                        if (event.type == KeyEventType.KeyDown) player.seekRelativeMs(if (event.key == Key.DirectionLeft) -10_000 else 10_000)
                        true
                    } else false
                }) { focused ->
                Canvas(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
                    val radius = (if (focused) 5.dp else 4.dp).toPx()
                    val trackHeight = (if (focused) 4.dp else 3.dp).toPx()
                    val start = Offset(radius, size.height / 2f)
                    val end = Offset((size.width - radius).coerceAtLeast(radius), start.y)
                    val thumb = Offset(start.x + (end.x - start.x) * fraction, start.y)
                    drawLine(Color.White.copy(alpha = .22f), start, end, trackHeight, StrokeCap.Round)
                    if (fraction > 0f) drawLine(colors.focus, start, thumb, trackHeight, StrokeCap.Round)
                    drawCircle(colors.focus, radius, thumb)
                }
            }
            TimeshiftButton(stringResource(R.string.ts_forward10), Modifier.width(44.dp).focusProperties {
                left = back10Focus
                right = liveFocus
                up = FocusRequester.Cancel
                down = timelineFocus
            }, focusRequester = forward10Focus) { player.seekRelativeMs(10_000) }
            Row(Modifier.wrapContentWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (state.isAtLiveEdge) stringResource(R.string.ts_live_badge) else org.imdtv.iptvtv.player.timeshift.delayLabel(state.liveOffsetMs),
                    color = Color.White, fontSize = 11.5.sp, maxLines = 1)
                Text(stringResource(when (state.storageTarget) {
                    org.imdtv.iptvtv.data.settings.TimeshiftTarget.SMB -> R.string.ts_badge_smb
                    org.imdtv.iptvtv.data.settings.TimeshiftTarget.USB -> R.string.ts_badge_usb
                    else -> R.string.ts_badge_cache
                }), color = muted, fontSize = 11.sp, maxLines = 1)
            }
            TimeshiftButton(stringResource(R.string.ts_live), Modifier.wrapContentWidth()
                .focusProperties {
                    left = forward10Focus
                    right = pauseFocus
                    up = FocusRequester.Cancel
                    down = timelineFocus
                }, horizontalPadding = 12.dp, focusRequester = liveFocus) { player.jumpToLive() }
        }
        if (state.isPreparing) Text(stringResource(R.string.ts_preparing), color = muted, fontSize = 11.sp, maxLines = 1)
        if (state.bufferTrimmedNotice) Text(stringResource(R.string.ts_trimmed), color = muted, fontSize = 11.sp, maxLines = 1)
    }
}

/** Local focus styling avoids FocusBox's additional theme-dependent outline. */
@Composable
private fun TimeshiftControl(onClick: () -> Unit, modifier: Modifier, timeline: Boolean = false,
    focusRequester: FocusRequester? = null,
    content: @Composable (Boolean) -> Unit) {
    val colors = LocalTheme.current.colors
    var focused by remember { mutableStateOf(false) }
    val self = remember { FocusRequester() }
    val targetFocus = focusRequester ?: self
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.height(32.dp)
        .background(if (timeline) Color.Transparent else if (focused) colors.focus else Color.White.copy(alpha = .06f), shape)
        .then(if (timeline && focused) Modifier.border(1.dp, colors.focus.copy(alpha = .68f), shape) else Modifier)
        .focusRequester(targetFocus)
        .onFocusChanged { focused = it.isFocused }
        .clickable(remember { MutableInteractionSource() }, indication = null,
            onClick = { runCatching { targetFocus.requestFocus() }; onClick() }),
        contentAlignment = Alignment.Center) { content(focused) }
}

@Composable
private fun TimeshiftButton(label: String, modifier: Modifier, icon: ImageVector? = null,
    horizontalPadding: Dp = 4.dp, focusRequester: FocusRequester? = null, click: () -> Unit) {
    val colors = LocalTheme.current.colors
    TimeshiftControl(onClick = click, modifier = modifier, focusRequester = focusRequester) { focused ->
        val foreground = if (focused) colors.onFocus else Color.White
        if (icon != null) {
            androidx.tv.material3.Icon(icon, contentDescription = label, tint = foreground, modifier = Modifier.size(20.dp))
        } else {
            Text(label, color = foreground, fontSize = 11.5.sp, maxLines = 1,
                modifier = Modifier.padding(horizontal = horizontalPadding))
        }
    }
}

/** Passive game OSD without focus or key handlers. */
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.SportsZapInfo(game: Game, hideScores: Boolean) {
    val shown = if (hideScores) game.spoilerFree() else game
    Text(text = listOf("${shown.home.short} / ${shown.away.short}", shown.detail).filter { it.isNotBlank() }.joinToString("  |  "), color = Color.White,
        modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp).background(Color.Black.copy(alpha = .8f)).padding(16.dp))
}
