package org.imdtv.iptvtv.ui.vod

import org.imdtv.iptvtv.ui.topNavContent
import org.imdtv.iptvtv.ui.topNavBoundary
import org.imdtv.iptvtv.ui.LocalTopNavState
import org.imdtv.iptvtv.ui.TopNavSlot
import org.imdtv.iptvtv.ui.theme.opaque
import org.imdtv.iptvtv.ui.onTouchTap
import org.imdtv.iptvtv.ui.live.railFocusTrap
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.metadata.displayTitle
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.ui.theme.themeBackground

import androidx.compose.foundation.background
import org.imdtv.iptvtv.ui.safeMarquee
import org.imdtv.iptvtv.ui.marqueeSupported
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.source.validImageUrl
import org.imdtv.iptvtv.player.nextEpisode
import org.imdtv.iptvtv.player.resumeAt
import org.imdtv.iptvtv.ui.ContextMenu
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.duration
import org.imdtv.iptvtv.ui.live.RailCategory
import org.imdtv.iptvtv.ui.live.SectionRowBox
import org.imdtv.iptvtv.ui.live.otherPlaylistItems
import org.imdtv.iptvtv.ui.live.railTitle
import org.imdtv.iptvtv.ui.live.toggled

/** Only placed, currently composed targets are eligible. One pending operation per screen. */
internal class VodFocusCoordinator {
    val targets = mutableStateMapOf<Pair<Any, Int>, FocusRequester>()
    private var pending: Job? = null
    private var pendingRow: Any? = null
    fun cancelRow(row: Any) { if (pendingRow == row) cancel() }
    fun cancel() { pending?.cancel(); pending = null }
    fun move(scope: CoroutineScope, row: Any, action: suspend () -> Unit) {
        cancel(); pendingRow = row
        pending = scope.launch { withFrameNanos { }; action() }
    }
    fun request(scope: CoroutineScope, row: Any, index: Int, finished: () -> Unit = {}, prepare: suspend () -> Boolean = { true }) {
        cancel()
        pendingRow = row
        pending = scope.launch {
            try {
            withTimeoutOrNull(1500) {
                if (!prepare()) return@withTimeoutOrNull
                val target = snapshotFlow {
                    targets[row to index] ?: if (index >= 0) targets.entries
                        .filter { it.key.first == row && it.key.second >= 0 }
                        .minByOrNull { it.key.second }?.value else null
                }.first { it != null }
                withFrameNanos { }
                if (targets[row to index] === target || (index >= 0 && targets.entries.any { it.key.first == row && it.value === target })) target?.requestFocus()
            }
            } finally { finished() }
        }
    }
}

@Composable
private fun activeTarget(coordinator: VodFocusCoordinator, row: Any, index: Int, requester: FocusRequester, active: Boolean): Modifier {
    var placed by remember(requester) { mutableStateOf(false) }
    DisposableEffect(coordinator, row, index, requester, placed, active) {
        val key = row to index
        if (placed && active) coordinator.targets[key] = requester
        onDispose { if (coordinator.targets[key] === requester) coordinator.targets.remove(key) }
    }
    return Modifier.onGloballyPositioned { placed = true }
}

private val leftKey: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft }

private val posterInstances = java.util.concurrent.atomic.AtomicLong()
private val LocalPosterPreviewFocus = androidx.compose.runtime.staticCompositionLocalOf<(PosterFocusEvent) -> Unit> { {} }

/** Movies/Series home (mockup 02 screen 1): backdrop + hero for the focused item, rows per category, ← opens the rail. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
/** [twoRows]: Appearance › Movies & Series rows = 2 rows (smaller posters). [onUsePlaylist]: a category of another
 *  playlist was picked in the rail; switch to that playlist. */
fun VodHomeScreen(vm: VodViewModel, nav: @Composable () -> Unit, onOpen: (VodItem) -> Unit, twoRows: Boolean = false,
                  onUsePlaylist: (CategoryEntity) -> Unit = {}) {
    val screenInstance = remember { java.util.UUID.randomUUID().toString() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vm, lifecycle, screenInstance) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) vm.cancelPreview()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); vm.previewController.cancelScreen(screenInstance) }
    }
    val kind by vm.kind.collectAsState()
    val cats by vm.categories.collectAsState()
    val favoriteCats by vm.favoriteCategories.collectAsState()
    val favs by vm.favourites.collectAsState()
    val watchlist by vm.watchlist.collectAsState()
    val gridCat by vm.gridCategory.collectAsState()
    val grid by vm.grid.collectAsState()
    val focused by vm.focused.collectAsState()
    val details by vm.details.collectAsState()
    val posterOverrides by vm.posterOverrides.collectAsState()
    val query by vm.query.collectAsState()
    val matches by vm.matches.collectAsState()
    val others by vm.otherPlaylists.collectAsState()
    var railOpen by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val firstItem = remember { FocusRequester() }
    val railFocus = remember { FocusRequester() }
    val categoryActions = remember { VodCategoryActions() }
    val categoryMove by vm.categoryMove.collectAsState()
    var refocus by remember { mutableStateOf(0) }
    // Rows load asynchronously, so the first poster grabs focus itself once it exists (per tab / grid).
    val returning = remember(kind, gridCat?.id) { vm.categoryReturn?.takeIf { gridCat == null && it.kind == kind && it.ready } }
    val wantFirst = remember(kind, gridCat?.id) { mutableStateOf(returning == null) }
    var restoringCategory by remember(kind, gridCat?.id) { mutableStateOf(returning != null) }
    val skipReturnFocus = remember(kind, gridCat?.id) { mutableStateOf(returning != null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val coordinator = remember { VodFocusCoordinator() }
    DisposableEffect(coordinator) { onDispose { coordinator.cancel() } }
    var activeRow by remember(kind, gridCat?.id) { mutableStateOf<Any?>(returning?.row) }
    val leadingRows = buildList {
        if (watchlist.isNotEmpty() && watchlist.first().kind == kind)
            add(Triple("watchlist", R.string.vod_watchlist, watchlist))
        if (favs.isNotEmpty()) add(Triple("fav", R.string.vod_favourites_row, favs))
    }
    val homeCategories = cats.filter { it.category.id == VodViewModel.CONTINUE_ID }.map { it to false } +
        favoriteCats.map { it to true } + cats.filter { it.category.id != VodViewModel.CONTINUE_ID }.map { it to false }
    fun homeRowKey(rc: RailCategory, favorite: Boolean) =
        if (favorite) VodViewModel.favoriteRowId(rc.category) else VodViewModel.rowId(rc.category)
    val visibleKeys by rememberUpdatedState(buildList<Any> {
        leadingRows.forEach { add(it.first) }
        homeCategories.forEach { (rc, favorite) -> add(homeRowKey(rc, favorite)) }
        others.forEach { o -> o.categories.forEach { add(VodViewModel.rowId(it.first)) } }
    })
    // Back from a title: its row/grid scrolled back and the title focused, not the first poster (#55).
    var back by remember(kind, gridCat?.id) { mutableStateOf(vm.reopen?.takeIf { it.kind == kind && it.gridId == gridCat?.id }) }
    // Fresh per tab / category (grid ↔ rows starts at the top, as before); only Back from a title restores a position.
    val rowsState = remember(kind, gridCat?.id) { androidx.compose.foundation.lazy.LazyListState(returning?.listIndex ?: back?.listIndex ?: 0, returning?.listOffset ?: back?.listOffset ?: 0) }
    val gridState = remember(kind, gridCat?.id) { androidx.compose.foundation.lazy.grid.LazyGridState(back?.listIndex ?: 0, back?.listOffset ?: 0) }
    fun opened(row: Any?, index: Int, rows: Boolean) {
        vm.cancelPreview()
        vm.reopen = if (rows) VodViewModel.Reopen(kind, null, row, index, rowsState.firstVisibleItemIndex, rowsState.firstVisibleItemScrollOffset)
            else VodViewModel.Reopen(kind, gridCat?.id, null, index, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
    }

    fun pickCategory(cat: CategoryEntity?, origin: VodViewModel.CategoryReturn? = null) {
        vm.cancelPreview()
        vm.categoryReturn = origin; vm.gridCategory.value = cat; railOpen = false
    }
    fun pickOther(cat: CategoryEntity, origin: VodViewModel.CategoryReturn? = null) {
        vm.cancelPreview()
        vm.categoryReturn = origin; if (vm.openOther(cat)) onUsePlaylist(cat); railOpen = false
    }
    fun showCategory(cat: CategoryEntity, row: Any, index: Int, sideIndex: Int, sideOffset: Int, other: Boolean) {
        val origin = VodViewModel.CategoryReturn(kind, row, index, rowsState.firstVisibleItemIndex,
            rowsState.firstVisibleItemScrollOffset, sideIndex, sideOffset)
        if (other) pickOther(cat, origin) else pickCategory(cat, origin)
    }
    fun enterRow(key: Any) {
        if (activeRow != key) {
            activeRow = key
            if (!restoringCategory) coordinator.move(scope, key) {
                // Lazy focus search can report focus while measuring a newly composed row.
                withFrameNanos { }
                val currentIndex = visibleKeys.indexOf(key)
                if (activeRow == key && currentIndex >= 0) rowsState.scrollToItem(currentIndex)
            }
        }
    }
    // Switching an IPTV playlist can move the originating category into the active section.
    LaunchedEffect(returning, visibleKeys) {
        val origin = returning?.takeIf { restoringCategory } ?: return@LaunchedEffect
        coordinator.request(scope, origin.row, -1, finished = {
            vm.categoryReturn = null; restoringCategory = false
        }) {
            val index = visibleKeys.indexOf(origin.row)
            if (index < 0) false else {
                rowsState.scrollToItem(index, origin.listOffset)
                true
            }
        }
    }
    val metadataLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales.toLanguageTags()
    LaunchedEffect(metadataLocale) { vm.refreshMetadataLanguage() }
    LaunchedEffect(focused?.detailKey) { val f = focused ?: return@LaunchedEffect; delay(500); vm.loadDetail(f) }
    LaunchedEffect(refocus, railOpen, gridCat?.id, kind) {
        val skip = !railOpen && skipReturnFocus.value
        if (!railOpen) skipReturnFocus.value = false
        withFrameNanos { }
        runCatching { if (railOpen) railFocus.requestFocus() else if (!skip) firstItem.requestFocus() }
    }
    // Rows can move while away (Continue watching appears after playing), so the opened row is found by its key.
    LaunchedEffect(back, visibleKeys) {
        val b = back?.takeIf { it.row != null } ?: return@LaunchedEffect
        val at = visibleKeys.indexOf(b.row)
        if (at < 0) {
            val next = visibleKeys.getOrNull(b.listIndex.coerceIn(0, visibleKeys.lastIndex.coerceAtLeast(0)))
            wantFirst.value = true
            back = next?.let { b.copy(row = it, index = 0) }
            vm.reopen = back
        } else if (wantFirst.value) rowsState.scrollToItem(at)
    }
    val claim: @Composable () -> Unit = {
        LaunchedEffect(Unit) { if (wantFirst.value) { withFrameNanos { }; runCatching { firstItem.requestFocus(); wantFirst.value = false; vm.reopen = null } } }
    }

    LaunchedEffect(railOpen) { if (railOpen) vm.cancelPreview() }
    androidx.compose.runtime.CompositionLocalProvider(LocalPosterPreviewFocus provides { event ->
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && !railOpen)
            vm.previewController.focus(if (event.areaId.isEmpty()) event.copy(areaId = "$kind:${gridCat?.id}:$query") else event, screenInstance)
    }) {
    val navInset = org.imdtv.iptvtv.ui.topNavInset()
    Box(Modifier.fillMaxSize().onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown && it.key in listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Back)) coordinator.cancel()
        false
    }.themeBackground(LocalTheme.current.colors.vodBg)) {
        VodPreviewBackdrop(focused?.let { details[it.detailKey]?.backdrop }, vm, screenInstance,
            fallbacks = focused?.let { listOfNotNull(details[it.detailKey]?.poster, posterOverrides[it.id], it.poster) }.orEmpty())
        Box(Modifier.padding(start = 50.dp, top = 22.dp).onFocusChanged { if (it.hasFocus) vm.cancelPreview() }) { nav() }
        // On the search bar's line: the nav's clock and ping take the top right.
        Row(Modifier.align(Alignment.TopEnd).padding(top = 66.dp - navInset, end = 50.dp), verticalAlignment = Alignment.CenterVertically) {
            if (vm.updating.collectAsState().value) {
                org.imdtv.iptvtv.ui.Spinner(size = 14.dp)
                Text(stringResource(if (kind == Kind.MOVIE) R.string.vod_updating_movies else R.string.vod_updating_series), fontSize = 11.sp, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White,
                    modifier = Modifier.padding(start = 6.dp, end = 16.dp))
            }
            Text(stringResource(R.string.vod_category), fontSize = 11.sp, color = LocalTheme.current.colors.muted)
            Text(stringResource(R.string.vod_category_pill, gridCat?.name ?: stringResource(if (kind == Kind.MOVIE) R.string.vod_all_movies else R.string.vod_all_series)), fontSize = 11.sp, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White,
                fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp).onTouchTap { railOpen = true }.clip(RoundedCornerShape(10.dp))
                    .background(LocalTheme.current.colors.cell).padding(horizontal = 8.dp, vertical = 3.dp))
        }
        // In-category search sits just above the title (search spec); it searches what the rows/grid show.
        LaunchedEffect(kind) { vm.warmSearch(); vm.refreshResume() }
        org.imdtv.iptvtv.ui.search.SearchBar(query, { vm.query.value = it },
            stringResource(R.string.vod_search_in, gridCat?.name ?: stringResource(if (kind == Kind.MOVIE) R.string.vod_all_movies else R.string.vod_all_series)),
            Modifier.topNavContent().topNavBoundary().padding(start = 50.dp, top = 62.dp - navInset).width(410.dp).onFocusChanged { if (it.hasFocus) vm.cancelPreview() },
            // Right opens the category rail (#44): nothing to the bar's right takes focus, so Right went nowhere.
            onSide = { if (it > 0) railOpen = true else focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Left) })
        var contentHasFocus by remember { mutableStateOf(false) }
        focused?.let { Hero(it, details[it.detailKey], Modifier.padding(start = 50.dp, top = 100.dp - navInset).width(410.dp), titleLines = 1, marqueeFocused = contentHasFocus) }

        val openRail = { vm.cancelPreview(); railOpen = true }
        val rowToTop = with(androidx.compose.ui.platform.LocalDensity.current) { remember { rowToTop(6.dp.toPx()) } }
        Box(Modifier.topNavContent().padding(start = 50.dp, top = 260.dp - navInset).fillMaxSize().onFocusChanged { contentHasFocus = it.hasFocus }.focusGroup()) {
            val found = matches
            if (found != null) {
                if (found.isEmpty()) Text(stringResource(R.string.vod_no_matches), fontSize = 15.sp, color = LocalTheme.current.colors.muted)
                else androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowToTop) { LazyVerticalGrid(GridCells.Fixed(7), verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, top = 6.dp, end = 42.dp, bottom = 20.dp),
                    modifier = Modifier.fillMaxSize().offset(x = (-8).dp)) {
                    // Back from detail refocuses the opened match (the screen's first-item focus lands here).
                    val home = found.indexOfFirst { it.id == focused?.id }.coerceAtLeast(0)
                    itemsIndexed(found, key = { _, it -> it.id }) { i, item ->
                        Poster(item, Modifier.then(if (i == home) Modifier.focusRequester(firstItem) else Modifier).onPreviewKeyEvent { if (i % 7 == 0 && leftKey(it)) { openRail(); true } else false }, vm = vm, posterOverride = posterOverrides[item.id], onFocused = { vm.focused.value = item }, onClick = { vm.cancelPreview(); onOpen(item) })
                    }
                } }
            } else if (gridCat != null) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowToTop) { LazyVerticalGrid(GridCells.Fixed(7), verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, top = 6.dp, end = 42.dp, bottom = 20.dp),
                    state = gridState, modifier = Modifier.fillMaxSize().offset(x = (-8).dp)) {
                    val home = back?.index?.takeIf { it < grid.size } ?: 0
                    itemsIndexed(grid, key = { _, it -> it.id }) { i, item ->
                        if (i == home) claim()
                        Poster(item, Modifier.then(if (i == home) Modifier.focusRequester(firstItem) else Modifier)
                            .onPreviewKeyEvent { if (i % 7 == 0 && leftKey(it)) { openRail(); true } else false },
                            vm = vm, posterOverride = posterOverrides[item.id],
                            onFocused = { vm.focused.value = item }, onClick = { opened(null, i, rows = false); onOpen(item) })
                    }
                } }
            } else {
                // The focused row scrolls to the top, whole: the TV pivot left the row above half showing under the hero.
                // Bottom padding lets the last row reach the top too. Rows keep the TV scroll sideways ([sideways]).
                val sideways = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
                val poster = if (twoRows) 90.dp else 165.dp
                val gap = if (twoRows) 8.dp else 18.dp
                val density = androidx.compose.ui.platform.LocalDensity.current
                val rowSpec = remember(density) { with(density) { rowToTop((ROW_TITLE + 12.dp).toPx()) } }
                BoxWithConstraints(Modifier.fillMaxSize()) { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowSpec) {
                LazyColumn(Modifier.fillMaxSize(), state = rowsState, contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    bottom = (maxHeight - rowHeight(poster, gap)).coerceAtLeast(0.dp))) {
                    items(leadingRows, key = { it.first }) { (key, title, titles) ->
                        PosterRow(stringResource(title), titles, firstItem.takeIf { back == null && key == visibleKeys.firstOrNull() },
                            vm, onOpen, openRail, claim, poster = poster, gap = gap, sideways = sideways,
                            coordinator = coordinator, restoreLocally = false, rowKey = key, onRowFocus = { enterRow(key) },
                            back = back?.takeIf { it.row == key }?.index?.let { it to firstItem }, onOpened = { opened(key, it, rows = true) })
                    }
                    items(homeCategories, key = { homeRowKey(it.first, it.second) }) { (rc, favorite) ->
                        val key = homeRowKey(rc, favorite)
                        val other = others.firstOrNull { it.provider.id == rc.category.providerId }
                        val title = (if (favorite) "★ " else "") +
                            (if (favorite && other != null && other.provider.type != ProviderType.STREMIO) "${other.provider.railTitle()} › " else "") +
                            rc.category.name.ifEmpty { stringResource(R.string.vod_uncategorised) }
                        val cont = rc.category.id == VodViewModel.CONTINUE_ID
                        val items by if (cont) vm.continueWatching.collectAsState()
                            else produceState<List<VodItem>?>(null, rc.category.id) { value = vm.inCategory(rc.category.id) }
                        val rows by vm.progress.collectAsState()
                        PosterRow(title, items, firstItem.takeIf { back == null && key == visibleKeys.firstOrNull() }, vm, onOpen, openRail, claim,
                            coordinator = coordinator, restoreLocally = false, progress = { if (cont) progressFraction(it, rows) else null }, poster = poster, gap = gap, sideways = sideways,
                            rowKey = key,
                            onCategoryLongPress = { if (favorite) categoryActions.openFavorite(rc.category) else categoryActions.open(rc.category) },
                            rowActive = rowsState.layoutInfo.visibleItemsInfo.any { it.key == key },
                            category = if (cont) null else { index, sideIndex, sideOffset -> showCategory(rc.category, key, index, sideIndex, sideOffset, other != null) },
                            restore = returning?.takeIf { it.row == key }, onRestored = { vm.categoryReturn = null; restoringCategory = false },
                            onRowFocus = { enterRow(key) },
                            back = back?.takeIf { it.row == key }?.index?.let { it to firstItem }, onOpened = { opened(key, it, rows = true) })
                    }
                    // All covers every playlist in use: the other playlists' categories follow, "Plex (Home) › Films".
                    others.forEach { o ->
                        items(o.categories, key = { VodViewModel.rowId(it.first) }) { (cat, _) ->
                            val items by produceState<List<VodItem>?>(null, cat.id) { value = vm.inCategory(cat.id) }
                            PosterRow((if (o.provider.type == ProviderType.STREMIO) "" else "${o.provider.railTitle()} › ") + cat.name.ifEmpty { stringResource(R.string.vod_uncategorised) }, items, firstItem.takeIf { back == null && VodViewModel.rowId(cat) == visibleKeys.firstOrNull() },
                                vm, onOpen, openRail, claim, poster = poster, gap = gap, sideways = sideways, coordinator = coordinator, restoreLocally = false,
                                rowKey = VodViewModel.rowId(cat),
                                onCategoryLongPress = { categoryActions.open(cat) },
                                rowActive = rowsState.layoutInfo.visibleItemsInfo.any { it.key == VodViewModel.rowId(cat) },
                                category = { index, sideIndex, sideOffset -> showCategory(cat, VodViewModel.rowId(cat), index, sideIndex, sideOffset, true) },
                                restore = returning?.takeIf { it.row == VodViewModel.rowId(cat) }, onRestored = { vm.categoryReturn = null; restoringCategory = false },
                                onRowFocus = { enterRow(VodViewModel.rowId(cat)) },
                                back = back?.takeIf { it.row == VodViewModel.rowId(cat) }?.index?.let { it to firstItem }, onOpened = { opened(VodViewModel.rowId(cat), it, rows = true) })
                        }
                    }
                } } }
            }
        }
        if (railOpen && categoryMove == null) VodRail(cats, categoryActions.origin?.id ?: gridCat?.id, railFocus, onLongPress = categoryActions::open,
            onPick = { pickCategory(it) },
            onClose = { railOpen = false; refocus++ },
            others = others, expanded = vm.expandedPlaylists.collectAsState().value,
            onToggle = { id -> vm.expandedPlaylists.value = vm.expandedPlaylists.value.toggled(id) },
            onPickOther = { pickOther(it) },
            activeTitle = vm.activeProvider.collectAsState().value?.railTitle(),
            favoriteCats = favoriteCats, onFavoriteLongPress = categoryActions::openFavorite)
        VodCategoryOverlay(vm, categoryActions) {
            if (railOpen) refocus++
            else activeRow?.let { row -> coordinator.request(scope, row, -1, prepare = {
                val index = visibleKeys.indexOf(row)
                if (index < 0) false else { rowsState.scrollToItem(index); true }
            }) }
        }
    }
    }
}

private const val PLACEHOLDERS = 6

/** Poster grids put the focused row at the top, whole; Android TV's default pivot left half a row above it. [padPx]: room for the focus scale. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun rowToTop(padPx: Float) = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - padPx
}

private val ROW_TITLE = 24.dp
/** Title + gap + the LazyRow's 6dp focus padding top and bottom + poster with its 3dp frame + [gap] below. */
private fun rowHeight(poster: androidx.compose.ui.unit.Dp, gap: androidx.compose.ui.unit.Dp) = ROW_TITLE + 6.dp + 12.dp + poster + 6.dp + gap

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun PosterRow(title: String, items: List<VodItem>?, focus: FocusRequester?, vm: VodViewModel?, onOpen: (VodItem) -> Unit, openRail: () -> Unit, claim: @Composable () -> Unit,
                      progress: (VodItem) -> Float? = { null }, poster: androidx.compose.ui.unit.Dp = 165.dp, gap: androidx.compose.ui.unit.Dp = 18.dp,
                      sideways: androidx.compose.foundation.gestures.BringIntoViewSpec,
                      back: Pair<Int, FocusRequester>? = null, onOpened: (Int) -> Unit = {},
                      category: ((Int, Int, Int) -> Unit)? = null, restore: VodViewModel.CategoryReturn? = null,
                      onRestored: () -> Unit = {}, onRowFocus: () -> Unit = {}, rowKey: Any = title,
                      coordinator: VodFocusCoordinator = remember { VodFocusCoordinator() }, restoreLocally: Boolean = true,
                      rowActive: Boolean = true, onPreviewFocus: (PosterFocusEvent) -> Unit = {},
                      onCategoryLongPress: () -> Unit = {}) {
    val posterOverrides = vm?.posterOverrides?.collectAsState()?.value.orEmpty()
    val inheritedPreviewFocus = LocalPosterPreviewFocus.current
    androidx.compose.runtime.CompositionLocalProvider(LocalPosterPreviewFocus provides { event ->
        val scoped = event.copy(areaId = rowKey.toString())
        inheritedPreviewFocus(scoped); onPreviewFocus(scoped)
    }) {
    // Keep every remembered requester, poster index and scroll state in its category's scope.
    key(rowKey) {
    val openCategory by rememberUpdatedState(category)
    // [back]: the poster opened before (#55) takes the screen's first focus, with the row scrolled to it.
    val target = (back?.first ?: 0).let { if (items != null) it.coerceAtMost(items.lastIndex.coerceAtLeast(0)) else it }
    val req = back?.second ?: focus
    val savedPosition = remember { vm?.rowPositions?.get(rowKey.toString()) }
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState(restore?.sideIndex ?: savedPosition?.sideIndex ?: target, restore?.sideOffset ?: savedPosition?.sideOffset ?: 0)
    val allFocus = remember { FocusRequester() }
    val posterFocus = coordinator.targets
    val rowScope = androidx.compose.runtime.rememberCoroutineScope()
    DisposableEffect(rowKey) { onDispose { coordinator.cancelRow(rowKey) } }
    var lastPoster by rememberSaveable { mutableStateOf(restore?.index ?: savedPosition?.index ?: target) }
    DisposableEffect(rowKey, rowState) {
        onDispose { vm?.rowPositions?.set(rowKey.toString(), VodViewModel.RowPosition(lastPoster,
            rowState.firstVisibleItemIndex, rowState.firstVisibleItemScrollOffset)) }
    }
    var restored by remember { mutableStateOf(restore == null) }
    LaunchedEffect(restore) {
        if (restoreLocally && restore != null && !restored) {
            coordinator.request(rowScope, rowKey, -1, finished = onRestored)
            restored = true
        }
    }
    fun down() { coordinator.request(rowScope, rowKey, lastPoster) }
    // Header and posters share one vertical target: only entering another row scrolls it.
    val vertical = remember { object : androidx.compose.foundation.gestures.BringIntoViewSpec {
        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
    } }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides
        (if (category != null) vertical else androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current)) {
    // A row still loading has only placeholders: scroll to the opened poster once its titles are in.
    if (back != null) LaunchedEffect(items != null) { if (items != null) rowState.scrollToItem(target) }
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    val rowFocus = Modifier.focusProperties {
        // Entering a category from above should reach its posters, not its trailing header.
        enter = { direction ->
            if (direction == androidx.compose.ui.focus.FocusDirection.Down)
                posterFocus[rowKey to lastPoster] ?: posterFocus.entries.filter { it.key.first == rowKey && it.key.second >= 0 }.minByOrNull { it.key.second }?.value ?: FocusRequester.Default
            else FocusRequester.Default
        }
    }.focusGroup()
    var rowHasFocus by remember { mutableStateOf(false) }
    Column(Modifier.padding(bottom = gap).onFocusChanged { rowHasFocus = it.hasFocus }.then(rowFocus).testTag("vod-row-$rowKey")) {
        // Fixed line height: the column's scroll-to-top offset counts on it ([ROW_TITLE]).
        if (category == null) {
        Text(title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, fontWeight = FontWeight.SemiBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, modifier = Modifier.height(ROW_TITLE).safeMarquee(enabled = rowHasFocus))
        } else Row(Modifier.fillMaxWidth().padding(end = 50.dp).height(ROW_TITLE), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1,
                fontWeight = FontWeight.SemiBold, overflow = TextOverflow.Ellipsis,
                color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White,
                modifier = Modifier.weight(1f).height(ROW_TITLE).safeMarquee(enabled = rowHasFocus))
            Spacer(Modifier.width(12.dp))
            Btn(stringResource(R.string.vod_show_all) + " ›",
                Modifier.width(124.dp).height(ROW_TITLE).then(activeTarget(coordinator, rowKey, -1, allFocus, rowActive))
                .onLongOk(action = onCategoryLongPress)
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown) { down(); true }
                    else false
                }, compact = true, onFocused = { vm?.cancelPreview(); onRowFocus() }, buttonFocus = allFocus) {
                openCategory?.invoke(lastPoster, rowState.firstVisibleItemIndex, rowState.firstVisibleItemScrollOffset)
            }
        }
        Spacer(Modifier.height(6.dp))
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides sideways) {
        // Padding leaves room for the focused poster's 1.06× scale and outline, which a LazyRow would clip.
        LazyRow(horizontalArrangement = Arrangement.spacedBy(11.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 50.dp, top = 6.dp, bottom = 6.dp),
            state = rowState, modifier = Modifier.padding(start = 0.dp).offset(x = (-8).dp)) {
            // While loading (null) the row shows focusable placeholders: an empty row has nothing to focus, so a fast
            // Down made the focus search lay out every remaining row in one key event (ANR). Keyed by position so the
            // placeholder that has focus becomes the real poster in the same slot and keeps it.
            itemsIndexed(items ?: List(maxOf(PLACEHOLDERS, (restore?.sideIndex ?: 0) + 8)) { null }, key = { i, _ -> i }) { i, item ->
                if (i == target && req != null) claim()
                val posterRequester = remember { FocusRequester() }
                Poster(item, Modifier.then(activeTarget(coordinator, rowKey, i, posterRequester,
                    rowActive && rowState.layoutInfo.visibleItemsInfo.any { it.index == i })).focusRequester(posterRequester)
                    .focusProperties { if (category != null) up = allFocus }
                    .then(if (i == target && req != null) Modifier.focusRequester(req) else Modifier)
                    .onPreviewKeyEvent {
                        if (i == 0 && leftKey(it)) { openRail(); true }
                        else false
                    },
                    progress = item?.let(progress), height = poster, vm = vm,
                    posterOverride = item?.let { posterOverrides[it.id] },
                    onFocused = { lastPoster = i; onRowFocus(); item?.let { vm?.focused?.value = it } }, onClick = { item?.let { onOpened(i); onOpen(it) } })
            }
        }
        }
    }
}

}

}

}

/** [item] null = a placeholder card while its row loads. */
@Composable
/** [progress] 0–1 draws a watched-so-far bar along the bottom. */
fun Poster(item: VodItem?, modifier: Modifier = Modifier, caption: Boolean = false, progress: Float? = null,
           height: androidx.compose.ui.unit.Dp = 165.dp, onFocused: () -> Unit,
           onPosterFocusChanged: (Boolean) -> Unit = {}, vm: VodViewModel? = null,
           posterOverride: String? = null, subtleFocus: Boolean = false, onClick: () -> Unit) {
    val width = height * 2 / 3
    val instanceId = remember { posterInstances.incrementAndGet() }
    val previewFocus by rememberUpdatedState(LocalPosterPreviewFocus.current)
    val focusChanged by rememberUpdatedState(onPosterFocusChanged)
    val currentItem by rememberUpdatedState(item)
    var actualFocus by remember { mutableStateOf(false) }
    var reportedItem by remember { mutableStateOf<VodItem?>(null) }
    val failedPoster = remember(item?.detailKey) { mutableSetOf<String>() }
    LaunchedEffect(item?.detailKey, item?.poster) {
        if (item?.kind == Kind.SERIES && validImageUrl(item.poster) == null)
            vm?.resolveSeriesPoster(item, item.poster)
    }
    DisposableEffect(instanceId) {
        onDispose {
            if (actualFocus) { focusChanged(false); previewFocus(PosterFocusEvent(currentItem, instanceId, false)) }
        }
    }
    FocusBox(onClick = onClick, showFocusBorder = !subtleFocus, modifier = modifier.onFocusChanged {
        if (actualFocus != it.isFocused) {
            actualFocus = it.isFocused
            reportedItem = item
            focusChanged(actualFocus)
            previewFocus(PosterFocusEvent(item, instanceId, actualFocus))
            if (actualFocus) onFocused()
        }
    }) { f -> Column(Modifier.width(width + 6.dp)) {
        // A placeholder that already has focus becomes this item without a focus change: report it now.
        LaunchedEffect(f, item) {
            if (actualFocus && item != reportedItem) {
                reportedItem = item
                onFocused()
                previewFocus(PosterFocusEvent(item, instanceId, true))
            }
        }
        Box(
            Modifier.graphicsLayer { val s = if (f && !subtleFocus) 1.06f else 1f; scaleX = s; scaleY = s }
                .border(if (subtleFocus) 1.5.dp else 2.dp, if (f) LocalTheme.current.colors.focusBorder else if (LocalTheme.current.colors.opaque) LocalTheme.current.colors.outline else Color.Transparent, RoundedCornerShape(8.dp)).padding(3.dp)
                .size(width, height).clip(RoundedCornerShape(6.dp)).background(LocalTheme.current.colors.vodCard),
            contentAlignment = Alignment.BottomStart,
        ) {
            if (item != null) {
                Text(item.displayTitle(), fontSize = 11.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, fontWeight = FontWeight.Bold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, maxLines = 3, modifier = Modifier.background(if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.vodCard else Color.Transparent).padding(7.dp))
                val image = posterOverride ?: item.poster
                if (image != null) AsyncImage(model = image, contentDescription = item.displayTitle(),
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    onError = {
                        if (item.kind == Kind.SERIES && (posterOverride == image || posterOverride == null && item.poster == image) && failedPoster.add(image))
                            vm?.resolveSeriesPoster(item, image)
                    })
                if (progress != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color(0x66FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(LocalTheme.current.colors.accent))
                }
            }
        }
        if (caption && item != null) Text(item.displayTitle(), fontSize = 12.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, lineHeight = 15.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, minLines = if (subtleFocus) 2 else 1, maxLines = if (f && !subtleFocus) 1 else 2, softWrap = subtleFocus || !f, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 3.dp, top = 6.dp)
                .then(if (f && !subtleFocus) Modifier.safeMarquee(iterations = 3, initialDelayMillis = 1200, velocity = 28.dp) else Modifier))
    } }
}

@Composable
private fun FallbackBackdropImage(url: String?, fallbacks: List<String>, onAllImagesFailed: (() -> Unit)?, localImage: java.io.File? = null) {
    val candidates = (listOfNotNull(localImage?.toURI()?.toString()) +
        (listOfNotNull(url) + fallbacks).mapNotNull { validImageUrl(it) }).distinct()
    key(candidates) {
        var index by remember { mutableStateOf(0) }
        val failed by rememberUpdatedState(onAllImagesFailed)
        val colors = LocalTheme.current.colors
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(colors.vodCard, colors.panel, colors.vodBg))))
        LaunchedEffect(index, candidates) {
            if (index >= candidates.size) failed?.invoke()
        }
        candidates.getOrNull(index)?.let { candidate ->
            key(index) {
                AsyncImage(candidate, null, alignment = Alignment.TopCenter, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(), onError = {
                        if (candidates.getOrNull(index) == candidate) index++
                    })
            }
        }
    }
}

@Composable
fun Backdrop(url: String?, fallbacks: List<String> = emptyList(), onAllImagesFailed: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
        Box(Modifier.size(700.dp, 410.dp)) {
            FallbackBackdropImage(url, fallbacks, onAllImagesFailed)
            BackdropFades()
        }
    }
}

@Composable
private fun BackdropFades(videoActive: Boolean = false) {
    val colors = LocalTheme.current.colors
    val opaqueFade = colors.opaque && !colors.autumn && !colors.obsidian && !videoActive
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
        0f to colors.vodBg,
        .22f to colors.vodBg.copy(alpha = if (opaqueFade) .96f else .85f),
        .6f to colors.vodBg.copy(alpha = if (opaqueFade) .7f else .2f),
        1f to colors.vodBg.copy(alpha = if (opaqueFade) .3f else 0f),
    )))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        .45f to colors.vodBg.copy(alpha = if (opaqueFade) .2f else 0f),
        .75f to colors.vodBg.copy(alpha = if (opaqueFade) .85f else .6f),
        1f to colors.vodBg,
    )))
}

/** Shared by home and series detail; each view only displays its screen's session. TextureView supports API 25 fades. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun VodPreviewBackdrop(url: String?, vm: VodViewModel, screenId: String,
    coverTop: androidx.compose.ui.unit.Dp = 260.dp, embedded: Boolean = false, homeHero: Boolean = false,
    fallbacks: List<String> = emptyList(), onAllImagesFailed: (() -> Unit)? = null,
    localImage: java.io.File? = null) {
    val preview by vm.previewState.collectAsState()
    val status by vm.player.previewStatus.collectAsState()
    val state = preview?.takeIf { it.target.screenId == screenId }
    val id = state?.sessionId
    val ownsPlayer = id != null && status?.sessionId == id &&
        state?.phase != VodPreviewPhase.FINISHED &&
        status?.state in listOf(org.imdtv.iptvtv.player.PreviewPlaybackState.Loading, org.imdtv.iptvtv.player.PreviewPlaybackState.Playing)
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        if (ownsPlayer && state?.firstFrameRendered == true) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(180), label = "vod-preview")
    DisposableEffect(vm, id) {
        var rendered = false
        val listener = object : androidx.media3.common.Player.Listener {
            fun publish() {
                if (rendered && id != null && vm.player.player.playbackState == androidx.media3.common.Player.STATE_READY)
                    vm.previewController.renderedFirstFrame(id)
            }
            override fun onRenderedFirstFrame() {
                if (id != null && vm.player.previewStatus.value?.sessionId == id) { rendered = true; publish() }
            }
            override fun onPlaybackStateChanged(playbackState: Int) { publish() }
        }
        vm.player.player.addListener(listener)
        onDispose {
            vm.player.player.removeListener(listener)
            id?.let(vm.player::stopVodPreview)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(if (embedded) Modifier.fillMaxSize() else Modifier.align(Alignment.TopEnd).size(700.dp, 410.dp)) {
            FallbackBackdropImage(url, fallbacks, onAllImagesFailed, localImage)
            if (ownsPlayer) key(id) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { context ->
                        (android.view.LayoutInflater.from(context).inflate(R.layout.vod_preview_player, null) as androidx.media3.ui.PlayerView).apply {
                            useController = false
                            isFocusable = false; isFocusableInTouchMode = false
                            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            resizeMode = if (homeHero) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                            vm.player.attach(this)
                        }
                    },
                    update = { view ->
                        view.resizeMode = if (homeHero) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                    },
                    onRelease = { vm.player.detach(it) },
                    modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
                )
            }
            if (homeHero) {
                val bg = LocalTheme.current.colors.vodBg
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    0f to bg,
                    .16f to bg.copy(alpha = 0f),
                    1f to bg.copy(alpha = 0f),
                )))
            } else {
                BackdropFades(videoActive = ownsPlayer)
            }
        }
        if (!embedded) Box(Modifier.padding(top = coverTop).fillMaxSize().background(LocalTheme.current.colors.vodBg.copy(alpha = 1f)))
    }
}

@Composable
private fun Meta(item: VodItem, d: VodDetail?, extra: String? = null, resolution: String? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 11.dp)) {
        item.year?.let { Text(it.toString(), fontSize = 12.sp, color = LocalTheme.current.colors.muted) }
        extra?.let { Text(it, fontSize = 12.sp, color = LocalTheme.current.colors.muted) }
        resolution?.let { Text(it, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White,
            modifier = Modifier.border(1.dp, if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.outline else Color(0xB3FFFFFF), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) }
        d?.durationSecs?.takeIf { it > 0 }?.let { Text(duration(it * 1000L), fontSize = 12.sp, color = LocalTheme.current.colors.muted) }
        item.rating?.takeIf { it > 0 }?.let { Text("★ ${"%.1f".format(it)}", fontSize = 12.sp, color = LocalTheme.current.colors.accent) }
        d?.genre?.let { Text(it.replace(", ", " · "), fontSize = 12.sp, color = LocalTheme.current.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Hero(item: VodItem, d: VodDetail?, modifier: Modifier, extra: String? = null, titleLines: Int = 2, resolution: String? = null, marqueeFocused: Boolean = false) {
    val displayTitle = item.displayTitle()
    Column(modifier) {
        Text(displayTitle, fontSize = 40.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, lineHeight = 42.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, fontWeight = FontWeight.ExtraBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, maxLines = titleLines, softWrap = titleLines != 1, overflow = TextOverflow.Ellipsis,
            modifier = if (titleLines == 1) Modifier.safeMarquee(iterations = 3, initialDelayMillis = 1500, velocity = 28.dp, enabled = marqueeFocused) else Modifier)
        Meta(item, d, extra, resolution)
        (d?.plot ?: when {
            d?.descriptionLoading == true -> stringResource(R.string.vod_description_loading)
            d?.descriptionUnavailable == true -> stringResource(R.string.vod_description_unavailable)
            else -> null
        })?.let {
            Text(it, fontSize = 12.5.sp, lineHeight = 18.sp, color = Color(0xFFD6D6D6), maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 10.dp))
        }
    }
}

/**
 * All and Continue watching (every playlist's) on top; then this playlist as a section header ([activeTitle], OK opens
 * or closes it) with its categories under it, then the other playlists' sections.
 */
internal class VodCategoryActions {
    var isFavoriteRow = false
        private set
    var menu by mutableStateOf<CategoryEntity?>(null)
    var origin: CategoryEntity? = null
        private set
    fun open(category: CategoryEntity) { if (category.id > 0) { isFavoriteRow = false; origin = category; menu = category } }
    fun openFavorite(category: CategoryEntity) { open(category); isFavoriteRow = true }
}

/** Shared by the standard home and all theme entry points. Moving always uses the same ID-keyed rail. */
@Composable
internal fun VodCategoryOverlay(vm: VodViewModel, actions: VodCategoryActions, onFinished: () -> Unit = {}) {
    val cats by vm.categories.collectAsState()
    val favoriteCats by vm.favoriteCategories.collectAsState()
    val favoriteSettings by vm.favoriteCategorySettings.collectAsState()
    val others by vm.otherPlaylists.collectAsState()
    val provider by vm.activeProvider.collectAsState()
    val kind by vm.kind.collectAsState()
    val parental by vm.parentalOn.collectAsState()
    val move by vm.categoryMove.collectAsState()
    val focus = remember { FocusRequester() }
    val finish by rememberUpdatedState(onFinished)
    val real = cats.map { it.category }.filter { it.id > 0 } + others.flatMap { it.categories.map { c -> c.first } }
    var wasMoving by remember { mutableStateOf(false) }
    LaunchedEffect(move) {
        if (move != null) wasMoving = true
        else if (wasMoving) { wasMoving = false; finish() }
    }
    LaunchedEffect(move, provider?.id, kind, real.map { it.id }, favoriteCats) {
        move?.let { m ->
            if (m.activeProviderId != provider?.id || m.tab != kind || real.none { it.id == m.category.id } ||
                (m.isFavoriteRow && favoriteCats.none { it.category.id == m.category.id })) vm.endCategoryMove(false)
        }
        actions.menu?.let { cat ->
            if (cat.kind != kind || real.none { it.id == cat.id }) { actions.menu = null; finish() }
        }
    }
    DisposableEffect(vm) { onDispose { vm.endCategoryMove(false) } }
    move?.let { m ->
        val expanded = vm.expandedPlaylists.collectAsState().value + m.category.providerId
        androidx.activity.compose.BackHandler { vm.endCategoryMove(true) }
        VodRail(cats, m.category.id, focus, {}, {}, {}, others, expanded,
            {}, {}, provider?.railTitle(), m,
            onMove = { if (m.isFavoriteRow) vm.moveFavoriteCategory(m.category, it) else vm.moveCategory(m.category, it) },
            onMoveEnd = { vm.endCategoryMove(it) }, favoriteCats = favoriteCats)
    }
    actions.menu?.let { original ->
        val cat = real.firstOrNull { it.id == original.id } ?: original
        val movable = if (actions.isFavoriteRow) favoriteCats.size > 1
            else real.count { it.providerId == cat.providerId && it.kind == cat.kind } > 1
        val favorite = remember(favoriteSettings, cat) { vm.isFavoriteCategory(cat) }
        val items = buildList<Pair<String, () -> Unit>> {
            add(stringResource(if (favorite) R.string.vod_cat_favorite_remove else R.string.vod_cat_favorite_add) to {
                vm.toggleFavoriteCategory(cat); actions.menu = null; finish()
            })
            if (movable) add(stringResource(R.string.live_menu_move) to {
                actions.menu = null; vm.beginCategoryMove(cat, actions.isFavoriteRow)
            })
            if (parental) add(stringResource(if (cat.parentalLock) R.string.live_menu_parental_off else R.string.live_menu_parental_on) to {
                vm.setParentalLock(cat, !cat.parentalLock); actions.menu = null; finish()
            })
            if (!movable && !parental) add(stringResource(R.string.live_cancel) to { actions.menu = null; finish() })
        }
        ContextMenu(cat.name, items) { actions.menu = null; finish() }
    }
}

@Composable
private fun VodRail(cats: List<RailCategory>, selectedId: Long?, focus: FocusRequester, onLongPress: (CategoryEntity) -> Unit, onPick: (CategoryEntity?) -> Unit, onClose: () -> Unit,
                    others: List<org.imdtv.iptvtv.data.repo.OtherPlaylist>, expanded: Set<Long>, onToggle: (Long) -> Unit, onPickOther: (CategoryEntity) -> Unit,
                    activeTitle: String?, move: VodViewModel.CategoryMove? = null,
                    onMove: (Int) -> Unit = {}, onMoveEnd: (Boolean) -> Unit = {},
                    favoriteCats: List<RailCategory> = emptyList(), onFavoriteLongPress: (CategoryEntity) -> Unit = onLongPress) {
    var open by remember { mutableStateOf(true) }
    val (lead, own) = (listOf<RailCategory?>(null) + cats).partition { it == null || it.category.id == VodViewModel.CONTINUE_ID }
    fun key(rc: RailCategory?) = "v${rc?.category?.id ?: -1L}"
    val shownOwn = if (open || activeTitle == null) own else emptyList()
    // Hold Up/Down jumps by section: the top rows, this playlist, then each other playlist, as on the Live rail.
    val keys = remember(cats, others, expanded, open, activeTitle, favoriteCats) {
        lead.map(::key) + favoriteCats.map { VodViewModel.favoriteRowId(it.category) } +
            listOfNotNull(activeTitle?.let { "pa" }) + shownOwn.map(::key) + org.imdtv.iptvtv.ui.live.otherPlaylistKeys(others, expanded)
    }
    val starts = remember(keys) { keys.indices.filter { it == 0 || keys[it].startsWith("p") } }
    val selectedKey = if (move?.isFavoriteRow == true) VodViewModel.favoriteRowId(move.category)
        else listOf("v${selectedId ?: -1L}", "o$selectedId").firstOrNull { it in keys } ?: "v-1"
    val state = rememberLazyListState(keys.indexOf(selectedKey).coerceAtLeast(0))
    val railKeys = org.imdtv.iptvtv.ui.live.rememberRailKeys(state, keys, starts)
    val moveFocus = remember { FocusRequester() }
    val movingKey = move?.let { m -> if (m.isFavoriteRow) VodViewModel.favoriteRowId(m.category)
        else if (cats.any { it.category.id == m.category.id }) "v${m.category.id}" else "o${m.category.id}" }
    val movingIndex = keys.indexOf(movingKey)
    LaunchedEffect(movingKey, movingIndex) {
        if (movingKey != null && movingIndex >= 0) {
            state.scrollToItem((movingIndex - 3).coerceAtLeast(0))
            withFrameNanos { }
            runCatching { moveFocus.requestFocus() }
        }
    }
    Column(
        Modifier.fillMaxHeight().width(260.dp).railFocusTrap().shadow(30.dp).background(LocalTheme.current.colors.panel).padding(horizontal = 20.dp, vertical = 35.dp)
            .onPreviewKeyEvent { e ->
                if (move != null) {
                    val down = e.type == KeyEventType.KeyDown
                    when (e.key) {
                        Key.DirectionUp -> if (down) onMove(-1)
                        Key.DirectionDown -> if (down) onMove(1)
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!down) onMoveEnd(false)
                        Key.Back -> if (!down) onMoveEnd(true)
                        else -> Unit
                    }
                    true
                } else if (railKeys.onKey(e)) true else if (e.type == KeyEventType.KeyDown && (e.key == Key.Back || e.key == Key.DirectionLeft && e.nativeKeyEvent.repeatCount == 0)) { onClose(); true } else false
            },
    ) {
        Text(stringResource(R.string.vod_categories_header), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = LocalTheme.current.colors.muted, letterSpacing = 2.sp, modifier = Modifier.padding(bottom = 12.dp))
        if (move != null) Text(stringResource(R.string.live_rail_move_hint), fontSize = 11.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(bottom = 8.dp))
        if (move == null && others.isNotEmpty() && org.imdtv.iptvtv.ui.LocalRailHoldJump.current) Text(stringResource(R.string.live_rail_jump_hint), fontSize = 11.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(bottom = 8.dp))
        @Composable
        fun CatRow(rc: RailCategory?, nested: Boolean) {
            // Right picks, as on the Live rail; unhandled it moved focus behind the rail and left the rail open.
            FocusBox(onClick = { if (move != null) onMoveEnd(false) else onPick(rc?.category) }, modifier = (if (key(rc) == selectedKey) Modifier.focusRequester(focus) else Modifier).then(railKeys.track(key(rc)))
                .then(if (key(rc) == movingKey) Modifier.focusRequester(moveFocus) else Modifier)
                .then(rc?.category?.takeIf { it.id > 0 }?.let { c -> Modifier.onLongOk { onLongPress(c) } } ?: Modifier)
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight) { onPick(rc?.category); true } else false }) { f ->
                val colors = LocalTheme.current.colors
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(if (key(rc) == movingKey) Color(0xFFE5A00D) else if (f) colors.focus else if (colors.contrastAware) colors.cell else Color.Transparent)
                    .padding(start = if (nested) 25.dp else 11.dp, end = 11.dp, top = 8.dp, bottom = 8.dp)) {
                    val fg = if (f) colors.onFocus else colors.text
                    Text(rc?.category?.name?.ifEmpty { stringResource(R.string.vod_uncategorised) } ?: stringResource(R.string.vod_all), fontSize = 14.sp, color = fg, maxLines = 1,
                        overflow = if (f && marqueeSupported) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).then(if (f) Modifier.safeMarquee(3) else Modifier)) // bounded, as the Live rail (#36)
                    rc?.let { Text(it.count.toString(), fontSize = 11.sp, color = if (f) fg else LocalTheme.current.colors.muted) }
                }
            }
        }
        LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(lead, key = ::key) { CatRow(it, nested = false) }
            items(favoriteCats, key = { VodViewModel.favoriteRowId(it.category) }) { rc ->
                val cat = rc.category
                val favoriteKey = VodViewModel.favoriteRowId(cat)
                val sourceProvider = others.firstOrNull { it.provider.id == cat.providerId }?.provider
                val source = sourceProvider?.railTitle()
                val title = (if (favoriteKey == movingKey) "↕ " else "") + "★ " + (source?.takeIf { sourceProvider?.type != ProviderType.STREMIO }?.let { "$it › " } ?: "") +
                    cat.name.ifEmpty { stringResource(R.string.vod_uncategorised) }
                SectionRowBox(title, rc.count.toString(), false, false,
                    { if (move != null) onMoveEnd(false) else if (source != null) onPickOther(cat) else onPick(cat) }, LocalTheme.current.colors.focus, LocalTheme.current.colors.onFocus,
                    railKeys.track(favoriteKey)
                        .then(if (favoriteKey == selectedKey) Modifier.focusRequester(focus) else Modifier)
                        .then(if (favoriteKey == movingKey) Modifier.focusRequester(moveFocus) else Modifier)
                        .onLongOk { onFavoriteLongPress(cat) })
            }
            if (activeTitle != null) item(key = "pa") {
                Box(railKeys.track("pa")) { SectionRowBox(activeTitle, if (open) "⌃" else "⌄", true, false, { open = !open }, LocalTheme.current.colors.focus, LocalTheme.current.colors.onFocus) }
            }
            items(shownOwn, key = ::key) { CatRow(it, nested = activeTitle != null) }
            others.forEach { o ->
                item(key = "p${o.provider.id}") {
                    SectionRowBox(o.provider.railTitle(), if (o.provider.id in expanded) "⌃" else "⌄", true, false,
                        { onToggle(o.provider.id) }, LocalTheme.current.colors.focus, LocalTheme.current.colors.onFocus, railKeys.track("p${o.provider.id}"))
                }
                if (o.provider.id in expanded) items(o.categories, key = { "o${it.first.id}" }) { (cat, n) ->
                    val moving = movingKey == "o${cat.id}"
                    SectionRowBox((if (moving) "↕ " else "") + cat.name.ifEmpty { stringResource(R.string.vod_uncategorised) }, n.toString(), false, true,
                        { if (move != null) onMoveEnd(false) else onPickOther(cat) }, LocalTheme.current.colors.focus, LocalTheme.current.colors.onFocus,
                        railKeys.track("o${cat.id}")
                            .then(if (selectedKey == "o${cat.id}") Modifier.focusRequester(focus) else Modifier)
                            .then(if (moving) Modifier.focusRequester(moveFocus) else Modifier).onLongOk { onLongPress(cat) })
                }
            }
        }
    }
}

@Composable
private fun Btn(text: String, modifier: Modifier = Modifier, compact: Boolean = false,
                onFocused: () -> Unit = {}, buttonFocus: FocusRequester? = null, onClick: () -> Unit) {
    if (compact) {
        var focused by remember { mutableStateOf(false) }
        val localRequester = remember { FocusRequester() }
        val requester = buttonFocus ?: localRequester
        val t = LocalTheme.current.colors
        // The existing VOD button palette/shape, without its scale or FocusBox's outer frame.
        Box(modifier.focusRequester(requester).onFocusChanged {
            if (focused != it.isFocused) { focused = it.isFocused; if (focused) onFocused() }
        }.clip(RoundedCornerShape(6.dp))
            .background(if (focused) t.focus else t.cell)
            .clickable(remember { MutableInteractionSource() }, indication = null) {
                onClick()
            }, contentAlignment = Alignment.Center) {
            Text(text, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                color = if (focused) t.onFocus else t.text,
                modifier = Modifier.padding(horizontal = 8.dp))
        }
        return
    }
    FocusBox(onClick = onClick, modifier = modifier) { f ->
        Text(
            text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (f) LocalTheme.current.colors.onFocus else LocalTheme.current.colors.text,
            modifier = Modifier.graphicsLayer { val s = if (f) 1.05f else 1f; scaleX = s; scaleY = s }
                .clip(RoundedCornerShape(6.dp)).background(if (f) LocalTheme.current.colors.focus else LocalTheme.current.colors.cell)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Movie detail (mockup 02 screen 3) and series detail with season tabs and episode cards (screen 2). */
@Composable
fun VodDetailScreen(vm: VodViewModel, item: VodItem, onPlay: (url: String, title: String, episode: String, startMs: Long) -> Unit, onOpen: (VodItem) -> Unit) {
    val detailScreenId = remember(item.providerId, item.kind, item.id) { java.util.UUID.randomUUID().toString() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vm, lifecycle, detailScreenId) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) vm.previewController.cancelScreen(detailScreenId)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.previewController.cancelScreen(detailScreenId)
            vm.leaveEpisodes()
            vm.leaveCollection(item)
        }
    }
    fun startPlayback(url: String, title: String, episode: String, startMs: Long) {
        vm.previewController.cancelScreen(detailScreenId)
        onPlay(url, title, episode, startMs)
    }
    val details by vm.details.collectAsState()
    val posterOverrides by vm.posterOverrides.collectAsState()
    val favs by vm.favourites.collectAsState()
    val listed by remember(vm, item.providerId, item.kind, item.remoteId) { vm.watchlistStatus(item) }.collectAsState(initial = false)
    val rows by vm.progress.collectAsState()
    val d = details[item.detailKey]
    val context = androidx.compose.ui.platform.LocalContext.current
    fun episodeTitle(ep: Episode) = context.getString(R.string.vod_episode_title, item.displayTitle(), ep.season, ep.number)
    val play = remember { FocusRequester() }
    val metadataLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales.toLanguageTags()
    LaunchedEffect(item.detailKey, metadataLocale) { vm.loadDetail(item); withFrameNanos { }; runCatching { play.requestFocus() } }
    // #41 Stremio: Choose source lists every link the add-ons give (Play keeps taking the first); (title, episode, start, links).
    var sources by remember { mutableStateOf<SourcePick?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun chooseSource(url: String, title: String, episode: String, startMs: Long) {
        vm.previewController.cancelScreen(detailScreenId)
        scope.launch {
            val links = vm.sourceChoices(url, item)
            if (links.isEmpty()) android.widget.Toast.makeText(context, R.string.vod_stremio_no_stream, android.widget.Toast.LENGTH_LONG).show()
            else {
                vm.previewController.cancelScreen(detailScreenId)
                sources = SourcePick(title, episode, startMs, links)
            }
        }
    }
    val stremio = item.streamUrl?.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY) == true || item.kind == Kind.SERIES && d?.episodes?.firstOrNull()?.streamUrl?.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY) == true
    val fav = favs.any { it.id == item.id }
    vm.learnedHeights.collectAsState().value // recompose when a height is learned
    val resolution = (d?.height ?: vm.learnedHeight(item))?.let { org.imdtv.iptvtv.player.resolutionLabel(it) }

    Box(Modifier.fillMaxSize().themeBackground(LocalTheme.current.colors.vodBg)) {
        if (item.kind == Kind.SERIES) VodPreviewBackdrop(d?.backdrop, vm, detailScreenId, coverTop = 300.dp,
            fallbacks = listOfNotNull(d?.poster, posterOverrides[item.id], item.poster))
        else Backdrop(d?.backdrop, fallbacks = listOfNotNull(d?.poster, item.poster))
        if (item.kind == Kind.MOVIE) {
            val collection by vm.collection.collectAsState()
            val cards = collection?.cards.orEmpty()
            val catalogGeneration by vm.similarCatalogGeneration.collectAsState()
            fun openMovie(movie: VodItem) {
                scope.launch { vm.selectedMovie(movie)?.let(onOpen) }
            }
            // A detail/collection refresh keeps the previous posters until the new result is ready.
            val more by key(item.detailKey) {
                produceState(emptyList<VodItem>(), item, d, collection, catalogGeneration) {
                    value = vm.similarMovies(item, d, collection)
                }
            }
            val vertical = rememberLazyListState()
            val collectionRow = rememberLazyListState()
            val moreRow = rememberLazyListState()
            val firstCollection = remember(item.detailKey) { FocusRequester() }
            val firstMore = remember(item.detailKey) { FocusRequester() }
            val actions = remember(item.detailKey) { List(6) { FocusRequester() } }
            var lastAction by remember(item.detailKey) { mutableStateOf(play) }
            fun action(index: Int): Modifier {
                val requester = if (index == 0) play else actions[index]
                return Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) lastAction = requester }
            }
            fun returnToActions() {
                scope.launch {
                    vertical.scrollToItem(0)
                    withFrameNanos { }
                    if (runCatching { lastAction.requestFocus() }.getOrDefault(false).not())
                        runCatching { play.requestFocus() }
                }
            }
            LazyColumn(state = vertical, modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 50.dp, end = 40.dp, top = 55.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
              item(key = "hero_actions") {
               Column {
                Hero(item, d, Modifier.width(430.dp), resolution = resolution)
                listOfNotNull(d?.director?.let { stringResource(R.string.vod_director, it) }, d?.cast?.let { stringResource(R.string.vod_cast, it) }).takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString("  ·  "), fontSize = 10.5.sp, color = LocalTheme.current.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(430.dp).padding(top = 9.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && (cards.isNotEmpty() || more.isNotEmpty())) {
                            scope.launch {
                                vertical.scrollToItem(1)
                                if (cards.isNotEmpty()) collectionRow.scrollToItem(0) else moreRow.scrollToItem(0)
                                withFrameNanos { }
                                runCatching { (if (cards.isNotEmpty()) firstCollection else firstMore).requestFocus() }
                            }
                            true
                        } else false
                    }.horizontalScroll(rememberScrollState())) {
                    val row = rows.find { it.kind == item.kind && it.itemId == item.id && it.episode == "" }
                    val at = resumeAt(row)
                    if (at > 0) {
                        Btn(stringResource(R.string.vod_btn_resume_from, duration(at)), action(0)) { item.streamUrl?.let { startPlayback(it, item.displayTitle(), "", at) } }
                        Btn(stringResource(R.string.vod_btn_from_start), action(1)) { item.streamUrl?.let { startPlayback(it, item.displayTitle(), "", 0) } }
                    } else Btn(stringResource(R.string.vod_btn_play), action(0)) { item.streamUrl?.let { startPlayback(it, item.displayTitle(), "", 0) } }
                    if (stremio) Btn(stringResource(R.string.vod_btn_choose_source), action(2)) { item.streamUrl?.let { chooseSource(it, item.displayTitle(), "", at) } }
                    Btn(stringResource(if (fav) R.string.vod_btn_favourited else R.string.vod_btn_favourite), action(3)) { vm.toggleFavourite(item) }
                    Btn(stringResource(if (listed) R.string.vod_in_watchlist else R.string.vod_add_watchlist), action(4)) { vm.setWatchlisted(item, !listed) }
                    Btn(stringResource(if (row?.completed == true) R.string.vod_btn_watched else R.string.vod_btn_mark_watched), action(5)) { vm.setWatched(item, row?.completed != true) }
                }
               }
              }
              if (cards.size > 1) item(key = "collection") {
                Column {
                    Text(stringResource(R.string.vod_collection), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        color = LocalTheme.current.colors.text)
                    collection?.name?.takeIf { it.isNotBlank() }?.let {
                        Text(it, fontSize = 11.sp, color = LocalTheme.current.colors.muted)
                    }
                    LazyRow(state = collectionRow, horizontalArrangement = Arrangement.spacedBy(11.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
                        modifier = Modifier.offset(x = (-8).dp).onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp) {
                                returnToActions(); true
                            } else if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && more.isNotEmpty()) {
                                scope.launch {
                                    vertical.scrollToItem(2); moreRow.scrollToItem(0); withFrameNanos { }
                                    runCatching { firstMore.requestFocus() }
                                }; true
                            } else false
                        }) {
                        itemsIndexed(cards, key = { _, card -> card.part.id }) { index, card ->
                            CollectionPoster(card, if (index == 0) Modifier.focusRequester(firstCollection) else Modifier) {
                                if (card.item != null) openMovie(card.item)
                                else if (!card.checkingAvailability) scope.launch {
                                    val resolved = vm.resolveCollectionCard(card)
                                    if (resolved != null) openMovie(resolved)
                                    else android.widget.Toast.makeText(context, R.string.vod_collection_unavailable,
                                        android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
              }
              if (more.isNotEmpty()) item(key = "more") {
                Column {
                    Text(stringResource(R.string.vod_more_like_this), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        color = LocalTheme.current.colors.text, modifier = Modifier.padding(bottom = 2.dp))
                    LazyRow(state = moreRow, horizontalArrangement = Arrangement.spacedBy(11.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                        modifier = Modifier.offset(x = (-8).dp).onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp) {
                                if (cards.isEmpty()) returnToActions() else scope.launch {
                                    vertical.scrollToItem(1); collectionRow.scrollToItem(0); withFrameNanos { }
                                    runCatching { firstCollection.requestFocus() }
                                }
                                true
                            } else false
                        }) {
                        itemsIndexed(more, key = { _, m -> m.id }) { index, m ->
                            Poster(m, vm = vm, modifier = if (index == 0) Modifier.focusRequester(firstMore) else Modifier,
                                posterOverride = posterOverrides[m.id], onFocused = {}, onClick = { openMovie(m) })
                        }
                    }
                }
              }
            }
        } else {
            val eps = d?.episodes.orEmpty()
            val seasons = eps.map { it.season }.distinct().sorted()
            var season by remember(item.detailKey) { mutableStateOf<Int?>(null) }
            val seriesRows = rows.filter { it.kind == item.kind && it.itemId == item.id }
            val next = nextEpisode(eps, seriesRows)
            val sel = season ?: next?.episode?.season ?: seasons.firstOrNull()
            val selectedEpisodes = eps.filter { it.season == sel }
            val initialEpisode = next?.episode?.takeIf { it.season == sel } ?: selectedEpisodes.firstOrNull()
            LaunchedEffect(item.detailKey, sel, initialEpisode?.remoteId) { initialEpisode?.let { vm.selectEpisode(item, it.remoteId) } }
            val episodeList = rememberLazyListState()
            val firstEpisode = remember(item.detailKey) { FocusRequester() }
            LaunchedEffect(item.detailKey, sel) { episodeList.scrollToItem(0) }
            var menuFor by remember(item.detailKey) { mutableStateOf<Episode?>(null) }
            Column(Modifier.fillMaxWidth().padding(start = 50.dp, end = 40.dp, top = 55.dp)) {
                Hero(item, d, Modifier.width(430.dp), extra = seasons.size.takeIf { it > 0 }?.let { androidx.compose.ui.res.pluralStringResource(R.plurals.vod_seasons, it, it) }, resolution = resolution)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp).horizontalScroll(rememberScrollState())) {
                    val ne = next?.episode
                    val ntitle = ne?.let { episodeTitle(it) }
                    if (ne == null) Btn(stringResource(R.string.vod_btn_play), Modifier.focusRequester(play)) { }
                    else if (next.resume) {
                        Btn(stringResource(R.string.vod_btn_resume_episode, ne.season, ne.number), Modifier.focusRequester(play)) { startPlayback(ne.streamUrl, ntitle!!, ne.remoteId, next.startMs) }
                        Btn(stringResource(R.string.vod_btn_from_start)) { startPlayback(ne.streamUrl, ntitle!!, ne.remoteId, 0) }
                    } else Btn(stringResource(R.string.vod_btn_play_episode, ne.season, ne.number), Modifier.focusRequester(play)) { startPlayback(ne.streamUrl, ntitle!!, ne.remoteId, 0) }
                    if (ne != null && (stremio || ne.streamUrl.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY))) {
                        Btn(stringResource(R.string.vod_btn_choose_source)) {
                            chooseSource(ne.streamUrl, ntitle!!, ne.remoteId, resumeAt(seriesRows.find { it.episode == ne.remoteId }))
                        }
                    }
                    Btn(stringResource(if (fav) R.string.vod_btn_favourited else R.string.vod_btn_favourite)) { vm.toggleFavourite(item) }
                    Btn(stringResource(if (listed) R.string.vod_in_watchlist else R.string.vod_add_watchlist)) { vm.setWatchlisted(item, !listed) }
                    if (ne != null) Btn(stringResource(R.string.vod_btn_mark_episode_watched, ne.number)) { vm.setWatched(item, true, ne.remoteId) }
                }
            }
            Column(Modifier.padding(start = 50.dp, top = 300.dp)) {
                if (d == null) Text(stringResource(R.string.vod_loading_episodes), fontSize = 12.sp, color = LocalTheme.current.colors.muted)
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(end = 50.dp),
                    modifier = Modifier.fillMaxWidth().height(36.dp).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && selectedEpisodes.isNotEmpty()) {
                            scope.launch {
                                episodeList.scrollToItem(0)
                                withFrameNanos { }
                                firstEpisode.requestFocus()
                            }
                            true
                        } else false
                    },
                ) {
                    items(seasons, key = { it }) { s ->
                        fun selectSeason() { vm.previewController.cancelScreen(detailScreenId); season = s }
                        FocusBox(onClick = { selectSeason() }, onFocused = { selectSeason() }) { f ->
                            val colors = LocalTheme.current.colors
                            val highlighted = f || s == sel
                            Text(stringResource(R.string.vod_season_tab, s), fontSize = 11.5.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, softWrap = false,
                                color = if (colors.contrastAware) { if (highlighted) colors.onFocus else colors.text } else if (s == sel) Color.Black else colors.muted,
                                modifier = Modifier.border(1.5.dp, if (f || s == sel) colors.focusBorder else if (colors.opaque || colors.contrastAware) colors.outline else Color.Transparent, RoundedCornerShape(17.dp)).padding(2.dp)
                                    .clip(RoundedCornerShape(15.dp)).background(if (colors.contrastAware) { if (highlighted) colors.focus else colors.cell } else if (s == sel) Color.White else Color(0x14FFFFFF))
                                    .padding(horizontal = 13.dp, vertical = 5.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                // 36 + 8 + 190 dp fits below the 300 dp header on the 540 dp TV canvas.
                LazyRow(state = episodeList, modifier = Modifier.fillMaxWidth().height(190.dp),
                    horizontalArrangement = Arrangement.spacedBy(13.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(end = 50.dp, top = 6.dp, bottom = 6.dp)) {
                    itemsIndexed(selectedEpisodes, key = { _, ep -> ep.remoteId }) { index, ep ->
                        val instanceId = remember { posterInstances.incrementAndGet() }
                        var actualFocus by remember { mutableStateOf(false) }
                        val currentItem by rememberUpdatedState(item)
                        val episodeRemoteId = ep.remoteId
                        val reportFocus by rememberUpdatedState<(Boolean) -> Unit>({ focused ->
                            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                                (!focused || (menuFor == null && sources == null))) {
                                vm.previewController.focus(PosterFocusEvent(currentItem, instanceId, focused,
                                    episodeRemoteId = episodeRemoteId), detailScreenId)
                            }
                        })
                        DisposableEffect(instanceId) {
                            onDispose { if (actualFocus) reportFocus(false) }
                        }
                        val r = seriesRows.find { it.episode == ep.remoteId }
                        FocusBox(onClick = { startPlayback(ep.streamUrl, episodeTitle(ep), ep.remoteId, resumeAt(r)) },
                            onFocused = { vm.selectEpisode(item, ep.remoteId) },
                            modifier = Modifier.width(216.dp)
                                .then(if (index == 0) Modifier.focusRequester(firstEpisode) else Modifier)
                                .onFocusChanged {
                                    if (actualFocus != it.isFocused) {
                                        actualFocus = it.isFocused
                                        reportFocus(actualFocus)
                                    }
                                }
                                .onLongOk { vm.previewController.cancelScreen(detailScreenId); menuFor = ep }) { f ->
                            Column {
                                Box(
                                    Modifier.graphicsLayer { val s = if (f) 1.06f else 1f; scaleX = s; scaleY = s }
                                        .border(2.dp, if (f) LocalTheme.current.colors.focusBorder else if (LocalTheme.current.colors.opaque) LocalTheme.current.colors.outline else Color.Transparent, RoundedCornerShape(8.dp)).padding(3.dp)
                                        .size(210.dp, 118.dp).clip(RoundedCornerShape(6.dp)).background(LocalTheme.current.colors.vodCard),
                                ) {
                                    androidx.compose.runtime.key(item.id, ep.remoteId) {
                                                        EpisodeImage(ep.thumb, d?.backdrop, d?.poster, item.poster, Modifier.fillMaxSize(),
                                                            onThumbError = { vm.resolveEpisodeThumbnail(item, ep, it) })
                                    }
                                    Chip(stringResource(R.string.vod_episode_short, ep.number), Modifier.align(Alignment.BottomStart))
                                    ep.durationSecs?.takeIf { it > 0 }?.let { Chip(duration(it * 1000L), Modifier.align(Alignment.BottomEnd)) }
                                    if (r != null && !r.completed && r.durationMs > 0) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color(0x66FFFFFF))) {
                                        Box(Modifier.fillMaxHeight().fillMaxWidth((r.positionMs.toFloat() / r.durationMs).coerceIn(0f, 1f)).background(LocalTheme.current.colors.accent))
                                    }
                                    if (r?.completed == true) Chip("✓", Modifier.align(Alignment.TopEnd))
                                }
                                Text(ep.title, fontSize = 12.sp * org.imdtv.iptvtv.ui.LocalVodTitleScale.current, fontWeight = FontWeight.SemiBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, bottom = 3.dp).safeMarquee(enabled = f))
                                (ep.plot ?: if (d?.localizedDescriptions == true)
                                    stringResource(if (d?.descriptionLoading == true || d?.translatingEpisode == ep.remoteId) R.string.vod_description_loading else R.string.vod_description_unavailable)
                                else null)?.let { Text(it, fontSize = 9.5.sp, lineHeight = 13.sp, color = LocalTheme.current.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                    }
                }
            }
            menuFor?.let { ep ->
                val r = seriesRows.find { it.episode == ep.remoteId }
                val items = listOfNotNull<Pair<String, () -> Unit>>(
                    if (r != null && !r.completed && r.positionMs > 0) stringResource(R.string.vod_menu_play_from_start) to { menuFor = null; startPlayback(ep.streamUrl, episodeTitle(ep), ep.remoteId, 0) } else null,
                    if (stremio) stringResource(R.string.vod_btn_choose_source) to { menuFor = null; chooseSource(ep.streamUrl, episodeTitle(ep), ep.remoteId, resumeAt(r)) } else null,
                    if (r?.completed == true) stringResource(R.string.vod_menu_mark_unwatched) to { menuFor = null; vm.setWatched(item, false, ep.remoteId) }
                    else stringResource(R.string.vod_btn_mark_watched) to { menuFor = null; vm.setWatched(item, true, ep.remoteId) },
                )
                ContextMenu(stringResource(R.string.vod_season_episode, ep.season, ep.number), items) { menuFor = null }
            }
        }
        sources?.let { pick ->
            ContextMenu(stringResource(R.string.vod_btn_choose_source), pick.links.map { (label, url) -> label to { sources = null; startPlayback(url, pick.title, pick.episode, pick.startMs) } }) { sources = null }
        }
    }
}

private class SourcePick(val title: String, val episode: String, val startMs: Long, val links: List<Pair<String, String>>)

@Composable
private fun CollectionPoster(card: CollectionCard, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalTheme.current.colors
    FocusBox(onClick = onClick, modifier = modifier) { focused ->
        Column(Modifier.width(116.dp)) {
            Box(Modifier.border(2.dp, if (focused) colors.focusBorder else Color.Transparent, RoundedCornerShape(8.dp))
                .padding(3.dp).size(110.dp, 165.dp).clip(RoundedCornerShape(6.dp)).background(colors.vodCard)) {
                AsyncImage(model = card.part.posterUrl, contentDescription = card.part.title,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (card.item == null && !card.checkingAvailability) Chip(stringResource(R.string.vod_collection_unavailable), Modifier.align(Alignment.BottomCenter))
            }
            Text(card.part.title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.text,
                maxLines = if (focused) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).safeMarquee(enabled = focused))
            card.part.year?.let { Text(it.toString(), fontSize = 10.sp, color = colors.muted) }
        }
    }
}

@Composable
private fun Chip(text: String, modifier: Modifier) {
    val colors = LocalTheme.current.colors
    Text(text, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = if (colors.contrastAware) colors.onFocus else Color.White,
        modifier = modifier.padding(7.dp).clip(RoundedCornerShape(3.dp)).background(if (colors.contrastAware) colors.focus else Color(0x99000000)).padding(horizontal = 5.dp, vertical = 1.5.dp))
}


/** Independent cross-source scope; never changes the active playlist or the Movies/Series tabs. */
@Composable
fun VodPlatformScreen(vm: VodPlatformViewModel, platform: org.imdtv.iptvtv.data.repo.VodPlatform, onOpen: (VodItem) -> Unit) {
    LaunchedEffect(platform) { vm.select(platform) }
    val sections by vm.sections.collectAsState()
    val loading by vm.loading.collectAsState()
    val gridKind by vm.gridKind.collectAsState()
    val position by vm.position.collectAsState()
    val colors = LocalTheme.current.colors
    key(platform, position, gridKind) {
        val kind = gridKind
        if (kind != null) {
            val section = sections[kind] ?: PlatformSection()
            val offset = position.grids[kind] ?: (0 to 0)
            val grid = remember { androidx.compose.foundation.lazy.grid.LazyGridState(offset.first, offset.second) }
            val target = remember { position.gridFocus[kind] ?: section.items.firstOrNull()?.platformKey() }
            var focusRestored by remember { mutableStateOf(false) }
            DisposableEffect(grid) { onDispose { position.grids[kind] = grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset } }
            LaunchedEffect(grid, target) {
                withFrameNanos { }
                val index = section.items.indexOfFirst { it.platformKey() == target }
                if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == index }) grid.scrollToItem(index)
            }
            LaunchedEffect(grid, section.next, section.done, section.available, loading) {
                if (!section.done && !loading) snapshotFlow {
                    grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                }.collect { last -> if (last >= section.items.size - 14) vm.loadMore(kind) }
            }
            Column(Modifier.fillMaxSize().background(colors.vodBg).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                org.imdtv.iptvtv.ui.home.PlatformHeader(platform,
                    stringResource(if (kind == Kind.MOVIE) R.string.vod_all_movies else R.string.vod_all_series))
                if (section.items.isEmpty()) Text(
                    if (loading || !section.done || sections.isEmpty())
                        stringResource(R.string.platform_loading_content)
                    else stringResource(R.string.home_empty), color = colors.muted, fontSize = 13.sp)
                LazyVerticalGrid(GridCells.Adaptive(116.dp), state = grid,
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp),
                    modifier = Modifier.fillMaxSize().focusGroup()) {
                    items(section.items, key = { it.platformKey() }) { item ->
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) {
                            if (!focusRestored && item.platformKey() == target) {
                                withFrameNanos { }; focus.requestFocus(); focusRestored = true
                            }
                        }
                        PlatformPoster(item, Modifier.focusRequester(focus),
                            onFocused = { position.gridFocus[kind] = item.platformKey() },
                            onOpen = { position.gridFocus[kind] = item.platformKey(); onOpen(item) })
                    }
                }
            }
        } else {
            val list = rememberLazyListState(position.overview.first, position.overview.second)
            val entryRow = remember { position.returnToMore ?: position.focusedRow }
            var focusRestored by remember { mutableStateOf(false) }
            DisposableEffect(list) { onDispose { position.overview = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset } }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().background(colors.vodBg).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item { org.imdtv.iptvtv.ui.home.PlatformHeader(platform) }
                if (sections.values.all { it.items.isEmpty() } && !(platform == org.imdtv.iptvtv.data.repo.VodPlatform.NETFLIX && (loading || sections.isEmpty())))
                    item { Text(if (loading) stringResource(R.string.platform_loading_content) else stringResource(R.string.home_empty),
                        color = colors.muted, fontSize = 13.sp) }
                listOf(Kind.MOVIE, Kind.SERIES).forEach { rowKind ->
                    val section = sections[rowKind]
                    if (platform == org.imdtv.iptvtv.data.repo.VodPlatform.NETFLIX && section?.items.isNullOrEmpty() &&
                        (loading || sections.isEmpty() || section?.done == false)) item(key = rowKind.name) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(if (rowKind == Kind.MOVIE) R.string.vod_all_movies else R.string.vod_all_series),
                                    color = colors.text, fontSize = 20.sp)
                                Text(stringResource(R.string.platform_loading_content), color = colors.muted, fontSize = 13.sp)
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), userScrollEnabled = false) {
                                items(8) {
                                    Box(Modifier.width(116.dp).height(171.dp).padding(3.dp)
                                        .clip(RoundedCornerShape(6.dp)).background(colors.vodCard))
                                }
                            }
                        }
                    } else if (section != null && section.items.isNotEmpty()) item(key = rowKind.name) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(if (rowKind == Kind.MOVIE) R.string.vod_all_movies else R.string.vod_all_series), color = colors.text, fontSize = 20.sp)
                            val posters = section.items.take(8)
                            val row = rememberLazyListState(position.rows[rowKind]?.first ?: 0, position.rows[rowKind]?.second ?: 0)
                            val restore = entryRow == rowKind || entryRow == null &&
                                (rowKind == Kind.MOVIE || sections[Kind.MOVIE]?.items.isNullOrEmpty())
                            val target = remember { if (position.returnToMore == rowKind) "more" else
                                position.rowFocus[rowKind]?.takeIf { saved -> saved == "more" || posters.any { it.platformKey() == saved } }
                                    ?: posters.firstOrNull()?.platformKey() }
                            val more = !section.done || section.items.size > 8 || target == "more"
                            DisposableEffect(row) { onDispose { position.rows[rowKind] = row.firstVisibleItemIndex to row.firstVisibleItemScrollOffset } }
                            LaunchedEffect(row, target) {
                                if (restore) {
                                    withFrameNanos { }
                                    val index = if (target == "more") posters.size else posters.indexOfFirst { it.platformKey() == target }
                                    if (index >= 0 && row.layoutInfo.visibleItemsInfo.none { it.index == index }) row.scrollToItem(index)
                                }
                            }
                            LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.focusGroup()) {
                                items(posters, key = { it.platformKey() }) { item ->
                                    val focus = remember { FocusRequester() }
                                    LaunchedEffect(Unit) {
                                        if (!focusRestored && restore && target == item.platformKey()) {
                                            withFrameNanos { }; focus.requestFocus(); focusRestored = true
                                        }
                                    }
                                    PlatformPoster(item, Modifier.focusRequester(focus),
                                        onFocused = { position.focusedRow = rowKind; position.rowFocus[rowKind] = item.platformKey() },
                                        onOpen = { position.focusedRow = rowKind; position.rowFocus[rowKind] = item.platformKey(); onOpen(item) })
                                }
                                if (more) item(key = "more") {
                                    val focus = remember { FocusRequester() }
                                    LaunchedEffect(Unit) {
                                        if (!focusRestored && restore && target == "more") {
                                            withFrameNanos { }; focus.requestFocus(); position.returnToMore = null; focusRestored = true
                                        }
                                    }
                                    FocusBox(onClick = { position.focusedRow = rowKind; position.rowFocus[rowKind] = "more"; vm.openGrid(rowKind) },
                                        modifier = Modifier.focusRequester(focus).clip(RoundedCornerShape(20.dp)),
                                        onFocused = { position.focusedRow = rowKind; position.rowFocus[rowKind] = "more" }) { focused ->
                                        Text(stringResource(R.string.platform_more) + " \u203a", fontSize = 14.sp,
                                            color = if (focused) colors.onFocus else colors.text,
                                            modifier = Modifier.background(if (focused) colors.focus else colors.cell)
                                                .padding(horizontal = 14.dp, vertical = 8.dp))
                                    }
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
private fun PlatformPoster(item: VodItem, modifier: Modifier, onFocused: () -> Unit, onOpen: () -> Unit) {
    Poster(item = item, modifier = modifier, caption = true, onFocused = onFocused, subtleFocus = true, onClick = onOpen)
}

private fun VodItem.platformKey() = "$providerId:$kind:$id"
