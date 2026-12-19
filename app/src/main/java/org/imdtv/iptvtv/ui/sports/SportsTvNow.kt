package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.sports.*
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.Spinner
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.live.Preview
import org.imdtv.iptvtv.ui.live.PreviewEdge
import org.imdtv.iptvtv.ui.theme.LocalTheme

data class SportsTvProgramme(val tv: OnTv, val game: Game?) {
    val key get() = "${tv.ch.providerId}:${tv.ch.remoteId}:${tv.p.start}"
}

/** Preselect by cached aliases so large playlists do not compare every programme with every fixture. */
internal class SportsTvMatcher(games: List<Game>) {
    private val words = HashMap<String, MutableSet<Game>>()
    private val special = games.filter { it.race != null || it.league.sdb || it.schedule != null }
    init {
        for (game in games.filter { it.race == null && !it.league.sdb && it.schedule == null }) {
            for (side in listOf(game.home, game.away)) {
                teamNames(side, regionalTvNames(game.league), game.league.sport == Sport.BASKETBALL)
                    .flatMap { it.split(' ') }.filter { it.length >= 3 }.forEach { word ->
                        words.getOrPut(word) { LinkedHashSet() }.add(game)
                    }
            }
        }
    }
    fun match(p: GuideProgramme): Game? {
        val title = org.imdtv.iptvtv.data.search.foldForSports(listOfNotNull(p.title, p.subTitle).joinToString(" "))
        val candidates = normTeam(title).split(' ').flatMap { words[it].orEmpty() }
        return matchTvProgramme(p, (candidates + special).distinctBy { it.league.id to it.id })
    }
}

/** Require an actual title match. Timing only ranks known fixtures, never fabricates their state. */
internal fun matchTvProgramme(p: GuideProgramme, games: List<Game>): Game? {
    val text = listOfNotNull(p.title, p.subTitle).joinToString(" ")
    val replay = isReplayProgramme(p)
    val candidates = games.mapNotNull { game ->
        if (game.start > p.stop) return@mapNotNull null
        if (replay && game.start > p.start) return@mapNotNull null
        val score = when {
            game.league.sdb -> sdbMatch(text, game)
            game.schedule != null -> scheduleMatch(text, game)
            game.isF1 && game.race != null -> raceMatch(text, game.race)
            else -> gameMatch(text, game.home, game.away, regional = regionalTvNames(game.league),
                basketball = game.league.sport == Sport.BASKETBALL)
        } ?: return@mapNotNull null
        // Loose mentions (score 1) also match highlights/news: keep those as unlinked ON AIR.
        if (score != 0) return@mapNotNull null
        game to score
    }
    val best = candidates.minOfOrNull { it.second } ?: return null
    val ranked = candidates.filter { it.second == best }
        .sortedBy { kotlin.math.abs(it.first.start - p.start) }
    if (ranked.size > 1 && kotlin.math.abs(ranked[0].first.start - p.start) == kotlin.math.abs(ranked[1].first.start - p.start)) return null
    return ranked.firstOrNull()?.first
}

@Composable
internal fun BoxScope.SportsTvNow(vm: SportsViewModel, live: LiveViewModel, hideScores: Boolean,
    screen: Size, onFull: (ChannelEntity, SportsRowContext?) -> Unit) {
    val colors = LocalTheme.current.colors
    val settings by vm.settings.collectAsState()
    val entries by vm.tvNow.collectAsState()
    val failed by vm.tvNowFailed.collectAsState()
    val revision by vm.tvGuideRevision.collectAsState()
    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(5_000) }
    }
    val languageRevision by org.imdtv.iptvtv.ui.AppLanguage.changes.collectAsState()
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val language = remember(languageRevision, configuration) { sportsTvEffectiveLanguage(context) }
    LaunchedEffect(revision, language, languageRevision, settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds) {
        vm.pollTvNow(language)
    }
    val current = entries.orEmpty().filter { it.tv.liveAt(now) }
    var selectedKey by remember { mutableStateOf(vm.selectedTvKey) }
    val selected = current.find { it.key == selectedKey }
    val list = rememberLazyListState()
    val requests = remember(current.map { it.key }.toSet()) { current.associate { it.key to FocusRequester() } }
    val previewFocus = remember { FocusRequester() }
    val watchFocus = remember { FocusRequester() }
    fun select(entry: SportsTvProgramme) { selectedKey = entry.key; vm.selectedTvKey = entry.key }
    fun watch(entry: SportsTvProgramme) {
        select(entry)
        val game = entry.game?.takeUnless { broadcastState(it, entry.tv, now) == BroadcastState.REPLAY }
        live.setExplicitSportsGame(entry.tv.ch.id, if (hideScores) game?.spoilerFree() else game)
        onFull(entry.tv.ch, game?.let { SportsRowContext("tv-now", current.mapNotNull { item -> item.game?.takeUnless { broadcastState(it, item.tv, now) == BroadcastState.REPLAY } }.distinctBy { it.id }, it.id) })
    }
    LaunchedEffect(selected?.tv?.ch?.id, selected?.tv?.p?.start) {
        if (selected != null) live.preview(selected.tv.ch, ask = false) else live.player.stop()
    }
    LaunchedEffect(entries != null, current.map { it.key }) {
        if (!vm.returning || entries == null) return@LaunchedEffect
        if (selected != null && vm.tvFocusControl != null) {
            withFrameNanos { }
            runCatching { (if (vm.tvFocusControl == "watch") watchFocus else previewFocus).requestFocus() }
            vm.returning = false
            return@LaunchedEffect
        }
        val index = current.indexOfFirst { it.key == vm.lastFocusedTvKey }
        if (index >= 0) {
            list.scrollToItem(index)
            snapshotFlow { list.layoutInfo.visibleItemsInfo.any { it.index == index } }.first { it }
            withFrameNanos { }
            val target = requests[current[index].key]
            runCatching { target?.requestFocus() }
        }
        vm.returning = false
    }
    Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 104.dp, bottom = 12.dp).fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f).fillMaxHeight().panel().padding(10.dp)) {
            when {
                entries == null && !failed -> Spinner(Modifier.align(Alignment.Center), 22.dp, colors.muted)
                current.isEmpty() -> Text(stringResource(if (failed) R.string.sports_tv_error else R.string.sports_tv_empty),
                    color = colors.muted, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
                else -> LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(current, key = { it.key }) { entry ->
                        val request = requests.getValue(entry.key)
                        val game = entry.game?.let { if (hideScores) it.spoilerFree() else it }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            FocusBox({ select(entry) }, Modifier.weight(1f).focusRequester(request).onLongOk { watch(entry) },
                                onFocused = { vm.lastFocusedTvKey = entry.key; vm.tvFocusControl = null }) { focused ->
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (focused) colors.focus else colors.cell)
                                    .border(if (focused) 2.dp else 1.dp, if (focused) colors.focusBorder else colors.muted.copy(alpha = .15f), RoundedCornerShape(12.dp))
                                    .padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val fg = if (focused) colors.onFocus else colors.text
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        SportsBroadcastBadge(broadcastState(entry.game, entry.tv, now), focused)
                                        Text(entry.tv.ch.name, color = fg, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    }
                                    // EPG text can contain results: hide it completely when spoiler protection is on.
                                    val title = if (game?.schedule != null) game.schedule.title else if (!hideScores) entry.tv.p.title else if (game != null && game.race == null)
                                        "${game.home.short} · ${game.away.short}" else stringResource(R.string.sports_tv_hidden_title)
                                    Text(title, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (game != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Badge(game.leagueLogo, 16.dp)
                                        Text(gameCompetitionName(game), color = fg, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(clockTime(entry.tv.p.start) + " – " + clockTime(entry.tv.p.stop) + " · " + stringResource(R.string.sports_tv_ok_preview),
                                        color = fg, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(Modifier.width(324.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FocusBox({ selected?.let(::watch) }, Modifier.fillMaxWidth().height(182.dp).focusRequester(previewFocus),
                onFocused = { vm.tvFocusControl = "preview" }) { focused ->
                Box(Modifier.fillMaxSize().panel()
                    .border(if (focused) 2.dp else 1.dp, if (focused) colors.focusBorder else colors.muted.copy(alpha = .2f), RoundedCornerShape(20.dp))) {
                    if (selected != null) Preview(live, visible = true, screen = screen, edge = PreviewEdge.RIM, modifier = Modifier.fillMaxSize())
                    else Text(stringResource(R.string.sports_tv_select), color = colors.muted, fontSize = 13.sp,
                        modifier = Modifier.align(Alignment.Center).padding(14.dp))
                }
            }
            selected?.let {
                Text(it.tv.ch.name, color = colors.text, fontSize = 14.sp)
                SportsBroadcastBadge(broadcastState(it.game, it.tv, now))
                Pill(stringResource(R.string.sports_watch_full), Modifier.focusRequester(watchFocus)
                    .onFocusChanged { focus -> if (focus.isFocused) vm.tvFocusControl = "watch" }) { watch(it) }
            }
        }
    }
}
