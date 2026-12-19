package org.imdtv.iptvtv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
}
