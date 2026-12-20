package org.imdtv.iptvtv.data.sports

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate

internal fun usesOpenLiga(l: League) = l.id == "soccer/ger.3"

class SportsRepository(private val espn: EspnClient, private val openLiga: OpenLigaDbClient, private val goal: GoalApiClient = GoalApiClient.disabled(), private val euroLeague: EuroLeagueClient? = null, private val balkanBasketball: BalkanBasketballClient? = null, private val sportingEvents: SportingEventsClient? = null) {
    private suspend fun <T> optional(block: suspend () -> T): T? = try { block() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    suspend fun day(leagues: List<League>, date: LocalDate, cacheOnly: Boolean = false): Fetched<List<Game>>? = coroutineScope {
        val sourceLeagues = leagues.filter { it.fixtureSlug == null }
        val original = sourceLeagues.filterNot { usesOpenLiga(it) || usesGoal(it) || usesEuroLeague(it) || usesBalkanBasketball(it) }
        val requested = sourceLeagues.any(::usesOpenLiga)
        val a = async { if (original.isEmpty()) null else espn.day(original, date, cacheOnly) }
        val b = async { if (requested) optional { openLiga.day(date, cacheOnly) } else null }
        val goals = sourceLeagues.filter(::usesGoal).map { l -> async { optional { goal.day(l, date, cacheOnly) } } }
        val el = sourceLeagues.filter(::usesEuroLeague).map { l -> async { optional { requireNotNull(euroLeague).day(date, cacheOnly, l) } } }
        val bb = sourceLeagues.filter(::usesBalkanBasketball).map { l -> async { optional { requireNotNull(balkanBasketball).day(l, date.toString(), cacheOnly) } } }
        val calendars = leagues.filter { it.fixtureSlug != null }.map { l -> async { optional { requireNotNull(sportingEvents).day(l, date, cacheOnly) } } }
        val parts = listOfNotNull(a.await(), b.await()) + el.awaitAll().filterNotNull() + goals.awaitAll().filterNotNull() + bb.awaitAll().filterNotNull() + calendars.awaitAll().filterNotNull()
        if (parts.isEmpty()) null else Fetched(parts.flatMap { it.value }.map(::colored), parts.minOf { it.updatedAt },
            parts.any { it.stale } || parts.size < (if (original.isEmpty()) 0 else 1) + (if (requested) 1 else 0) + goals.size + el.size + bb.size + calendars.size)
    }
    fun dayProgress(leagues: List<League>, date: LocalDate, cacheOnly: Boolean = false) = kotlinx.coroutines.flow.channelFlow {
        val results = kotlinx.coroutines.channels.Channel<List<Game>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val jobs = leagues.map { league -> launch {
            try { day(listOf(league), date, cacheOnly)?.let { results.send(it.value) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
        } }
        launch { jobs.forEach { it.join() }; results.close() }
        val accumulated = linkedMapOf<String, Game>()
        for (part in results) {
            part.forEach { accumulated[it.id] = it }
            send(accumulated.values.toList())
        }
    }
    private fun colored(g: Game) = g.copy(home = TeamColors.resolve(g.league.sport, g.home), away = TeamColors.resolve(g.league.sport, g.away))
    suspend fun match(g: Game): Fetched<Match> {
        val f = sourceMatch(g)
        return f.copy(value = f.value.copy(game = f.value.game?.let(::colored), teams = f.value.teams.map { it.copy(side = TeamColors.resolve(g.league.sport, it.side)) }))
    }
    private suspend fun sourceMatch(g: Game) = if (g.league.fixtureSlug != null) {
        val date = java.time.Instant.ofEpochMilli(g.start).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        sportingEvents?.day(g.league, date)?.let { f ->
            Fetched(Match(f.value.find { it.id == g.id } ?: g, emptyList(), emptyList(), g.schedule?.location), f.updatedAt, f.stale)
        } ?: Fetched(Match(g, emptyList(), emptyList(), g.schedule?.location), 0L, true)
    } else if (usesBalkanBasketball(g.league)) requireNotNull(balkanBasketball).match(g) else if (usesEuroLeague(g.league)) requireNotNull(euroLeague).match(g) else if (usesOpenLiga(g.league)) openLiga.match(g) else if (usesGoal(g.league)) goal.match(g) else espn.match(g)
    suspend fun standings(l: League): Fetched<List<Table>> {
        val f = sourceStandings(l)
        return f.copy(value = f.value.map { table -> table.copy(rows = table.rows.map { it.copy(team = TeamColors.resolve(l.sport, it.team)) }) })
    }
    private suspend fun sourceStandings(l: League) = if (l.fixtureSlug != null) Fetched(emptyList<Table>(), System.currentTimeMillis(), false) else if (usesBalkanBasketball(l)) requireNotNull(balkanBasketball).standings(l) else if (usesEuroLeague(l)) requireNotNull(euroLeague).standings(l) else if (usesOpenLiga(l)) openLiga.standings() else if (usesGoal(l)) goal.standings(l) else espn.standings(l)
    suspend fun teams(l: League): List<Side> = sourceTeams(l).map { TeamColors.resolve(l.sport, it) }
    private suspend fun sourceTeams(l: League) = if (l.fixtureSlug != null) emptyList() else if (usesBalkanBasketball(l)) requireNotNull(balkanBasketball).teams(l) else if (usesEuroLeague(l)) requireNotNull(euroLeague).teams(l) else if (usesOpenLiga(l)) openLiga.teams() else if (usesGoal(l)) goal.teams(l) else espn.teams(l)
    fun supportsLineups(l: League) = l.fixtureSlug == null && !usesBalkanBasketball(l) && !usesEuroLeague(l) && l.sport != Sport.TENNIS && !l.sdb && !usesOpenLiga(l) && !usesGoal(l)
    suspend fun lineups(g: Game): Boolean? = if (!supportsLineups(g.league)) null else
        optional { espn.match(g).value.teams.any { it.starters.isNotEmpty() } }
    suspend fun form(l: League, teams: Set<String>): Map<String, String> = coroutineScope {
        if (l.fixtureSlug != null) return@coroutineScope emptyMap()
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
