package org.imdtv.iptvtv.data.sports

import android.app.Application
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OpenLigaDbTest {
    private fun json(s: String) = Json.parseToJsonElement(s)
    private val league = leagueById("soccer/ger.3")!!
    private fun temp() = kotlin.io.path.createTempDirectory("oldb").toFile()
    private val date = LocalDate.of(2030, 8, 10)
    private val time = Instant.parse("2030-08-10T14:30:00Z").toEpochMilli()
    private val metadata = """[{"leagueShortcut":"bl3","leagueSeason":"2031"},{"leagueShortcut":"bl3","leagueSeason":"2030"},{"leagueShortcut":"bl3","leagueSeason":"2029"},{"leagueShortcut":"bl2","leagueSeason":"2030"}]"""
    private fun matches(finished: Boolean = false, iso: String = "2030-08-10T14:00:00Z") = """[{
      "matchID":42,"matchDateTimeUTC":"$iso","matchIsFinished":$finished,"group":{"groupOrderID":1},
      "team1":{"teamId":1,"teamName":"Home","shortName":"H","teamIconUrl":"https://example.org/h.png"},
      "team2":{"teamId":2,"teamName":"Away"},"location":{"locationStadium":"Ground"},
      "matchResults":[{"resultTypeKind":"After90Minutes","pointsTeam1":2,"pointsTeam2":1},
      {"resultTypeKind":"HalfTime","pointsTeam1":1,"pointsTeam2":0}]}]"""
    private val table = """[{"teamInfoId":1,"teamId":1,"teamName":"Home","points":12,"matches":6,"won":3,"draw":3,"lost":0,"goals":9,"opponentGoals":4,"goalDiff":5}]"""
    private fun client(server: MockWebServer, dir: File, clock: () -> Long = { time }) = OpenLigaDbClient(
        File(dir, "cache"), File(dir, "rate.json"), clock, { ZoneOffset.UTC }, server.url("/").toString().trimEnd('/'))
    @Test fun seasonCandidatesComeFromMetadataAndIgnoreFutureAndOtherLeagues() {
        assertEquals(listOf(2030, 2029), openLigaSeasonCandidates(json(metadata), date))
    }
    @Test fun semanticResultWinsRegardlessOfArrayOrderAndIdsAreSafe() {
        val game = parseOpenLigaGames(json(matches(true)), league, time).single()
        assertEquals("2", game.home.score); assertEquals("1", game.away.score)
        assertEquals("oldb-42", game.id); assertEquals("oldb-1", game.home.id)
        assertEquals(Instant.parse("2030-08-10T14:00:00Z").toEpochMilli(), game.start)
        assertEquals(GameState.POST, game.state)
        assertEquals("soccer:oldb-1", favouriteTeamKey(favouriteKey(Sport.FOOTBALL, game.home.id, "Home")))
        assertTrue(game.has("soccer:oldb-1")); assertFalse(game.has("soccer:1"))
        assertEquals("https://example.org/h.png", game.home.logo)
        // Event lists may lag behind: the semantic result remains authoritative.
        val partialEvents = json(matches()).jsonArray.first().jsonObject.toMutableMap()
        partialEvents["goals"] = json("[{\"scoreTeam1\":1,\"scoreTeam2\":0}]")
        assertEquals("2", parseOpenLigaGames(JsonArray(listOf(JsonObject(partialEvents))), league, time).single().home.score)
    }
    @Test fun liveHasNoInventedMinuteAndKickoffAloneIsNotLive() {
        assertEquals("LIVE", parseOpenLigaGames(json(matches()), league, time).single().detail)
        assertEquals(GameState.IN, parseOpenLigaGames(json(matches()), league, time).single().state)
        val empty = json(matches()).jsonArray.first().jsonObject.toMutableMap()
        empty["matchResults"] = JsonArray(emptyList())
        assertEquals(GameState.PRE, parseOpenLigaGames(JsonArray(listOf(JsonObject(empty))), league, time).single().state)
        assertTrue(parseOpenLigaGames(json("[{\"matchID\":1}]"), league, time).isEmpty())
    }
    @Test fun tableUsesExactExistingColumns() {
        val row = parseOpenLigaTable(json(table)).single().rows.single()
        assertEquals(tableColumns(Sport.FOOTBALL).toSet(), row.stats.keys)
        assertEquals("9", row.stats["pointsFor"]); assertEquals("4", row.stats["pointsAgainst"])
        assertEquals("oldb-1", row.team.id); assertEquals(1, row.rank)
    }
    @Test fun rollingGatePersistsAndRejectsClockRollback() {
        var clock = time; val file = File(temp(), "rate.json")
        repeat(20) { OpenLigaRateGate(file) { clock }.reserve() }
        assertTrue(runCatching { OpenLigaRateGate(file) { clock }.reserve() }.isFailure)
        clock -= 1
        assertTrue(runCatching { OpenLigaRateGate(file) { clock }.reserve() }.isFailure)
        clock += 60_002
        OpenLigaRateGate(file) { clock }.reserve()
    }
    @Test fun ramDiskCacheStaleAndBackoffAreDurableAndBounded() = runBlocking {
        var clock = time; var calls = 0; val dir = temp()
        val cache = OpenLigaCache(dir) { clock }
        suspend fun read(c: OpenLigaCache, only: Boolean = false) = c.get("x", 1000, only) { calls++; json("[]") }
        read(cache); read(cache); read(OpenLigaCache(dir) { clock }); assertEquals(1, calls)
        assertTrue(read(cache, true).stale)
        clock += 1001
        var failures = 0
        suspend fun fail() = cache.get("x", 1000) { failures++; error("offline") }
        assertTrue(fail().stale); assertTrue(fail().stale); assertEquals(1, failures)
        clock += 300001; assertTrue(fail().stale); assertEquals(2, failures)
        assertEquals(1, dir.listFiles()!!.size)
        assertTrue(dir.listFiles()!!.single().name.matches(Regex("[0-9a-f]{64}\\.json")))
    }
    @Test fun cacheOnlyMissDoesNotBlockFirstFetch() = runBlocking {
        val cache = OpenLigaCache(temp()) { time }
        assertTrue(runCatching { cache.get("x", 1000, true) { error("network") } }.isFailure)
        assertFalse(cache.get("x", 1000) { json("[]") }.stale)
    }
    @Test fun concurrentDayCallsDeduplicateAndUnchangedRoundAvoidsFullDownload() = runBlocking {
        val server = MockWebServer(); server.start(); var clock = time
        try {
            server.enqueue(MockResponse().setBody(metadata)); server.enqueue(MockResponse().setBody(matches()))
            val c = client(server, temp()) { clock }
            coroutineScope { (1..15).map { async { c.day(date) } }.awaitAll() }
            assertEquals(2, server.requestCount)
            clock += 60001
            server.enqueue(MockResponse().setBody("\"changed\"")); server.enqueue(MockResponse().setBody(matches()))
            c.day(date); assertEquals(4, server.requestCount)
            clock += 60001; server.enqueue(MockResponse().setBody("\"changed\""))
            c.day(date); assertEquals(5, server.requestCount)
            clock += 60001; server.enqueue(MockResponse().setResponseCode(500))
            assertTrue(c.day(date).stale); assertTrue(c.day(date).stale); assertEquals(6, server.requestCount)
            clock += 300001
            server.enqueue(MockResponse().setBody("\"new change\"")); server.enqueue(MockResponse().setBody(matches()))
            assertFalse(c.day(date).stale); assertEquals(8, server.requestCount)
        } finally { server.shutdown() }
    }
    @Test fun seasonBeforeAnnouncedOpeningUsesPriorSeason() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody(metadata)); server.enqueue(MockResponse().setBody(matches(iso = "2030-09-01T14:00:00Z")))
            server.enqueue(MockResponse().setBody(matches(true)))
            client(server, temp()).day(date)
            val paths = (1..3).map { server.takeRequest().path }
            assertEquals("/getmatchdata/bl3/2029", paths.last())
        } finally { server.shutdown() }
    }
    @Test fun repositoryRoutesOnlyGer3AndDetailsFormNeverFetchMore() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody(metadata)); server.enqueue(MockResponse().setBody(matches(true)))
            val urls = java.util.Collections.synchronizedList(mutableListOf<String>())
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                urls += chain.request().url.toString()
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                    .body("{\"events\":[],\"children\":[]}".toResponseBody()).build()
            }.build()
            val c = client(server, temp())
            val repo = SportsRepository(EspnClient(http, Json, temp()), c)
            val games = repo.day(listOf(league), date)!!.value
            val match = repo.match(games.single())
            assertEquals("Ground", match.value.venue)
            assertEquals("W", repo.form(league, setOf("oldb-1"))["oldb-1"])
            assertNull(repo.lineups(games.single())); assertEquals(2, server.requestCount); assertTrue(urls.isEmpty())
            val others = LEAGUES.filterNot { it.id == league.id || usesGoal(it) }
            repo.day(others, date)
            assertEquals(others.size, urls.size); assertTrue(urls.none { "/ger.3/" in it })
            assertTrue(urls.any { "/ger.2/" in it }); assertTrue(urls.none { "/cro.1/" in it || "/bih.1/" in it })
            assertEquals(11, others.count { it.sport == Sport.FOOTBALL && it.region == Region.INTERNATIONAL })
            server.enqueue(MockResponse().setBody(table))
            assertEquals("12", repo.standings(league).value.single().rows.single().stats["points"])
        } finally { server.shutdown() }
    }
    @Test fun cachedGoalsMapScorersAndOwnGoalsWithoutRequests() = runBlocking {
        val raw=json(matches(true)).jsonArray.single().jsonObject
        val goals=json("""[
          {"goalID":3,"matchMinute":90,"scoreTeam1":2,"scoreTeam2":1,"scoringTeamId":2,"goalGetterName":"Own","isOwnGoal":true},
          {"goalID":1,"matchMinute":9,"scoreTeam1":1,"scoreTeam2":0,"goalGetterName":"First"},
          {"goalID":2,"matchMinute":12,"scoreTeam1":2,"scoreTeam2":0,"scoringTeamId":999,"goalGetterName":"Second"},
          {"goalID":1,"matchMinute":9,"scoreTeam1":1,"scoreTeam2":0,"goalGetterName":"First"},
          {"goalID":4,"matchMinute":91,"scoreTeam1":4,"scoreTeam2":2,"goalGetterName":"Unclear"}]
        """)
        val payload=JsonArray(listOf(JsonObject(raw+("goals" to goals)))).toString()
        val server=MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody(metadata)); server.enqueue(MockResponse().setBody(payload))
            val c=client(server,temp()); val g=c.day(date).value.single(); val m=c.match(g).value
            assertEquals(2,server.requestCount); assertEquals("Ground",m.venue); assertEquals("2",m.game!!.home.score)
            assertEquals(listOf("Unclear","Own","Second","First"),m.events.map { it.who.single() })
            assertEquals(listOf(null,"oldb-2","oldb-1","oldb-1"),m.events.map { it.teamId })
            assertEquals("90'",m.events[1].minute); assertTrue(m.events.all { it.kind == EventKind.GOAL })
        } finally { server.shutdown() }
    }
}
