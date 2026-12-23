package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.favouriteName
import org.imdtv.iptvtv.data.sports.favouriteTeamKey
import org.imdtv.iptvtv.ui.theme.LocalTheme

@Composable
internal fun SportsRowOrderDialog(vm: SportsViewModel, settings: AppSettings, onDismiss: () -> Unit) {
    org.imdtv.iptvtv.ui.TrackModalPrompt()
    val colors = LocalTheme.current.colors
    var rows by remember { mutableStateOf(vm.personalizedRowKeys(settings)) }
    val focus = remember(rows.toSet()) { rows.associateWith { FocusRequester() to FocusRequester() } }
    val close = remember { FocusRequester() }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun move(key: String, delta: Int, target: FocusRequester) {
        val from = rows.indexOf(key)
        val to = from + delta
        if (from < 0 || to !in rows.indices) return
        rows = rows.toMutableList().apply { add(to, removeAt(from)) }
        vm.moveSportsRow(key, delta)
        scope.launch {
            scroll.scrollToItem(to)
            withFrameNanos { }
            runCatching { target.requestFocus() }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(720.dp).heightIn(max = 440.dp).panel().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.sports_sort_rows), color = colors.text, fontSize = 20.sp)
            Text(stringResource(R.string.sports_sort_rows_hint), color = colors.muted, fontSize = 12.sp)
            if (rows.isEmpty()) Text(stringResource(R.string.sports_sort_rows_empty), color = colors.muted, fontSize = 13.sp)
            else LazyColumn(Modifier.weight(1f, fill = false), state = scroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(rows, key = { _, key -> key }) { _, key ->
                    val league = LEAGUES.find { it.id == key.removePrefix("league:") }
                    val title = if (key.startsWith("team:")) settings.sportsTeams.find { favouriteTeamKey(it) == key.removePrefix("team:") }
                        ?.let(::favouriteName).orEmpty() else league?.let { competitionName(it) }.orEmpty()
                    val request = focus.getValue(key)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(title, color = colors.text, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Pill(stringResource(R.string.sports_move_up), Modifier.focusRequester(request.first), small = true) { move(key, -1, request.first) }
                        Pill(stringResource(R.string.sports_move_down), Modifier.focusRequester(request.second), small = true) { move(key, 1, request.second) }
                    }
                }
            }
            Pill(stringResource(R.string.sports_done), Modifier.focusRequester(close)) { onDismiss() }
        }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { (rows.firstOrNull()?.let { focus[it]?.first } ?: close).requestFocus() }
        }
    }
}
