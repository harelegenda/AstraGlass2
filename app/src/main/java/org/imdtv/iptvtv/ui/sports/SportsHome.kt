package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.isF1
import org.imdtv.iptvtv.data.sports.spoilerFree
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.Sport
import org.imdtv.iptvtv.data.sports.favouriteKey
import org.imdtv.iptvtv.data.sports.favouriteName
import org.imdtv.iptvtv.data.sports.favouriteTeamKey
import org.imdtv.iptvtv.data.sports.teamKey
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.Spinner
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.live.Preview
import org.imdtv.iptvtv.ui.live.PreviewEdge
import org.imdtv.iptvtv.ui.theme.LocalGlassBackdrop
import org.imdtv.iptvtv.ui.theme.LocalTheme

@Composable
internal fun androidx.compose.foundation.layout.BoxScope.SportsHome(vm: SportsViewModel, live: LiveViewModel, s: AppSettings, sport: Sport, screen: Size, onFull: (ChannelEntity, SportsRowContext?) -> Unit, onMatch: (Game) -> Unit) {
    val owner = LocalLifecycleOwner.current
    var active by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            active = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val offset by vm.dayOffset.collectAsState()
    val mode by vm.homeMode.collectAsState()
    val leagueFilter by vm.leagueFilter.collectAsState()
    val sportFilter by vm.sportFilter.collectAsState()
    val fetched = vm.games.collectAsState().value.let { f -> if (s.spoilerFree && f != null) f.copy(value = f.value.map { it.spoilerFree() }) else f }
    val failed by vm.failed.collectAsState()
    val pane = vm.pane.collectAsState().value.let { p -> if (s.spoilerFree && p != null) p.copy(game = p.game.spoilerFree()) else p }
    val playbackChannel by live.playbackChannel.collectAsState()
    val lineups by vm.lineupsOut.collectAsState()
    val strip by live.strip.collectAsState()
    val providerStrips by vm.providerStrips.collectAsState()
    val colors = LocalTheme.current.colors
    LaunchedEffect(sportFilter, s.sports, offset, leagueFilter, s.sportsTeams, s.sportsLeagues, mode == SportsHomeMode.TV_NOW) {
        if (mode != SportsHomeMode.TV_NOW) vm.poll(sportFilter, offset, strip)
    }
    // The channel search index (47k names) builds while ESPN answers, not after it on the first lookup.
    LaunchedEffect(strip) { vm.warm(strip) }
    LaunchedEffect(sportFilter, leagueFilter, s.sports, s.sportsTeams, s.sportsLeagues, mode == SportsHomeMode.TV_NOW) {
        if (mode != SportsHomeMode.TV_NOW && LEAGUES.any {
            it.id == "racing/f1" && (leagueFilter == null || leagueFilter == it.id) &&
                (sportFilter == null && (it.sport.key in s.sports || s.sportsTeams.any { team -> team.startsWith("racing:") } || it.id in s.sportsLeagues) || sportFilter == it.sport)
        }) vm.loadDriverTeams()
    }
    val driverTeams by vm.driverTeams.collectAsState()
    if (mode == SportsHomeMode.TV_NOW) {
        SportsTvNow(vm, live, s.spoilerFree, screen, onFull, active)
        return
    }
    val all = fetched?.value.orEmpty().filter { g ->
        (leagueFilter == null || g.league.id == leagueFilter) &&
            (sportFilter == null || g.league.sport == sportFilter || leagueFilter != null) &&
            (mode != SportsHomeMode.LIVE || g.state == GameState.IN && g.stateConfirmed)
    }
    // A favorite's current or next game stays beside the existing video preview.
    val heroes = remember(all, s.sportsTeams, s.sportsTeamResults) { vm.heroes(all, s) }
    val favTeams = remember(s.sportsTeams) { s.sportsTeams.map(::favouriteTeamKey).toSet() }
    val returnFocus = remember { SportsReturnFocus(vm.lastFocusedGame) }
    val returningHero = returnFocus.id?.takeIf { vm.returning && it.startsWith("hero:") }?.removePrefix("hero:")
    val favoriteGames = (heroes + all.filter { it.league.id in s.sportsLeagues }).distinctBy { it.id }
    val manualHero = if (vm.paneManual) all.find { it.id == pane?.game?.id } else null
    val displayedHero = manualHero ?: all.find { it.id == returningHero } ?: liveFirst(favoriteGames).firstOrNull()
        ?: pane?.game?.takeIf { shown -> all.any { it.id == shown.id } }
        ?: liveFirst(all).firstOrNull()
    val leagueScroll = rememberLazyListState()
    // Every row is a projection of the same cached day response.
    val sections = remember(all, mode, leagueFilter, s.sportsTeams, s.sportsLeagues, s.sportsTeamResults, s.sportsRowOrder) {
        buildList<Pair<String, List<Game>>> {
            if (mode == SportsHomeMode.MY_SPORT && leagueFilter == null) {
                val upcoming = liveFirst(all.filter { it.state != GameState.POST })
                if (upcoming.isNotEmpty()) add("upcoming" to upcoming)
                for (team in s.sportsTeams.sorted().distinctBy(::favouriteTeamKey)) {
                    val matches = liveFirst(all.filter { it.has(favouriteTeamKey(team)) && (s.sportsTeamResults || it.state != GameState.POST) })
                    if (matches.isNotEmpty()) add("team:${favouriteTeamKey(team)}" to matches)
                }
                for (league in LEAGUES.filter { it.id in s.sportsLeagues }) {
                    val matches = liveFirst(all.filter { it.league.id == league.id })
                    if (matches.isNotEmpty()) add("league:${league.id}" to matches)
                }
            } else {
                all.groupBy { it.league.id }.forEach { (id, matches) -> add("league:$id" to liveFirst(matches)) }
            }
        }.let { rows ->
            if (mode == SportsHomeMode.MY_SPORT && leagueFilter == null) {
                val order = vm.personalizedRowKeys(s)
                rows.sortedBy { if (it.first == "upcoming") -1 else order.indexOf(it.first).let { rank -> if (rank < 0) Int.MAX_VALUE else rank } }
            } else rows
        }
    }
    val leagueRows = remember(sections.map { it.first }) { sections.associate { it.first to LazyListState() } }
    val paneFocus = remember { FocusRequester() }
    var toPane by remember { mutableStateOf<String?>(null) }
    // The card OK was pressed on (no followed games): Down from Watch full screen returns to it.
    val fromCard = remember { FocusRequester() }
    var cameFrom by remember { mutableStateOf<String?>(null) }
    var selectedRow by remember { mutableStateOf<SportsRowContext?>(null) }
    // A card held in focus for a moment previews its game if a channel shows it now (no Preview buttons).
    var dwell by remember { mutableStateOf<Game?>(null) }
    // Off (Settings › SportsHub › Preview on focus): only the hold-OK menu's Preview changes the preview.
    LaunchedEffect(dwell, active) { dwell?.takeIf { active && s.sportsFocusPreview }?.let { kotlinx.coroutines.delay(250); vm.focusPreview(it, strip) } } // long enough to scroll past a card

    // Hold OK on a card: Preview, Stats, and each team in or out of the favourites.
    var menuGame by remember { mutableStateOf<Game?>(null) }
    var pickerGame by remember { mutableStateOf<Game?>(null) }
    var savingChannel by remember { mutableStateOf(false) }
    var channelSaveError by remember { mutableStateOf(false) }
    var restoreCard by remember { mutableStateOf(false) }
    val channelScope = androidx.compose.runtime.rememberCoroutineScope()
    val assignmentOrigin = remember { FocusRequester() }
    var assignmentOriginKey by remember { mutableStateOf<String?>(null) }
    fun saveChannel(g: Game, channel: ChannelEntity?) {
        if (savingChannel) return
        savingChannel = true
        channelSaveError = false
        channelScope.launch {
            try {
                vm.setPickedChannel(g.id, channel, strip)
                pickerGame = null
                restoreCard = true
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                android.util.Log.e("SportsHub", "Cannot save event channel assignment", e)
                channelSaveError = true
                pickerGame = g
            } finally { savingChannel = false }
        }
    }
    LaunchedEffect(restoreCard, pickerGame) {
        if (restoreCard && pickerGame == null) {
            androidx.compose.runtime.withFrameNanos { }
            runCatching { assignmentOrigin.requestFocus() }
            restoreCard = false
        }
    }
    pickerGame?.let { g ->
        EventChannelPicker(vm, g, channelSaveError, onDismiss = {
            if (!savingChannel) { pickerGame = null; restoreCard = true }
        }) { saveChannel(g, it) }
    }
    menuGame?.let { g ->
        val close = { menuGame = null }
        org.imdtv.iptvtv.ui.ContextMenu(if (g.schedule != null) g.schedule.title else if (g.race != null) raceTitle(g) else "${g.home.short} v ${g.away.short}", buildList {
            add(stringResource(R.string.sports_preview) to { close(); vm.preview(g, strip) })
            add(stringResource(R.string.sports_stats) to { close(); onMatch(g) })
            add(stringResource(R.string.sports_fix_channel) to { close(); channelSaveError = false; pickerGame = g })
            if (vm.pickedChannelFor(g.id) != null) add(stringResource(R.string.sports_channel_automatic) to {
                close(); saveChannel(g, null)
            })
            // F1: both "sides" are the Grand Prix; teams are followed on Favourite teams.
            if (g.race == null && g.schedule == null) for (side in listOf(g.home, g.away)) {
                val key = teamKey(g.league.sport, side.id)
                if (key in favTeams) add(stringResource(R.string.sports_fav_remove, side.name) to { close(); vm.update { st -> st.copy(sportsTeams = st.sportsTeams.filterNot { favouriteTeamKey(it) == key }.toSet()) } })
                else add(stringResource(R.string.sports_fav_add, side.name) to { close(); vm.update { st -> st.copy(sportsTeams = st.sportsTeams + favouriteKey(g.league.sport, side.id, side.name)) } })
            }
        }, onDismiss = close)
    }
    @Composable fun Card(g: Game, width: androidx.compose.ui.unit.Dp = 206.dp, origin: String = "hero:${g.id}", onFocused: () -> Unit = { dwell = g }) =
        SportsEventCard(g, favTeams, returnFocus.modifier(origin)
            .then(if (origin == cameFrom) Modifier.focusRequester(fromCard) else Modifier).then(if (origin == assignmentOriginKey) Modifier.focusRequester(assignmentOrigin) else Modifier).onLongOk { assignmentOriginKey = origin; menuGame = g }, vm.day(), width,
            onFocused = { vm.lastFocusedGame = origin; onFocused() }, tv = pane?.takeIf { it.game.id == g.id }?.tv, hideScores = s.spoilerFree,
            strip = providerStrips[pane?.takeIf { it.game.id == g.id }?.tv?.ch?.providerId].orEmpty()) {
            // No followed games: OK puts the game in the top card and moves to Watch full screen (Stats beside it; Down comes back).
            selectedRow = sections.firstOrNull { it.first == origin.substringBefore("|") }?.let { SportsRowContext(it.first, it.second.toList(), g.id) }; vm.preview(g, strip); toPane = g.id; cameFrom = origin
        }

    // Favourites box: the whole width, the preview inside it on the right.
    val boxH = 192.dp
    val heroH = boxH - 20.dp
    val previewH = 182.5.dp
    val previewW = 324.dp
    Box(Modifier.padding(start = 24.dp, top = 104.dp, end = 24.dp).height(boxH).fillMaxWidth().panel()) {
        // Reserve the preview width so the hero's team names can truncate safely.
        Box(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = previewW + 20.dp).fillMaxSize()) {
            when {
                fetched == null && !failed -> Spinner(Modifier.align(Alignment.Center), 20.dp, colors.muted)
                failed -> Text(stringResource(R.string.sports_unavailable), fontSize = 13.sp, color = colors.muted, modifier = Modifier.align(Alignment.Center))
                else -> displayedHero?.let { g ->
                    Hero(g, favTeams, lineups[g.id] == true, pane?.takeIf { it.game.id == g.id }?.tv,
                        Modifier.height(heroH).fillMaxWidth(),
                        if (g.isF1 && g.race != null) followedDrivers(g, s.sportsTeams, driverTeams) else emptyList(),
                        returnFocus.modifier("hero:${g.id}"),
                        onFocused = { focused ->
                            if (focused) {
                                vm.lastFocusedGame = "hero:${g.id}"
                                dwell = null
                                if (s.sportsFocusPreview) vm.focusHero(g, strip)
                            }
                        }, favoriteLeague = g.league.id in s.sportsLeagues,
                        strip = providerStrips[pane?.takeIf { it.game.id == g.id }?.tv?.ch?.providerId].orEmpty()) { onMatch(g) }
                } ?: Text(stringResource(R.string.sports_no_favourites), fontSize = 12.sp, color = colors.muted,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp))
            }
        }
        // Preview pane: the channel showing the game, else its score card. OK = full screen.
        val tv = pane?.tv?.takeIf { it.liveAt(System.currentTimeMillis()) }
        val resolving = pane?.resolving == true || (pane == null && fetched == null && !failed)
        LaunchedEffect(tv?.ch?.id, resolving, active) {
            if (active && !resolving) {
                if (tv != null) live.previewSportsChannel(tv.ch) else live.player.stop()
            }
        }
        val fade = s.sportsPreviewFade && LocalGlassBackdrop.current == null // Liquid: framed, like its guide
        LaunchedEffect(toPane, pane?.game?.id) { if (toPane != null && pane?.game?.id == toPane) { toPane = null; runCatching { paneFocus.requestFocus() } } }
        FocusBox(onClick = { tv?.let {
            live.setExplicitSportsGame(it.ch.id, pane?.game)
            onFull(it.ch, selectedRow?.takeIf { row -> row.selectedId == pane?.game?.id } ?: pane?.game?.let { game -> sections.firstOrNull { row -> row.second.any { g -> g.id == game.id } }?.let { row -> SportsRowContext(row.first, row.second.toList(), game.id) } })
        } ?: pane?.game?.let(onMatch) },
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp).size(previewW, previewH).focusRequester(paneFocus)
                .focusProperties { canFocus = pane != null }
                // Unhandled (card scrolled away): the usual Down.
                .onPreviewKeyEvent { e -> e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && cameFrom != null && runCatching { fromCard.requestFocus() }.isSuccess }) { f ->
            Box(Modifier.fillMaxSize()) {
                if (tv != null || resolving && playbackChannel != null) {
                    Preview(live, visible = true, screen = screen, edge = if (fade) PreviewEdge.NONE else PreviewEdge.RIM, modifier = Modifier.fillMaxSize())
                    if (fade) PanelFade(screen)
                } else pane?.game?.let { ScoreCard(it, Modifier.fillMaxSize()) }
                val line = when {
                    tv != null -> stringResource(R.string.sports_watch_full) // the channel's name meant little here (user, 2026-11-25)
                    pane?.looked == true && pane?.tv != null -> stringResource(R.string.sports_on_channel_at, pane!!.tv!!.ch.name, clockTime(pane!!.tv!!.p.start))
                    pane?.looked == true -> stringResource(R.string.sports_not_on_tv)
                    else -> null
                }
                if (line != null) Text(line, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (f) colors.onFocus else colors.text,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(10.dp)).background(if (f) colors.focus else colors.panel)
                        .padding(horizontal = 10.dp, vertical = 5.dp))
                else if (f) Box(Modifier.fillMaxSize().border(2.dp, LocalTheme.current.colors.focusBorder, RoundedCornerShape(16.dp)))
            }
        }
    }

    // All matches: league sections; only this part scrolls, so the preview stays put.
    Box(Modifier.padding(start = 24.dp, top = 304.dp, end = 24.dp, bottom = 12.dp).fillMaxSize().panel().padding(horizontal = 12.dp, vertical = 6.dp)) {
        if (fetched != null && sections.isEmpty()) Text(stringResource(if (all.isEmpty()) R.string.sports_no_games else R.string.sports_no_other_games), fontSize = 12.sp,
            color = colors.muted, modifier = Modifier.align(Alignment.Center))
        // Fixed card heights keep a complete row visible beneath the hero on TV.
        // Exactly four cards across: with scroll-only-if-needed, moving along shifts by whole cards, none half off the edge.
        androidx.compose.foundation.layout.BoxWithConstraints {
        val cardW = (maxWidth - 6.dp * 3) / 4
        LazyColumn(state = leagueScroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(sections, key = { it.first }) { (name, games) ->
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(16.dp).padding(start = 2.dp)) {
                        Badge(games.first().leagueLogo, 14.dp)
                        Text(when { name == "upcoming" -> stringResource(R.string.sports_live_upcoming); name.startsWith("team:") -> "★ " + s.sportsTeams.find { favouriteTeamKey(it) == name.removePrefix("team:") }?.let(::favouriteName).orEmpty(); else -> (if (games.first().league.id in s.sportsLeagues) "★ " else "") + gameCompetitionName(games.first()) }, fontSize = 11.sp, color = colors.text, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 6.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Box {
                        val row = leagueRows.getValue(name)
                        LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(games, key = { it.id }) { Card(it, cardW, "$name|${it.id}") } }
                        // More games off to the right.
                        if (row.canScrollForward) Text("▸", fontSize = 16.sp, color = colors.text, modifier = Modifier.align(Alignment.CenterEnd).offset(x = 9.dp)
                            .clip(RoundedCornerShape(8.dp)).background(colors.panel).padding(horizontal = 4.dp, vertical = 10.dp))
                    }
                }
            }
        }
        }
    }
    // Back from a match page or full screen: the card it was opened from (only then: opening the tab leaves focus on the pills).
    LaunchedEffect(fetched != null, sections, heroes) {
        if (fetched == null || !vm.returning) return@LaunchedEffect
        val id = returnFocus.id
        val section = sections.indexOfFirst { (name, games) -> games.any { "$name|${it.id}" == id } }
        when {
            id == null -> vm.returning = false
            displayedHero?.let { "hero:${it.id}" == id } == true -> { returnFocus.restore(); vm.returning = false }
            section >= 0 -> {
                val (name, games) = sections[section]
                returnFocus.restore(leagueScroll, section, leagueRows.getValue(name), games.indexOfFirst { "$name|${it.id}" == id })
                vm.returning = false
            }
            else -> vm.returning = false
        }
    }
}
