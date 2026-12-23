@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.topNavContent
import org.imdtv.iptvtv.ui.topNavBoundary
import org.imdtv.iptvtv.ui.LocalTopNavState
import org.imdtv.iptvtv.ui.TopNavSlot
import org.imdtv.iptvtv.ui.theme.opaque
import org.imdtv.iptvtv.ui.onSwipe
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import org.imdtv.iptvtv.ui.hasCatchUp
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import org.imdtv.iptvtv.ui.safeMarquee
import org.imdtv.iptvtv.ui.marqueeSupported
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.onLongOk
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.ui.theme.LocalTheme

/** How a theme draws the timeline grid. A field is added by the first theme that needs it. */
data class GridStyle(
    val rowHeight: Dp, val channelCol: Dp, val dpPerMin: Dp, val windowMin: Int, val gap: Dp, val font: FontWeight,
    /** Background and text of the focused row's current programme (flat cells add a light border). */
    val focusedProgramme: Color, val focusedProgrammeText: Color = Color.White,
    /** Opaque separate boxes (Plus/Retro) instead of flat translucent cells that touch (Glass). */
    val boxed: Boolean = false,
    /** Channel column reads "101 BBC One" instead of "BBC One   101". */
    val numberFirst: Boolean = false,
    /** ◀ ▶ marks where a programme runs past the window's start or end. */
    val overflowArrows: Boolean = false,
    /** "Today" and the times; null = white and muted (for a grid on a dark background). */
    val headerColor: Color? = null,
    /** A thin light line under each row (Xcube: rows touch, gap 0). */
    val rowDividers: Boolean = false,
    /** Flat cells with slightly rounded corners and a small gap instead of touching (Glass, Liquid). */
    val roundedCells: Boolean = false,
    /** Set by [forGuide]: scales the guide's fonts to the row height; [lines] is the max lines for names and titles. */
    val textScale: Float = 1f, val lines: Int = 1,
) {
    fun sp(size: Float) = (size * textScale).sp
}

/** Keeps the focused row one row below the top, so rows line up with the list's edges. (The TV default keeps it 30% down,
 *  which shows a sliver of a row at the top and cuts the last one off.) */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun wholeRowScroll(pitchPx: Int) = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - pitchPx
}

/** Whole-pixel row height for [count] rows plus their gaps in [areaPx]: rows that fill the list exactly scroll by whole
 *  rows (fractional ones left a sliver at the top and cut the last row off). */
fun guideRowPx(areaPx: Int, count: Int, gapPx: Int): Int = (areaPx - gapPx * (count - 1)) / count

/**
 * Fonts shrink once the rows are shorter than ~21dp (14sp text), never below 65%. With [multiLine], names and titles get 2 lines
 * when the font can still be at least 70% size and fit both (rows of 27dp and up); shorter rows keep 1 line.
 */
fun GridStyle.forGuide(multiLine: Boolean, epgScale: Float = 1f): GridStyle {
    val h = rowHeight.value
    val fit = (h - 2) / 33.6f // two lines of 14sp at 1.2 line height
    val two = multiLine && fit >= .7f
    // EPG text size, capped at what one line of the row holds (the 1f case is the old coerceIn(.65f, 1f)).
    val shrink = minOf(epgScale, (h - 4) / 17.5f).coerceAtLeast(.65f)
    return copy(textScale = if (two) minOf(shrink, fit) else shrink, lines = if (two) 2 else 1)
}

/** Wide channel names (#20): twice the channel column; the programmes give up that width, so the grid's width stays the same. */
fun GridStyle.wideChannels() = copy(channelCol = channelCol * 2, dpPerMin = (dpPerMin * windowMin - channelCol) / windowMin)

/** Celestial Glass: mockup 01, 420px per half hour (1dp = 2px on a 1080p TV). */
// 150 min (195 + 5 + 150 × 5.9 = 1085dp) runs off the right edge of the screen on purpose (user, 2026-11-16).
val GLASS_GRID = GridStyle(32.dp, 195.dp, 5.9.dp, 150, 4.dp, FontWeight.Medium, focusedProgramme = Color(0x8C7891AA), roundedCells = true) // frosted glass

/** Liquid Glass: the Glass grid inside one glass panel; the focused programme is a brighter tint (spec §6A.6). */
// Like Glass, the panel runs off the right edge.
val LIQUID_GRID = GLASS_GRID.copy(focusedProgramme = Color(0x59FFFFFF), dpPerMin = 5.75.dp)

/** Xcube 180 (spec §6A.7): flat rows with thin light dividers, pale-green focus, ~6 rows × 1½ hours. */
val XCUBE_GRID = GridStyle(30.dp, 200.dp, 6.dp, 90, 0.dp, FontWeight.Medium, focusedProgramme = Color(0xFFE8F5D8),
    focusedProgrammeText = Color(0xFF1A3A0E), rowDividers = true)

/** Celestial Plus (spec §6A.4): boxed cells, number first, yellow focus, overflow arrows, 1½ hours. */
val PLUS_GRID = GridStyle(30.dp, 215.dp, 7.75.dp, 90, 3.dp, FontWeight.SemiBold, focusedProgramme = Color(0xFFF2C94C),
    focusedProgrammeText = Color(0xFF0A1A5C), boxed = true, numberFirst = true, overflowArrows = true)

/** Celestial Retro (spec §6A.5): 10 rows × 1½ hours, bordered royal-blue boxes, bold, yellow focus, navy header on sky. */
val RETRO_GRID = GridStyle(27.dp, 180.dp, 7.5.dp, 90, 3.dp, FontWeight.Bold, focusedProgramme = Color(0xFFFFCC33),
    focusedProgrammeText = Color(0xFF15257A), boxed = true, numberFirst = true, overflowArrows = true, headerColor = Color(0xFF15257A))

private val PILL = RoundedCornerShape(5.dp)
/** A long channel name scrolls this many times, then stops: scrolling forever redrew the whole screen ~40 times a second
 *  while the guide sat still, which on a 4K stream made the Thomson 140G's UI crawl (25-50 ms a frame). */
internal const val MARQUEE_TIMES = 3
private val BOX = RoundedCornerShape(2.dp)
private val CELL = RoundedCornerShape(4.dp)
private val SEPARATOR = Color(0x40FFFFFF)

/** Header (Today + times), the channel rows and the now line. Left at the window start calls [onLeftAtStart];
 *  with [onUpAtTop], Up on the first row calls it instead of moving focus. */
@Composable
fun GuideGrid(
    vm: LiveViewModel, state: GuideState, base: GridStyle, onFullScreen: (ChannelEntity) -> Unit, onLeftAtStart: () -> Unit,
    modifier: Modifier = Modifier, onUpAtTop: (() -> Unit)? = null, rows: Int = 0,
    onSearch: (() -> Unit)? = null, searchFocus: FocusRequester? = null,
) {
    val settings = vm.settings.collectAsState().value
    val multiLine = settings.multiLineGuide
    val epg = settings.epgTextSize.scale
    val logoSource by vm.logoSource.collectAsState()
    val display = vm.settings.collectAsState().value.guideDisplay
    val logos = logoSource.takeIf { display != org.imdtv.iptvtv.data.settings.GuideChannelDisplay.NAME }
    val wide = vm.settings.collectAsState().value.wideGuideNames
    val grid = remember(base, wide) { if (wide) base.wideChannels() else base }
    val style = remember(grid, multiLine, epg) { grid.forGuide(multiLine, epg) }
    val listed by vm.channels.collectAsState()
    val move = state.rowMove
    val channels = move?.order ?: listed
    // Shared by all rows: a hold moves focus to the first row before its key-up arrives.
    val rightHold = remember(state, listed) { intArrayOf(0) }
    androidx.activity.compose.BackHandler(enabled = move != null && !move.dropped) { state.rowMove = null }
    val merging = state.rowMerge
    state.hasGrid = true
    androidx.activity.compose.BackHandler(enabled = merging != null) { state.rowMerge = null }
    androidx.compose.runtime.LaunchedEffect(listed) { if (state.rowMove?.dropped == true) state.rowMove = null }
    // Keep the moved row clear of the list's edges, so the channel it is passing shows. Measured after the move is laid
    // out: the list keeps its first visible item by key, so a row moving up past the top drags the view with it.
    androidx.compose.runtime.LaunchedEffect(move?.order) {
        val m = move?.takeIf { !it.dropped } ?: return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        val j = m.order.indexOfFirst { it.id == m.ch.id }
        val seen = state.list.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        when {
            // At the very top (j = 0) too: the list may still be scrolled down, leaving the row above the screen.
            j <= seen.first().index -> state.list.scrollToItem((j - 1).coerceAtLeast(0))
            j >= seen.last().index -> state.list.scrollToItem(seen.first().index + (j - seen.last().index) + if (j < m.order.lastIndex) 1 else 0)
        }
    }
    if (move != null && !move.dropped) androidx.compose.ui.window.Popup(alignment = Alignment.BottomCenter) {
        org.imdtv.iptvtv.ui.InfoBar(stringResource(R.string.live_row_move_hint), Modifier.padding(bottom = 40.dp))
    }
    if (merging != null) androidx.compose.ui.window.Popup(alignment = Alignment.BottomCenter) {
        org.imdtv.iptvtv.ui.InfoBar(stringResource(R.string.live_row_merge_hint, merging.ch.displayName(vm.strip.value)), Modifier.padding(bottom = 40.dp))
    }
    val programmes by vm.programmes.collectAsState()
    val now by vm.now.collectAsState()
    val windowStart by vm.windowStart.collectAsState()
    val cursor by vm.cursor.collectAsState()
    val past by vm.inPast.collectAsState()
    val guideFocus by vm.guideFocus.collectAsState()
    val at = Timeline.cursorAt(cursor, now, past) // the focused row highlights the programme on at
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focused = vm.focused.collectAsState()
    val strip by vm.strip.collectAsState()
    val marks by vm.marks.collectAsState()
    val recordingOnChannel by vm.liveRecordingChannels.collectAsState()
    val catchUpCount by vm.catchUpCount.collectAsState()
    val catchUpOnly by vm.catchUpOnly.collectAsState()
    val allFocus = remember { FocusRequester() }
    val catchUpFocus = remember { FocusRequester() }
    val searchButtonFocus = searchFocus ?: remember { FocusRequester() }
    val showCatchUp = settings.catchUpOn && catchUpCount > 0
    fun returnToGrid() {
        state.heldFocus = null
        state.focusIndex = state.list.firstVisibleItemIndex.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        state.refocus()
    }
    androidx.activity.compose.BackHandler(enabled = !state.railOpen && (
        (showCatchUp && (state.heldFocus == allFocus || state.heldFocus == catchUpFocus)) ||
            (onSearch != null && state.heldFocus == searchButtonFocus))) { returnToGrid() }
    fun filterModifier(focus: FocusRequester, left: FocusRequester?, right: FocusRequester?) =
        Modifier.topNavBoundary().focusRequester(focus).onPreviewKeyEvent { event ->
            when (event.key) {
                Key.DirectionLeft, Key.DirectionRight -> {
                    if (event.key == Key.DirectionLeft && left == null) {
                        if (event.type == KeyEventType.KeyUp) returnToGrid()
                    } else if (event.type == KeyEventType.KeyDown) {
                        (if (event.key == Key.DirectionLeft) left else right)?.requestFocus()
                    }
                    true
                }
                Key.DirectionDown, Key.Back -> {
                    if ((event.key == Key.DirectionDown && event.type == KeyEventType.KeyDown) ||
                        (event.key == Key.Back && event.type == KeyEventType.KeyUp)) {
                        returnToGrid()
                    }
                    true
                }
                else -> false
            }
        }
    val liveSports by vm.liveSportsMatches.collectAsState()
    androidx.compose.runtime.LaunchedEffect(vm) { vm.refreshLiveMatchesIfStale() }
    val sportsByChannel = remember(liveSports.matches, now) {
        liveSports.matches.filter { it.game.state == org.imdtv.iptvtv.data.sports.GameState.IN && it.onTv.liveAt(now) }
            .groupBy { it.onTv.ch.id }
    }
    Column(modifier) {
        if (showCatchUp || onSearch != null) {
            Row(Modifier.fillMaxWidth().height(29.dp).padding(end = 10.dp), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                if (showCatchUp) {
                    CatchUpFilter(stringResource(R.string.live_catchup_filter_all), active = !catchUpOnly,
                        modifier = filterModifier(allFocus, null, catchUpFocus),
                        onFocused = { state.heldFocus = allFocus }) { vm.catchUpOnly.value = false }
                    Spacer(Modifier.width(5.dp))
                    CatchUpFilter(stringResource(R.string.live_catchup_filter_count, catchUpCount), active = catchUpOnly,
                        modifier = filterModifier(catchUpFocus, allFocus, searchButtonFocus.takeIf { onSearch != null }),
                        onFocused = { state.heldFocus = catchUpFocus }) { vm.catchUpOnly.value = true }
                }
                if (onSearch != null) {
                    if (showCatchUp) Spacer(Modifier.width(5.dp))
                    CatchUpFilter(stringResource(R.string.live_search_programmes), active = false,
                        modifier = filterModifier(searchButtonFocus, catchUpFocus.takeIf { showCatchUp }, null),
                        onFocused = { state.heldFocus = searchButtonFocus }, onClick = onSearch)
                }
            }
        }
        Row(Modifier.height(25.dp).drawBehind { drawRect(Color(0x33FFFFFF), Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) },
            verticalAlignment = Alignment.Bottom) {
            Text(if (windowStart - now > 12 * 3600_000) stringResource(R.string.live_later) else if (past && org.imdtv.iptvtv.ui.dayDate(windowStart) != org.imdtv.iptvtv.ui.dayDate(now)) org.imdtv.iptvtv.ui.dayDate(windowStart) else stringResource(R.string.live_today), fontSize = 13.sp * epg, fontWeight = FontWeight.SemiBold,
                color = style.headerColor ?: if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, modifier = Modifier.width(style.channelCol).padding(bottom = 5.dp))
            for (i in 0 until style.windowMin / 30) {
                Text(clockTime(windowStart + i * LiveViewModel.HALF_HOUR), fontSize = 11.sp * epg, color = style.headerColor ?: LocalTheme.current.colors.muted,
                    fontWeight = if (style.headerColor != null) FontWeight.Bold else null,
                    modifier = Modifier.width(style.dpPerMin * 30).padding(bottom = 5.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
            // rows > 0: [rows] whole-pixel rows fill the measured height (5–9 in Glass and Liquid); else the style's row height.
            val density = LocalDensity.current
            val area = constraints.maxHeight
            val (style, listHeight, scrollSpec) = remember(style, rows, area, epg) {
                if (rows <= 0) Triple(style, null, null) else with(density) {
                    val gap = style.gap.roundToPx()
                    val row = guideRowPx(area, rows, gap)
                    Triple(grid.copy(rowHeight = row.toDp()).forGuide(multiLine, epg), (row * rows + gap * (rows - 1)).toDp(), wholeRowScroll(row + gap))
                }
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides (scrollSpec ?: LocalBringIntoViewSpec.current)) {
            LazyColumn(state = state.list, verticalArrangement = Arrangement.spacedBy(style.gap),
                modifier = if (listHeight != null) Modifier.height(listHeight) else Modifier.fillMaxSize()) {
                itemsIndexed(channels, key = { _, ch -> ch.id }) { i, ch ->
                    val moving = move?.ch?.id == ch.id && !move.dropped || merging?.ch?.id == ch.id
                    val hasFocus by remember(ch.id) { androidx.compose.runtime.derivedStateOf { focused.value?.id == ch.id } }
                    val focusTarget by remember(i) { androidx.compose.runtime.derivedStateOf { i == state.focusIndex } }
                    GuideRow(
                        ch, (if (moving && merging == null) "↕ " else "") + ch.displayName(strip), programmes[ch.id].orEmpty(), now, at, windowStart, style,
                        isFocused = hasFocus && !state.railOpen && state.heldFocus == null, focusArea = guideFocus, moving = moving, logos = logos, display = display,
                        sportsMatches = sportsByChannel[ch.id].orEmpty(),
                        marked = { p -> (ch.id to p.start) in marks || ch.id in recordingOnChannel && p.start <= now && now < p.stop },
                        modifier = (if (focusTarget) Modifier.focusRequester(state.rowFocus) else Modifier)
                            .onPreviewKeyEvent { e ->
                                if (moving && move != null) return@onPreviewKeyEvent moveKey(e, move, i, state, vm)
                                if (merging != null && e.key in OK_KEYS) return@onPreviewKeyEvent mergeKey(e, merging, ch, state, vm)
                                if (state.railOpen) return@onPreviewKeyEvent true // rail is taking focus; don't move the guide behind it
                                if (vm.numberKey(e, false)) return@onPreviewKeyEvent true
                                if (e.key == Key.DirectionLeft) {
                                    if (e.type == KeyEventType.KeyUp) {
                                        if (guideFocus == GuideFocus.CHANNEL) {
                                            state.focusIndex = i
                                            onLeftAtStart()
                                        } else if (!vm.moveCursor(programmes[ch.id].orEmpty(), -1, style.windowMin, ch.archiveDays)) {
                                            if (vm.inPast.value) {
                                                // Stay on the oldest available programme at the archive boundary.
                                            } else if (ch.hasCatchUp) {
                                                vm.enterPast(ch, style.windowMin)
                                            } else {
                                                vm.guideFocus.value = GuideFocus.CHANNEL
                                            }
                                        }
                                    }
                                    return@onPreviewKeyEvent true
                                }
                                if (e.key == Key.DirectionRight) {
                                    val native = e.nativeKeyEvent
                                    when {
                                        native.isCanceled -> rightHold[0] = 0
                                        e.type == KeyEventType.KeyDown -> {
                                            if (native.repeatCount == 0 && !native.isLongPress) rightHold[0] = 1
                                            else if (rightHold[0] == 1) {
                                                rightHold[0] = 2
                                                vm.guideFocus.value = GuideFocus.CHANNEL
                                                state.focusIndex = 0
                                                scope.launch { state.list.scrollToItem(0); state.refocus() }
                                            }
                                        }
                                        e.type == KeyEventType.KeyUp -> {
                                            val shortPress = rightHold[0] == 1
                                            rightHold[0] = 0
                                            if (shortPress) {
                                                if (guideFocus == GuideFocus.CHANNEL) {
                                                    vm.leavePast()
                                                    vm.guideFocus.value = GuideFocus.EPG
                                                } else {
                                                    vm.moveCursor(programmes[ch.id].orEmpty(), 1, style.windowMin, ch.archiveDays)
                                                }
                                            }
                                        }
                                    }
                                    return@onPreviewKeyEvent true
                                }
                                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (e.key) {
                                    Key.DirectionUp -> {
                                        vm.guideFocus.value = GuideFocus.CHANNEL
                                        if (i == 0 && onUpAtTop != null) { onUpAtTop(); true } else false
                                    }
                                    Key.DirectionDown -> { vm.guideFocus.value = GuideFocus.CHANNEL; false }
                                    // A screen of rows at a time, focus keeping its place on screen (issue #10).
                                    else -> pageKey(e.key)?.let { d ->
                                        val info = state.list.layoutInfo
                                        val page = if (rows > 0) rows else info.visibleItemsInfo.count { it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
                                        val j = (i + d * page.coerceAtLeast(1)).coerceIn(0, channels.lastIndex)
                                        if (j != i) { vm.guideFocus.value = GuideFocus.CHANNEL; state.focusIndex = j; scope.launch { state.list.scrollToItem((state.list.firstVisibleItemIndex + j - i).coerceAtLeast(0)); state.refocus() } }
                                        true
                                    } ?: false
                                }
                            }
                            // Touch: a sideways swipe is Left/Right on this row (finger right = earlier); a picked-up row is dragged.
                            .then(if (moving && move != null) Modifier.onSwipe(horizontal = false) { _, dy ->
                                val m = state.rowMove ?: return@onSwipe
                                val from = m.order.indexOfFirst { it.id == ch.id }
                                val j = from + dy
                                if (from >= 0 && j in m.order.indices) { state.rowMove = m.copy(order = m.order.toMutableList().apply { add(j, removeAt(from)) }); state.focusIndex = j }
                            } else Modifier.onSwipe(vertical = false) { dx, _ ->
                                if (state.railOpen || merging != null) return@onSwipe
                                state.focusIndex = i; vm.focused.value = ch
                                vm.guideFocus.value = GuideFocus.EPG
                                val progs = programmes[ch.id].orEmpty()
                                if (dx < 0) vm.moveCursor(progs, 1, style.windowMin, ch.archiveDays)
                                else if (!vm.moveCursor(progs, -1, style.windowMin, ch.archiveDays)) {
                                    if (ch.hasCatchUp && !vm.inPast.value) vm.enterPast(ch, style.windowMin) else onLeftAtStart()
                                }
                            })
                            .onLongOk {
                                state.focusIndex = i
                                val menu = if (guideFocus == GuideFocus.EPG) {
                                    val p = programmes[ch.id].orEmpty().firstOrNull { it.start <= at && at < it.stop }
                                    p?.let { GuideMenu.Programme(ch, it) } ?: GuideMenu.Channel(ch)
                                } else {
                                    GuideMenu.Channel(ch)
                                }
                                vm.guideFocus.value = GuideFocus.CHANNEL
                                state.menu = menu
                            },
                        onFocused = {
                            state.heldFocus = null
                            vm.focused.value = ch
                            vm.guideFocus.value = GuideFocus.CHANNEL
                            state.focusIndex = i
                            if (past && !ch.hasCatchUp) vm.leavePast()
                        },
                        onClick = {
                            if (tapDuringPick(ch, state, vm)) return@GuideRow
                            if (guideFocus == GuideFocus.CHANNEL) {
                                onFullScreen(ch)
                                return@GuideRow
                            }
                            // A past programme highlighted (catch-up): OK plays it.
                            val aired = if (past) programmes[ch.id].orEmpty().firstOrNull { it.start <= at && at < it.stop && it.stop <= now } else null
                            // A later programme highlighted: OK offers a reminder and, with recording on, to record it, instead of playing.
                            val later = programmes[ch.id].orEmpty().firstOrNull { at > now && it.start <= at && at < it.stop }
                            if (aired != null) vm.playCatchUp(ch, aired)
                            else if (later != null) { state.focusIndex = i; state.menu = GuideMenu.Programme(ch, later) } else state.onOk(ch, onFullScreen)
                        },
                        // The tapped programme, not the row's cursor: aired (catch-up) plays, later offers Record/Remind, on now is OK.
                        onTapAt = { t ->
                            if (tapDuringPick(ch, state, vm)) return@GuideRow
                            val p = programmes[ch.id].orEmpty().firstOrNull { it.start <= t && t < it.stop }
                            state.focusIndex = i; vm.focused.value = ch
                            vm.guideFocus.value = GuideFocus.EPG
                            when {
                                p != null && p.stop <= now && ch.hasCatchUp -> vm.playCatchUp(ch, p)
                                p != null && p.start > now -> state.menu = GuideMenu.Programme(ch, p)
                                else -> state.onOk(ch, onFullScreen)
                            }
                        },
                    )
                }
            }
            }
            val nowMin = (now - windowStart) / 60_000
            if (nowMin in 0..style.windowMin) {
                Box(Modifier.offset(x = style.channelCol + style.dpPerMin * nowMin.toInt()).width(1.dp).fillMaxHeight().background(Color(0xB3FFFFFF)))
            }
        }
    }
}

@Composable
private fun CatchUpFilter(
    label: String, active: Boolean, modifier: Modifier = Modifier, onFocused: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val colors = LocalTheme.current.colors
    FocusBox(onClick = onClick, modifier = modifier, onFocused = { onFocused?.invoke() }, showFocusBorder = false) { focused ->
        val background = when {
            focused -> colors.focus
            active -> colors.accent.copy(alpha = .16f)
            else -> colors.cellDim
        }
        val foreground = when {
            focused -> colors.onFocus
            active -> colors.accent
            else -> colors.text
        }
        Box(
            Modifier.clip(PILL).background(background)
                .border(1.dp, if (focused) colors.focusBorder else if (active) colors.accent else colors.outline, PILL)
                .padding(horizontal = 9.dp, vertical = 3.dp),
        ) {
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = foreground, maxLines = 1)
        }
    }
}

/** A key on the picked-up row: Up/Down carry it, OK (on release, so the press isn't also a click) drops it; the rest is swallowed. */
private fun moveKey(e: androidx.compose.ui.input.key.KeyEvent, m: RowMove, i: Int, state: GuideState, vm: LiveViewModel): Boolean {
    val down = e.type == KeyEventType.KeyDown
    when (e.key) {
        Key.DirectionUp, Key.DirectionDown -> if (down) {
            val j = i + if (e.key == Key.DirectionUp) -1 else 1
            if (j in m.order.indices) {
                state.rowMove = m.copy(order = m.order.toMutableList().apply { add(j, removeAt(i)) })
                state.focusIndex = j
            }
        }
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!down) { vm.saveGuideOrder(m.ch, m.before, m.order); state.rowMove = m.copy(dropped = true) }
        Key.Back, Key.Escape -> return false // to the BackHandler, which cancels the move
        else -> {}
    }
    return true
}

/** Touch has no OK: a tap while a row is picked up drops it ([moveKey]), while merging merges into the tapped row ([mergeKey]). */
private fun tapDuringPick(ch: ChannelEntity, state: GuideState, vm: LiveViewModel): Boolean {
    state.rowMove?.takeIf { !it.dropped }?.let { vm.saveGuideOrder(it.ch, it.before, it.order); state.rowMove = it.copy(dropped = true); return true }
    state.rowMerge?.let { if (ch.id != it.ch.id) vm.merge(it.ch, ch); state.rowMerge = null; return true }
    return false
}

/** Channel Up/Down and Page Up/Down page through a list: -1 up, 1 down, null for any other key. */
internal fun pageKey(key: Key): Int? = when (key) { Key.ChannelUp, Key.PageUp -> -1; Key.ChannelDown, Key.PageDown -> 1; else -> null }

private val OK_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/** OK while merging: on release of a fresh press, merges the gold channel into [ch] (on itself, just cancels). */
private fun mergeKey(e: androidx.compose.ui.input.key.KeyEvent, m: RowMerge, ch: ChannelEntity, state: GuideState, vm: LiveViewModel): Boolean {
    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) m.armed = true
    else if (e.type == KeyEventType.KeyUp && m.armed) { if (ch.id != m.ch.id) vm.merge(m.ch, ch); state.rowMerge = null }
    return true
}

@Composable
private fun GuideRow(
    ch: ChannelEntity, name: String, progs: List<GuideProgramme>, now: Long, at: Long, windowStart: Long, style: GridStyle, isFocused: Boolean,
    focusArea: GuideFocus,
    marked: (GuideProgramme) -> Boolean, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit,
    /** Picked up by Move: the gold of every move (Settings, the category rail). */
    moving: Boolean = false,
    /** Non-null: the channel's logo replaces its name (Settings › Channels › Logos instead of names, issue #13). */
    logos: List<org.imdtv.iptvtv.data.settings.LogoKind>? = null,
    display: org.imdtv.iptvtv.data.settings.GuideChannelDisplay = org.imdtv.iptvtv.data.settings.GuideChannelDisplay.NAME,
    sportsMatches: List<org.imdtv.iptvtv.ui.sports.MatchedLiveGame> = emptyList(),
    /** Touch (#29): a tap on the programmes, with the time under the finger. */
    onTapAt: ((Long) -> Unit)? = null,
) {
    val colors = LocalTheme.current.colors
    val sportChannelHint = stringResource(R.string.sports_on_channel, ch.name)
    Row(Modifier.height(style.rowHeight).then(if (style.rowDividers) Modifier.drawBehind {
        drawRect(Color(0x40FFFFFF), Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
    } else Modifier)) {
        FocusBox(onClick = onClick, onFocused = onFocused, showFocusBorder = focusArea == GuideFocus.CHANNEL,
            modifier = modifier.width(style.channelCol - 5.dp).fillMaxHeight()) { focusedBox ->
            val f = focusedBox && !moving && focusArea == GuideFocus.CHANNEL
            // No logo for this channel: the name, as with the setting off.
            val logo = logos?.takeIf { org.imdtv.iptvtv.data.logos.shownLogos(ch, it).isNotEmpty() }
            // A logo keeps the dark cell and gets a focus-coloured border: white logos vanished on the light fill (#23).
            val fill = f && logo == null
            Row(
                Modifier.fillMaxSize()
                    // A bordered logo row stays its size: grown, its border's left edge was clipped by the column.
                    .graphicsLayer { val s = if (fill && !style.boxed) 1.03f else 1f; scaleX = s; scaleY = s }
                    .then(if (fill && !style.boxed && !colors.opaque) Modifier.shadow(14.dp, RoundedCornerShape(5.dp), ambientColor = Color(0xFFA0BEFF), spotColor = Color(0xFFA0BEFF)) else Modifier)
                    .background(if (moving) Color(0xFFE5A00D) else if (fill) colors.focus else colors.cell, if (style.boxed) BOX else PILL)
                    .then(if (f && !fill) Modifier.border(1.5.dp, if (colors.opaque) colors.focusBorder else colors.focus, if (style.boxed) BOX else PILL) else Modifier)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val fg = if (moving) Color.Black else if (fill) colors.onFocus else if (colors.contrastAware) colors.text else Color.White
                // The focused row scrolls a name too long for its box (issue #5); multi-line names wrap instead.
                val marquee = f && style.lines == 1 && marqueeSupported
                val number = (ch.customNumber ?: ch.number)?.takeIf { org.imdtv.iptvtv.ui.LocalShowNumbers.current }
                val nameText = @Composable { Text(name, fontSize = style.sp(14f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = style.font, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = f)) }
                if (logo != null && display == org.imdtv.iptvtv.data.settings.GuideChannelDisplay.BOTH) {
                    // Logo in a fixed box, then the name (marquee when focused, as the plain name).
                    if (style.numberFirst) number?.let { Text("$it  ", fontSize = style.sp(14f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = style.font, color = fg) }
                    Box(Modifier.fillMaxHeight().padding(vertical = 3.dp).aspectRatio(1.6f), contentAlignment = Alignment.Center) {
                        org.imdtv.iptvtv.ui.ChannelLogo(ch, logo, Modifier.fillMaxSize(), fallback = {})
                    }
                    Text(name, fontSize = style.sp(14f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = style.font, color = fg, maxLines = style.lines,
                        overflow = if (marquee) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 6.dp).then(if (marquee) Modifier.safeMarquee(MARQUEE_TIMES) else Modifier))
                    if (ch.hasCatchUp) CatchUpClock(colors.accent, Modifier.padding(start = 6.dp))
                    if (!style.numberFirst) number?.let { Text("  $it", fontSize = style.sp(12f), color = fg.copy(alpha = .85f)) }
                } else if (logo != null) {
                    if (style.numberFirst) number?.let { Text("$it  ", fontSize = style.sp(14f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = style.font, color = fg) }
                    Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 3.dp), contentAlignment = Alignment.CenterStart) {
                        org.imdtv.iptvtv.ui.ChannelLogo(ch, logo, Modifier.fillMaxSize(), fallback = nameText)
                    }
                    if (ch.hasCatchUp) CatchUpClock(colors.accent, Modifier.padding(start = 6.dp))
                    if (!style.numberFirst) number?.let { Text("  $it", fontSize = style.sp(12f), color = fg.copy(alpha = .85f)) }
                } else if (style.numberFirst) {
                    Text(listOfNotNull(number, name).joinToString("  "), fontSize = style.sp(14f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = style.font, color = fg, maxLines = style.lines,
                        overflow = if (marquee) TextOverflow.Clip else TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).then(if (marquee) Modifier.safeMarquee(MARQUEE_TIMES) else Modifier))
                    if (ch.hasCatchUp) CatchUpClock(colors.accent, Modifier.padding(start = 6.dp))
                } else {
                    // Name and clock fill the box up to the number; a weighted spacer beside the name capped it at half the box.
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontSize = style.sp(14f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = style.font, color = fg, maxLines = style.lines,
                            overflow = if (marquee) TextOverflow.Clip else TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).then(if (marquee) Modifier.safeMarquee(MARQUEE_TIMES) else Modifier))
                        if (ch.hasCatchUp) CatchUpClock(colors.accent, Modifier.padding(start = 6.dp))
                    }
                    number?.let { Text("  $it", fontSize = style.sp(12f), color = fg.copy(alpha = .85f)) }
                }
                if (sportsMatches.isNotEmpty()) {
                    val label = stringResource(R.string.sports_live_now)
                    Text(label.uppercase(), fontSize = style.sp(8.5f), fontWeight = FontWeight.Bold, color = colors.onFocus,
                        modifier = Modifier.padding(start = 5.dp).background(colors.accent, RoundedCornerShape(3.dp))
                            .semantics { contentDescription = sportChannelHint }
                            .padding(horizontal = 4.dp, vertical = 2.dp))
                }
            }
        }
        Spacer(Modifier.width(5.dp))
        Box(Modifier.fillMaxSize().clipToBounds().then(if (onTapAt == null) Modifier else Modifier.pointerInput(windowStart, style.dpPerMin) {
            val perMin = style.dpPerMin.toPx()
            detectTapGestures { o -> onTapAt(windowStart + (o.x / perMin * 60_000).toLong()) }
        })) {
            val end = windowStart + style.windowMin * 60_000L
            if (progs.none { it.stop > windowStart && it.start < end }) {
                // Shaped and spaced like a programme cell of this style.
                Box(Modifier.width(style.dpPerMin * style.windowMin - when { style.boxed -> 3.dp; style.roundedCells -> 2.dp; else -> 0.dp })
                    .fillMaxHeight().background(colors.cellDim, when { style.boxed -> BOX; style.roundedCells -> CELL; else -> RectangleShape }),
                    contentAlignment = Alignment.CenterStart) {
                    Text(if (progs.isEmpty()) stringResource(R.string.live_no_guide_info) else "", fontSize = style.sp(12f), color = colors.muted, modifier = Modifier.padding(horizontal = 10.dp))
                }
            }
            var drawnTo = Long.MIN_VALUE
            for (p in progs) {
                // Overlapping guide entries (#51): a programme starts where the one before it ends, or isn't drawn (they were drawn over each other).
                val from = maxOf(p.start, drawnTo)
                if (from >= p.stop) continue
                drawnTo = p.stop
                val span = Timeline.span(from, p.stop, windowStart, end) ?: continue
                val isNow = p.start <= now && now < p.stop
                val past = p.stop <= now
                val replayAvailable = past && ch.hasCatchUp && p.start > 0 &&
                    p.start >= now - (ch.archiveDays ?: 0) * 86_400_000L
                val focusedNow = isFocused && focusArea == GuideFocus.EPG && p.start <= at && at < p.stop
                val cell = when {
                    // Boxed: separate opaque boxes with a small gap (spec §6A.4).
                    style.boxed -> Modifier.width(style.dpPerMin * span.lengthMin - 3.dp)
                        .background(if (focusedNow) colors.focus else colors.cell, BOX)
                    // Flat cells: rounded with a small gap (Glass, Liquid) or touching (Xcube).
                    focusedNow -> Modifier.width(style.dpPerMin * span.lengthMin - if (style.roundedCells) 2.dp else 0.dp)
                        .background(colors.focus, if (style.roundedCells) CELL else RectangleShape)
                        .border(1.dp, colors.focusBorder, if (style.roundedCells) CELL else RectangleShape)
                    // Glass/Liquid: the theme's cell colour plus a faint edge, so boxes stay distinct on the lighter right of the background.
                    style.roundedCells -> Modifier.width(style.dpPerMin * span.lengthMin - 2.dp)
                        .background(if (colors.opaque) colors.cellDim else colors.cellDim.copy(alpha = if (past) .19f else .35f), CELL)
                        .border(1.dp, if (colors.opaque || colors.contrastAware) colors.outline else Color.White.copy(alpha = if (past) .08f else .16f), CELL)
                    else -> Modifier.width(style.dpPerMin * span.lengthMin)
                        .background(colors.cellDim.copy(alpha = if (past) .19f else .35f), RectangleShape)
                }
                val runsBefore = style.overflowArrows && from < windowStart
                val runsAfter = style.overflowArrows && p.stop > end
                val rec = marked(p)
                val liveSportProgram = sportsMatches.any {
                    it.isEpgProgramMatch && it.onTv.p == p
                }
                Box(
                    Modifier.offset(x = style.dpPerMin * span.offsetMin).fillMaxHeight().then(cell)
                        // Separator (flat) or ◀ ▶ overflow marks (boxed), drawn in the same pass: no extra nodes.
                        .drawBehind {
                            if (!style.boxed && !style.roundedCells && p.stop <= end && size.width > 1.dp.toPx()) drawRect(SEPARATOR, Offset(size.width - 1.dp.toPx(), 0f), Size(1.dp.toPx(), size.height))
                            val a = 4.dp.toPx(); val mid = size.height / 2
                            val mark = if (focusedNow) colors.onFocus else if (colors.contrastAware) colors.text else Color.White
                            if (runsBefore) drawPath(Path().apply { moveTo(1f, mid); lineTo(1f + a, mid - a); lineTo(1f + a, mid + a); close() }, mark)
                            if (runsAfter) drawPath(Path().apply { val x = size.width - 1f; moveTo(x, mid); lineTo(x - a, mid - a); lineTo(x - a, mid + a); close() }, mark)
                            // Scheduled or recording: a small red dot top-right.
                            if (rec) drawCircle(REC_DOT, 3.dp.toPx(), Offset(size.width - 7.dp.toPx(), 7.dp.toPx()))
                        },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(p.title, fontSize = style.sp(12.5f) * org.imdtv.iptvtv.ui.LocalTitleScale.current, fontWeight = if (focusedNow) FontWeight.SemiBold else FontWeight.Normal,
                        color = (if (focusedNow) colors.onFocus else if (colors.contrastAware) colors.text else Color.White).copy(alpha = if (past && !focusedNow && !colors.contrastAware) .55f else 1f), maxLines = style.lines, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp, end = when {
                            replayAvailable && liveSportProgram -> 50.dp
                            liveSportProgram -> 48.dp
                            replayAvailable -> 22.dp
                            else -> 10.dp
                        }))
                    if (replayAvailable) CatchUpClock(colors.accent, Modifier.align(Alignment.CenterEnd).padding(end = 5.dp))
                    if (liveSportProgram) {
                        Text(stringResource(R.string.sports_live_now).uppercase(), fontSize = style.sp(8.5f), fontWeight = FontWeight.Bold,
                            color = colors.accent, modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 5.dp)
                                .semantics { contentDescription = sportChannelHint })
                    }
                }
            }
        }
    }
}

private val REC_DOT = Color(0xFFE53935)

/** Marks a channel with catch-up (guide channel column, full-screen overlay). */
@Composable
fun CatchUpClock(color: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier.then(Modifier.width(11.dp).height(11.dp))) {
        val r = size.minDimension / 2
        val w = 1.3.dp.toPx()
        drawCircle(color, r - w / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
        drawLine(color, center, Offset(center.x, center.y - r * .6f), w)
        drawLine(color, center, Offset(center.x + r * .45f, center.y), w)
    }
}
