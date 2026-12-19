package org.imdtv.iptvtv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.data.sports.Sport
import org.imdtv.iptvtv.ui.sports.sportName
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.settings.HomeContentType
import org.imdtv.iptvtv.ui.home.HomeGenre

@Composable
fun HomeSettingsRows(vm: SettingsViewModel, first: Modifier) {
    val settings by vm.settings.collectAsState()
    ChoiceRow(stringResource(R.string.set_home_type), stringResource(R.string.set_home_type_help),
        HomeContentType.entries, settings.homeContentType, { stringResource(when (it) {
            HomeContentType.BOTH -> R.string.set_home_both
            HomeContentType.MOVIES_ONLY -> R.string.set_home_movies
            HomeContentType.SERIES_ONLY -> R.string.set_home_series
        }) }, first, default = HomeContentType.BOTH, onPick = vm::setHomeContentType)
    HomeGenre.entries.forEach { genre ->
        SwitchRow(stringResource(genre.labelRes), stringResource(R.string.set_home_genres_help), genre.name in settings.homeGenres) {
            vm.toggleHomeGenre(genre.name)
        }
    }
    SettingRow(stringResource(R.string.set_home_reset), stringResource(R.string.set_home_genres_help), null) { vm.resetHomeGenres() }
    Text(stringResource(R.string.home_live_sports), color = LocalTheme.current.colors.text,
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
    Sport.entries.forEach { sport ->
        SwitchRow(sportName(sport), stringResource(R.string.set_home_sports_help), sport.key in settings.homeSports) {
            vm.toggleHomeSport(sport.key)
        }
    }
    SettingRow(stringResource(R.string.set_home_sports_reset), stringResource(R.string.set_home_sports_help), null) { vm.resetHomeSports() }
}
