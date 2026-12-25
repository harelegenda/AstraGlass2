package org.imdtv.iptvtv.ui.home

import org.imdtv.iptvtv.ui.topNavContent
import org.imdtv.iptvtv.ui.topNavBoundary
import org.imdtv.iptvtv.ui.LocalTopNavState
import org.imdtv.iptvtv.ui.TopNavSlot
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import org.imdtv.iptvtv.ui.ChannelLogo
import org.imdtv.iptvtv.ui.safeMarquee
import org.imdtv.iptvtv.data.settings.HomeResumePosterSize
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.catalogue.displayName
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.ui.ContextMenu
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.LongOkPress
import org.imdtv.iptvtv.ui.consumeLongOk
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.vod.*
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.ui.sports.SportsEventCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.player.NextEpisode
import org.imdtv.iptvtv.player.nextEpisode
import androidx.compose.ui.input.key.*

/** The nav requests focus asynchronously: Lazy targets must be composed after scrolling first. */
class HomeFocusEntry {
    var restore: (() -> Unit)? = null
    fun requestFocus() { restore?.invoke() }
}
private data class HomeTarget(val row: Int, val section: String, val column: Int)


@Composable
fun HomeScreen(vm: HomeViewModel, vod: VodViewModel, nav: @Composable () -> Unit,
               entry: HomeFocusEntry, menu: FocusRequester, navHasFocus: Boolean, logoSources: List<LogoKind>, onOpen: (VodItem) -> Unit,
                onLive: (ChannelEntity, List<ChannelEntity>) -> Unit,
                favouriteIds: Set<Long>, onToggleFavourite: (ChannelEntity) -> Unit,
                onSportLive: (ChannelEntity, Game) -> Unit, onMatch: (Game) -> Unit, onPlatform: (org.imdtv.iptvtv.data.repo.VodPlatform) -> Unit) {
    val livePress = remember { LongOkPress() }
    var liveMenu by remember { mutableStateOf<ChannelEntity?>(null) }
    var removedLiveId by remember { mutableStateOf<Long?>(null) }
    var removedLiveColumn by remember { mutableIntStateOf(0) }
    val colors = LocalTheme.current.colors
    val resumePosterSize by vm.homeResumePosterSize.collectAsState()
    val headerSize by vm.homeHeaderSize.collectAsState()
    val largeHeader = headerSize == org.imdtv.iptvtv.data.settings.HomeHeaderSize.LARGE
    val smallHeader = headerSize == org.imdtv.iptvtv.data.settings.HomeHeaderSize.SMALL
    val headerHeight = if (largeHeader) 280.dp else if (smallHeader) 220.dp else 250.dp
    val headerTop = if (largeHeader) 16.dp else if (smallHeader) 10.dp else 12.dp
    val headerGap = if (largeHeader) 6.dp else if (smallHeader) 4.dp else 5.dp
    val heroes by vm.heroes.collectAsState()
    val savedHeader by vm.header.collectAsState()
    val channels by vm.channels.collectAsState()
    val providerStrips by vm.providerStrips.collectAsState()
    val programmes by vm.programmes.collectAsState()
    val platforms by vm.platforms.collectAsState()
    val platformRow = rememberLazyListState(vm.savedRowOffsets["platforms"]?.first ?: 0, vm.savedRowOffsets["platforms"]?.second ?: 0)
    val games by vm.games.collectAsState()
    val hideScores by vm.spoilerFree.collectAsState()
    val details by vod.details.collectAsState()
    val heroPosterOverrides by vod.posterOverrides.collectAsState()
    val movies by vm.continueMovies.collectAsState()
    val series by vm.continueSeries.collectAsState()
    val vertical = rememberLazyListState(vm.savedVerticalIndex, vm.savedVerticalOffset)
    val liveRow = rememberLazyListState(vm.savedRowOffsets["live"]?.first ?: 0, vm.savedRowOffsets["live"]?.second ?: 0)
    val sportsRow = rememberLazyListState(vm.savedRowOffsets["sport"]?.first ?: 0, vm.savedRowOffsets["sport"]?.second ?: 0)
    val moviesRow = rememberLazyListState(vm.savedRowOffsets["movies"]?.first ?: 0, vm.savedRowOffsets["movies"]?.second ?: 0)
    val seriesRow = rememberLazyListState(vm.savedRowOffsets["series"]?.first ?: 0, vm.savedRowOffsets["series"]?.second ?: 0)
    val rowStates = mapOf("platforms" to platformRow, "live" to liveRow, "sport" to sportsRow, "movies" to moviesRow, "series" to seriesRow)
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val placedTargets = remember { mutableStateMapOf<String, FocusRequester>() }
    val scope = rememberCoroutineScope()
    var restoreJob by remember { mutableStateOf<Job?>(null) }
    var index by remember { mutableIntStateOf(vm.savedHeroIndex) }
    val latestHeroIndex by rememberUpdatedState(index)
    val focusEntryVersion = remember { vm.focusEntryVersion }
    DisposableEffect(vm, vertical, liveRow, sportsRow, moviesRow, seriesRow) {
        onDispose {
            // A tab selection deliberately resets Home before it leaves composition.
            if (vm.focusEntryVersion == focusEntryVersion) {
                vm.savePosition(vertical.firstVisibleItemIndex, vertical.firstVisibleItemScrollOffset,
                    rowStates.filterValues { it.layoutInfo.totalItemsCount > 0 }
                        .mapValues { (_, state) -> state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset },
                    latestHeroIndex)
            }
        }
    }
    var manualStepTick by remember { mutableIntStateOf(0) }
    var heroFocused by remember { mutableStateOf(false) }
    val topNav = LocalTopNavState.current
    val homeScreenId = remember { "home_hero:${java.util.UUID.randomUUID()}" }
    val owner = LocalLifecycleOwner.current
    var active by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val previewActive = active && !org.imdtv.iptvtv.ui.LocalOpeningVisible.current
    DisposableEffect(owner, vod, homeScreenId) {
        val observer = LifecycleEventObserver { _, _ ->
            active = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!active) vod.previewController.cancelScreen(homeScreenId)
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            vod.previewController.cancelScreen(homeScreenId)
        }
    }
    LaunchedEffect(active) { if (active) vm.observe() }
    LaunchedEffect(active, heroFocused, heroes, manualStepTick) {
        if (active && !heroFocused && heroes.size > 1) while (true) { delay(10_000L); index = (index + 1) % heroes.size }
    }
    val candidate = heroes.getOrNull(index % heroes.size.coerceAtLeast(1))
    val candidateDetail = candidate?.let { details[it.detailKey] }
    LaunchedEffect(candidate, candidateDetail) {
        if (candidate != null) vm.prepareHeader(candidate, candidateDetail)
    }
    val hero = savedHeader?.item ?: candidate
    LaunchedEffect(active, heroFocused, hero?.detailKey) {
        if (active && heroFocused && hero != null && vertical.firstVisibleItemIndex == 0 &&
            vertical.firstVisibleItemScrollOffset > 0) {
            vertical.animateScrollToItem(0, 0)
        }
    }
    val heroAtTop by remember {
        derivedStateOf { vertical.firstVisibleItemIndex == 0 && vertical.firstVisibleItemScrollOffset < 90 }
    }
    LaunchedEffect(previewActive, heroFocused, hero?.detailKey, heroAtTop) {
        if (previewActive && heroFocused && heroAtTop && hero != null) {
            vod.previewController.focus(PosterFocusEvent(hero, 0L, true, areaId = "hero"), homeScreenId)
        } else vod.previewController.cancelScreen(homeScreenId)
    }
    LaunchedEffect(candidate?.detailKey, active) { if (active && candidate != null) vod.loadDetail(candidate) }
    val targets = linkedMapOf<String, HomeTarget>()
    if (hero != null) {
        targets["hero:poster"] = HomeTarget(0, "hero", 0)
    }
    var nextRow = 1
    fun addTargets(section: String, keys: List<String>) {
        if (keys.isNotEmpty()) {
            keys.forEachIndexed { column, key -> targets[key] = HomeTarget(nextRow, section, column) }
            nextRow++
        }
    }
    addTargets("live", channels.map { "live:${it.id}" })
    addTargets("sport", games.map { "sport:${it.first.league.id}:${it.first.id}" })
    addTargets("platforms", platforms.map { "platform:${it.platform.name}" })
    addTargets("movies", movies.map { it.key })
    addTargets("series", series.map { it.key })
    targets.keys.forEach { requesters.getOrPut(it) { FocusRequester() } }
    val heroDownKey = targets.entries.firstOrNull { it.value.row > 0 && it.value.column == 0 }?.key
    val latestTargets by rememberUpdatedState(targets)
    fun restore(key: String?, savedPosition: Boolean = false): Job {
        restoreJob?.cancel()
        val neighbours = vm.returnNeighbours.toList()
        restoreJob = scope.launch {
            val targetKey = key ?: latestTargets.keys.firstOrNull()
            suspend fun awaitFocus(candidates: List<String>): Boolean = withTimeoutOrNull(1500L) {
                val rejected = mutableSetOf<String>()
                while (true) {
                    withFrameNanos { }
                    val available = candidates.filter(latestTargets::containsKey)
                    val candidate = available.firstOrNull { it !in rejected }
                        ?: available.firstOrNull()?.also { rejected.clear() } ?: continue
                    val destination = latestTargets[candidate] ?: continue
                    if (vertical.layoutInfo.visibleItemsInfo.none { it.index == destination.row }) {
                        if (destination.row < vertical.layoutInfo.totalItemsCount) vertical.scrollToItem(destination.row)
                        continue
                    }
                    val row = rowStates[destination.section]
                    if (row != null && row.layoutInfo.visibleItemsInfo.none { it.index == destination.column }) {
                        if (destination.column < row.layoutInfo.totalItemsCount) row.scrollToItem(destination.column)
                        continue
                    }
                    val requester = placedTargets[candidate] ?: continue
                    val result = runCatching { requester.requestFocus() }
                    if (result.isSuccess && result.getOrNull() == true) return@withTimeoutOrNull true
                    rejected.add(candidate)
                }
                @Suppress("UNREACHABLE_CODE")
                false
            } == true

            // The lists already start at their saved pixel offsets. Only scroll if the
            // destination moved out of view, and wait for its actual layout before focus.
            val restored = awaitFocus(listOfNotNull(targetKey)) ||
                awaitFocus(neighbours.filter { it != targetKey })
            if (restored) {
                if (savedPosition && vm.pendingReturnKey == key) vm.consumeReturnKey()
                return@launch
            }
            if (targetKey != "hero:poster" && awaitFocus(listOf("hero:poster"))) {
                if (savedPosition && vm.pendingReturnKey == key) vm.consumeReturnKey()
                return@launch
            }
            if (topNav != null) topNav.revealAndFocusTopNav() else runCatching { menu.requestFocus() }
        }
        return restoreJob!!
    }
    // Capture only on entry: a click may wait for a PIN before Home is disposed.
    val returnKey = remember { vm.pendingReturnKey }
    LaunchedEffect(returnKey, active) {
        if (returnKey != null && vm.pendingReturnKey == returnKey && active) {
            restore(returnKey, savedPosition = true).join()
        }
    }
    fun rememberReturn(key: String) {
        val section = targets[key]?.section
        vm.setReturnKey(key, targets.filterValues { it.section == section }.keys.toList(),
            vertical.firstVisibleItemIndex, vertical.firstVisibleItemScrollOffset,
            rowStates.filterValues { it.layoutInfo.totalItemsCount > 0 }
                .mapValues { (_, state) -> state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset })
    }
    val latestRestore by rememberUpdatedState(newValue = {
        if (vm.pendingReturnKey != null) restore(vm.pendingReturnKey, savedPosition = true)
        else restore(null)
    })
    DisposableEffect(entry) {
        entry.restore = { latestRestore() }
        onDispose { entry.restore = null; restoreJob?.cancel() }
    }
    var previousTargets by remember { mutableStateOf<Map<String, HomeTarget>>(emptyMap()) }
    LaunchedEffect(targets, active, navHasFocus) {
        val missing = vm.lastFocusedKey?.takeIf { it !in targets }
        val old = previousTargets[missing]
        if (missing != null && old != null && active && !navHasFocus && vm.pendingReturnKey == null) {
            val neighbour = targets.entries.filter { it.value.section == old.section }
                .minByOrNull { kotlin.math.abs(it.value.column - old.column) }?.key
            restore(neighbour ?: "hero:poster")
        }
        previousTargets = targets
    }
    fun target(key: String) = Modifier.composed {
        val requester = requesters.getOrPut(key) { FocusRequester() }
        DisposableEffect(key, requester) {
            onDispose { if (placedTargets[key] === requester) placedTargets.remove(key) }
        }
        Modifier.onGloballyPositioned { coordinates ->
            if (coordinates.isAttached) placedTargets[key] = requester
        }.focusRequester(requester)
        .onFocusChanged { if (it.isFocused) vm.lastFocusedKey = key }
        .onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && targets[key]?.row == 0) {
                if (topNav != null) topNav.revealAndFocusTopNav() else menu.requestFocus(); true
            } else false
        }
    }
    LaunchedEffect(channels, removedLiveId) {
        val removed = removedLiveId
        if (removed != null && channels.none { it.id == removed }) {
            val neighbour = channels.getOrNull(removedLiveColumn.coerceAtMost(channels.lastIndex))
            restore(neighbour?.let { "live:${it.id}" } ?: "hero:poster")
            removedLiveId = null
        }
    }
    liveMenu?.let { ch ->
        val close = { liveMenu = null; restore("live:${ch.id}"); Unit }
        ContextMenu(vm.displayNameFor(ch), listOf(
            stringResource(if (ch.id in favouriteIds) R.string.live_menu_fav_remove else R.string.live_menu_fav_add) to {
                onToggleFavourite(ch); close()
            },
            stringResource(R.string.home_live_remove_from_row) to {
                removedLiveColumn = channels.indexOfFirst { it.id == ch.id }.coerceAtLeast(0)
                removedLiveId = ch.id
                liveMenu = null
                vm.removeFromLiveRow(ch)
            },
            stringResource(R.string.live_cancel) to close,
        ), onDismiss = close)
    }
    Column(Modifier.fillMaxSize().consumeLongOk(livePress).background(colors.vodBg).padding(start = 24.dp, end = 24.dp, bottom = 24.dp,
        top = if (topNav?.expanded == false) 0.dp else 24.dp)) {
        TopNavSlot(collapseSpace = true) { nav() }
        LazyColumn(state = vertical, modifier = Modifier.fillMaxSize().topNavContent(),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "hero") {
                    if (hero != null) {
                        val detail = details[hero.detailKey]
                        val stored = savedHeader?.takeIf { it.item.detailKey == hero.detailKey }
                            FocusBox(onClick = { vod.previewController.cancelScreen(homeScreenId); rememberReturn("hero:poster"); onOpen(hero) }, showFocusBorder = false,
                                modifier = target("hero:poster").focusProperties {
                                    down = heroDownKey?.let { requesters[it] } ?: FocusRequester.Default
                                }.onFocusChanged {
                                    heroFocused = it.hasFocus
                                    if (!it.hasFocus) vod.previewController.cancelScreen(homeScreenId)
                                }.onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && heroes.isNotEmpty()) {
                                        when (event.key) {
                                            Key.DirectionDown -> {
                                                // Lazy rows may have scrolled column zero out of composition.
                                                heroDownKey?.let { restore(it) } != null
                                            }
                                            Key.DirectionRight -> { index = (index + 1) % heroes.size; manualStepTick++; true }
                                            Key.DirectionLeft -> { index = (index - 1 + heroes.size) % heroes.size; manualStepTick++; true }
                                            else -> false
                                        }
                                    } else false
                                }) { focused ->
                                Box(Modifier.fillMaxWidth().height(headerHeight).background(colors.vodBg)) {
                                    Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(.68f).fillMaxHeight()) {
                                        key(hero.detailKey) {
                                        VodPreviewBackdrop(detail?.backdrop, vod, homeScreenId, embedded = true, homeHero = true, localImage = stored?.image,
                                            fallbacks = listOfNotNull(detail?.poster, heroPosterOverrides[hero.id], hero.poster),
                                            onAllImagesFailed = { vm.removeFailedHero(hero) })
                                        }
                                    }
                            Column(Modifier.width(430.dp).then(if (largeHeader) Modifier else Modifier.fillMaxHeight()).padding(start = 16.dp, top = headerTop, end = 12.dp), verticalArrangement = Arrangement.spacedBy(headerGap)) {
                                Text(stringResource(R.string.home_discover), color = colors.accent, fontSize = 18.sp)
                                Text(hero.name, color = colors.text, fontSize = 28.sp, lineHeight = 30.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(hero.year?.toString(), hero.rating?.toString()).joinToString(" · "), color = colors.muted)
                                Text(stored?.plot ?: detail?.plot.orEmpty(), color = colors.text, fontSize = 13.sp, lineHeight = 18.sp,
                                    maxLines = if (largeHeader) 6 else if (smallHeader) 4 else 5, overflow = TextOverflow.Ellipsis,
                                    modifier = if (largeHeader) Modifier else Modifier.weight(1f, fill = false))
                            }
                                    if (focused) Box(Modifier.align(Alignment.CenterStart).width(2.dp).height(64.dp).background(colors.focusBorder))
                                }
                        }
                    } else Box(Modifier.fillMaxWidth().height(headerHeight)) { Text(stringResource(R.string.home_empty), color = colors.muted) }
            }
            if (channels.isNotEmpty()) item(key = "live") {
                Column {
                    Text(stringResource(R.string.home_live_tv), color = colors.text, fontSize = 18.sp)
                    LazyRow(state = liveRow, contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(channels, key = { it.id }) { ch ->
                            FocusBox(onClick = { rememberReturn("live:${ch.id}"); onLive(ch, channels.toList()) }, showFocusBorder = false,
                                modifier = target("live:${ch.id}").onLongOk(livePress) { liveMenu = ch }.focusProperties { if (hero == null) up = menu }) { focused ->
                                val scale by animateFloatAsState(if (focused) 1.025f else 1f, tween(140), label = "homeLiveFocus")
                                Column(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.width(206.dp).height(72.dp)
                                    .background(colors.vodCard, RoundedCornerShape(12.dp))
                                    .background(if (focused) colors.focus.copy(alpha = .12f) else Color.Transparent, RoundedCornerShape(12.dp))
                                    .border(if (focused) 2.dp else 1.dp, if (focused) colors.focusBorder else colors.outline, RoundedCornerShape(12.dp)).padding(7.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ChannelLogo(ch, logoSources, Modifier.size(24.dp), fontSize = 8.sp)
                                        Text(ch.displayName(providerStrips[ch.providerId].orEmpty()), color = colors.muted,
                                            fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Text(programmes[ch.id]?.firstOrNull()?.title ?: stringResource(R.string.home_no_programme),
                                        color = colors.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().safeMarquee(enabled = focused))
                                }
                            }
                        }
                    }
                }
            }
            if (games.isNotEmpty()) item(key = "sport") {
                Column {
                    Text(stringResource(R.string.home_live_sports), color = colors.text, fontSize = 18.sp)
                    LazyRow(state = sportsRow, contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(games, key = { it.first.league.id + it.first.id }) { (game, tv) ->
                            SportsEventCard(game, emptySet(), modifier = target("sport:${game.league.id}:${game.id}").focusProperties { if (hero == null && channels.isEmpty()) up = menu }, tv = tv, hideScores = hideScores, strip = providerStrips[tv?.ch?.providerId].orEmpty()) {
                                rememberReturn("sport:${game.league.id}:${game.id}")
                                scope.launch {
                                    val channel = vm.channelForGame(game)
                                    if (channel != null) onSportLive(channel, game) else onMatch(game)
                                }
                            }
                        }
                    }
                }
            }
            if (platforms.isNotEmpty()) item(key = "platforms") {
                Column {
                    Text(stringResource(R.string.home_platforms), color = colors.text, fontSize = 18.sp)
                    LazyRow(state = platformRow, horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(4.dp)) {
                        items(platforms, key = { it.platform.name }) { scope ->
                            val key = "platform:${scope.platform.name}"
                            FocusBox(onClick = { rememberReturn(key); onPlatform(scope.platform) }, modifier = target(key), showFocusBorder = false) { focused ->
                                PlatformLogoPlate(scope.platform, Modifier.width(160.dp).height(72.dp), focused = focused)
                            }
                        }
                    }
                }
            }
            if (movies.isNotEmpty()) item(key = "movies") {
                ResumeRow(stringResource(R.string.home_continue_movies), movies, moviesRow, vod, resumePosterSize,
                    modifierFor = { card ->
                        target(card.key).focusProperties {
                            if (hero == null && channels.isEmpty() && games.isEmpty() && platforms.isEmpty()) up = menu
                        }
                    },
                    onOpen = { item -> rememberReturn(movies.first { it.item == item }.key); onOpen(item) })
            }
            if (series.isNotEmpty()) item(key = "series") {
                ResumeRow(stringResource(R.string.home_continue_series), series, seriesRow, vod, resumePosterSize,
                    modifierFor = { card ->
                        target(card.key).focusProperties {
                            if (hero == null && channels.isEmpty() && games.isEmpty() && movies.isEmpty()) up = menu
                        }
                    },
                    onOpen = { item -> rememberReturn(series.first { it.item == item }.key); onOpen(item) })
            }
        }
    }
}

@Composable
private fun ResumeRow(title: String, cards: List<HomeResume>, state: LazyListState, vod: VodViewModel, posterSize: HomeResumePosterSize,
                      modifierFor: (HomeResume) -> Modifier, onOpen: (VodItem) -> Unit) {
    val colors = LocalTheme.current.colors
    val posterWidth = when (posterSize) {
        HomeResumePosterSize.SMALL -> 120
        HomeResumePosterSize.STANDARD -> 140
        HomeResumePosterSize.LARGE -> 160
    }
    val posterHeight = posterWidth * 3 / 2
    Column {
        Text(title, color = colors.text, fontSize = 18.sp)
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cards, key = { it.key }) { card ->
                val next by produceState<NextEpisode?>(null, card) {
                    if (card.item.kind == Kind.SERIES) {
                        try {
                            val detail = vod.ensureProviderDetail(card.item) as? ProviderDetailResult.Ready
                            value = nextEpisode(detail?.detail?.episodes.orEmpty(), card.rows)
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    }
                }
                val row = if (card.item.kind == Kind.SERIES) card.rows.find { it.episode == next?.episode?.remoteId } else card.rows.firstOrNull()
                val fraction = if (row != null && !row.completed && row.durationMs > 0)
                    (row.positionMs.toFloat() / row.durationMs).coerceIn(0f, 1f) else 0f
                FocusBox(onClick = { onOpen(card.item) }, modifier = modifierFor(card), showFocusBorder = false) { focused ->
                    Column(Modifier.width((posterWidth + 8).dp).padding(horizontal = 4.dp, vertical = 8.dp)) {
                        Box(Modifier.graphicsLayer {
                            val scale = if (focused) 1.04f else 1f
                            scaleX = scale; scaleY = scale
                        }.then(if (focused) Modifier.border(2.dp, colors.focusBorder, RoundedCornerShape(6.dp)) else Modifier)
                            .size(posterWidth.dp, posterHeight.dp).clip(RoundedCornerShape(6.dp))) {
                            AsyncImage(ImageRequest.Builder(LocalContext.current).data(card.item.poster).size(posterWidth * 2, posterHeight * 2).build(),
                                contentDescription = card.item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = .45f))) {
                                Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(colors.accent))
                            }
                        }
                        Column(Modifier.fillMaxWidth().height(48.dp).padding(top = 6.dp)) {
                            Text(card.item.name, color = colors.text, fontSize = 12.sp, lineHeight = 16.sp,
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().safeMarquee(enabled = focused))
                            next?.let { ep ->
                                Text(stringResource(if (ep.resume) R.string.vod_btn_resume_episode else R.string.vod_btn_play_episode,
                                    ep.episode.season, ep.episode.number), color = colors.muted, fontSize = 11.sp, lineHeight = 15.sp,
                                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().safeMarquee(enabled = focused))
                            }
                        }
                    }
                }
            }
        }
    }
}

