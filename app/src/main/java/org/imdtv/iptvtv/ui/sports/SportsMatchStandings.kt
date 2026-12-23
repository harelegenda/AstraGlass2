package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.ui.theme.LocalTheme

/** Keeps match composition, channel assignments and its navigation stack intact beneath the table. */
@Composable
internal fun MatchStandingsDialog(vm: SportsViewModel, game: Game, onDismiss: () -> Unit) {
    if (game.league.fixtureSlug != null || !game.league.table) return
    org.imdtv.iptvtv.ui.TrackModalPrompt()
    val settings by vm.settings.collectAsState()
    val colors = LocalTheme.current.colors
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().sportsBackground()) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Pill(stringResource(R.string.sports_back_to_match)) { onDismiss() }
                Text(stringResource(R.string.sports_table_match_teams, game.home.short, game.away.short),
                    color = colors.accent, fontSize = 13.sp)
            }
            StandingsPage(vm, settings, game.league.sport, initialLeague = game.league,
                highlightTeams = setOf(game.home.id, game.away.id), top = 62.dp)
        }
    }
}
