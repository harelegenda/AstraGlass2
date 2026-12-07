package org.imdtv.iptvtv.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.search.GuideHit
import org.imdtv.iptvtv.ui.MenuItem
import org.imdtv.iptvtv.ui.TrackModalPrompt
import org.imdtv.iptvtv.ui.search.SearchBar
import org.imdtv.iptvtv.ui.theme.LocalTheme

internal data class GuideSearchHit(val hit: GuideHit, val channelName: String)

/** A separate focus window keeps remote navigation inside the search until Back or a selection. */
@Composable
internal fun GuideSearchDialog(vm: LiveViewModel, onDismiss: () -> Unit, onPick: (GuideHit) -> Unit) {
    TrackModalPrompt()
    val query by vm.guideSearchQuery.collectAsState()
    val results by vm.guideSearchResults.collectAsState()
    val now by vm.now.collectAsState()
    val field = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val colors = LocalTheme.current.colors
    val visible = results.orEmpty().filter { it.hit.p.stop > now }
    LaunchedEffect(Unit) {
        vm.refreshGuideSearch()
        withFrameNanos { }
        runCatching { field.requestFocus() }
    }
    // Expired hits are removed locally immediately and replaced from the repository on the clock tick.
    LaunchedEffect(now) { vm.refreshGuideSearch() }
    LaunchedEffect(visible.isEmpty()) {
        if (visible.isEmpty()) {
            withFrameNanos { }
            runCatching { field.requestFocus() }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(680.dp).heightIn(max = 480.dp)
            .background(colors.vodBg, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.live_search_programmes), color = colors.text, fontSize = 20.sp)
            SearchBar(query, { vm.guideSearchQuery.value = it }, stringResource(R.string.live_search_programmes_hint),
                Modifier.fillMaxWidth().focusRequester(field).focusProperties {
                    if (visible.isNotEmpty()) down = first
                }, color = colors.text, background = colors.cell)
            if (visible.isEmpty()) {
                Text(stringResource(if (query.isBlank()) R.string.live_search_programmes_hint else R.string.vod_search_no_programmes),
                    color = colors.muted, fontSize = 14.sp)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(visible, key = { _, row -> "${row.hit.ch.id}:${row.hit.p.start}:${row.hit.p.stop}" }) { index, row ->
                    val hit = row.hit
                    val onNow = hit.p.start <= now && now < hit.p.stop
                    val time = org.imdtv.iptvtv.ui.dayDate(hit.p.start) + " · " +
                        org.imdtv.iptvtv.ui.clockTime(hit.p.start) + "–" + org.imdtv.iptvtv.ui.clockTime(hit.p.stop)
                    val status = if (onNow) stringResource(R.string.vod_search_on_now) + " · " +
                        stringResource(R.string.live_search_watch_now) else time
                    MenuItem("$status · ${row.channelName}\n${hit.p.title}" + if (onNow) "\n$time" else "",
                        Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                            .onPreviewKeyEvent { event ->
                                if (index == 0 && event.key == Key.DirectionUp) {
                                    if (event.type == KeyEventType.KeyDown) field.requestFocus()
                                    true
                                } else false
                            }) {
                        // The clock can cross either boundary between rendering and pressing OK.
                        if (hit.p.stop <= System.currentTimeMillis()) vm.refreshGuideSearch() else onPick(hit)
                    }
                }
            }
        }
    }
}
