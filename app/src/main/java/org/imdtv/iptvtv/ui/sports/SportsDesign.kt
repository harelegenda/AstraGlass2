package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.sports.BroadcastState
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.Side
import org.imdtv.iptvtv.ui.theme.LocalTheme

internal val SportsScoreStyle = TextStyle(fontFeatureSettings = "tnum")
private val replayWords = Regex("\\b(replay|repeat|rerun|wiederholung|wdh|reprise|rediffusion|repriza|snimak|repetición|repeticao|repetição|retransmissão|replica|tekrar|herhaling|powtórka|reluare|rishfaqje|ritransmetim|επανάληψη|repris)\\b", RegexOption.IGNORE_CASE)

internal fun isReplayProgramme(p: org.imdtv.iptvtv.data.repo.GuideProgramme): Boolean =
    replayWords.containsMatchIn(listOfNotNull(p.title, p.subTitle).joinToString(" "))

/** EPG timing is evidence of a transmission, never evidence of a live contest. */
internal fun broadcastState(g: Game?, tv: OnTv?, now: Long): BroadcastState {
    val started = tv != null && tv.p.start <= now
    val replay = started && (isReplayProgramme(tv!!.p) ||
        g?.schedule == null && g?.state == GameState.POST && g.stateConfirmed && tv.p.start >= org.imdtv.iptvtv.data.sports.usualEnd(g))
    return when {
        replay -> BroadcastState.REPLAY
        g?.schedule == null && g?.state == GameState.IN && g.stateConfirmed -> BroadcastState.LIVE
        tv?.liveAt(now) == true -> BroadcastState.ON_AIR
        g?.schedule == null && g?.state == GameState.POST && g.stateConfirmed -> BroadcastState.FINAL
        started && tv!!.p.stop <= now -> BroadcastState.AIRED
        else -> BroadcastState.SCHEDULED
    }
}

/** Brand colors are content; mix them into the selected theme's cell surface. */
internal fun teamBand(side: Side, cell: Color, accent: Color): Color {
    val brand = side.color?.removePrefix("#")?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }
        ?.toLongOrNull(16)?.let { Color((it or 0xFF000000).toInt()) } ?: accent
    return lerp(cell, brand, .52f)
}

/** Black/white guarantees readable text on the actual mixed team surface. */
internal fun teamInk(background: Color): Color =
    if (background.luminance() > .179f) Color.Black else Color.White

/** Semantic red/blue hues retain the active theme accent's brightness and saturation. */
private fun statusTint(accent: Color, live: Boolean): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((accent.red * 255).toInt(), (accent.green * 255).toInt(), (accent.blue * 255).toInt(), hsv)
    hsv[0] = if (live) 0f else 210f
    hsv[1] = hsv[1].coerceIn(.65f, .85f)
    hsv[2] = hsv[2].coerceAtLeast(.8f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

@Composable
internal fun SportsStatusBadge(g: Game, tv: OnTv? = null, focused: Boolean = false) {
    val now by produceState(System.currentTimeMillis(), g.id, tv) {
        while (true) { value = System.currentTimeMillis(); delay(30_000) }
    }
    val state = broadcastState(g, tv, now)
    SportsBroadcastBadge(state, focused)
}

@Composable
internal fun SportsBroadcastBadge(state: BroadcastState, focused: Boolean = false) {
    val colors = LocalTheme.current.colors
    if (state == BroadcastState.SCHEDULED) return
    val label = stringResource(when (state) {
        BroadcastState.LIVE -> R.string.sports_status_live
        BroadcastState.ON_AIR -> R.string.sports_status_on_air
        BroadcastState.REPLAY -> R.string.sports_status_replay
        BroadcastState.FINAL -> R.string.sports_status_final
        else -> R.string.sports_status_aired
    })
    val tint = when (state) {
        BroadcastState.LIVE -> statusTint(colors.accent, true)
        BroadcastState.ON_AIR -> statusTint(colors.accent, false)
        else -> colors.muted
    }
    Text(label, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        color = if (focused) colors.onFocus else tint,
        modifier = Modifier.clip(RoundedCornerShape(5.dp))
            .background(if (focused) colors.focus else tint.copy(alpha = .14f))
            .padding(horizontal = 5.dp, vertical = 2.dp))
}
