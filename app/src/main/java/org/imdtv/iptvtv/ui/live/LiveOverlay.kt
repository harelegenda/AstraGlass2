package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.safeMarquee
import androidx.activity.compose.BackHandler
import org.imdtv.iptvtv.ui.hasCatchUp
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.ui.theme.glass
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.opaque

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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.platform.LocalDensity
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
import org.imdtv.iptvtv.data.sports.Side
import org.imdtv.iptvtv.data.sports.TeamColors
import org.imdtv.iptvtv.ui.sports.Badge
import org.imdtv.iptvtv.ui.sports.OnTv
import org.imdtv.iptvtv.ui.sports.SportsStatusBadge
import org.imdtv.iptvtv.ui.sports.SportsScoreStyle
import org.imdtv.iptvtv.ui.sports.gameCompetitionName
import org.imdtv.iptvtv.ui.sports.teamBand
import org.imdtv.iptvtv.ui.sports.teamInk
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
    val switcherSports by vm.liveSportsSwitcherMatches.collectAsState()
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
                if (switcherSports.loaded) {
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
                matches = switcherSports.matches,
                onPick = { onPick(it) },
            )
        }
        if (matchPanelOpen && currentLiveGame != null) {
            LiveMatchDetailPanel(currentLiveGame, vm, settings.spoilerFree,
                liveSports.matches.firstOrNull { it.game.id == currentLiveGame.id && it.onTv.ch.id == channel?.id }?.onTv,
                maxPanelHeight = with(LocalDensity.current) { overlayHeightPx.toDp() } - 24.dp -
                    (ROW_BOTTOM + ACTION_HEIGHT + (if (recentRowVisible) ROW_HEIGHT + ACTION_SPACING else 0.dp) + 28.dp),
            ) {
                returnMatchInfoFocus = true
                matchPanelOpen = false
            }
        }
    }
}

@Composable
private fun LiveMatchDetailPanel(game: Game, vm: LiveViewModel, spoilerFree: Boolean, tv: OnTv?, maxPanelHeight: Dp, onClose: () -> Unit) {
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
    val home = TeamColors.resolve(shownGame.league.sport, shownGame.home)
    val away = TeamColors.resolve(shownGame.league.sport, shownGame.away)
    val homeBand = teamBand(home, colors.cell.copy(alpha = 1f), colors.accent)
    val awayBand = teamBand(away, colors.cell.copy(alpha = 1f), colors.accent)
    fun marker(teamId: String?): Color = when (teamId) {
        home.id -> homeBand
        away.id -> awayBand
        else -> colors.outline
    }
    val listState = rememberLazyListState()
    val listFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    org.imdtv.iptvtv.ui.TrackModalPrompt()
    Popup(alignment = Alignment.TopEnd, onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        BackHandler(onBack = onClose)
        LaunchedEffect(Unit) {
            withFrameNanos { }
            listFocus.requestFocus()
        }
        Column(
            Modifier.padding(top = 24.dp, end = 24.dp).width(400.dp)
                .heightIn(max = maxPanelHeight.coerceAtLeast(0.dp)).wrapContentHeight()
                .clip(RoundedCornerShape(16.dp)).background(colors.panel.copy(alpha = 1f))
                .border(1.dp, colors.outline, RoundedCornerShape(16.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.sports_live_match_info), color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(gameCompetitionName(shownGame), color = colors.muted, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                SportsStatusBadge(shownGame, tv)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val showScore = !spoilerFree && !home.score.isNullOrBlank() && !away.score.isNullOrBlank()
                MatchPanelTeam(home, homeBand, showScore, Modifier.weight(1f))
                MatchPanelTeam(away, awayBand, showScore, Modifier.weight(1f))
            }
            val meta = listOfNotNull(shownGame.detail.takeIf { it.isNotBlank() }, shownMatch?.venue)
                .map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" \u2022 ")
            if (meta.isNotEmpty()) Text(meta, color = colors.muted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth().focusRequester(listFocus)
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
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (spoilerFree) item {
                    Text(stringResource(R.string.sports_live_spoiler_hidden), color = colors.text.copy(alpha = .75f), fontSize = 12.sp)
                }
                val events = shownMatch?.events.orEmpty()
                if (events.isNotEmpty()) {
                    item { MatchPanelHeading(stringResource(R.string.sports_live_events)) }
                    itemsIndexed(events) { _, ev ->
                        Row(Modifier.matchPanelCard().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.width(4.dp).height(16.dp).clip(RoundedCornerShape(2.dp)).background(marker(ev.teamId)))
                            Text(ev.minute, color = colors.muted, fontSize = 12.sp, modifier = Modifier.width(34.dp))
                            Text(listOf(ev.kind.toString(), ev.who.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")).filter { it.isNotBlank() }.joinToString("  "), color = colors.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
                val stats = shownMatch?.stats.orEmpty()
                if (stats.isNotEmpty()) {
                    item {
                        MatchPanelHeading(stringResource(R.string.sports_live_stats))
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(home.short, color = teamInk(homeBand), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(5.dp)).background(homeBand).padding(6.dp))
                            Text(away.short, color = teamInk(awayBand), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(5.dp)).background(awayBand).padding(6.dp))
                        }
                    }
                    itemsIndexed(stats) { _, stat ->
                        Row(Modifier.matchPanelCard().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stat.home, color = teamInk(homeBand), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(homeBand).padding(6.dp))
                            Text(stat.label, modifier = Modifier.weight(1f), textAlign = TextAlign.Center, color = colors.text, fontSize = 12.sp)
                            Text(stat.away, color = teamInk(awayBand), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(awayBand).padding(6.dp))
                        }
                    }
                }
                val teams = shownMatch?.teams.orEmpty().filter { it.starters.isNotEmpty() || it.subs.isNotEmpty() }
                if (teams.isNotEmpty()) {
                    item { MatchPanelHeading(stringResource(R.string.sports_live_lineups)) }
                    teams.forEach { team ->
                        item {
                            Row(Modifier.matchPanelCard().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.width(4.dp).height(16.dp).background(marker(team.side.id)))
                                Badge(team.side.logo, 20.dp)
                                Text(team.side.name, color = colors.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            }
                        }
                        itemsIndexed(team.starters + team.subs) { _, player ->
                            Text(listOf(player.jersey, player.name, player.position).filter { it.isNotBlank() }.joinToString("  "), color = colors.text, fontSize = 12.sp,
                                modifier = Modifier.matchPanelCard().padding(horizontal = 8.dp, vertical = 6.dp))
                        }
                    }
                }
                if (events.isEmpty() && stats.isEmpty() && teams.isEmpty()) item {
                    if (loading) Text("…", color = colors.text, fontSize = 16.sp)
                    else Text(stringResource(R.string.sports_live_no_details), color = colors.text.copy(alpha = .75f), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun Modifier.matchPanelCard(): Modifier {
    val colors = LocalTheme.current.colors
    val shape = RoundedCornerShape(10.dp)
    return fillMaxWidth().clip(shape).background(colors.cell.copy(alpha = 1f)).border(1.dp, colors.outline, shape)
}

@Composable
private fun MatchPanelTeam(side: Side, surface: Color, showScore: Boolean, modifier: Modifier) {
    val ink = teamInk(surface)
    Row(modifier.clip(RoundedCornerShape(8.dp)).background(surface).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Badge(side.logo, 22.dp)
        Text(side.name, color = ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (showScore) Text(side.score.orEmpty(), color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, style = SportsScoreStyle)
    }
}

@Composable
private fun MatchPanelHeading(text: String) {
    Text(text, color = LocalTheme.current.colors.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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
                .clip(RoundedCornerShape(14.dp)).background(colors.panel.copy(alpha = if (colors.opaque) 1f else minOf(colors.panel.alpha, 0.85f)))
                .border(1.dp, colors.accent.copy(alpha = .65f), RoundedCornerShape(14.dp))
                .padding(18.dp),
        ) {
            Text(stringResource(R.string.sports_live_games_now), fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = colors.accent, modifier = Modifier.padding(bottom = 12.dp))
            if (matches.isEmpty()) {
                Text(stringResource(R.string.sports_live_games_empty), fontSize = 16.sp, color = colors.muted)
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(matches, key = { _, match -> "${match.game.id}:${match.onTv.ch.providerId}:${match.onTv.ch.remoteId}" }) { index, match ->
                        val game = match.game
                        val home = remember(game.league.sport, game.home) { TeamColors.resolve(game.league.sport, game.home) }
                        val away = remember(game.league.sport, game.away) { TeamColors.resolve(game.league.sport, game.away) }
                        val teams = "${game.home.name} – ${game.away.name}"
                        val accessibility = stringResource(R.string.sports_live_switch_to, teams, match.onTv.ch.name)
                        FocusBox(
                            onClick = { onPick(match.onTv.ch) },
                            modifier = (if (index == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                .fillMaxWidth().height(78.dp).semantics { contentDescription = accessibility },
                        ) { focused ->
                            Row(
                                Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                                    .background(if (focused) colors.focus else colors.cell)
                                    .border(if (focused) 2.dp else 0.dp, if (focused) colors.focusBorder else Color.Transparent, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    QuickSwitcherTeam(home, focused, Modifier.weight(1f))
                                    QuickSwitcherTeam(away, focused, Modifier.weight(1f))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(.55f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SportsStatusBadge(game, match.onTv, focused)
                                    Text(stringResource(R.string.sports_on_channel, match.onTv.ch.name), fontSize = 12.sp,
                                        color = if (focused) colors.onFocus else colors.accent, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSwitcherTeam(side: Side, focused: Boolean, modifier: Modifier) {
    val colors = LocalTheme.current.colors
    val surface = remember(side.color, colors.cell, colors.accent) { teamBand(side, colors.cell.copy(alpha = 1f), colors.accent) }
    val ink = teamInk(surface)
    Row(modifier.clip(RoundedCornerShape(6.dp)).background(surface).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Badge(side.logo, 24.dp)
        Text(side.name, color = ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).safeMarquee(enabled = focused))
        side.score?.let { Text(it, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, style = SportsScoreStyle) }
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
