package org.imdtv.iptvtv.data.sports

import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25], application = android.app.Application::class)
class EspnTest {

    @Test fun regionalEpgNamesAndTransliterations() {
        fun side(name: String) = Side(name, name, name, "", null, null)
        val pairs = listOf(
            Triple("FK \u017deljezni\u010dar", "H\u0160K Zrinjski Mostar", "Zeljeznicar - Zrinjski"),
            Triple("GNK Dinamo Zagreb", "HNK Hajduk Split", "Dinamo vs Hajduk"),
            Triple("TSV 1860 M\u00fcnchen", "Preu\u00dfen M\u00fcnster", "TSV 1860 - Preussen Muenster"),
            Triple("NK \u0160iroki Brijeg", "FK Vele\u017e Mostar", "Siroki - Velez"),
            Triple("\u0110akovo", "Vara\u017edin", "Djakovo - Varazdin"))
        pairs.forEach { (h, a, text) ->
            assertEquals(text, 0, gameMatch(text, side(h), side(a), true))
            val candidate = org.imdtv.iptvtv.data.search.foldForSports(text)
            assertTrue(text, teamNames(side(h), true).any { candidate.contains(it) })
            assertEquals(null, gameMatch(h, side(h), side(a), true))
        }
        assertTrue("dinamo" in teamNames(side("Dinamo Zagreb"), true))
        assertFalse("dinamo" in teamNames(side("Dinamo Zagreb")))
        assertFalse("scotland" in Region.entries.map { it.name.lowercase() })
        listOf("NK", "FK", "HNK", "GNK", "TSV", "SV", "FC", "SC", "VfL", "VfB", "1.").forEach {
            assertFalse(it, normTeam(it) in teamNames(side("$it Hajduk Split"), true))
        }
    }


    @Test fun regionalAliasesCoverGermanCroatianAndBosnianClubs() {
        fun side(name: String) = Side(name, name, name, "", null, null)
        val names = listOf(
            "Dynamo Dresden|Dresden", "Hansa Rostock|Hansa", "Energie Cottbus|Energie",
            "Rot-Weiss Essen|RWE", "Arminia Bielefeld|Arminia", "Erzgebirge Aue|Erzgebirge",
            "Waldhof Mannheim|Waldhof", "1. FC Saarbr\u00fccken|Saarbruecken", "FC Ingolstadt 04|Ingolstadt",
            "VfL Osnabr\u00fcck|Osnabrueck", "SpVgg Unterhaching|Unterhaching", "Viktoria K\u00f6ln|Viktoria Koeln",
            "SV Sandhausen|Sandhausen", "SC Verl|Verl", "SV Wehen Wiesbaden|Wehen",
            "HNK Rijeka|Rijeka", "NK Osijek|Osijek", "NK Lokomotiva Zagreb|Lokomotiva",
            "NK Slaven Belupo|Slaven", "NK Istra 1961|Istra", "NK Vara\u017edin|Varazdin", "HNK Gorica|Gorica", "HNK \u0160ibenik|Sibenik",
            "FK Sarajevo|Sarajevo", "FK Borac Banja Luka|Borac", "H\u0160K Posu\u0161je|Posusje",
            "FK Sloga Doboj|Sloga", "FK Igman Konjic|Igman", "NK GO\u0160K Gabela|Gosk",
            "FK Radnik Bijeljina|Radnik", "FK Sloboda Tuzla|Sloboda")
        names.forEach { row ->
            val (api, epg) = row.split('|')
            assertTrue(row, gameMatch("$epg - Opponent", side(api), side("Opponent"), true) != null)
        }
        assertEquals(0, gameMatch("\u017deljezni\u010dar - Vara\u017edin", side("Zeljeznicar"), side("Varazdin"), true))
        assertTrue(regionalTvNames(leagueById("soccer/ger.3")!!))
        assertTrue(regionalTvNames(leagueById("soccer/cro.1")!!))
        assertTrue(regionalTvNames(leagueById("soccer/bih.1")!!))
        assertFalse(regionalTvNames(ucl))
    }

    private fun fx(name: String) = Json.parseToJsonElement(javaClass.getResource("/espn/$name")!!.readText())
    private val ucl = leagueById("soccer/uefa.champions")!!
    private val eng2 = leagueById("soccer/eng.2")!!

    @Test fun scoreboardEverySport() {
        val games = parseScoreboard(fx("scoreboard-soccer-ucl-20261124.json"), ucl)
        val villa = games.single { it.id == "401915300" }
        assertEquals("Aston Villa", villa.away.name)
        assertEquals("Galatasaray", villa.home.name)
        assertEquals(java.time.Instant.parse("2026-11-24T17:45:00Z").toEpochMilli(), villa.start)
        assertEquals(GameState.PRE, villa.state)
        assertEquals("UEFA Champions League", villa.leagueName)
        assertEquals(8, parseScoreboard(fx("scoreboard-soccer-eng2-20261124.json"), eng2).size)
        for ((f, l) in listOf("scoreboard-nfl.json" to "football/nfl", "scoreboard-nba.json" to "basketball/nba", "scoreboard-nhl.json" to "hockey/nhl"))
            assertTrue(f, parseScoreboard(fx(f), leagueById(l)!!).isNotEmpty())

    }

    @Test fun badShapesDropGamesNotTheScreen() {
        val bad = Json.parseToJsonElement("""{"events":[{"id":"1"},{"id":"2","date":"x","competitions":[{"competitors":"no"}]}, 3], "leagues": "?"}""")
        assertTrue(parseScoreboard(bad, eng2).isEmpty())
        assertTrue(parseSummary(Json.parseToJsonElement("[]"), eng2).teams.isEmpty())
        assertTrue(parseStandings(Json.parseToJsonElement("{}")).isEmpty())
    }

    @Test fun summaryLineupsFormAndStats() {
        val m = parseSummary(fx("summary-soccer-eng2-post.json"), eng2)
        assertEquals(GameState.POST, m.game!!.state)
        val saints = m.teams.single { it.side.name == "Southampton" }
        assertEquals("4-2-3-1", saints.formation)
        assertEquals(11, saints.starters.size)
        assertEquals(9, saints.subs.size)
        assertEquals(5, saints.form.size)
        assertTrue(m.stats.any { it.label == "Possession" })
        // Keeper, then the back four left to right, two, three, one.
        val lines = lineup(saints.formation, saints.starters).map { l -> l.map { it.name } }
        assertEquals(listOf(listOf("D. Peretz"), listOf("R. Manning", "J. Stephens", "Z. Abbott", "F. Downes"), listOf("J. Ward-Prowse", "C. Bragg"),
            listOf("S. Edozie", "F. Azaz", "T. Fellows"), listOf("C. Larin")), lines)
    }

    @Test fun preMatchGenericPositionsUseFormationPlaces() {
        val m = parseSummary(fx("summary-soccer-ucl-pre-lineups.json"), ucl)
        val villa = m.teams.single { it.side.name == "Aston Villa" }
        val lines = lineup(villa.formation, villa.starters).map { l -> l.map { it.name } }
        // 4-2-3-1: left-back Maatsen (3) ... right-back Harwood-Bellis (2); Gomes (4) and Kamara (8) behind McGinn (11), Manzambi (10), Alysson (7).
        assertEquals(listOf(listOf("Z. Suzuki"), listOf("I. Maatsen", "T. Mings", "V. Lindelöf", "T. Harwood-Bellis"), listOf("J. Gomes", "B. Kamara"),
            listOf("J. McGinn", "J. Manzambi", "Alysson"), listOf("N. Jackson")), lines)
        val gala = m.teams.single { it.side.name == "Galatasaray" }
        assertEquals(listOf(1, 4, 3, 3), lineup(gala.formation, gala.starters).map { it.size })
    }

    @Test fun kitColoursAvoidAClash() {
        val m = parseSummary(fx("summary-soccer-ucl-pre-lineups.json"), ucl)
        val gala = m.teams.single { it.side.name == "Galatasaray" }.side
        val villa = m.teams.single { it.side.name == "Aston Villa" }.side
        assertEquals("aa0031" to "000000", kitColours(gala, villa)) // Villa away in their away colour
        val whiteHome = gala.copy(color = "ffffff")
        val whiteAway = villa.copy(altColor = "fefefe")
        assertEquals("ffffff" to "660e36", kitColours(whiteHome, whiteAway)) // both white: Villa wear their home colour
    }

    @Test fun lineupWithoutFormationStillPlacesEveryone() {
        val ps = listOf("G", "LB", "CD", "RB", "CM", "F").mapIndexed { i, p -> Player("$i", p, p, true, i + 1, false, false) }
        val lines = lineup(null, ps)
        assertEquals(6, lines.flatten().size)
        assertEquals("G", lines[0][0].position)
    }

    @Test fun standingsAndTeams() {
        val t = parseStandings(fx("standings-eng1.json")).single()
        assertEquals(20, t.rows.size)
        assertEquals(1, t.rows[0].rank)
        assertEquals(20, parseTeams(fx("teams-eng1.json")).size)
    }

    @Test fun favouriteTeamBeatsFollowedLeague() {
        val games = parseScoreboard(fx("scoreboard-soccer-eng2-20261124.json"), eng2) + parseScoreboard(fx("scoreboard-soccer-ucl-20261124.json"), ucl)
        val (fav, rest) = favouritesFirst(games, setOf(favouriteKey(Sport.FOOTBALL, "362", "Aston Villa")), setOf("soccer/eng.1", "soccer/eng.2"))
        assertEquals("401915300", fav.first().id) // UCL: not a followed league, but Villa are playing
        assertEquals(9, fav.size)
        assertTrue(rest.none { it.league == eng2 })
        assertFalse(rest.any { it.id == "401915300" })
    }

    @Test fun finishedTeamGameLeavesFavouritesWhenResultsOff() {
        val games = parseScoreboard(fx("scoreboard-soccer-eng2-20261124.json"), eng2) + parseScoreboard(fx("scoreboard-soccer-ucl-20261124.json"), ucl)
        val villa = setOf(favouriteKey(Sport.FOOTBALL, "362", "Aston Villa"))
        val ended = games.single { it.id == "401915300" }.copy(state = GameState.POST)
        val list = games.map { if (it.id == ended.id) ended else it }
        assertTrue(favouritesFirst(list, villa, emptySet(), teamResults = true).first.any { it.id == ended.id })
        assertTrue(favouritesFirst(list, villa, emptySet(), teamResults = false).second.any { it.id == ended.id })
    }

    @Test fun eventChannelNamesNameBothTeams() {
        val wolves = Side("380", "Wolverhampton Wanderers", "Wolves", "WOL", null, null)
        val leeds = Side("357", "Leeds United", "Leeds", "LEE", null, null)
        assertTrue(titleNamesGame("UK| EPL 03: Wolves v Leeds 20:00", wolves, leeds))
        assertFalse(titleNamesGame("UK| Championship PPV 03", wolves, leeds))
    }

    @Test fun programmeTitlesNameBothTeams() {
        val gala = Side("1", "Galatasaray", "Galatasaray", "GAL", null, null)
        val villa = Side("362", "Aston Villa", "Aston Villa", "AVL", null, null)
        assertTrue(titleNamesGame("Live: Galatasaray v Aston Villa", gala, villa))
        // TNT Sports 2 in a real UK guide (2026-11-24): the title names only the competition, the description the teams.
        assertFalse(titleNamesGame("Live UEFA Champions League", gala, villa))
        assertTrue(titleNamesGame("Live UEFA Champions League Galatasaray v Aston Villa (Kick-off 5.45pm). Coverage of the league phase match from Rams Park.", gala, villa))
        assertTrue(titleNamesGame("UEFA Champions League - Galatasaray vs Aston Villa FC", gala, villa))
        assertEquals(0, gameMatch("Live UEFA Champions League Galatasaray v Aston Villa (Kick-off 5.45pm). Coverage of the league phase match from Rams Park.", gala, villa))
        assertEquals(0, gameMatch("UEFA Champions League - Galatasaray vs Aston Villa FC", gala, villa))
        assertEquals(0, gameMatch("UCL: Aston Villa @ Galatasaray", gala, villa))
        // Real UK goals show (2026-11-24): names the game among others, so it ranks below the match itself.
        assertEquals(1, gameMatch("Live: UEFA Champions League Goals Show Xtra Coverage of all the goals from Tuesday's fixtures, including Manchester City v Napoli, Arsenal v Borussia Dortmund, and Galatasaray v Aston Villa.", gala, villa))
        assertEquals(1, gameMatch("Galatasaray host Aston Villa in Istanbul", gala, villa))
        assertFalse(titleNamesGame("Aston Villa: Season Review", gala, villa))
        val utd = Side("360", "Manchester United", "Man United", "MUN", null, null)
        val spurs = Side("367", "Tottenham Hotspur", "Tottenham", "TOT", null, null)
        assertTrue(titleNamesGame("Live PL: Man Utd v Spurs", utd, spurs))
        assertTrue(titleNamesGame("Brighton & Hove Albion v Man Utd", Side("331", "Brighton & Hove Albion", "Brighton", "BHA", null, null), utd))
    }

    @Test fun keyEventsNewestFirst() {
        val ev = parseSummary(fx("summary-soccer-eng2-post.json"), eng2).events
        assertEquals(EventKind.FULLTIME, ev.first().kind)
        assertEquals(EventKind.KICKOFF, ev.last().kind)
        assertEquals(2, ev.count { it.kind == EventKind.GOAL })
        assertTrue(ev.none { it.who.isEmpty() && it.kind == EventKind.SUB })
        val sub = ev.last { it.kind == EventKind.SUB } // the first substitution of the game
        assertEquals(listOf("Kuryu Matsuki", "Cameron Bragg"), sub.who)
        assertEquals("45'", sub.minute)
        val lastGoal = ev.first { it.kind == EventKind.GOAL }
        assertEquals("90'+5'", lastGoal.minute); assertEquals("376", lastGoal.teamId); assertEquals("Divin Mubama", lastGoal.who.first())
    }

    private val f1 = leagueById("racing/f1")!!

    @Test fun f1WeekendIsOneGamePerSession() {
        val sessions = parseRacing(fx("scoreboard-f1-20261121.json"), f1)
        assertEquals(listOf(RaceSession.FP1, RaceSession.FP2, RaceSession.FP3, RaceSession.QUALIFYING, RaceSession.RACE), sessions.map { it.race!!.session })
        val race = sessions.last()
        assertEquals("Las Vegas Grand Prix", race.race!!.gp)
        assertEquals(GameState.POST, race.state)
        assertEquals("Max Verstappen", race.race!!.order.first().name)
        assertTrue(race.has("racing:106893:Mercedes"))
        assertFalse(race.has("soccer:362:Aston Villa"))
    }

    @Test fun gpNameDropsTheSponsor() {
        assertEquals("Qatar Grand Prix", gpName("Qatar Airways Qatar Grand Prix"))
        assertEquals("São Paulo Grand Prix", gpName("MSC Cruises São Paulo Grand Prix"))
        assertEquals("Mexico City Grand Prix", gpName("Mexico City Grand Prix"))
        assertEquals("Monaco Grand Prix", gpName("Monaco Grand Prix"))
        assertEquals("Bahrain Grand Prix in Malaysia", gpName("Gulf Air Bahrain Grand Prix in Malaysia"))
    }

    @Test fun raceMatchKnowsTheSession() {
        val r = Race("Qatar Grand Prix", RaceSession.QUALIFYING, setOf("qatar", "lusail"), emptyList())
        assertEquals(0, raceMatch("Formula 1: Qatar Grand Prix Qualifying", r))
        assertEquals(1, raceMatch("F1: Qatar Grand Prix", r))
        assertEquals(null, raceMatch("F1: Qatar Grand Prix Sprint Qualifying", r))
        assertEquals(null, raceMatch("Formula 1: Qatar Grand Prix - Race", r))
        assertEquals(null, raceMatch("Formula 1: Las Vegas Grand Prix Qualifying", r))
        assertEquals(null, raceMatch("Qatar v Oman", r))
        assertEquals(0, raceMatch("Formula 1: Qatar GP Race", r.copy(session = RaceSession.RACE)))
        assertEquals(0, raceMatch("F1 Sprint Qualifying Lusail", r.copy(session = RaceSession.SPRINT_QUALIFYING)))
    }

    @Test fun f1DriversAndTeams() {
        val teams = parseDriverTeams(fx("jolpica-driverstandings.json"))
        assertTrue(teams.size >= 20)
        val race = parseRacing(fx("scoreboard-f1-20261121.json"), f1).last().race!!
        assertTrue(race.order.count { driverTeam(it, teams) != null } >= 20)
        assertTrue(sameTeam("Haas F1 Team", "Haas")); assertTrue(sameTeam("RB F1 Team", "Racing Bulls")); assertFalse(sameTeam("Red Bull", "Racing Bulls"))
        val tables = parseStandings(fx("standings-f1.json"))
        assertEquals(2, tables.size)
        assertTrue(tables[0].rows.first().stats["championshipPts"].orEmpty().isNotEmpty())
    }

    @Test fun usualEndIsKickOffPlusTheSportsLength() {
        val g = parseScoreboard(fx("scoreboard-soccer-ucl-20261124.json"), ucl).first()
        assertEquals(g.start + 115 * 60_000L, usualEnd(g))
        val race = parseRacing(fx("scoreboard-f1-20261121.json"), f1)
        assertEquals(race.first().start + 60 * 60_000L, usualEnd(race.first())) // practice
        assertEquals(race.last().start + 120 * 60_000L, usualEnd(race.last()))
    }

    /** 26 Nov: ESPN's "CSU Craiova" is "Universitatea Craiova" in the guide and event channel names, so Brighton's game found nothing. */
    @Test fun clubsMatchOnTheirDistinctiveLastWord() {
        val brighton = Side("331", "Brighton & Hove Albion", "Brighton", "BHA", null, null)
        val craiova = Side("2", "CSU Craiova", "CSU Craiova", "CRA", null, null)
        assertEquals(0, gameMatch("Brighton vs. Universitatea Craiova", brighton, craiova))
        assertEquals(0, gameMatch("Live UEFA Conference League Brighton v Universitatea Craiova (Kick-off 5.45pm).", brighton, craiova))
        // Generic last words stay out: "Leeds United" must not match any "... United".
        val leeds = Side("357", "Leeds United", "Leeds United", "LEE", null, null)
        assertEquals(null, gameMatch("Brighton v Newcastle United", brighton, leeds))
        assertEquals(null, gameMatch("Brighton v Aston Villa", brighton, craiova))
    }

    @Test
    fun levelScoreSettledOnPenaltiesIsADraw() {
        assertEquals("D", formResult("L", "1-1"))  // Carabao Cup, lost the shoot-out
        assertEquals("D", formResult("W", "2 - 2"))
        assertEquals("L", formResult("L", "0-1"))
        assertEquals("W", formResult("W", ""))
    }

    private val atp get() = leagueById("tennis/atp")!!
    private val wta get() = leagueById("tennis/wta")!!
    private fun tennisFixture(tournament: String = "154-2026", category: String = "mens-singles",
                              round: String = "Final", roundId: String = "7", date: String = "2026-01-18T23:30Z") =
        Json.parseToJsonElement("""{"events":[{"id":"$tournament","name":"Tournament","groupings":[
        {"grouping":{"slug":"$category"},"competitions":[{"id":"123","date":"$date",
        "round":{"id":"$roundId","displayName":"$round"},"type":{"slug":"$category"},
        "status":{"type":{"state":"post","shortDetail":"Final"}},"competitors":[
        {"id":"1","type":"athlete","homeAway":"home","athlete":{"displayName":"Player One","shortName":"P. One"},
         "linescores":[{"value":7,"tiebreak":8},{"value":6}]},
        {"id":"2","type":"athlete","homeAway":"away","athlete":{"displayName":"Player Two"},
         "linescores":[{"value":6,"tiebreak":6},{"value":3}]}]}]}]}]}""")

    @Test fun catalogRemovesOldSportsAndAddsOptInAustria() {
        assertEquals(null, leagueById("soccer/sco.1"))
        assertTrue(LEAGUES.none { it.sport.key in setOf("rugby", "cricket", "boxing") })
        val austria = leagueById("soccer/aut.1")!!
        assertTrue(austria.optIn && austria.table && !austria.cup)
        assertEquals(Region.AUSTRIA, austria.region)
        assertEquals(null, leagueById("soccer/sco.tennents"))
        assertEquals(null, leagueById("soccer/sco.cis"))
        assertTrue(LEAGUES.none { it.id.startsWith("soccer/sco.") })
        assertFalse(atp.table || wta.table)
    }

    @Test fun tennisSetsTiebreaksAndLocalDay() {
        val day = java.time.LocalDate.parse("2026-01-19")
        val zone = java.time.ZoneId.of("Europe/Sarajevo")
        val game = parseTennis(tennisFixture(), atp, day, zone).single()
        assertEquals("tennis:154-2026:123", game.id)
        assertEquals("P. One", game.home.short)
        assertEquals("7(8)  6", game.home.score)
        assertEquals("6(6)  3", game.away.score)
        assertEquals(8, game.tennis!!.homeSets.first().tiebreak)
        assertTrue(parseTennis(tennisFixture(), atp, day.minusDays(1), zone).isEmpty())
        assertEquals(GameState.POST, game.state)
    }

    @Test fun tennisAllowsOnlyMainTourEventsAndSinglesMainDraw() {
        for (id in listOf("154", "172", "188", "189", "411", "713", "42", "413", "414", "421", "718", "315", "13", "339"))
            assertEquals(id, 1, parseTennis(tennisFixture("$id-2026"), atp).size)
        for (id in listOf("256", "25", "411", "713", "413", "414", "421", "718", "959", "381", "382"))
            assertEquals(id, 1, parseTennis(tennisFixture("$id-2026", "womens-singles"), wta).size)
        for (id in listOf("959", "199", "99999")) assertTrue(parseTennis(tennisFixture("$id-2026"), atp).isEmpty())
        for (category in listOf("mens-doubles", "mixed-doubles", "boys-singles", "womens-singles"))
            assertTrue(parseTennis(tennisFixture(category = category), atp).isEmpty())
        assertTrue(parseTennis(tennisFixture(round = "Qualifying 1st Round", roundId = "11"), atp).isEmpty())
        assertTrue(parseTennis(tennisFixture(round = "", roundId = "11"), atp).isEmpty())
        assertTrue(parseTennis(tennisFixture(round = "Qualifying Final", roundId = "14"), atp).isEmpty())
        assertTrue(parseTennis(Json.parseToJsonElement("{}"), atp).isEmpty())
    }

    @Test fun tennisDedupeAndLegacyFavouritesAreSafe() {
        val game = parseTennis(tennisFixture(), atp).single()
        val duplicate = game.copy(league = wta)
        assertEquals(listOf(game), deduplicateTennis(listOf(game, duplicate)))
        val (fav, rest) = favouritesFirst(listOf(game), setOf("rugby:1:Old", "cricket:2:Old"), setOf("soccer/sco.1", "soccer/sco.tennents", "soccer/sco.cis"))
        assertTrue(fav.isEmpty())
        assertEquals(listOf(game), rest)
        assertEquals(listOf(game), favouritesFirst(listOf(game), setOf("tennis:1:Player One"), emptySet()).first)
    }

    @Test fun tennisDetailsRefreshScoreboardAndNeverAskTeamsOrSummary() = kotlinx.coroutines.runBlocking {
        val urls = mutableListOf<String>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            urls += chain.request().url.toString()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(tennisFixture().toString().toResponseBody()).build()
        }.build()
        val cache = java.io.File.createTempFile("tennis-test", "cache").apply { check(delete()); check(mkdir()) }
        try {
            val client = EspnClient(http, Json, cache)
            val game = parseTennis(tennisFixture(), atp).single()
            assertEquals(game.tennis, client.match(game).value.game!!.tennis)
            assertTrue(client.teams(atp).isEmpty())
            assertEquals(1, urls.size)
            assertTrue(urls.single().contains("/tennis/atp/scoreboard?dates="))
        } finally { cache.deleteRecursively() }
    }
}
