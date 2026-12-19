package org.imdtv.iptvtv.ui.home

import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.League
import org.imdtv.iptvtv.data.sports.fetchDaily

internal object HomeSportsFilter {
    fun leagues(selected: Set<String>, followedLeagues: Set<String>): List<League> =
        LEAGUES.filter { (selected.isEmpty() || it.sport.key in selected) && it.fetchDaily(followedLeagues) }

    fun games(candidates: List<Game>, leagues: List<League>): List<Game> {
        val allowed = leagues.map { it.id }.toSet()
        return candidates.filter { it.league.id in allowed && (it.state == GameState.IN || it.state == GameState.PRE) }
            .sortedWith(compareBy<Game> { it.state != GameState.IN }.thenBy { it.start }).take(12)
    }
}
