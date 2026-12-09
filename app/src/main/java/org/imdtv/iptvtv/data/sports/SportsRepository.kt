package org.imdtv.iptvtv.data.sports

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate

internal fun usesOpenLiga(l: League) = l.id == "soccer/ger.3"

class SportsRepository(private val espn: EspnClient, private val openLiga: OpenLigaDbClient, private val goal: GoalApiClient = GoalApiClient.disabled(), private val euroLeague: EuroLeagueClient? = null, private val balkanBasketball: BalkanBasketballClient? = null) {
    private suspend fun <T> optional(block: suspend () -> T): T? = try { block() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    suspend fun day(leagues: List<League>, date: LocalDate, cacheOnly: Boolean = false): Fetched<List<Game>>? = coroutineScope {
        val original = leagues.filterNot { usesOpenLiga(it) || usesGoal(it) || usesEuroLeague(it) || usesBalkanBasketball(it) }
        val requested = leagues.any(::usesOpenLiga)
        val a = async { if (original.isEmpty()) null else espn.day(original, date, cacheOnly) }
        val b = async { if (requested) optional { openLiga.day(date, cacheOnly) } else null }
        val goals = leagues.filter(::usesGoal).map { l -> async { optional { goal.day(l, date, cacheOnly) } } }
        val el = leagues.filter(::usesEuroLeague).map { l -> async { optional { requireNotNull(euroLeague).day(date, cacheOnly, l) } } }
        val bb = leagues.filter(::usesBalkanBasketball).map { l -> async { optional { requireNotNull(balkanBasketball).day(l, date.toString(), cacheOnly) } } }
        val parts = listOfNotNull(a.await(), b.await()) + el.awaitAll().filterNotNull() + goals.awaitAll().filterNotNull() + bb.awaitAll().filterNotNull()
        if (parts.isEmpty()) null else Fetched(parts.flatMap { it.value }, parts.minOf { it.updatedAt },
            parts.any { it.stale } || parts.size < (if (original.isEmpty()) 0 else 1) + (if (requested) 1 else 0) + goals.size + el.size + bb.size)
    }
    suspend fun match(g: Game) = if (usesBalkanBasketball(g.league)) requireNotNull(balkanBasketball).match(g) else if (usesEuroLeague(g.league)) requireNotNull(euroLeague).match(g) else if (usesOpenLiga(g.league)) openLiga.match(g) else if (usesGoal(g.league)) goal.match(g) else espn.match(g)
    suspend fun standings(l: League) = if (usesBalkanBasketball(l)) requireNotNull(balkanBasketball).standings(l) else if (usesEuroLeague(l)) requireNotNull(euroLeague).standings(l) else if (usesOpenLiga(l)) openLiga.standings() else if (usesGoal(l)) goal.standings(l) else espn.standings(l)
    suspend fun teams(l: League) = if (usesBalkanBasketball(l)) requireNotNull(balkanBasketball).teams(l) else if (usesEuroLeague(l)) requireNotNull(euroLeague).teams(l) else if (usesOpenLiga(l)) openLiga.teams() else if (usesGoal(l)) goal.teams(l) else espn.teams(l)
    fun supportsLineups(l: League) = !usesBalkanBasketball(l) && !usesEuroLeague(l) && l.sport != Sport.TENNIS && !l.sdb && !usesOpenLiga(l) && !usesGoal(l)
    suspend fun lineups(g: Game): Boolean? = if (!supportsLineups(g.league)) null else
        optional { espn.match(g).value.teams.any { it.starters.isNotEmpty() } }
    suspend fun form(l: League, teams: Set<String>): Map<String, String> = coroutineScope {
        if (usesBalkanBasketball(l)) return@coroutineScope requireNotNull(balkanBasketball).form(l, teams)
        if (usesEuroLeague(l)) return@coroutineScope requireNotNull(euroLeague).form(teams, l)
        if (usesOpenLiga(l)) return@coroutineScope openLiga.form(teams)
        if (usesGoal(l)) return@coroutineScope goal.form(l, teams)
        val found = LinkedHashMap<String, String>()
        for (week in 0 until 4) {
            (week * 7 until week * 7 + 7).map { d -> async {
                optional { espn.day(listOf(l), LocalDate.now().minusDays(d.toLong()))?.value }.orEmpty()
            } }.awaitAll().flatten().filter { it.state == GameState.POST }.sortedByDescending { it.start }
                .flatMap { listOf(it.home, it.away) }.filter { !it.form.isNullOrEmpty() && it.id !in found }
                .forEach { found.putIfAbsent(it.id, it.form!!.take(5).reversed()) }
            if (found.keys.containsAll(teams)) break
        }
        found
    }
    suspend fun driverTeams() = espn.driverTeams()
}
