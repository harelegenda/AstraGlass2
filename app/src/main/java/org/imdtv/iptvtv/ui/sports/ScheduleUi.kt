package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.dayDate
import org.imdtv.iptvtv.ui.theme.LocalTheme

@Composable
internal fun scheduleStatus(g: Game): String = when {
    g.schedule?.cancelled == true -> stringResource(R.string.sports_event_cancelled)
    g.schedule?.postponed == true -> stringResource(R.string.sports_event_postponed)
    g.state == GameState.POST -> stringResource(R.string.sports_event_past)
    !g.timed -> stringResource(R.string.sports_time_tbc)
    else -> stringResource(R.string.sports_schedule_only)
}

@Composable
internal fun ScheduleCardLines(g: Game, fg: Color) {
    val event = g.schedule ?: return
    Text(event.title, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (event.location.isNotBlank()) Text(event.location, color = fg, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(dayDate(g.start) + if (g.timed) " · " + clockTime(g.start) else "", color = fg, fontSize = 9.sp, maxLines = 1)
    Text(scheduleStatus(g), color = fg, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(stringResource(R.string.sports_source_attribution, "sporting-events.org"), color = fg, fontSize = 8.sp, maxLines = 1)
}

/** The same calendar content in the hero, preview and detail page. No session/results assumptions. */
@Composable
internal fun ScheduleSummary(g: Game, modifier: Modifier = Modifier, full: Boolean = false, tv: OnTv? = null) {
    val event = g.schedule ?: return
    val colors = LocalTheme.current.colors
    val uri = LocalUriHandler.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (full) 8.dp else 3.dp)) {
        Text(event.title, color = colors.text, fontSize = if (full) 22.sp else 17.sp,
            fontWeight = FontWeight.Bold, maxLines = if (full) 4 else 1, overflow = TextOverflow.Ellipsis)
        Text(dayDate(g.start) + " · " + if (g.timed) clockTime(g.start) else stringResource(R.string.sports_time_tbc),
            color = colors.text, fontSize = 12.sp)
        Text(stringResource(R.string.sports_schedule_only) + if (g.state == GameState.POST || event.cancelled || event.postponed)
            " · " + scheduleStatus(g) else "", color = colors.muted, fontSize = 11.sp)
        if (event.location.isNotBlank()) Text(event.location, color = colors.text, fontSize = 12.sp, maxLines = if (full) 3 else 1, overflow = TextOverflow.Ellipsis)
        val channel = tv?.ch?.name ?: g.broadcasts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        if (channel != null) Text(stringResource(R.string.sports_on_channel, channel), color = colors.accent,
            fontSize = 11.sp, maxLines = if (full) 3 else 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(colors.cell).padding(horizontal = 5.dp, vertical = 2.dp))
        if (full) {
            Text(stringResource(R.string.sports_participants), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(event.participants.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                ?: stringResource(R.string.sports_no_participants), color = colors.muted, fontSize = 13.sp)
            FocusBox({ runCatching { uri.openUri(event.sourceUrl) } }) { focused ->
                Text(stringResource(R.string.sports_source_attribution, "sporting-events.org"),
                    color = if (focused) colors.accent else colors.muted, fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp))
            }
        } else Text(stringResource(R.string.sports_source_attribution, "sporting-events.org"), color = colors.muted, fontSize = 9.sp)
    }
}

@Composable
internal fun SchedulePanel(g: Game, modifier: Modifier = Modifier) {
    ScheduleSummary(g, modifier.panel().verticalScroll(rememberScrollState()).padding(18.dp), full = true)
}
