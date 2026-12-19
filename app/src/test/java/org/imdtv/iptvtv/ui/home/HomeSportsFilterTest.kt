package org.imdtv.iptvtv.ui.home

import org.imdtv.iptvtv.data.sports.*
import org.junit.Assert.*
import org.junit.Test

class HomeSportsFilterTest {
    @Test fun allSportsIsDefaultAndExplicitSelectionKeepsCompetitionOptIns() {
        val defaults = HomeSportsFilter.leagues(emptySet(), emptySet())
        assertEquals(LEAGUES.filterNot { it.optIn }, defaults)
        val tennis = HomeSportsFilter.leagues(setOf("tennis"), emptySet())
        assertTrue(tennis.isNotEmpty())
        assertTrue(tennis.all { it.sport == Sport.TENNIS })
        val euro = LEAGUES.first { it.slug == "euroleague" }
        assertFalse(euro in HomeSportsFilter.leagues(setOf("basketball"), emptySet()))
        assertTrue(euro in HomeSportsFilter.leagues(setOf("basketball"), setOf(euro.id)))
        assertFalse(euro in HomeSportsFilter.leagues(setOf("tennis"), setOf(euro.id)))
    }

    @Test fun selectedSportsAreFilteredBeforeLimitWithLiveFirstAndNoUnrelatedFallback() {
        val soccer = LEAGUES.first { it.sport == Sport.FOOTBALL }
        val tennis = LEAGUES.first { it.sport == Sport.TENNIS }
        val side = Side("a", "Team", "Team", "T", null, null)
        fun game(id: String, league: League, state: GameState, start: Long) =
            Game(id, league, league.name, null, start, state, "", side, side, emptyList())
        val candidates = (1..15).map { game("soccer$it", soccer, GameState.IN, it.toLong()) } +
            (1..14).map { game("tennis$it", tennis, GameState.PRE, it.toLong()) } +
            game("live", tennis, GameState.IN, 100) + game("finished", tennis, GameState.POST, 0)
        val leagues = HomeSportsFilter.leagues(setOf("tennis"), emptySet())
        val selected = HomeSportsFilter.games(candidates, leagues)
        assertEquals(listOf("live") + (1..11).map { "tennis$it" }, selected.map { it.id })
        assertTrue(HomeSportsFilter.games(candidates.filter { it.league == soccer }, leagues).isEmpty())
    }
}
