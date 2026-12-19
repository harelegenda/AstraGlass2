package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.imdtv.iptvtv.ui.search.SearchBar
import org.imdtv.iptvtv.ui.TrackModalPrompt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.sports.EventKind
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.spoilerFree
import org.imdtv.iptvtv.data.sports.KeyEvent
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.Player
import org.imdtv.iptvtv.data.sports.Sport
import org.imdtv.iptvtv.data.sports.StatLine
import org.imdtv.iptvtv.data.sports.TeamSheet
import org.imdtv.iptvtv.data.sports.lineup
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.Spinner
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.dayDate
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.theme.LocalTheme

/** Two stacked team cards (mock-match.png): name, badge and recent form · lineup on a pitch · competition, where to watch and subs. */
@Composable
fun MatchScreen(vm: SportsViewModel, live: LiveViewModel, game: Game, onFull: (ChannelEntity, Game) -> Unit) {
    val colors = LocalTheme.current.colors
    LaunchedEffect(game.id) { vm.pollMatch(game) }
    val settings by vm.settings.collectAsState()
    val spoilerFree = settings.spoilerFree
    val fetched = vm.match.collectAsState().value.let { f -> if (spoilerFree && f != null) f.copy(value = f.value.spoilerFree()) else f }
    val failed by vm.matchFailed.collectAsState()
    val strip by live.strip.collectAsState()
    val picked = remember(game.id, settings.sportsEventChannelsJson) {
        parsePickedEventChannels(settings.sportsEventChannelsJson)[game.id]
    }
    val manualWatch by androidx.compose.runtime.key(game.id, picked) {
        produceState<OnTv?>(null) { value = vm.pickedOnTv(game, picked) }
    }
    val automaticWatch by androidx.compose.runtime.key(game.id, settings.sportsEventChannelsJson, strip) {
        produceState(emptyList<OnTv>()) { value = vm.whereToWatch(game, strip) }
    }
    val watch = (listOfNotNull(manualWatch) + automaticWatch)
        .distinctBy { it.ch.providerId to it.ch.remoteId }
    val firstWatch = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val assignChannel = remember { FocusRequester() }
    val eventsFocus = remember { FocusRequester() }
    var pickerOpen by remember(game.id) { mutableStateOf(false) }
    var restoreFocus by remember(game.id) { mutableStateOf(false) }
    var standingsOpen by remember(game.id) { mutableStateOf(false) }
    var restoreTableFocus by remember(game.id) { mutableStateOf(false) }
    val tableButton = remember(game.id) { FocusRequester() }
    val saveScope = androidx.compose.runtime.rememberCoroutineScope()
    var saving by remember(game.id) { mutableStateOf(false) }
    var saveError by remember(game.id) { mutableStateOf(false) }
    fun saveChannel(channel: ChannelEntity?) {
        if (saving) return
        saving = true
        saveError = false
        saveScope.launch {
            try {
                vm.setPickedChannel(game.id, channel)
                pickerOpen = false
                restoreFocus = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("SportsHub", "Cannot save event channel assignment", e)
                saveError = true
            } finally {
                saving = false
            }
        }
    }
    val enabledChannels by produceState<List<PickableChannel>?>(null, game.id, settings.sportsEventChannelsJson, pickerOpen) {
        value = vm.allEnabledLiveChannels()
    }
    val resolvedPicked = manualWatch?.ch
        ?: picked?.resolve(enabledChannels.orEmpty().map { it.channel })
    val m = fetched?.value
    val g = m?.game ?: if (spoilerFree) game.spoilerFree() else game
    val hasEvents = g.league.sport == Sport.FOOTBALL && g.race == null && g.tennis == null && !m?.events.isNullOrEmpty()
    val actionNavigation = Modifier.focusProperties {
        if (watch.isNotEmpty()) up = firstWatch
        if (hasEvents) down = eventsFocus
    }
    LaunchedEffect(game.id, watch.isNotEmpty(), pickerOpen, standingsOpen) {
        if (!pickerOpen && !standingsOpen) {
            withFrameNanos { }
            runCatching { (if (restoreTableFocus) tableButton else if (restoreFocus || watch.isEmpty()) assignChannel else firstWatch).requestFocus() }
            restoreFocus = false
            restoreTableFocus = false
        }
    }
    if (pickerOpen) EventChannelPicker(vm, saveError, onDismiss = {
        if (!saving) { pickerOpen = false; restoreFocus = true }
    }) { channel -> saveChannel(channel) }
    if (standingsOpen) MatchStandingsDialog(vm, g) {
        standingsOpen = false
        restoreTableFocus = true
    }
    Box(Modifier.sportsBackground()) {
        // Keep channel actions available even while match details are loading or unavailable.
        Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Where to watch: every channel showing it, best first (an IPTV playlist often has several).
                if (watch.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    // A TV icon instead of the words, so more channels fit.
                    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.ic_tab_live), stringResource(R.string.sports_where_to_watch),
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(colors.muted), modifier = Modifier.padding(end = 10.dp).size(18.dp))
                    // Two rows that scroll sideways together, best first along the top row (the score moved to the left panel for room).
                    val row = androidx.compose.foundation.rememberScrollState()
                    val split = if (watch.size < 3) watch.size else (watch.size + 1) / 2
                    Column(Modifier.weight(1f).horizontalScroll(row), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(watch.take(split), watch.drop(split)).filter { it.isNotEmpty() }.forEachIndexed { r, line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                line.forEachIndexed { i, tv ->
                                    val lastRow = r == 1 || watch.size <= split
                                    WatchCard(tv, (if (r == 0 && i == 0) Modifier.focusRequester(firstWatch) else Modifier)
                                        .focusProperties { if (lastRow) down = assignChannel }) { onFull(tv.ch, game) }
                                }
                            }
                        }
                    }
                    // More channels to the right: like the SportsHub box's "more below" marker.
                    if (row.canScrollForward) Text("▸", fontSize = 16.sp, color = Color.White, modifier = Modifier.padding(start = 6.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0x33FFFFFF)).padding(horizontal = 8.dp))
                }
                if (saveError) Text(stringResource(R.string.sports_channel_save_failed), color = colors.muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (g.league.table) ChannelAction(stringResource(R.string.sports_table_jump),
                        Modifier.focusRequester(tableButton).then(actionNavigation)) { standingsOpen = true }
                    if (picked != null && (resolvedPicked != null || enabledChannels != null)) Text(
                        if (resolvedPicked != null) stringResource(R.string.sports_channel_fixed, resolvedPicked.name)
                        else stringResource(R.string.sports_channel_missing),
                        color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    ChannelAction(stringResource(R.string.sports_fix_channel), Modifier.focusRequester(assignChannel).then(actionNavigation)) { pickerOpen = true }
                    if (picked != null) ChannelAction(stringResource(R.string.sports_channel_automatic), actionNavigation) {
                        assignChannel.requestFocus()
                        saveChannel(null)
                    }
                }
                if (g.schedule != null) {
                    SchedulePanel(g, Modifier.weight(1f).fillMaxWidth())
                    return@Column
                }
                if (m == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (!failed) Spinner(Modifier, 24.dp, colors.muted)
                        else Text(stringResource(R.string.sports_unavailable), fontSize = 14.sp, color = colors.muted)
                    }
                    return@Column
                }
                if (g.race != null) {
                    LaunchedEffect(Unit) { if (g.league.id == "racing/f1") vm.loadDriverTeams() }
                    val driverTeams by vm.driverTeams.collectAsState()
                    val favs by vm.settings.collectAsState()
                    RacePanel(g, if (g.league.id != "racing/f1") emptyList() else driverTeams, if (g.league.id != "racing/f1") emptyList() else favs.sportsTeams,
                        fetched?.takeIf { it.stale }?.updatedAt, Modifier.weight(1f))
                    return@Column
                }
                if (g.tennis != null) {
                    TennisPanel(g, fetched?.takeIf { it.stale }?.updatedAt, Modifier.weight(1f))
                    return@Column
                }
                if (g.league.id == "soccer/aut.1") Text(gameCompetitionName(g), color = colors.text, fontSize = 14.sp)
                BasketballPeriods(g)
                val teams = m.teams.ifEmpty { listOf(TeamSheet(g.home, null, emptyList(), emptyList(), emptyList()), TeamSheet(g.away, null, emptyList(), emptyList(), emptyList())) }
                val kits = org.imdtv.iptvtv.data.sports.kitColours(g.home, g.away)
                fun kitOf(teamId: String?) = colour(if (teamId == g.away.id) kits.second else kits.first)
                val football = g.league.sport == Sport.FOOTBALL
                // Football: team cards narrowed, with the minute-by-minute events panel beside both (user's mockup, 2026-11-24).
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TeamsPanel(g, teams.take(2), fetched?.takeIf { it.stale }?.updatedAt, Modifier.width(190.dp).fillMaxHeight())
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        teams.take(2).forEachIndexed { i, t ->
                            TeamCard(t, g, m.stats, home = i == 0, modifier = Modifier.weight(1f), kit = kitOf(t.side.id), side = if (football) 118.dp else 190.dp)
                        }
                    }
                    if (football) EventsPanel(m.events, ::kitOf, Modifier.width(170.dp).fillMaxHeight()
                        .focusRequester(eventsFocus).focusProperties { up = assignChannel })
                }
        }
    }
}

@Composable
private fun ChannelAction(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = FocusBox(onClick, modifier) { focused ->
    val colors = LocalTheme.current.colors
    Text(label, color = if (focused) colors.onFocus else colors.text, fontSize = 12.sp,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (focused) colors.focus else colors.cell)
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.focusBorder else colors.muted.copy(alpha = .2f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 7.dp))
}

@Composable
private fun EventChannelPicker(vm: SportsViewModel, saveError: Boolean, onDismiss: () -> Unit, onPick: (ChannelEntity) -> Unit) {
    TrackModalPrompt()
    DisposableEffect(vm) {
        vm.setManualSearchPaused(true)
        onDispose { vm.setManualSearchPaused(false) }
    }
    val colors = LocalTheme.current.colors
    var query by remember { mutableStateOf("") }
    val channels by produceState<List<PickableChannel>?>(null) { value = vm.allEnabledLiveChannels() }
    val visible by produceState(emptyList<PickableChannel>(), channels, query) {
        value = withContext(Dispatchers.Default) { channels.orEmpty().filter { item ->
        ensureActive()
        item.channel.name.contains(query, ignoreCase = true) ||
            item.categoryName.contains(query, ignoreCase = true) || item.providerName.contains(query, ignoreCase = true)
        } }
    }
    val field = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    var attachedFirst by remember { mutableStateOf<Long?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { field.requestFocus() } }
        Column(Modifier.width(680.dp).heightIn(max = 480.dp)
            .background(colors.vodBg, RoundedCornerShape(16.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (saveError) Text(stringResource(R.string.sports_channel_save_failed), color = colors.muted, fontSize = 14.sp)
            Text(stringResource(R.string.sports_select_channel), color = colors.text, fontSize = 20.sp)
            SearchBar(query, { query = it }, stringResource(R.string.live_picker_search),
                Modifier.fillMaxWidth().focusRequester(field).focusProperties {
                    down = if (attachedFirst != null && attachedFirst == visible.firstOrNull()?.channel?.id) first else cancel
                },
                color = colors.text, background = colors.cell)
            if (channels == null) Spinner(Modifier.size(24.dp), 24.dp, colors.muted)
            else if (visible.isEmpty()) Text(stringResource(R.string.sports_no_channels), color = colors.muted, fontSize = 14.sp)
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(visible, key = { _, item -> item.channel.id }) { index, item ->
                    if (index == 0) DisposableEffect(item.channel.id) {
                        onDispose { if (attachedFirst == item.channel.id) attachedFirst = null }
                    }
                    FocusBox({ onPick(item.channel) }, Modifier.fillMaxWidth()
                        .then(if (index == 0) Modifier.focusRequester(first)
                            .onGloballyPositioned { attachedFirst = item.channel.id }.focusProperties { up = field } else Modifier)) { focused ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (focused) Color.White else colors.cell).padding(10.dp)) {
                            Text(item.channel.name, color = if (focused) colors.vodBg else colors.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(item.categoryName, item.providerName).filter { it.isNotBlank() }.joinToString(" · "),
                                color = if (focused) colors.vodBg else colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            ChannelAction(stringResource(R.string.live_cancel), Modifier.focusRequester(cancel), onClick = onDismiss)
        }
    }
}

/** Left panel: competition badge and the game's state at the top, then each team (badge, name, score, recent form) level with its pitch. */
@Composable
private fun TeamsPanel(g: Game, teams: List<TeamSheet>, staleSince: Long?, modifier: Modifier) {
    val colors = LocalTheme.current.colors
    Column(modifier.panel().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
            Badge(g.leagueLogo, 44.dp)
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(if (g.state == GameState.PRE) dayDate(g.start) + " " + clockTime(g.start) else g.detail, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = if (g.state == GameState.IN) colors.accent else colors.muted)
                staleSince?.let { Text(stringResource(R.string.sports_updated, clockTime(it)), fontSize = 10.sp, color = colors.muted) }
            }
        }
        teams.forEach { t ->
            Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(teamBand(t.side, colors.cell, colors.accent)).padding(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Badge(t.side.logo, 32.dp)
                    Text(t.side.name, fontSize = 15.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, color = teamInk(teamBand(t.side, colors.cell, colors.accent)), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp).weight(1f))
                    if (g.state != GameState.PRE) Text((if (t.side.id == g.away.id) g.away.score else g.home.score).orEmpty(), fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        color = teamInk(teamBand(t.side, colors.cell, colors.accent)), modifier = Modifier.padding(start = 6.dp))
                }
                Text(stringResource(R.string.sports_recent_form), fontSize = 11.sp, color = teamInk(teamBand(t.side, colors.cell, colors.accent)), modifier = Modifier.padding(top = 6.dp, bottom = 3.dp))
                t.form.take(5).forEach { f ->
                    Row(Modifier.padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(f.result, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.width(18.dp).clip(RoundedCornerShape(4.dp)).background(when (f.result) { "W" -> Color(0xFF2E7D32); "L" -> Color(0xFFC62828); else -> Color(0xFF757575) }))
                        Text("${f.score}  ${f.atVs} ${f.opponent}", fontSize = 11.sp, color = teamInk(teamBand(t.side, colors.cell, colors.accent)), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamCard(t: TeamSheet, g: Game, stats: List<StatLine>, home: Boolean, modifier: Modifier, kit: Color?, side: androidx.compose.ui.unit.Dp) {
    val colors = LocalTheme.current.colors
    Row(modifier.fillMaxWidth().panel().padding(12.dp)) {
        // Middle: the lineup on a pitch (football), else the stats.
        Box(Modifier.padding(end = 12.dp).weight(1f).fillMaxHeight()) {
            when {
                g.league.sport == Sport.FOOTBALL && t.starters.isNotEmpty() -> Pitch(lineup(t.formation, t.starters), t.formation, kit)
                stats.isNotEmpty() -> Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) { StatBars(stats, home) }
                    if (g.league.sport == Sport.FOOTBALL) Text(stringResource(R.string.sports_lineup_soon), fontSize = 11.sp, color = colors.muted)
                }
                else -> Text(stringResource(if (g.league.sport == Sport.FOOTBALL) R.string.sports_lineup_soon else R.string.sports_no_stats), fontSize = 12.sp,
                    color = colors.muted, modifier = Modifier.align(Alignment.Center))
            }
        }
        // Right: subs.
        Column(Modifier.width(side).fillMaxHeight()) {
            if (t.subs.isNotEmpty()) {
                Text(stringResource(R.string.sports_subs), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.muted, modifier = Modifier.padding(bottom = 2.dp))
                t.subs.take(10).forEach { p ->
                    Text((if (p.subbedIn) "↑ " else "") + "${p.jersey}  ${p.name}", fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (p.subbedIn) colors.accent else Color.White)
                }
            }
        }
    }
}

/** Goals, cards, subs and the half markers, newest at the top; each line has its team's kit colour down the side. */
@Composable
private fun EventsPanel(events: List<KeyEvent>, kit: (String?) -> Color?, modifier: Modifier) {
    val colors = LocalTheme.current.colors
    val scroll = androidx.compose.foundation.rememberScrollState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var focused by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val step = with(androidx.compose.ui.platform.LocalDensity.current) { 60.dp.toPx() }
    // Down from the channels focuses it; Up/Down scroll, and Up at the top hands focus back to the channels.
    Column(modifier.panel()
        .border(2.dp, if (focused) LocalTheme.current.colors.focusBorder else Color.Transparent, RoundedCornerShape(20.dp))
        .onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent { e ->
            if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.key) {
                androidx.compose.ui.input.key.Key.DirectionDown -> { if (scroll.canScrollForward) scope.launch { scroll.animateScrollBy(step) }; true }
                androidx.compose.ui.input.key.Key.DirectionUp -> if (scroll.canScrollBackward) { scope.launch { scroll.animateScrollBy(-step) }; true } else false
                else -> false
            }
        }
        .focusable(events.isNotEmpty())
        .padding(10.dp)) {
        Text(stringResource(R.string.sports_events), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(bottom = 6.dp))
        // shortcut: what the panel shows before kick-off is the user's call (2026-11-24); one muted line until then.
        if (events.isEmpty()) Text(stringResource(R.string.sports_events_soon), fontSize = 11.sp, color = colors.muted)
        val bar = Color(0x99FFFFFF); val track = Color(0x22FFFFFF)
        // A scroll bar down the right edge whenever the list is longer than the panel.
        Column(Modifier.clip(RoundedCornerShape(4.dp)).drawWithContent {
            drawContent()
            if (scroll.maxValue in 1 until Int.MAX_VALUE) {
                val w = 3.dp.toPx(); val x = size.width - w
                val thumb = size.height * size.height / (size.height + scroll.maxValue)
                drawRoundRect(track, Offset(x, 0f), Size(w, size.height), CornerRadius(w / 2))
                drawRoundRect(bar, Offset(x, (size.height - thumb) * scroll.value / scroll.maxValue), Size(w, thumb), CornerRadius(w / 2))
            }
        }.verticalScroll(scroll).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            events.forEach { e -> EventLine(e, kit(e.teamId)) }
        }
    }
}

@Composable
private fun EventLine(e: KeyEvent, kit: Color?) {
    val colors = LocalTheme.current.colors
    val marker = when (e.kind) {
        EventKind.KICKOFF -> R.string.sports_ev_kickoff; EventKind.HALFTIME -> R.string.sports_ev_halftime
        EventKind.SECOND_HALF -> R.string.sports_ev_second_half; EventKind.FULLTIME -> R.string.sports_ev_fulltime
        else -> null
    }
    Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(if (marker == null) kit ?: colors.accent else Color.Transparent))
        Text(e.minute, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = colors.muted, maxLines = 1, modifier = Modifier.padding(start = 5.dp).width(42.dp))
        if (marker != null) { Text(stringResource(marker), fontSize = 10.sp, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis); return@Row }
        when (e.kind) {
            EventKind.GOAL -> Text("⚽", fontSize = 10.sp)
            EventKind.YELLOW, EventKind.RED -> Box(Modifier.size(7.dp, 10.dp).clip(RoundedCornerShape(1.dp)).background(if (e.kind == EventKind.RED) Color(0xFFE53935) else Color(0xFFFDD835)))
            else -> Text("⇄", fontSize = 10.sp, color = colors.accent)
        }
        Column(Modifier.padding(start = 5.dp)) {
            Text(e.who.firstOrNull().orEmpty(), fontSize = 10.sp, lineHeight = 12.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // A substitution's second name is the player going off.
            if (e.kind == EventKind.SUB) e.who.getOrNull(1)?.let { Text("↓ $it", fontSize = 9.sp, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

fun colour(hex: String?): Color? = hex?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

/** Where to watch: the channel's logo and name, live now or its start time; OK plays it full screen. */
@Composable
private fun WatchCard(tv: OnTv, modifier: Modifier, onWatch: () -> Unit) = FocusBox(onWatch, modifier) { f ->
    val colors = LocalTheme.current.colors
    val now = tv.liveAt(System.currentTimeMillis())
    // A button named after the channel: a red dot when it's on now, else its start time.
    Row(Modifier.clip(RoundedCornerShape(15.dp)).background(if (f) Color.White else colors.cell).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (now) Box(Modifier.padding(end = 6.dp).size(7.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (LocalTheme.current.colors.cinema) LocalTheme.current.colors.accent else Color(0xFFFF3B3B)))
        Text(tv.ch.name + if (now) "" else "  " + clockTime(tv.p.start), fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = if (f) colors.onFocus else Color.White, maxLines = 1)
    }
}

/** Sky style: the team attacks to the right, keeper on the left; each player a number tag + name. Lines are [lineup]'s. */
@Composable
private fun Pitch(lines: List<List<Player>>, formation: String?, color: Color?) {
    val accent = color ?: LocalTheme.current.colors.accent
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).drawWithCache {
        val stripe = size.width / 10
        val line = Color(0x8CFFFFFF)
        val w = 1.dp.toPx()
        onDrawBehind {
            for (i in 0 until 10) drawRect(if (i % 2 == 0) Color(0xFF1B5E20) else Color(0xFF226B27), Offset(i * stripe, 0f), Size(stripe + 1, size.height))
            val m = 4.dp.toPx()
            drawRoundRect(line, Offset(m, m), Size(size.width - 2 * m, size.height - 2 * m), CornerRadius(2f), style = Stroke(w))
            drawLine(line, Offset(size.width / 2, m), Offset(size.width / 2, size.height - m), w)
            drawCircle(line, size.height * .16f, Offset(size.width / 2, size.height / 2), style = Stroke(w))
            val boxW = size.width * .13f; val boxH = size.height * .56f
            drawRect(line, Offset(m, (size.height - boxH) / 2), Size(boxW, boxH), style = Stroke(w))
            drawRect(line, Offset(size.width - m - boxW, (size.height - boxH) / 2), Size(boxW, boxH), style = Stroke(w))
        }
    }) {
        formation?.let { Text(it, fontSize = 10.sp, color = Color(0xCCFFFFFF), modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) }
        // Each tag is centred on its spot: column = line, row = place in the line (the team's left at the top).
        Layout({ lines.flatten().forEach { PlayerTag(it, accent) } }, Modifier.fillMaxSize()) { ms, c ->
            val ps = ms.map { it.measure(c.copy(minWidth = 0, minHeight = 0)) }
            layout(c.maxWidth, c.maxHeight) {
                var k = 0
                lines.forEachIndexed { li, l ->
                    val x = c.maxWidth * (li + .5f) / lines.size
                    l.forEachIndexed { pi, _ ->
                        val p = ps[k++]
                        val y = c.maxHeight * (pi + .5f) / l.size
                        p.place((x - p.width / 2).toInt().coerceIn(0, (c.maxWidth - p.width).coerceAtLeast(0)), (y - p.height / 2).toInt().coerceIn(0, (c.maxHeight - p.height).coerceAtLeast(0)))
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerTag(p: Player, accent: Color) = Row(Modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xF2FFFFFF)), verticalAlignment = Alignment.CenterVertically) {
    // The team's colour behind the number; a light colour (white kits) gets dark digits.
    Text(p.jersey, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = if (accent.luminance() > .6f) Color(0xFF14213D) else Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.background(accent).width(18.dp).padding(vertical = 1.dp))
    Text((if (p.subbedOut) "↓ " else "") + p.name.substringAfter(". "), fontSize = 9.sp, fontWeight = FontWeight.Medium, color = Color(0xFF14213D), maxLines = 1,
        modifier = Modifier.padding(horizontal = 4.dp))
}

/** A few box-score lines as two-sided bars, this team's side highlighted. */
@Composable
private fun StatBars(stats: List<StatLine>, home: Boolean) {
    val colors = LocalTheme.current.colors
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        stats.take(7).forEach { s ->
            val a = (s.home.toFloatOrNull() ?: 0f).coerceAtLeast(0f); val b = (s.away.toFloatOrNull() ?: 0f).coerceAtLeast(0f) // goal difference can be negative
            val share = if (a + b > 0) a / (a + b) else .5f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.home, fontSize = 11.sp, color = if (home) Color.White else colors.muted, modifier = Modifier.width(44.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.label, fontSize = 10.sp, color = colors.muted, maxLines = 1, modifier = Modifier.align(Alignment.CenterHorizontally))
                    Row(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))) {
                        if (share > 0f) Box(Modifier.weight(share).fillMaxHeight().background(if (home) colors.accent else Color(0x55FFFFFF)))
                        if (share < 1f) Box(Modifier.weight(1f - share).fillMaxHeight().background(if (home) Color(0x55FFFFFF) else colors.accent))
                    }
                }
                Text(s.away, fontSize = 11.sp, color = if (home) colors.muted else Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(44.dp))
            }
        }
    }
}

/** Singles details share the existing panel and theme colours. */
@Composable
private fun TennisPanel(g: Game, staleSince: Long?, modifier: Modifier) {
    val colors = LocalTheme.current.colors
    val result = g.tennis ?: return
    Column(modifier.panel().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(gameCompetitionName(g), color = colors.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(result.round, color = colors.muted, fontSize = 14.sp)
        Text(if (g.state == GameState.PRE) dayDate(g.start) + " " + clockTime(g.start) else g.detail,
            color = if (g.state == GameState.IN) colors.accent else colors.muted, fontSize = 16.sp)
        val count = maxOf(result.homeSets.size, result.awaySets.size)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.width(230.dp))
            repeat(count) { Text(stringResource(R.string.sports_tennis_set, it + 1), modifier = Modifier.width(65.dp), color = colors.muted, fontSize = 14.sp) }
        }
        listOf(g.home to result.homeSets, g.away to result.awaySets).forEach { (player, sets) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.width(230.dp), verticalAlignment = Alignment.CenterVertically) {
                    Badge(player.logo, 28.dp)
                    Text(player.name, color = colors.text, fontSize = 18.sp, modifier = Modifier.padding(start = 8.dp), maxLines = 2)
                }
                repeat(count) { index ->
                    val set = sets.getOrNull(index)
                    Text(set?.let { it.games.toString() + (it.tiebreak?.let { n -> "($n)" } ?: "") } ?: "",
                        color = colors.text, fontSize = 20.sp, modifier = Modifier.width(65.dp))
                }
            }
        }
        result.court?.let { Text(it, color = colors.muted, fontSize = 14.sp) }
        staleSince?.let { Text(stringResource(R.string.sports_updated, clockTime(it)), color = colors.muted, fontSize = 12.sp) }
    }
}
