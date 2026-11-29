package org.imdtv.iptvtv.data.sports

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25], application = android.app.Application::class)
class EuroLeagueTest {
    private fun tempDir(): File = File.createTempFile("euroleague", "cache").apply { check(delete()); check(mkdir()) }
    private val json = Json
    private fun fixture(played: Boolean = true, code: Int = 7) = """{"season":{"code":"E2026"},"gameCode":$code,"played":$played,"utcDate":"2026-09-24T18:15:00Z","local":{"club":{"code":"PAN","name":"Panathinaikos","images":{"crest":"https://example.org/p.png"}},"score":91,"partials":{"partials1":31,"partials2":11,"partials3":27,"partials4":22}},"road":{"club":{"code":"PRS","name":"Paris Basketball","images":{"crest":"https://example.org/paris.png"}},"score":72,"partials":{"partials1":17,"partials2":14,"partials3":13,"partials4":28}}}"""
    @Test fun jsonStatusAndIndividualQuarters() {
        val game = parseEuroGame(json.parseToJsonElement(fixture()))!!
        assertEquals("el-E2026-7", game.id); assertEquals("el-PAN", game.home.id)
        assertEquals(GameState.POST, game.state); assertEquals(11, game.basketball!!.periods[1].home)
        assertEquals("Panathinaikos", favouriteName(favouriteKey(Sport.BASKETBALL, game.home.id, game.home.name)))
        val pre = parseEuroGame(json.parseToJsonElement(fixture(false)))!!
        assertEquals(GameState.PRE, pre.state); assertNull(pre.home.score); assertNull(pre.basketball!!.periods[0].home)
        val live = applyEuroHeader(pre, json.parseToJsonElement("""{"Live":true,"Quarter":"2","RemainingPartialTime":"03:12","ScoreA":"42","ScoreB":"31","ScoreQuarter1A":31,"ScoreQuarter2A":42,"ScoreQuarter1B":17,"ScoreQuarter2B":31}"""))
        assertEquals(GameState.IN, live.state); assertEquals(11, live.basketball!!.periods[1].home)
        assertNull(live.basketball.periods[2].home); assertEquals("42", live.home.score)
        assertNull(parseEuroGame(json.parseToJsonElement("{}")))
    }

    @Test fun euroLeagueCrestsFromClubsSurviveRestartAndOffline() = runBlocking {
        val server = MockWebServer(); server.start(); val dir = tempDir()
        val day = LocalDate.of(2026, 9, 24)
        val league = LEAGUES.first { it.slug == "euroleague" }
        val body = fixture(false).replace("\"crest\":\"https://example.org/p.png\"", "\"crest\":null")
            .replace("\"crest\":\"https://example.org/paris.png\"", "\"crest\":\" \"")
        fun client() = EuroLeagueClient(OkHttpClient(), json, dir,
            server.url("").toString().trimEnd('/'), now = { 0L })
        try {
            server.enqueue(MockResponse().setBody("{\"total\":1,\"data\":[$body]}"))
            server.enqueue(MockResponse().setBody("""{"data":[{"code":"PAN","images":{"crest":"https://example.org/pan-hd.png"}},{"code":"PRS","images":{"crest":null,"logo":"https://example.org/prs-hd.png"}}],"total":2}"""))
            val games = client().day(day).value
            assertEquals("https://example.org/pan-hd.png", games.single().home.logo)
            assertEquals("https://example.org/prs-hd.png", games.single().away.logo)
            assertTrue(server.takeRequest().path!!.contains("/games?"))
            assertEquals("/v2/competitions/E/seasons/E2026/clubs", server.takeRequest().path)
            assertEquals(games, client().day(day, cacheOnly = true).value)
            assertEquals(2, server.requestCount)
            assertEquals(games.single().home.logo, client().teams(league).first { it.id == "el-PAN" }.logo)
            server.enqueue(MockResponse().setBody(body))
            assertEquals(games.single().home.logo, client().match(games.single()).value.game!!.home.logo)
            server.takeRequest()
            server.enqueue(MockResponse().setBody("<standings><group name=\"RS\"><team><name>Panathinaikos</name><code>PAN</code><ranking>1</ranking></team></group></standings>"))
            assertEquals(games.single().home.logo, client().standings(league).value.single().rows.single().team.logo)
            assertEquals(4, server.requestCount)
            // A fresh API-25 client recovers the AtomicFile backup after an interrupted write.
            val clubUrl = "${server.url("").toString().trimEnd('/')}/v2/competitions/E/seasons/E2026/clubs"
            val key = java.security.MessageDigest.getInstance("SHA-256").digest(clubUrl.toByteArray()).joinToString("") { "%02x".format(it) }
            val cached = File(dir, key)
            check(cached.renameTo(File(dir, "$key.bak")))
            cached.writeText("interrupted")
            server.shutdown()
            assertEquals(games, client().day(day, cacheOnly = true).value)
        } finally { server.shutdown(); dir.deleteRecursively() }
    }
    @Test fun officialXmlOrderAndColumns() {
        val tables = parseEuroStandings("""<standings><group name="Regular Season"><team><name>Paris</name><code>PRS</code><ranking>2</ranking><totalgames>3</totalgames><wins>2</wins><losses>1</losses><ptsfavour>240</ptsfavour><ptsagainst>230</ptsagainst><difference>10</difference></team><team><name>Bayern</name><code>MUN</code><ranking>1</ranking></team></group></standings>""")
        assertEquals(2, tables[0].rows[0].rank); assertEquals("240", tables[0].rows[0].stats["pointsFor"])
        assertEquals(listOf("gamesPlayed", "wins", "losses", "pointsFor", "pointsAgainst", "pointDifferential"), tableColumns(LEAGUES.first(::usesEuroLeague)))
        assertEquals(tableColumns(Sport.BASKETBALL), tableColumns(LEAGUES.first { it.slug == "nba" }))
        assertFalse(usesEuroLeague(League(Sport.FOOTBALL, "euroleague", "Other")))
    }
    @Test fun aliasesAreRestrictedToEuroLeagueIds() {
        fun side(id: String, name: String) = Side(id,name,name,"",null,null)
        assertEquals(0, gameMatch("Roter Stern vs Partizan", side("el-RED","Crvena Zvezda Meridianbet"), side("el-PAR","Partizan Mozzart Bet")))
        assertTrue("bayern munchen" in teamNames(side("el-MUN","FC Bayern Munich")))
        assertFalse("roter stern" in teamNames(side("RED","Crvena Zvezda")))
    }

    @Test fun repositoryRoutingAndConcurrentRequests() = runBlocking {
        val server = MockWebServer(); server.start()
        val dir = tempDir()
        try {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                check(chain.request().url.port == server.port) { "Unexpected provider fallback" }
                chain.proceed(chain.request())
            }.build()
            val client = EuroLeagueClient(http, json, java.io.File(dir,"el"), server.url("").toString().trimEnd('/'))
            val repo = SportsRepository(EspnClient(http, json, java.io.File(dir,"espn")),
                OpenLigaDbClient(java.io.File(dir,"ol"), java.io.File(dir,"rate")), euroLeague = client)
            val league = LEAGUES.first(::usesEuroLeague)
            assertFalse(repo.supportsLineups(league)); assertNull(repo.lineups(parseEuroGame(json.parseToJsonElement(fixture()))!!))
            server.enqueue(MockResponse().setBody("""{"total":1,"data":[${fixture()}]}"""))
            kotlinx.coroutines.coroutineScope {
                val first = async { repo.day(listOf(league), LocalDate.of(2026,9,24)) }
                val second = async { repo.teams(league) }
                assertEquals(1, first.await()!!.value.size); assertEquals(2, second.await().size)
            }
            assertEquals(1, server.requestCount)
            assertEquals("W", repo.form(league,setOf("el-PAN"))["el-PAN"])
            server.enqueue(MockResponse().setBody("<standings><group name=\"Regular Season\"/></standings>"))
            assertEquals("Regular Season", repo.standings(league).value.first().name)
            assertEquals(2, server.requestCount)
        } finally { server.shutdown(); dir.deleteRecursively() }
    }

    @Test fun paginationCacheAndOfflineFallback() = runBlocking {
        val server = MockWebServer(); server.start()
        val dir = tempDir(); var clock = System.currentTimeMillis()
        try {
            val client = EuroLeagueClient(OkHttpClient(), json, dir, server.url("").toString().trimEnd('/'), server.url("live").toString(), { clock })
            server.enqueue(MockResponse().setBody("""{"total":2,"data":[${fixture(code=7)}]}"""))
            server.enqueue(MockResponse().setBody("""{"total":2,"data":[${fixture(code=8)}]}"""))
            val day = LocalDate.of(2026,9,24); assertEquals(2, client.day(day).value.size)
            assertEquals(2, server.requestCount); assertTrue(server.takeRequest().path!!.contains("offset=0")); assertTrue(server.takeRequest().path!!.contains("offset=1"))
            assertFalse(client.day(day).stale); assertEquals(2, server.requestCount)
            clock += 7 * 3_600_000L
            server.enqueue(MockResponse().setResponseCode(503)); server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(client.day(day).stale); assertEquals(2, client.day(day, true).value.size)
        } finally { server.shutdown(); dir.deleteRecursively() }
    }

    @Test fun xmlRejectsDoctypeAndParsesEscapedNames() {
        val xml = "<standings><group name=\"Regular Season\"><team><name>A &amp; B</name><code>AB</code><ranking>1</ranking></team></group></standings>"
        assertEquals("A & B", parseEuroStandings(xml).single().rows.single().team.name)
        for (decl in listOf("<!DOCTYPE standings>", "<!DOCTYPE standings SYSTEM 'https://example.org/evil'>")) {
            assertTrue(runCatching { parseEuroStandings(decl + xml) }.isFailure)
        }
    }

    @Test fun euroCupGroupsRoundIdsHeadersAndCache() = runBlocking {
        val league = LEAGUES.first { it.slug == "eurocup" }
        fun game(code: Int, played: Boolean, round: Int, phase: String = "RS") = fixture(played, code)
            .replace("E2026", "U2026").replace("PAN", "BOS").replace("Panathinaikos", "BOSNA BH Telecom Sarajevo")
            .replace("{\"season\"", "{\"round\":$round,\"phaseType\":{\"code\":\"$phase\"},\"season\"")
        val server = MockWebServer(); server.start(); val dir = tempDir()
        try {
            val client = EuroLeagueClient(OkHttpClient(), json, dir, server.url("").toString().trimEnd('/'), server.url("live").toString(), { 0L })
            // Future rounds and played playoff games must not determine the RS table round.
            val schedule = "{\"total\":3,\"data\":[${game(1,true,3)},${game(2,false,18)},${game(3,true,20,"PO" )}]}"
            server.enqueue(MockResponse().setBody(schedule))
            val teams = listOf("D", "B", "A", "C").flatMap { group -> listOf(2,1).map { rank ->
                """{"groupName":"$group","position":$rank,"club":{"code":"$group$rank","name":"Team $group$rank"},"gamesPlayed":3,"gamesWon":2,"gamesLost":1,"pointsFor":240,"pointsAgainst":230,"pointsDifference":"+10"}"""
            } }.joinToString(",")
            server.enqueue(MockResponse().setBody("{\"teams\":[$teams]}"))
            val tables = client.standings(league)
            assertEquals(listOf("A","B","C","D"), tables.value.map { it.name })
            assertEquals(listOf(1,2), tables.value.first().rows.map { it.rank })
            assertEquals("ec-A1", tables.value.first().rows.first().team.id)
            assertEquals("+10", tables.value.first().rows.first().stats["pointDifferential"])
            assertTrue(server.takeRequest().path!!.contains("/competitions/U/"))
            assertTrue(server.takeRequest().path!!.contains("/rounds/3/basicstandings"))
            assertEquals(tables.value, client.standings(league).value)
            assertEquals(2, server.requestCount)
            val g = parseEuroGame(json.parseToJsonElement(game(1,true,3)), league)!!
            assertEquals("ec-U2026-1", g.id); assertEquals("ec-BOS", g.home.id)
            assertEquals(11, g.basketball!!.periods[1].home)
            assertTrue(usesEuroLeague(league)); assertTrue(league.optIn && league.table)
            val pre = parseEuroGame(json.parseToJsonElement(game(2,false,18)), league)!!
            val live = applyEuroHeader(pre, json.parseToJsonElement("""{"Live":true,"Quarter":"5","ScoreA":"95","ScoreB":"93","ScoreQuarter1A":20,"ScoreQuarter2A":42,"ScoreQuarter3A":62,"ScoreQuarter4A":82,"ScoreExtraTimeA":13,"ScoreExtraTimeB":11}"""))
            assertEquals(GameState.IN, live.state); assertEquals(22, live.basketball!!.periods[1].home)
            assertEquals(13, live.basketball.periods[4].home)
            val opponent = Side("ec-PAR","Partizan","Partizan","PAR",null,null)
            for (alias in euroLeagueAliases(g.home)) assertNotNull(alias, gameMatch("$alias vs Partizan", g.home, opponent))
            assertTrue(euroLeagueAliases(g.home.copy(id="BOS")).isEmpty())
            server.enqueue(MockResponse().setBody(game(2,false,18)))
            client.match(pre)
            assertTrue(server.takeRequest().path!!.contains("/competitions/U/seasons/U2026/games/2"))
        } finally { server.shutdown(); dir.deleteRecursively() }
    }

    @Test fun bothCompetitionsRouteInParallelAndReportPartialFailure() = runBlocking {
        val server = MockWebServer(); server.start(); val dir = tempDir()
        val cup = LEAGUES.first { it.slug == "eurocup" }; val el = LEAGUES.first { it.slug == "euroleague" }
        var failCup = false
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val cupRequest = request.path!!.contains("/competitions/U/")
                if (cupRequest && failCup) return MockResponse().setResponseCode(503)
                val body = if (cupRequest) fixture().replace("E2026", "U2026") else fixture()
                return MockResponse().setBody("{\"total\":1,\"data\":[$body]}")
            }
        }
        try {
            val http = OkHttpClient()
            fun repo(cache: String) = SportsRepository(EspnClient(http,json,java.io.File(dir,"espn")),
                OpenLigaDbClient(java.io.File(dir,"ol"),java.io.File(dir,"rate")), euroLeague =
                EuroLeagueClient(http,json,java.io.File(dir,cache),server.url("").toString().trimEnd('/')))
            val first = repo("both").day(listOf(el,cup),LocalDate.of(2026,9,24))!!
            assertEquals(setOf("el-E2026-7","ec-U2026-7"),first.value.map { it.id }.toSet())
            assertFalse(first.stale)
            assertFalse(repo("unused").supportsLineups(cup))
            failCup = true
            val partial = repo("partial").day(listOf(el,cup),LocalDate.of(2026,9,24))!!
            assertTrue(partial.stale); assertEquals(el,partial.value.single().league)
        } finally { server.shutdown(); dir.deleteRecursively() }
    }

    @Test fun euroCupLiveHeaderAndBoxscoreUseUSeason() = runBlocking {
        val server = MockWebServer(); server.start(); val dir = tempDir()
        val cup = LEAGUES.first { it.slug == "eurocup" }
        val body = fixture(false).replace("E2026","U2026")
        val g = parseEuroGame(json.parseToJsonElement(body),cup)!!
        try {
            val client = EuroLeagueClient(OkHttpClient(),json,dir,server.url("").toString().trimEnd('/'),
                server.url("live").toString().trimEnd('/'), { g.start })
            server.enqueue(MockResponse().setBody(body))
            server.enqueue(MockResponse().setBody("""{"Live":true,"Quarter":"2","ScoreA":"42","ScoreB":"31","ScoreQuarter1A":20,"ScoreQuarter2A":42}"""))
            server.enqueue(MockResponse().setBody("""{"Stats":[]}"""))
            val match = client.match(g)
            assertEquals(GameState.IN,match.value.game!!.state)
            assertTrue(server.takeRequest().path!!.contains("/competitions/U/seasons/U2026/games/7"))
            assertEquals("/live/Header?gamecode=7&seasoncode=U2026",server.takeRequest().path)
            assertEquals("/live/Boxscore?gamecode=7&seasoncode=U2026",server.takeRequest().path)
        } finally { server.shutdown(); dir.deleteRecursively() }
    }
}
