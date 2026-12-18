package org.imdtv.iptvtv.ui.sports

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.Sport
import org.imdtv.iptvtv.ui.ContextMenu
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class SportsHomeMode { MY_SPORT, LIVE, ALL, TV_NOW }

private enum class SportsManagementMenu { MAIN, SORT, DAY, COMPETITION }

/** One entry in the navigation row; filters and management live in modal menus. */
@Composable
internal fun SportsManagement(vm: SportsViewModel, settings: AppSettings, sport: Sport,
    sportFilter: Sport?, selected: Boolean, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf<SportsManagementMenu?>(null) }
    var restoreFocus by remember { mutableStateOf(false) }
    val button = remember { FocusRequester() }
    val offset by vm.dayOffset.collectAsState()
    val league by vm.leagueFilter.collectAsState()
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    fun close() { menu = null; restoreFocus = true }
    fun openPage(page: SportsPage) { vm.page.value = page; close() }
    fun showGames() {
        vm.page.value = SportsPage.GAMES
        if (vm.homeMode.value == SportsHomeMode.TV_NOW) vm.homeMode.value = SportsHomeMode.ALL
    }
    LaunchedEffect(menu, restoreFocus) {
        if (menu == null && restoreFocus) {
            withFrameNanos { }
            runCatching { button.requestFocus() }
            restoreFocus = false
        }
    }
    Pill(stringResource(R.string.sports_management), modifier.focusRequester(button), selected, small = true) {
        menu = SportsManagementMenu.MAIN
    }
    when (menu) {
        SportsManagementMenu.MAIN -> ContextMenu(stringResource(R.string.sports_management), listOf(
            stringResource(if (sport == Sport.TENNIS) R.string.sports_fav_players else R.string.sports_fav_teams) to { openPage(SportsPage.TEAMS) },
            stringResource(R.string.sports_followed_leagues) to { openPage(SportsPage.LEAGUES) },
            stringResource(R.string.sports_sort_rows) to { menu = SportsManagementMenu.SORT },
            stringResource(R.string.sports_matchday) to { menu = SportsManagementMenu.DAY },
            stringResource(R.string.sports_competition_filter) to { menu = SportsManagementMenu.COMPETITION },
            stringResource(R.string.sports_settings) to { openPage(SportsPage.SETTINGS) }
        ), onDismiss = { close() })
        SportsManagementMenu.SORT -> SportsRowOrderDialog(vm, settings) { menu = SportsManagementMenu.MAIN }
        SportsManagementMenu.DAY -> {
            val days = (-1..5).toList()
            ContextMenu(stringResource(R.string.sports_matchday), days.map { day ->
                val label = when (day) {
                    -1 -> stringResource(R.string.sports_yesterday)
                    0 -> stringResource(R.string.sports_today)
                    1 -> stringResource(R.string.sports_tomorrow)
                    else -> LocalDate.now().plusDays(day.toLong()).format(DateTimeFormatter.ofPattern("EEE dd.MM", locale))
                }
                label to { vm.dayOffset.value = day; showGames(); close() }
            }, focusIndex = days.indexOf(offset).coerceAtLeast(0), onDismiss = { menu = SportsManagementMenu.MAIN })
        }
        SportsManagementMenu.COMPETITION -> {
            // Opt-in leagues (BiH, HNL and 3. Liga included) remain available here.
            val competitions = LEAGUES.filter { sportFilter == null || it.sport == sportFilter }
            ContextMenu(stringResource(R.string.sports_competition_filter),
                listOf(stringResource(R.string.sports_all_competitions) to {
                    vm.leagueFilter.value = null; showGames(); close()
                }) + competitions.map { competition ->
                    competitionName(competition) to { vm.leagueFilter.value = competition.id; showGames(); close() }
                }, focusIndex = (competitions.indexOfFirst { it.id == league } + 1).coerceAtLeast(0),
                onDismiss = { menu = SportsManagementMenu.MAIN })
        }
        null -> Unit
    }
}
