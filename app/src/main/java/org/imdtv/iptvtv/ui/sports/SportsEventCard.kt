package org.imdtv.iptvtv.ui.sports

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.data.sports.*
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.theme.LocalTheme
import java.time.LocalDate

@Composable
internal fun SportsEventCard(g: Game, favTeams: Set<String>, modifier: Modifier = Modifier, day: LocalDate? = null,
    width: Dp = 206.dp, onFocused: () -> Unit = {}, tv: OnTv? = null, hideScores: Boolean = false, strip: List<String> = emptyList(), onClick: () -> Unit) {
    val game = if (hideScores) g.spoilerFree() else g
    FocusBox(onClick, modifier, onFocused, showFocusBorder = false) { focused ->
        val colors = LocalTheme.current.colors
        val fg = colors.text
        val scale by animateFloatAsState(if (focused) 1.025f else 1f, tween(140), label = "sportsCardFocus")
        Row(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .width(width).height(if (game.schedule != null) 100.dp else 72.dp).clip(RoundedCornerShape(12.dp))
            .background(colors.panel)
            .background(if (focused) colors.focus.copy(alpha = .12f) else Color.Transparent)
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.focusBorder else colors.outline, RoundedCornerShape(12.dp))
            .padding(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (game.schedule != null) ScheduleCardLines(game, fg)
                else if (game.race != null) RaceCardLines(game, fg)
                else for (side in listOf(game.home, game.away)) {
                    val teamFg = teamInk(teamBand(side, colors.cell, colors.accent))
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp))
                        .background(teamBand(side, colors.cell, colors.accent))
                        .background(if (focused) colors.focus.copy(alpha = .12f) else Color.Transparent)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Badge(side.logo, 18.dp)
                        Text(side.short, fontSize = 11.sp, color = teamFg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp).weight(1f))
                        if (teamKey(game.league.sport, side.id) in favTeams) Text("★", fontSize = 10.sp, color = colors.accent)
                        if (game.state != GameState.PRE && side.score != null) Text(side.score, style = SportsScoreStyle,
                            fontSize = 14.sp, fontWeight = FontWeight.Bold, color = teamFg, modifier = Modifier.padding(start = 5.dp))
                    }
                }
            }
            Column(Modifier.padding(start = 5.dp).width(56.dp), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                SportsStatusBadge(game, tv)
                Text(status(game, day), fontSize = 9.sp, color = colors.muted, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                val channel = tv?.ch?.displayName(strip) ?: game.broadcasts.firstOrNull()
                if (channel != null) Text(channel, fontSize = 8.sp, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(colors.cell.copy(alpha = .3f)).padding(horizontal = 3.dp))
            }
        }
    }
}
