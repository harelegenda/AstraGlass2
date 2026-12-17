package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.safeMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.RailEntry
import org.imdtv.iptvtv.ui.ChannelLogo
import org.imdtv.iptvtv.ui.theme.LocalTheme

/** Browsing changes only the selected rail entry. Playback is committed exclusively by onPick. */
@Composable
fun LiveChannelListOverlay(vm: LiveViewModel, onPick: (ChannelEntity, Int?) -> Unit) {
    val rail by vm.rail.collectAsState()
    val userRail by vm.userRail.collectAsState()
    val entry by vm.entry.collectAsState()
    val listing by vm.listing.collectAsState()
    val channels by vm.channels.collectAsState()
    val programmes by vm.programmes.collectAsState()
    val now by vm.now.collectAsState()
    val strip by vm.strip.collectAsState()
    val logos by vm.logoSource.collectAsState()
    val items = remember(rail, userRail) {
        (userRail.orEmpty() + rail.orEmpty()).distinctBy { it.entry.key }
    }
    // channels is a separately shared flow and can still contain the previous category for one frame.
    val ready = entry != null && listing.first == entry?.key && channels == listing.second
    val shown = if (ready) channels else emptyList()
    val playing = remember(vm) { vm.focused.value }
    val playingId = playing?.id
    val categoryList = rememberLazyListState()
    val channelList = rememberLazyListState()
    val rootFocus = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    val channelFocus = remember { FocusRequester() }
    var categoryIndex by remember { mutableIntStateOf(0) }
    var channelIndex by remember { mutableIntStateOf(0) }
    var inChannels by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(true) }
    var locatedPlaying by remember { mutableStateOf(false) }
    var committed by remember { mutableStateOf(false) }
    val colors = LocalTheme.current.colors

    fun pick(channel: ChannelEntity, code: Int?) {
        if (!committed && ready) {
            committed = true
            onPick(channel, code)
        }
    }

    LaunchedEffect(Unit) { rootFocus.requestFocus() }

    LaunchedEffect(entry?.key, ready, items.map { it.entry.key }, shown.map { it.id }) {
        categoryIndex = items.indexOfFirst { it.entry.key == entry?.key }.coerceAtLeast(0)
        if (ready) {
            // The guide may have been browsed away from the playing channel before entering full screen.
            if (opening && !locatedPlaying && playing != null && shown.none { it.id == playingId }) {
                locatedPlaying = true
                val playingEntry = items.firstOrNull {
                    val category = it.entry as? RailEntry.Provider
                    category != null && category.category.id == playing.categoryId
                }?.entry ?: items.firstOrNull {
                    it.entry == RailEntry.Recent && vm.recents.value.any { channel -> channel.id == playingId }
                }?.entry
                if (playingEntry != null && playingEntry.key != entry?.key) {
                    vm.select(playingEntry)
                    return@LaunchedEffect
                }
            }
            channelIndex = shown.indexOfFirst { it.id == playingId }.takeIf { it >= 0 } ?: 0
            if (opening) {
                inChannels = shown.isNotEmpty()
                opening = false
            } else if (shown.isEmpty()) inChannels = false
        } else inChannels = false
    }

    // Scroll first, then wait until the keyed row is laid out before requesting its focus.
    LaunchedEffect(inChannels, categoryIndex, channelIndex, ready, items.map { it.entry.key }, shown.map { it.id }) {
        if (inChannels && shown.isNotEmpty()) {
            channelIndex = channelIndex.coerceIn(0, shown.lastIndex)
            val id = shown[channelIndex].id
            if (channelList.layoutInfo.visibleItemsInfo.none { it.key == id }) channelList.scrollToItem(channelIndex)
            snapshotFlow { channelList.layoutInfo.visibleItemsInfo.any { it.key == id } }.first { it }
            withFrameNanos { }
            runCatching { channelFocus.requestFocus() }
        } else if (items.isNotEmpty()) {
            categoryIndex = categoryIndex.coerceIn(0, items.lastIndex)
            val key = items[categoryIndex].entry.key
            if (categoryList.layoutInfo.visibleItemsInfo.none { it.key == key }) categoryList.scrollToItem(categoryIndex)
            snapshotFlow { categoryList.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
            withFrameNanos { }
            runCatching { categoryFocus.requestFocus() }
        } else {
            withFrameNanos { }
            runCatching { rootFocus.requestFocus() }
        }
    }

    Box(Modifier.fillMaxSize().focusRequester(rootFocus).onPreviewKeyEvent { event ->
        val navigation = event.key in setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
        val ok = event.key in setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
        if (!navigation && !ok) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) {
            when (event.key) {
                Key.DirectionUp -> if (inChannels) channelIndex = (channelIndex - 1).coerceAtLeast(0)
                    else categoryIndex = (categoryIndex - 1).coerceAtLeast(0)
                Key.DirectionDown -> if (inChannels) channelIndex = (channelIndex + 1).coerceAtMost(shown.lastIndex.coerceAtLeast(0))
                    else categoryIndex = (categoryIndex + 1).coerceAtMost(items.lastIndex.coerceAtLeast(0))
                Key.DirectionLeft -> if (inChannels) {
                    categoryIndex = items.indexOfFirst { it.entry.key == entry?.key }.coerceAtLeast(0)
                    inChannels = false
                }
                Key.DirectionRight -> if (!inChannels && ready && shown.isNotEmpty()) inChannels = true
                else -> if (event.nativeKeyEvent.repeatCount == 0) {
                    if (inChannels) shown.getOrNull(channelIndex)?.let { pick(it, event.nativeKeyEvent.keyCode) }
                    else items.getOrNull(categoryIndex)?.let { vm.select(it.entry) }
                }
            }
        }
        true
    }.focusable()) {
        val shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)
        Column(Modifier.fillMaxHeight().fillMaxWidth(.52f)
            .background(colors.panel.copy(alpha = minOf(colors.panel.alpha, 0.85f)), shape)
            .border(1.dp, colors.outline, shape)
            .padding(start = 24.dp, end = 12.dp, top = 24.dp, bottom = 24.dp)) {
            Text(stringResource(R.string.live_channel_list), color = colors.text,
                fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 14.dp))
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyColumn(Modifier.weight(.37f).fillMaxHeight(), state = categoryList,
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    itemsIndexed(items, key = { _, item -> item.entry.key }) { index, item ->
                        var focused by remember { mutableStateOf(false) }
                        Column(Modifier.fillMaxWidth()
                            .then(if (index == categoryIndex) Modifier.focusRequester(categoryFocus) else Modifier)
                            .onFocusChanged { focused = it.isFocused }
                            .background(if (focused) colors.focus else if (item.entry.key == entry?.key)
                                colors.accent.copy(alpha = .18f) else colors.cell, RoundedCornerShape(8.dp))
                            .then(if (focused) Modifier.border(1.dp, colors.focusBorder, RoundedCornerShape(8.dp)) else Modifier)
                            .clickable { categoryIndex = index; inChannels = false; vm.select(item.entry) }
                            .padding(horizontal = 9.dp, vertical = 11.dp)) {
                            Text(item.entry.titleText(), color = if (focused) colors.onFocus else colors.text,
                                fontSize = 12.sp, maxLines = if (focused) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
                            Text(item.count.toString(), color = if (focused) colors.onFocus else colors.muted, fontSize = 10.sp)
                        }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outline))
                if (shown.isEmpty()) {
                    Box(Modifier.weight(.63f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Text(stringResource(if (ready) R.string.live_channel_list_empty else R.string.live_channel_list_loading),
                            color = colors.muted, fontSize = 12.sp)
                    }
                } else LazyColumn(Modifier.weight(.63f).fillMaxHeight(), state = channelList,
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    itemsIndexed(shown, key = { _, channel -> channel.id }) { index, channel ->
                        var focused by remember { mutableStateOf(false) }
                        val current = programmes[channel.id]?.firstOrNull { it.start <= now && now < it.stop }
                        val progress = current?.let { ((now - it.start).toFloat() / (it.stop - it.start).coerceAtLeast(1L)).coerceIn(0f, 1f) } ?: 0f
                        val foreground = if (focused) colors.onFocus else colors.text
                        Column(Modifier.fillMaxWidth()
                            .then(if (index == channelIndex) Modifier.focusRequester(channelFocus) else Modifier)
                            .onFocusChanged { focused = it.isFocused }
                            .background(if (focused) colors.focus else if (channel.id == playingId)
                                colors.accent.copy(alpha = .12f) else colors.cell, RoundedCornerShape(8.dp))
                            .then(if (focused) Modifier.border(1.dp, colors.focusBorder, RoundedCornerShape(8.dp)) else Modifier)
                            .clickable { pick(channel, null) }.padding(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                ChannelLogo(channel, logos, Modifier.size(32.dp), fontSize = 10.sp)
                                Column(Modifier.weight(1f)) {
                                    Text(listOfNotNull((channel.customNumber ?: channel.number)?.toString(), channel.displayName(strip)).joinToString("  "),
                                        color = foreground, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.safeMarquee(enabled = focused))
                                    Text(current?.title ?: "—", color = if (focused) foreground else colors.muted,
                                        fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(2.dp).background(colors.outline)) {
                                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(if (focused) foreground else colors.accent))
                            }
                        }
                    }
                }
            }
        }
    }
}
