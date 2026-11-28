package org.imdtv.iptvtv.data.sports

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.*
import org.imdtv.iptvtv.data.support.scrubLog

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28])
class GoalApiTest {
    private fun temp() = kotlin.io.path.createTempDirectory("goal-test").toFile()
    private val l = leagueById("soccer/cro.1")!!
    private val time = Instant.parse("2030-08-10T14:00:00Z").toEpochMilli()
    private fun fixture(id: String = "one", status: String = "FINISHED", iso: String = "2030-08-10T14:00:00Z", h: Int = 2, a: Int = 1) = """{"id":"$id","leagueId":"${goalLeagues[l.id]}","kickoffUtc":"$iso","matchStatus":"$status","matchPeriod":"SECOND_HALF","matchElapsed":90,"matchExtra":3,"matchLive":"1","homeTeamId":"h","homeTeamName":"Home","homeTeamScore":"$h","awayTeamId":"a","awayTeamName":"Away","awayTeamScore":"$a"}"""
    private fun games(s: String) = parseGoalGames(Json.parseToJsonElement("[$s]"),l)
    @Test fun mappingStatusClockTimezoneAndFavourites() {
        val g = games(fixture(status="LIVE")).single()
        assertEquals(GameState.IN,g.state); assertEquals("90+3'",g.detail); assertEquals(time,g.start)
        assertEquals(GameState.POST,games(fixture()).single().state)
        assertEquals(GameState.PRE,games(fixture(status="POSTPONED")).single().state)
        assertTrue(g.has(teamKey(Sport.FOOTBALL,"ga-h")))
        assertEquals("soccer:ga-h",favouriteTeamKey(favouriteKey(Sport.FOOTBALL,"ga-h","Home")))
        assertTrue(games(fixture(iso="invalid")).isEmpty())
        assertEquals(LocalDate.parse("2030-08-11"),Instant.ofEpochMilli(games(fixture(iso="2030-08-10T23:30:00Z")).single().start).atZone(ZoneId.of("Europe/Sarajevo")).toLocalDate())
    }
    @Test fun formOldestFirstAndTableColumns() {
        val gs = listOf(games(fixture("a",iso="2030-08-08T14:00:00Z",h=0,a=1)).single(), games(fixture("b",iso="2030-08-09T14:00:00Z",h=1,a=1)).single(),games(fixture("c")).single())
        assertEquals("LDW",goalForm(gs,setOf("ga-h"),time)["ga-h"])
        val table = parseGoalTable(Json.parseToJsonElement("""[{"teamId":"h","teamName":"Home","overallLeaguePosition":"1","overallLeaguePlayed":"3","overallLeagueW":"1","overallLeagueD":"1","overallLeagueL":"1","overallLeagueGF":"3","overallLeagueGA":"2","overallLeaguePTS":"4"}]"""),l).single()
        assertEquals(tableColumns(Sport.FOOTBALL).toSet(),table.rows.single().stats.keys)
    }
    @Test fun cacheRamDiskStaleExpiryOnlyAndDeduplication() = runBlocking {
        var clock = time; var calls=0; val dir=temp(); val cache=GoalApiCache(dir) { clock }
        suspend fun read(c: GoalApiCache, only: Boolean=false) = c.get("x",1000,only) { calls++; delay(10); JsonArray(emptyList()) }
        assertTrue(runCatching { read(cache,true) }.isFailure); assertEquals(0,calls)
        coroutineScope { (1..8).map { async { read(cache) } }.awaitAll() }; assertEquals(1,calls)
        read(GoalApiCache(dir) { clock }); assertEquals(1,calls)
        clock+=1001
        assertTrue(cache.get("x",1000) { error("offline") }.stale)
        read(cache); assertEquals(1,calls)
        assertTrue(read(cache,true).stale)
    }
    @Test fun budgetPersistsCapsAndChangesOnUtcDay() {
        var clock=time; val file=File(temp(),"rate.json"); val gate=GoalApiRateGate(file) { clock }
        repeat(850) { gate.reserve() }
        assertTrue(runCatching { GoalApiRateGate(file) { clock }.reserve() }.isFailure)
        clock+=86_400_000; gate.reserve(); gate.observe("0",null)
        assertTrue(runCatching { gate.reserve() }.isFailure)
        clock+=86_400_000; gate.reserve(); gate.observe(null,"600")
        assertTrue(runCatching { gate.reserve() }.isFailure)
        clock+=600001; gate.reserve(); clock-=1
        assertTrue(runCatching { gate.reserve() }.isFailure)
    }
    @Test fun bearerEmptyKeyErrorsAndNoFallback() = runBlocking {
        var calls=0; var code=200
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            calls++; assertEquals("https://api.goal-api.com/v1/leagues/${goalLeagues[l.id]}/fixtures?limit=100&offset=0",chain.request().url.toString())
            assertEquals("Bearer test-secret",chain.request().header("Authorization"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test").body("""{"success":true,"data":[${fixture()}]}""".toResponseBody()).build()
        }.build()
        val dir=temp(); val cache=GoalApiCache(dir) { time }
        fun client(key:String,c:GoalApiCache=cache)=GoalApiClient(key,c,GoalApiRateGate(File(temp(),"rate")){time},{time},{ZoneOffset.UTC},http)
        assertTrue(runCatching { client("").day(l,LocalDate.of(2030,8,10)) }.isFailure); assertEquals(0,calls)
        val g=client("test-secret").day(l,LocalDate.of(2030,8,10)); assertFalse(g.stale)
        assertEquals("W",g.value.single().home.form)
        assertEquals("W",client("test-secret").form(l,setOf("ga-h"))["ga-h"])
        assertTrue(client("").day(l,LocalDate.of(2030,8,10)).stale); assertEquals(1,calls)
        for (status in listOf(401,403,429,500)) {
            code=status
            assertTrue(runCatching { client("test-secret",GoalApiCache(temp())).day(l,LocalDate.of(2030,8,10)) }.isFailure)
        }
        assertFalse(dir.walkTopDown().filter { it.isFile }.any { it.readText().contains("test-secret") })
        assertFalse(scrubLog("Authorization: Bearer test-secret\nraw test-secret",listOf("test-secret")).contains("test-secret"))
    }
    @Test fun routingCatalogueAndResourceAdditions() {
        assertEquals(setOf("soccer/cro.1","soccer/bih.1"),LEAGUES.filter(::usesGoal).map { it.id }.toSet())
        assertEquals(11,LEAGUES.count { it.sport==Sport.FOOTBALL && it.region==Region.INTERNATIONAL && !usesGoal(it) && !usesOpenLiga(it) })
        val bih=leagueById("soccer/bih.1")!!; assertTrue(bih.optIn && bih.table && !bih.cup); assertEquals(Region.BOSNIA_HERZEGOVINA,bih.region)
        val root=File("src/main/res")
        for ((folder,text) in listOf("values" to "Bosnia and Herzegovina","values-de" to "Bosnien und Herzegowina","values-bs" to "Bosna i Hercegovina")) assertTrue(File(root,"$folder/strings_goal_api.xml").readText().contains(text))
    }
    @Test fun repositoryRoutesEveryOperationWithoutEspnFallback() = runBlocking {
        val asked=java.util.Collections.synchronizedList(mutableListOf<String>())
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").body("{\"events\":[],\"children\":[]}".toResponseBody()).build()
        }.build()
        val repo=SportsRepository(EspnClient(http,Json,temp()),OpenLigaDbClient(temp(),File(temp(),"rate")),GoalApiClient.disabled())
        val others=LEAGUES.filterNot { usesGoal(it) || usesOpenLiga(it) }
        repo.day(LEAGUES.filterNot(::usesOpenLiga),LocalDate.of(2030,8,10))
        assertEquals(others.size,asked.size)
        assertTrue(asked.none { "/cro.1/" in it || "/bih.1/" in it || "/ger.3/" in it })
        val count=asked.size
        for (league in LEAGUES.filter(::usesGoal)) {
            assertFalse(repo.supportsLineups(league))
            val game=games(fixture()).single().copy(league=league)
            assertNull(repo.lineups(game))
            assertTrue(repo.match(game).stale)
            assertTrue(runCatching { repo.standings(league) }.isFailure)
            assertTrue(runCatching { repo.teams(league) }.isFailure)
            assertTrue(runCatching { repo.form(league,setOf("ga-h")) }.isFailure)
        }
        assertEquals(count,asked.size)
    }
    @Test fun standingsTwelveHoursAndFixturesThreeHoursPagination() = runBlocking {
        var clock=time; var calls=0
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val body=if (chain.request().url.encodedPath.contains("standings")) "{\"success\":true,\"data\":[]}" else
                "{\"success\":true,\"data\":[${fixture()}],\"pagination\":{\"hasMore\":${chain.request().url.queryParameter("offset")=="0"}}}"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").body(body.toResponseBody()).build()
        }.build()
        val c=GoalApiClient("test",GoalApiCache(temp()){clock},GoalApiRateGate(File(temp(),"rate")){clock},{clock},{ZoneOffset.UTC},http)
        c.standings(l); c.standings(l); assertEquals(1,calls)
        c.day(l,LocalDate.of(2030,8,10)); assertEquals(3,calls)
        c.day(l,LocalDate.of(2030,8,10)); assertEquals(3,calls)
        clock+=3*3_600_000L; c.day(l,LocalDate.of(2030,8,10)); assertEquals(5,calls)
        c.standings(l); assertEquals(5,calls)
        clock+=9*3_600_000L; c.standings(l); assertEquals(6,calls)
    }
    @Test fun liveSnapshotSharedForBothLeaguesAndExpiresAtTenMinutes() = runBlocking {
        var clock=time; var liveCalls=0
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val path=chain.request().url.encodedPath
            val body=if (path.endsWith("/live")) { liveCalls++; "[]" } else "[${fixture(status="LIVE")}]"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").body("{\"success\":true,\"data\":$body}".toResponseBody()).build()
        }.build()
        val c=GoalApiClient("test",GoalApiCache(temp()){clock},GoalApiRateGate(File(temp(),"rate")){clock},{clock},{ZoneOffset.UTC},http)
        val date=LocalDate.of(2030,8,10)
        c.day(l,date); c.day(leagueById("soccer/bih.1")!!,date); assertEquals(1,liveCalls)
        clock+=599999; c.day(l,date); assertEquals(1,liveCalls)
        clock+=1; c.day(l,date); assertEquals(2,liveCalls)
    }
    @Test fun detailMappingAndOnDemandCacheFallback() = runBlocking {
        var clock=time; var calls=0; var fail=false
        val raw = Json.parseToJsonElement(fixture(status="LIVE")).jsonObject
        val extra = Json.parseToJsonElement("""{
          "matchStadium":"  Ground  ",
          "events":[
            {"id":"g","type":"goal","minute":9,"teamId":"h","playerName":"Scorer"},
            {"id":"g","type":"goal","minute":9,"teamId":"h","playerName":"Scorer"},
            {"id":"y","type":"yellow_card","minute":90,"extra":2,"teamId":"a","playerName":"Booked"},
            {"id":"r","type":"second-yellow-card","minute":90,"extra":3,"teamId":"a","playerName":"Booked"},
            {"id":"s","type":"substitution","minute":67,"teamId":"h","playerIn":"Fresh","playerOut":"Keeper"}],
          "lineups":{"home":{"formation":"4-4-2","starters":[{"name":"Keeper","position":"GK","number":1}],"subs":[{"name":"Fresh","number":12}]},"away":{"starters":[]}},
          "statistics":{"home":{"possession":"54%","totalShots":12,"fouls":0},"away":{"possession":"46%","totalShots":8}}
        }""").jsonObject
        val body=JsonObject(raw+extra)
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            calls++; assertEquals("/v1/fixtures/one",chain.request().url.encodedPath)
            assertEquals("Bearer test",chain.request().header("Authorization"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if(fail) 500 else 200).message("test")
                .body(buildJsonObject { put("success",true); put("data",body) }.toString().toResponseBody()).build()
        }.build()
        val dir=temp(); val rate=GoalApiRateGate(File(temp(),"rate")){clock}
        val c=GoalApiClient("test",GoalApiCache(dir){clock},rate,{clock},{ZoneOffset.UTC},http)
        val g=games(fixture(status="LIVE")).single().copy(home=games(fixture()).single().home.copy(form="W",logo="saved"))
        val m=c.match(g); assertFalse(m.stale); assertEquals(1,calls)
        assertEquals(listOf(EventKind.RED,EventKind.YELLOW,EventKind.SUB,EventKind.GOAL),m.value.events.map { it.kind })
        assertEquals("90+3'",m.value.events.first().minute); assertEquals(listOf("Fresh","Keeper"),m.value.events[2].who)
        assertEquals(2,m.value.teams.size); assertEquals("G",m.value.teams[0].starters.single().position)
        assertTrue(m.value.teams[0].starters.single().subbedOut); assertTrue(m.value.teams[0].subs.single().subbedIn)
        assertEquals("54",m.value.stats.first().home); assertEquals(2,m.value.stats.size)
        assertEquals("Ground",m.value.venue); assertEquals("saved",m.value.game!!.home.logo); assertEquals("W",m.value.game!!.home.form)
        c.match(g); clock+=179999; c.match(g); assertEquals(1,calls)
        clock++; fail=true; assertTrue(c.match(g).stale); assertEquals(2,calls)
        assertEquals(4,c.match(g).value.events.size); assertEquals(2,calls)
        val disk=GoalApiClient("test",GoalApiCache(dir){clock},rate,{clock},{ZoneOffset.UTC},http)
        assertTrue(disk.match(g).stale); assertEquals(4,disk.match(g).value.events.size)
        val empty=GoalApiClient.disabled().match(g); assertTrue(empty.stale); assertEquals(g,empty.value.game); assertEquals(2,empty.value.teams.size)
    }
    @Test fun detailExpiryUsesStatusAndKickoffBoundary() {
        val g=games(fixture()).single()
        fun expiry(status:String,start:Long) = goalDetailExpiry(Json.parseToJsonElement(fixture(status=status,iso=Instant.ofEpochMilli(start).toString())),g,time)-time
        assertEquals(180000L,expiry("LIVE",time))
        assertEquals(1800000L,expiry("SCHEDULED",time+3600000))
        assertEquals(1000L,expiry("SCHEDULED",time+1000))
        assertEquals(3600000L,expiry("FINISHED",time-3600000))
        assertEquals(30L*86400000,expiry("FINISHED",time-86400001))
    }
    @Test fun exhaustedDetailBudgetReturnsBaseWithoutWireRequest() = runBlocking {
        val file=File(temp(),"rate.json")
        file.writeText("""{"day":"2030-08-10","count":850,"at":$time,"blocked":0}""")
        var calls=0
        val http=OkHttpClient.Builder().addInterceptor { calls++; error("must not send") }.build()
        val c=GoalApiClient("test",GoalApiCache(temp()){time},GoalApiRateGate(file){time},{time},{ZoneOffset.UTC},http)
        val g=games(fixture(status="LIVE")).single()
        val result=c.match(g)
        assertTrue(result.stale); assertEquals(g,result.value.game); assertEquals(0,calls)
    }
}

