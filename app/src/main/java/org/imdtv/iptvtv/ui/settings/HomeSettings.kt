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
    ChoiceRow(stringResource(R.string.set_home_header_size), stringResource(R.string.set_home_header_help),
        org.imdtv.iptvtv.data.settings.HomeHeaderSize.entries, settings.homeHeaderSize,
        { stringResource(it.labelRes) }, first, default = org.imdtv.iptvtv.data.settings.HomeHeaderSize.STANDARD,
        onPick = { size -> vm.update { it.copy(homeHeaderSize = size) } })
    ChoiceRow(stringResource(R.string.set_home_resume_size), stringResource(R.string.set_home_resume_help),
        org.imdtv.iptvtv.data.settings.HomeResumePosterSize.entries, settings.homeResumePosterSize,
        { stringResource(it.labelRes) }, default = org.imdtv.iptvtv.data.settings.HomeResumePosterSize.STANDARD,
        onPick = { size -> vm.update { it.copy(homeResumePosterSize = size) } })
    SwitchRow(stringResource(R.string.set_home_platforms), stringResource(R.string.set_home_platforms_help), settings.showHomePlatforms) { vm.update { it.copy(showHomePlatforms = !it.showHomePlatforms) } }
    SettingsSection(R.string.set_home_type)
    ChoiceRow(stringResource(R.string.set_home_type), stringResource(R.string.set_home_type_help),
        HomeContentType.entries, settings.homeContentType, { stringResource(when (it) {
            HomeContentType.BOTH -> R.string.set_home_both
            HomeContentType.MOVIES_ONLY -> R.string.set_home_movies
            HomeContentType.SERIES_ONLY -> R.string.set_home_series
        }) }, default = HomeContentType.BOTH, onPick = vm::setHomeContentType)
    HomeGenre.entries.forEach { genre ->
        SwitchRow(stringResource(genre.labelRes), stringResource(R.string.set_home_genres_help), genre.name in settings.homeGenres) {
            vm.toggleHomeGenre(genre.name)
        }
    }
    SettingRow(stringResource(R.string.set_home_reset), stringResource(R.string.set_home_genres_help), null) { vm.resetHomeGenres() }
    SettingsSection(R.string.home_live_sports)
    Sport.entries.forEach { sport ->
        SwitchRow(sportName(sport), stringResource(R.string.set_home_sports_help), sport.key in settings.homeSports) {
            vm.toggleHomeSport(sport.key)
        }
    }
    SettingRow(stringResource(R.string.set_home_sports_reset), stringResource(R.string.set_home_sports_help), null) { vm.resetHomeSports() }
}
