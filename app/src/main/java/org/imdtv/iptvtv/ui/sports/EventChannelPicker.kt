package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.Spinner
import org.imdtv.iptvtv.ui.theme.LocalTheme
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun EventChannelPicker(vm: SportsViewModel, game: Game, saveError: Boolean, onDismiss: () -> Unit, onPick: (ChannelEntity) -> Unit) {
    TrackModalPrompt()
    DisposableEffect(vm) {
        vm.setManualSearchPaused(true)
        onDispose { vm.setManualSearchPaused(false) }
    }
    val settings by vm.settings.collectAsState()
    val languageRevision by org.imdtv.iptvtv.ui.AppLanguage.changes.collectAsState()
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val language = remember(languageRevision, configuration) { sportsTvEffectiveLanguage(context) }
    val hits = remember(game.id) { vm.cachedMatchChannels(game.id) }
    val picked = remember(game.id, settings.sportsEventChannelsJson) { parsePickedEventChannels(settings.sportsEventChannelsJson)[game.id] }
    val colors = LocalTheme.current.colors
    var query by remember { mutableStateOf("") }
    val revision by vm.tvGuideRevision.collectAsState()
    val channelRevision by vm.channelRevision.collectAsState()
    val channels by produceState<List<PickableChannel>?>(null, channelRevision) {
        value = null
        value = vm.allEnabledLiveChannels()
    }
    val visible by produceState(emptyList<PickableChannel>(), channels, query, language, picked) {
        value = withContext(Dispatchers.Default) {
        val manual = picked?.resolve(channels.orEmpty().map { it.channel })
        channels.orEmpty().filter { item ->
        ensureActive()
        val allowed = item.channel.id == manual?.id ||
            (item.channel.providerId to item.channel.remoteId) in hits ||
            isSportsCategoryOrChannel(item.categoryName, item.channel.name)
        allowed && (item.channel.name.contains(query, ignoreCase = true) ||
            item.categoryName.contains(query, ignoreCase = true) || item.providerName.contains(query, ignoreCase = true))
        }.let { filtered ->
            val manual = picked?.resolve(channels.orEmpty().map { it.channel })
            filtered.map { item ->
                val preferred = sportsTvMatchesLanguage(language, item.channel.name, item.categoryName)
                val rank = when {
                    item.channel.id == manual?.id -> 0
                    (item.channel.providerId to item.channel.remoteId) in hits -> if (preferred) 1 else 2
                    preferred -> 3
                    else -> 4
                }
                item to rank
            }.sortedBy { it.second }.map { it.first }
        } }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var programmes by remember { mutableStateOf<Map<Long, org.imdtv.iptvtv.data.repo.GuideProgramme>>(emptyMap()) }
    val cache = remember(revision, settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds, settings.spoilerFree) {
        mutableMapOf<Long, Pair<Long, org.imdtv.iptvtv.data.repo.GuideProgramme?>>()
    }
    LaunchedEffect(visible, query, revision, settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds, settings.spoilerFree) {
        programmes = emptyMap()
        if (!settings.spoilerFree) {
            androidx.compose.runtime.snapshotFlow {
                val indices = listState.layoutInfo.visibleItemsInfo.map { it.index }
                val from = (indices.minOrNull() ?: 0).coerceAtLeast(0)
                val to = ((indices.maxOrNull() ?: 5) + 4).coerceAtMost(visible.lastIndex)
                if (to < from) emptyList() else visible.subList(from, to + 1).map { it.channel }
            }.collectLatest { batch ->
                while (true) {
                    val now = System.currentTimeMillis()
                    val missing = batch.filter { ch ->
                        val entry = cache[ch.id]
                        entry == null || now - entry.first >= 60_000 || entry.second?.let { now >= it.stop } == true
                    }
                    if (missing.isNotEmpty()) {
                        try {
                            val loaded = vm.currentPickerProgrammes(missing)
                            missing.forEach { cache[it.id] = now to loaded[it.id] }
                            programmes = cache.mapNotNull { (id, entry) -> entry.second?.takeIf { it.start <= now && now < it.stop }?.let { id to it } }.toMap()
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { /* Optional EPG must never block selection. */ }
                    }
                    programmes = cache.mapNotNull { (id, entry) -> entry.second?.takeIf { it.start <= now && now < it.stop }?.let { id to it } }.toMap()
                    kotlinx.coroutines.delay(15_000)
                }
            }
        }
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
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            if (!settings.spoilerFree) programmes[item.channel.id]?.let { programme ->
                                Text(programme.title, color = if (focused) colors.vodBg else colors.muted,
                                    fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(listOf(item.categoryName, item.providerName).filter { it.isNotBlank() }.joinToString(" · "),
                                color = if (focused) colors.vodBg else colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            FocusBox(onDismiss, Modifier.focusRequester(cancel)) { focused ->
                Text(stringResource(R.string.live_cancel), color = if (focused) colors.onFocus else colors.text,
                    modifier = Modifier.background(if (focused) colors.focus else colors.cell).padding(10.dp))
            }
        }
    }
}

