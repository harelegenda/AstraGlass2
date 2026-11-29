package org.imdtv.iptvtv.data.sports

import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.*
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

internal fun usesEuroLeague(l: League) = l.id in setOf("basketball/euroleague", "basketball/eurocup")
internal data class EuroCompetition(val league: League, val code: String, val prefix: String)
internal fun euroCompetition(l: League): EuroCompetition {
    require(usesEuroLeague(l))
    return if (l.slug == "eurocup") EuroCompetition(l, "U", "ec-") else EuroCompetition(l, "E", "el-")
}
private fun JsonElement?.field(k: String) = (this as? JsonObject)?.get(k)
private fun JsonElement?.text(k: String) = (field(k) as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.number(k: String) = text(k)?.toIntOrNull()
private fun JsonElement?.items(k: String) = (field(k) as? JsonArray).orEmpty()
private val euroLeague get() = LEAGUES.first { it.id == "basketball/euroleague" }
private fun JsonElement?.crest(): String? = sequenceOf(
    field("images").text("crest"), field("images").text("logo"), text("crest"), text("logo")
).mapNotNull { it?.trim() }.firstOrNull { it.startsWith("https://") || it.startsWith("http://") }

internal fun parseEuroGame(j: JsonElement, league: League = euroLeague): Game? = runCatching {
    val config = euroCompetition(league)
    val season = j.field("season").text("code") ?: return null
    require(season.startsWith(config.code))
    val code = j.number("gameCode") ?: return null
    val played = j.text("played") == "true"
    fun side(key: String): Side {
        val part = j.field(key); val club = part.field("club")
        val id = requireNotNull(club.text("code")); val name = requireNotNull(club.text("name"))
        return Side("${config.prefix}$id", name, club.text("abbreviatedName") ?: name, club.text("tvCode") ?: id,
            club.crest(), if (played) part.text("score") else null)
    }
    val home = side("local"); val away = side("road")
    fun partial(key: String, n: Int) = j.field(key).field("partials").number("partials$n")
    val periods = (1..4).map { BasketballPeriod(if (played) partial("local", it) else null, if (played) partial("road", it) else null) }.toMutableList()
    val h = j.field("local").field("partials").field("extraPeriods") as? JsonObject
    val a = j.field("road").field("partials").field("extraPeriods") as? JsonObject
    (h.orEmpty().keys + a.orEmpty().keys).sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 }.forEach { k ->
        periods += BasketballPeriod(h?.number(k), a?.number(k))
    }
    Game("${config.prefix}$season-$code", league, league.name, null, Instant.parse(requireNotNull(j.text("utcDate"))).toEpochMilli(),
        if (played) GameState.POST else GameState.PRE, if (played) "FT" else "", home, away, emptyList(), basketball = BasketballResult(periods))
}.getOrNull()

internal fun applyEuroHeader(g: Game, j: JsonElement): Game {
    val live = j.text("Live").equals("true", true)
    val state = if (live) GameState.IN else g.state
    val quarter = j.text("Quarter").orEmpty().trim().filter(Char::isDigit).toIntOrNull()
    fun points(team: String, n: Int): Int? {
        if (state == GameState.PRE || (state == GameState.IN && (quarter == null || n > quarter))) return null
        val current = j.number("ScoreQuarter$n$team") ?: return null
        val previous = if (n == 1) 0 else j.number("ScoreQuarter${n - 1}$team") ?: return null
        return (current - previous).takeIf { it >= 0 }
    }
    val periods = (1..4).map { BasketballPeriod(points("A", it), points("B", it)) }.toMutableList()
    if (quarter != null && quarter > 4 || state == GameState.POST && (j.number("ScoreExtraTimeA") ?: 0) > 0)
        periods += BasketballPeriod(j.number("ScoreExtraTimeA"), j.number("ScoreExtraTimeB"))
    return g.copy(state = state, detail = if (live) "${if ((quarter ?: 0) > 4) "OT" else "Q${quarter ?: "?"}"} ${j.text("RemainingPartialTime").orEmpty()}" else g.detail,
        home = g.home.copy(score = if (state == GameState.PRE) null else j.text("ScoreA") ?: g.home.score),
        away = g.away.copy(score = if (state == GameState.PRE) null else j.text("ScoreB") ?: g.away.score), basketball = BasketballResult(periods))
}

internal fun parseEuroStandings(xml: String): List<Table> {
    val parser = Xml.newPullParser()
    // KXml does not fetch external entities. Never enable document declaration processing.
    parser.setInput(xml.reader())
    val tables = mutableListOf<Table>()
    var group: String? = null
    var rows = mutableListOf<TableRow>()
    var team: MutableMap<String, String>? = null
    var field: String? = null
    while (true) {
        when (parser.nextToken()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.DOCDECL -> error("DOCTYPE is not allowed")
            XmlPullParser.ENTITY_REF -> {
                require(parser.name in setOf("amp", "lt", "gt", "apos", "quot") || parser.name.startsWith("#")) { "Entity references are not allowed" }
                field?.let { key -> team?.let { it[key] = it[key].orEmpty() + requireNotNull(parser.text) } }
            }
            XmlPullParser.START_TAG -> when (parser.name) {
                "standings" -> Unit
                "group" -> { group = parser.getAttributeValue(null, "name").orEmpty(); rows = mutableListOf() }
                "team" -> team = linkedMapOf()
                else -> if (team != null) { field = parser.name; team[field!!] = "" }
            }
            XmlPullParser.TEXT, XmlPullParser.CDSECT -> field?.let { key -> team?.let { it[key] = it[key].orEmpty() + parser.text } }
            XmlPullParser.END_TAG -> when (parser.name) {
                "team" -> {
                    val t = requireNotNull(team); val code = requireNotNull(t["code"])
                    val name = requireNotNull(t["name"])
                    rows += TableRow(t["ranking"]?.toIntOrNull() ?: 0, Side("el-$code", name, name, code, null, null),
                        mapOf("gamesPlayed" to t["totalgames"].orEmpty(), "wins" to t["wins"].orEmpty(), "losses" to t["losses"].orEmpty(),
                            "pointsFor" to t["ptsfavour"].orEmpty(), "pointsAgainst" to t["ptsagainst"].orEmpty(), "pointDifferential" to t["difference"].orEmpty()))
                    team = null; field = null
                }
                "group" -> { tables += Table(requireNotNull(group), rows); group = null }
                else -> field = null
            }
        }
    }
    return tables
}

internal fun parseEuroCupStandings(root: JsonElement, league: League): List<Table> {
    val config = euroCompetition(league)
    require(root.field("teams") is JsonArray) { "Invalid EuroCup standings" }
    return root.items("teams").groupBy { requireNotNull(it.text("groupName")) }.toSortedMap().map { (group, teams) ->
        Table(group, teams.map { t ->
            val club = t.field("club"); val code = requireNotNull(club.text("code")); val name = requireNotNull(club.text("name"))
            TableRow(requireNotNull(t.number("position")), Side("${config.prefix}$code", name, club.text("abbreviatedName") ?: name,
                club.text("tvCode") ?: code, club.crest(), null),
                mapOf("gamesPlayed" to t.text("gamesPlayed").orEmpty(), "wins" to t.text("gamesWon").orEmpty(),
                    "losses" to t.text("gamesLost").orEmpty(), "pointsFor" to t.text("pointsFor").orEmpty(),
                    "pointsAgainst" to t.text("pointsAgainst").orEmpty(), "pointDifferential" to t.text("pointsDifference").orEmpty()))
        }.sortedBy { it.rank })
    }
}

/** Separate raw-response cache. A per-URL lock shares fresh responses across day and match requests. */
class EuroLeagueClient(private val http: OkHttpClient, private val json: Json, private val cacheDir: File,
    private val api: String = "https://api-live.euroleague.net", private val live: String = "https://live.euroleague.net/api",
    private val now: () -> Long = System::currentTimeMillis) {
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private suspend fun get(url: String, age: Long, cacheOnly: Boolean = false): Fetched<String> = locks.getOrPut(url) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            val key = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
            val file = File(cacheDir, key)
            val atomic = AtomicFile(file)
            fun readCached() = atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            // openRead restores the backup after an interrupted write, including on API 25.
            val cached = runCatching { readCached() }.getOrNull()
            if (cached != null && (cacheOnly || now() - file.lastModified() < age))
                return@withContext Fetched(cached, file.lastModified(), cacheOnly)
            try {
                check(!cacheOnly) { "No cached EuroLeague response" }
                val body = http.newCall(Request.Builder().url(url).header("User-Agent", "AstraGlass2/${org.imdtv.iptvtv.BuildConfig.VERSION_NAME} (Android)").build()).execute().use {
                    check(it.isSuccessful) { "HTTP ${it.code}" }; requireNotNull(it.body).string()
                }
                if (body.trimStart().startsWith("<")) parseEuroStandings(body) else json.parseToJsonElement(body)
                cacheDir.mkdirs()
                val out = atomic.startWrite()
                try {
                    out.write(body.toByteArray(Charsets.UTF_8))
                    atomic.finishWrite(out)
                } catch (e: Exception) {
                    atomic.failWrite(out)
                    throw e
                }
                file.setLastModified(now()); Fetched(body, now(), false)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (!file.exists()) throw e
                Fetched(readCached(), file.lastModified(), true)
            }
        }
    }
    private fun season(date: LocalDate, l: League) = "${euroCompetition(l).code}${if (date.monthValue < 7) date.year - 1 else date.year}"
    // One season-wide response, shared by games, teams and XML standings. get() supplies
    // per-URL locking, API-25 AtomicFile persistence and stale/offline recovery.
    private suspend fun logos(season: String, l: League, sides: List<Side>, cacheOnly: Boolean = false): Map<String, String> {
        if (euroCompetition(l).code != "E" || sides.none { it.logo.isNullOrBlank() }) return emptyMap()
        return try {
            val f = get("$api/v2/competitions/E/seasons/$season/clubs", 7 * 24 * 3_600_000L, cacheOnly)
            json.parseToJsonElement(f.value).items("data").mapNotNull { club ->
                val code = club.text("code"); val crest = club.crest()
                if (code == null || crest == null) null else "el-$code" to crest
            }.toMap()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyMap() // Optional artwork must never hide a game or table.
        }
    }
    private fun Side.withLogo(logos: Map<String, String>) = if (logo.isNullOrBlank()) copy(logo = logos[id]) else this
    private suspend fun withLogos(games: List<Game>, season: String, l: League, cacheOnly: Boolean): List<Game> {
        val logos = logos(season, l, games.flatMap { listOf(it.home, it.away) }, cacheOnly)
        return games.map { it.copy(home = it.home.withLogo(logos), away = it.away.withLogo(logos)) }
    }
    private suspend fun games(season: String, l: League, cacheOnly: Boolean = false, age: Long = 6 * 3_600_000L): Fetched<List<Game>> {
        val parts = mutableListOf<Fetched<String>>(); val games = mutableListOf<Game>(); var offset = 0
        do {
            val f = get("$api/v2/competitions/${euroCompetition(l).code}/seasons/$season/games?limit=100&offset=$offset", age, cacheOnly)
            parts += f; val root = json.parseToJsonElement(f.value); val data = root.items("data")
            val total = requireNotNull(root.number("total")); check(data.isNotEmpty() || offset >= total) { "Incomplete EuroLeague pagination" }
            val parsed = data.mapNotNull { parseEuroGame(it, l) }
            check(parsed.size == data.size) { "Invalid EuroLeague schedule entry" }
            check(parsed.none { next -> games.any { it.id == next.id } }) { "Repeated EuroLeague page" }
            games += parsed; offset += data.size
        } while (offset < total)
        return Fetched(withLogos(games.distinctBy { it.id }, season, l, cacheOnly), parts.minOf { it.updatedAt }, parts.any { it.stale })
    }
    private suspend fun header(g: Game, cacheOnly: Boolean = false): Fetched<Game> {
        val f = get("$live/Header?gamecode=${g.id.substringAfterLast('-')}&seasoncode=${g.id.removePrefix(euroCompetition(g.league).prefix).substringBefore('-')}", 60_000, cacheOnly)
        return Fetched(applyEuroHeader(g, json.parseToJsonElement(f.value)), f.updatedAt, f.stale)
    }
    suspend fun day(date: LocalDate, cacheOnly: Boolean = false, l: League = euroLeague): Fetched<List<Game>> {
        val f = games(season(date, l), l, cacheOnly); var stale = f.stale; var updated = f.updatedAt
        val list = f.value.filter { Instant.ofEpochMilli(it.start).atZone(ZoneId.systemDefault()).toLocalDate() == date }.map { g ->
            if (g.state != GameState.POST && now() in (g.start - 15 * 60_000)..(g.start + 6 * 3_600_000)) {
                try {
                    val detail = get("$api/v2/competitions/${euroCompetition(l).code}/seasons/${g.id.removePrefix(euroCompetition(g.league).prefix).substringBefore('-')}/games/${g.id.substringAfterLast('-')}", 60_000, cacheOnly)
                    val fresh = parseEuroGame(json.parseToJsonElement(detail.value), l) ?: error("Invalid EuroLeague game")
                    stale = stale || detail.stale; updated = minOf(updated, detail.updatedAt)
                    if (fresh.state == GameState.POST) fresh else header(fresh, cacheOnly).let { stale = stale || it.stale; updated = minOf(updated, it.updatedAt); it.value }
                }
                catch (e: Exception) { if (e is CancellationException) throw e; stale = true; g }
            } else g
        }
        return Fetched(withLogos(list, season(date, l), l, cacheOnly), updated, stale)
    }
    suspend fun match(g: Game): Fetched<Match> {
        val l = g.league
        val season = g.id.removePrefix(euroCompetition(g.league).prefix).substringBefore('-'); val code = g.id.substringAfterLast('-')
        val f = get("$api/v2/competitions/${euroCompetition(l).code}/seasons/$season/games/$code", if (g.state == GameState.POST) 24 * 3_600_000 else 60_000)
        var game = parseEuroGame(json.parseToJsonElement(f.value), l) ?: error("Invalid EuroLeague game")
        var stale = f.stale; var updated = f.updatedAt
        if (game.state != GameState.POST && now() in (game.start - 15 * 60_000)..(game.start + 6 * 3_600_000)) {
            try { header(game).let { game = it.value; stale = stale || it.stale; updated = minOf(updated, it.updatedAt) } }
            catch (e: Exception) { if (e is CancellationException) throw e; stale = true }
        }
        val stats = mutableListOf<StatLine>()
        if (game.state != GameState.PRE) try {
            val box = get("$live/Boxscore?gamecode=$code&seasoncode=$season", if (game.state == GameState.POST) 24 * 3_600_000 else 60_000)
            stale = stale || box.stale; updated = minOf(updated, box.updatedAt)
            val teams = json.parseToJsonElement(box.value).items("Stats")
            val totals = teams.map { team -> team.items("PlayersStats") }
            for (key in listOf("TotalRebounds", "Assistances", "Steals", "Turnovers", "BlocksFavour")) {
                if (totals.size == 2) stats += StatLine(key, totals[0].sumOf { it.number(key) ?: 0 }.toString(), totals[1].sumOf { it.number(key) ?: 0 }.toString())
            }
        } catch (e: Exception) { if (e is CancellationException) throw e; stale = true }
        game = withLogos(listOf(game), season, l, false).single()
        return Fetched(Match(game, emptyList(), stats, json.parseToJsonElement(f.value).field("venue").text("name")), updated, stale)
    }
    suspend fun standings(l: League = euroLeague): Fetched<List<Table>> {
        val season = season(LocalDate.now(), l)
        if (euroCompetition(l).code == "U") {
            val schedule = games(season, l, age = 15 * 60_000L)
            // Read the cached raw schedule pages as Game intentionally has no provider round/phase fields.
            val rounds = mutableListOf<Int>(); var offset = 0
            var stale = schedule.stale; var updated = schedule.updatedAt
            do {
                val raw = get("$api/v2/competitions/${euroCompetition(l).code}/seasons/$season/games?limit=100&offset=$offset", 15 * 60_000L)
                stale = stale || raw.stale; updated = minOf(updated, raw.updatedAt)
                val root = json.parseToJsonElement(raw.value); val data = root.items("data")
                check(data.isNotEmpty() || offset >= requireNotNull(root.number("total")))
                data.filter { it.text("played") == "true" && it.field("phaseType").text("code") == "RS" }
                    .mapNotNullTo(rounds) { it.number("round") }
                offset += data.size
            } while (offset < requireNotNull(root.number("total")))
            val round = rounds.maxOrNull() ?: return Fetched(emptyList(), updated, stale)
            val f = get("$api/v3/competitions/${euroCompetition(l).code}/seasons/$season/rounds/$round/basicstandings", 15 * 60_000)
            return Fetched(parseEuroCupStandings(json.parseToJsonElement(f.value), l), minOf(updated, f.updatedAt), stale || f.stale)
        }
        val f = get("$api/v1/standings?seasoncode=$season", 15 * 60_000)
        val tables = parseEuroStandings(f.value)
        val logos = logos(season, l, tables.flatMap { it.rows.map { row -> row.team } })
        return Fetched(tables.map { it.copy(rows = it.rows.map { row -> row.copy(team = row.team.withLogo(logos)) }) }, f.updatedAt, f.stale)
    }
    suspend fun teams(l: League = euroLeague): List<Side> = games(season(LocalDate.now(), l), l, age = 24 * 3_600_000).value.flatMap { listOf(it.home, it.away) }.distinctBy { it.id }.map { it.copy(score = null) }
    suspend fun form(teams: Set<String>, l: League = euroLeague): Map<String, String> {
        val games = games(season(LocalDate.now(), l), l).value.filter { it.state == GameState.POST }.sortedByDescending { it.start }
        return teams.associateWith { id -> games.filter { it.home.id == id || it.away.id == id }.take(5).reversed().joinToString("") {
            val home = (it.home.score?.toIntOrNull() ?: 0) > (it.away.score?.toIntOrNull() ?: 0)
            if (home == (it.home.id == id)) "W" else "L"
        } }
    }
}

internal fun euroLeagueAliases(side: Side): List<String> {
    if (side.id.startsWith("ec-")) return when (side.id.removePrefix("ec-")) {
        "BOS" -> "KK Bosna|Bosna|Bosna Sarajevo|Bosna Visit Sarajevo|KK Bosna Visit Sarajevo|BOSNA BH Telecom Sarajevo"
        "BUD" -> "Buducnost|Budućnost|Buducnost VOLI|Budućnost Podgorica"
        "LJU" -> "Cedevita Olimpija|Cedevita|Olimpija Ljubljana"
        "BES" -> "Besiktas|Beşiktaş"
        "TUR" -> "Turk Telekom|Türk Telekom"
        "JOV" -> "Joventut|Joventut Badalona"
        "CAN" -> "Gran Canaria|Dreamland Gran Canaria"
        "HAP" -> "Hapoel Jerusalem|Hapoel Yerushalayim"
        "ULM" -> "Ratiopharm Ulm|Ulm"
        "BUR" -> "JL Bourg|Bourg en Bresse|Bourg"
        "PAO" -> "PAOK|PAOK Thessaloniki"
        else -> ""
    }.split('|').filter { it.isNotBlank() }
    if (!side.id.startsWith("el-")) return emptyList()
    return when (side.id.removePrefix("el-")) {
        "RED" -> "Crvena Zvezda|Roter Stern|Red Star"
        "PAR" -> "Partizan Mozzart Bet|Partizan"
        "MUN" -> "Bayern Munich|Bayern München|Bayern Muenchen|Bayern"
        "MAD" -> "Real Madrid"
        "OLY" -> "Olympiacos|Olympiakos"
        "PAN" -> "Panathinaikos"
        "ULK" -> "Fenerbahce|Fenerbahçe"
        "IST" -> "Anadolu Efes|Efes"
        "ZAL" -> "Zalgiris Kaunas|Zalgiris"
        "VIR" -> "Virtus Bologna|Virtus"
        "MIL" -> "Olimpia Milano|Milano|Armani Milan"
        "BAS" -> "Baskonia"
        "TEL" -> "Maccabi Tel Aviv|Maccabi"
        "ASV" -> "ASVEL|Villeurbanne"
        "MCO" -> "AS Monaco|Monaco"
        "PRS" -> "Paris Basketball|Paris"
        else -> ""
    }.split('|').filter { it.isNotBlank() }
}
