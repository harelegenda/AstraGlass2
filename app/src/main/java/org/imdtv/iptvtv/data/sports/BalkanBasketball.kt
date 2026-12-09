package org.imdtv.iptvtv.data.sports

import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal val BALKAN_BASKETBALL_IDS = setOf("basketball/aba", "basketball/aba2", "basketball/bih-liga",
    "basketball/hr-liga", "basketball/srb-kls", "basketball/bcl", "basketball/fiba-eurobasket", "basketball/fiba-wc")
internal fun usesBalkanBasketball(l: League) = l.id in BALKAN_BASKETBALL_IDS
private const val LIVE_AGE = 25_000L
private const val FINISHED_AGE = 86_400_000L
private fun JsonElement?.field(k: String) = (this as? JsonObject)?.get(k)
private fun JsonElement?.text(k: String) = (field(k) as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.number(k: String) = text(k)?.toDoubleOrNull()?.toInt()
private fun JsonElement?.items(k: String) = (field(k) as? JsonArray).orEmpty()
private suspend fun <T> safely(block: suspend () -> T): T? = runCatching { block() }.getOrElse {
    if (it is CancellationException) throw it
    null
}
private fun gameState(s: String?) = when (s?.uppercase(Locale.US)) {
    "IN", "LIVE", "INPROGRESS", "IN_PROGRESS", "1" -> GameState.IN
    "POST", "FINAL", "FINISHED", "COMPLETE", "COMPLETED", "ENDED", "3" -> GameState.POST
    else -> GameState.PRE
}
private fun dateString(millis: Long, pattern: String) = SimpleDateFormat(pattern, Locale.US).format(java.util.Date(millis))

/** Raw JSON files live in the app cache, with independent namespaces and no database changes. */
private class BasketballJsonCache(http: OkHttpClient, private val json: Json, private val dir: File) {
    private val client = http.newBuilder().callTimeout(6, TimeUnit.SECONDS).connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS).build()
    private val memory = ConcurrentHashMap<String, Fetched<JsonElement>>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    suspend fun get(url: String, cacheOnly: Boolean = false, age: (JsonElement) -> Long = { LIVE_AGE }): Fetched<JsonElement>? = safely {
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        locks.getOrPut(key) { Mutex() }.withLock {
            withContext(Dispatchers.IO) {
                val file = File(dir, "$key.json")
                val atomic = AtomicFile(file)
                val cached = memory[key] ?: runCatching {
                    val root = atomic.openRead().bufferedReader(Charsets.UTF_8).use { json.parseToJsonElement(it.readText()) }
                    Fetched(root, file.lastModified(), false)
                }.getOrNull()?.also { memory[key] = it }
                if (cached != null && (cacheOnly || System.currentTimeMillis() - cached.updatedAt < age(cached.value)))
                    return@withContext cached.copy(stale = System.currentTimeMillis() - cached.updatedAt >= age(cached.value))
                if (cacheOnly) return@withContext null
                val fresh = safely {
                    val root = client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                        check(response.isSuccessful) { "Basketball request failed" }
                        json.parseToJsonElement(requireNotNull(response.body).string())
                    }
                    require(root is JsonObject) { "Invalid basketball response" }
                    require(root["games"] is JsonArray || root["standings"] is JsonArray || root["events"] is JsonArray || root["tm"] is JsonObject) { "Missing basketball data" }
                    val fetched = Fetched<JsonElement>(root, System.currentTimeMillis(), false)
                    // A full disk must not discard a successful network response.
                    runCatching {
                        dir.mkdirs()
                        val out = atomic.startWrite()
                        try { out.write(root.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(out) }
                        catch (e: Exception) { atomic.failWrite(out); throw e }
                        file.setLastModified(fetched.updatedAt)
                    }
                    memory[key] = fetched
                    fetched
                }
                fresh ?: cached?.copy(stale = true)
            }
        }
    }
}

data class FibaLiveSnapshot(val state: GameState, val detail: String, val homeScore: String?, val awayScore: String?,
    val basketball: BasketballResult, val stats: List<StatLine>)

/** Optional Genius Sports enrichment; a failed response never replaces the base game. */
class FibaLiveStatsClient(http: OkHttpClient, json: Json, cacheDir: File) {
    private val cache = BasketballJsonCache(http, json, cacheDir)
    suspend fun game(gameId: String, cacheOnly: Boolean = false): Fetched<FibaLiveSnapshot>? = safely {
        require(gameId.matches(Regex("[0-9]+")))
        val fetched = cache.get("https://fibalivestats.dcd.shared.geniussports.com/data/$gameId/data.json", cacheOnly) {
            if (gameState(it.text("gs") ?: it.text("status")) == GameState.POST) FINISHED_AGE else LIVE_AGE
        } ?: return@safely null
        val root = fetched.value
        val home = requireNotNull(root.field("tm").field("1"))
        val away = requireNotNull(root.field("tm").field("2"))
        val status = requireNotNull(root.text("gs") ?: root.text("status"))
        require(status.uppercase(Locale.US) in setOf("PRE", "SCHEDULED", "NOT_STARTED", "IN", "LIVE", "INPROGRESS", "IN_PROGRESS", "POST", "FINAL", "FINISHED", "COMPLETE", "COMPLETED", "ENDED"))
        val state = gameState(status)
        val period = root.number("period") ?: root.field("period").number("current") ?: 0
        val clock = root.text("clock") ?: root.field("clock").text("displayValue").orEmpty()
        val detail = when (state) { GameState.POST -> "FT"; GameState.PRE -> ""; GameState.IN ->
            "${if (period > 4) "OT${period - 4}" else "Q$period"} $clock".trim() }
        fun points(t: JsonElement, k: String): Int? = if (state == GameState.PRE) null else t.number(k) ?: t.field("periods").number(k)
        val periods = (listOf("p1", "p2", "p3", "p4") + (1..3).map { "ot$it" }).mapIndexedNotNull { index, key ->
            val h = points(home, key); val a = points(away, key)
            if (index >= 4 && h == null && a == null) null else BasketballPeriod(h, a)
        }
        fun total(t: JsonElement, key: String): String = t.field("sTot").text(key) ?: t.text(key).orEmpty()
        val stats = listOf("Rebounds" to "sReboundsTotal", "Assists" to "sAssists", "Steals" to "sSteals",
            "Turnovers" to "sTurnovers", "Blocks" to "sBlocks", "2FG%" to "sTwoPointersPercentage",
            "3FG%" to "sThreePointersPercentage", "FT%" to "sFreeThrowsPercentage").mapNotNull { (label, key) ->
            val h = total(home, key); val a = total(away, key)
            if (h.isEmpty() && a.isEmpty()) null else StatLine(label, h, a)
        }
        Fetched(FibaLiveSnapshot(state, detail, home.text("score") ?: home.field("sTot").text("sPoints"),
            away.text("score") ?: away.field("sTot").text("sPoints"), BasketballResult(periods), stats), fetched.updatedAt, fetched.stale)
    }
}

/** Feed: games[] and flat standings[] rows, both keyed by the full competitionId. */
class BalkanBasketballClient(http: OkHttpClient, json: Json, cacheDir: File, private val feedUrl: String = "",
    private val liveStats: FibaLiveStatsClient = FibaLiveStatsClient(http, json, File(cacheDir, "live-stats"))) {
    private val cache = BasketballJsonCache(http, json, File(cacheDir, "feed"))
    private val liveIds = ConcurrentHashMap<String, String>()
    private suspend fun feed(cacheOnly: Boolean = false) = if (feedUrl.isBlank()) null else cache.get(feedUrl, cacheOnly)
    private val knownGames = ConcurrentHashMap<String, Game>()
    private fun side(j: JsonElement?, score: String? = null): Side {
        val name = requireNotNull(j.text("name") ?: j.text("displayName"))
        val id = j.text("id") ?: normTeam(name).replace(' ', '-')
        return Side("bb-$id", name, j.text("short") ?: j.text("shortName") ?: name,
            j.text("abbr") ?: j.text("abbreviation") ?: name.take(3).uppercase(Locale.US), j.text("logo"), score)
    }
    private fun games(root: JsonElement, l: League) = root.items("games").filter { it.text("competitionId") == l.id }.mapNotNull { j ->
        runCatching {
            val id = "bb-${l.slug}-${requireNotNull(j.text("gameId"))}"
            j.text("liveStatsGameId")?.takeIf { it.isNotBlank() }?.let { liveIds[id] = it }
            val periods = j.items("periods").map { BasketballPeriod(it.number("home") ?: it.number("homeScore"), it.number("away") ?: it.number("awayScore")) }
            Game(id, l, l.name, null, requireNotNull(j.text("startEpochMillis")?.toLongOrNull()), gameState(j.text("status")),
                j.text("statusDetail").orEmpty(), side(j.field("homeTeam"), j.text("homeScore")), side(j.field("awayTeam"), j.text("awayScore")),
                emptyList(), basketball = periods.takeIf { it.isNotEmpty() }?.let(::BasketballResult))
        }.getOrNull()
    }
    private suspend fun enrich(g: Game, cacheOnly: Boolean = false): Fetched<FibaLiveSnapshot>? =
        liveIds[g.id]?.let { liveStats.game(it, cacheOnly) }
    private fun apply(g: Game, s: FibaLiveSnapshot) = g.copy(state = s.state, detail = s.detail,
        home = g.home.copy(score = s.homeScore ?: g.home.score), away = g.away.copy(score = s.awayScore ?: g.away.score), basketball = s.basketball)

    suspend fun day(l: League, date: String, cacheOnly: Boolean = false): Fetched<List<Game>>? = safely {
        require(usesBalkanBasketball(l))
        val base = feed(cacheOnly)
        val primary = base?.let { games(it.value, l).filter { g -> dateString(g.start, "yyyy-MM-dd") == date } }.orEmpty()
        val fallback = if (primary.isEmpty() && l.slug in setOf("fiba-eurobasket", "fiba-wc")) fiba(l, date, cacheOnly) else null
        if (base == null && fallback == null) return@safely null
        var updated = (fallback ?: base)!!.updatedAt
        var stale = (fallback ?: base)!!.stale
        val result = (if (primary.isEmpty()) fallback?.value.orEmpty() else primary).map { g ->
            val live = if (g.state == GameState.IN) enrich(g, cacheOnly) else null
            if (live != null) { updated = minOf(updated, live.updatedAt); stale = stale || live.stale; apply(g, live.value) } else g
        }
        result.forEach { knownGames[it.id] = it }
        Fetched(result, updated, stale)
    }

    private suspend fun fiba(l: League, date: String, cacheOnly: Boolean): Fetched<List<Game>>? = safely {
        val fetched = cache.get("https://site.api.espn.com/apis/site/v2/sports/basketball/fiba/scoreboard?dates=${date.replace("-", "")}", cacheOnly) ?: return@safely null
        val root = fetched.value
        val events = root.items("events").filter { event ->
            // Unknown competitions fail closed: never relabel Olympics or club games as World Cup.
            val metadata = listOf(event.field("league"), event.field("leagues"), event.field("season"), event.field("seasonType"),
                event.field("tournament"), event.field("notes"), event.field("competitions")?.let { c ->
                    JsonArray((c as? JsonArray).orEmpty().map { comp -> JsonObject(listOf("notes", "type", "groups", "tournament").associateWith { comp.field(it) ?: JsonNull }) })
                }, root.field("leagues"), root.field("season")).joinToString(" ").lowercase(Locale.US)
            val tournament = if (l.slug == "fiba-eurobasket") "eurobasket" in metadata || "european championship" in metadata
                else "world cup" in metadata || "world championship" in metadata
            tournament && event.items("competitions").firstOrNull().items("competitors").let { competitors ->
                competitors.size == 2 && competitors.all { nationalTeam(it.field("team")) }
            }
        }
        val filtered = JsonObject((root as JsonObject).toMutableMap().apply { put("events", JsonArray(events)) })
        val parsed = parseScoreboard(filtered, l).filter { dateString(it.start, "yyyy-MM-dd") == date }.map { g ->
            val event = events.firstOrNull { it.text("id") == g.id }
            val competitors = event.items("competitions").firstOrNull().items("competitors")
            val h = competitors.firstOrNull { it.text("homeAway") == "home" }.items("linescores")
            val a = competitors.firstOrNull { it.text("homeAway") == "away" }.items("linescores")
            val periods = (0 until maxOf(h.size, a.size)).map { BasketballPeriod(h.getOrNull(it).number("value"), a.getOrNull(it).number("value")) }
            g.copy(id = "bb-${l.slug}-espn-${g.id}", basketball = periods.takeIf { it.isNotEmpty() }?.let(::BasketballResult))
        }
        Fetched(parsed, fetched.updatedAt, fetched.stale)
    }
    private fun nationalTeam(team: JsonElement?): Boolean {
        val name = normTeam(team.text("displayName") ?: team.text("name").orEmpty())
        val countries = Locale.getISOCountries().map { normTeam(Locale("", it).getDisplayCountry(Locale.US)) }
        return name in countries || name in setOf("usa", "united states", "turkey", "turkiye", "czech republic", "great britain", "kosovo", "chinese taipei", "ivory coast", "cape verde", "south korea", "dr congo") ||
            BASKETBALL_ALIAS_GROUPS.takeLast(5).any { group -> group.any { normTeam(it) == name } }
    }

    suspend fun match(g: Game): Fetched<Match> {
        val base = safely { day(g.league, dateString(g.start, "yyyy-MM-dd")) }
        val current = base?.value?.firstOrNull { it.id == g.id } ?: g
        val live = enrich(current)
        val game = live?.let { apply(current, it.value) } ?: current
        return Fetched(Match(game, emptyList(), live?.value?.stats.orEmpty(), null), live?.updatedAt ?: base?.updatedAt ?: System.currentTimeMillis(),
            live?.stale ?: base?.stale ?: true)
    }
    suspend fun standings(l: League): Fetched<List<Table>> {
        val f = safely { feed() }
        val rows = f?.value.items("standings").filter { it.text("competitionId") == l.id }
        val tables = rows.groupBy { it.text("groupName") ?: l.name }.map { (group, entries) ->
            Table(group, entries.mapNotNull { j -> runCatching {
                val pf = j.number("pointsFor"); val pa = j.number("pointsAgainst")
                TableRow(requireNotNull(j.number("rank")), side(j.field("team")), mapOf("gamesPlayed" to j.text("played").orEmpty(),
                    "wins" to j.text("wins").orEmpty(), "losses" to j.text("losses").orEmpty(), "pointsFor" to j.text("pointsFor").orEmpty(),
                    "pointsAgainst" to j.text("pointsAgainst").orEmpty(), "pointDifferential" to if (pf != null && pa != null) (pf - pa).toString() else ""))
            }.getOrNull() }.sortedBy { it.rank })
        }
        return Fetched(tables, f?.updatedAt ?: System.currentTimeMillis(), f?.stale ?: true)
    }
    suspend fun teams(l: League): List<Side> = safely {
        val f = feed()
        if (l.slug.startsWith("fiba-")) day(l, dateString(System.currentTimeMillis(), "yyyy-MM-dd"))
        (f?.let { games(it.value, l).flatMap { g -> listOf(g.home, g.away) } }.orEmpty() +
            knownGames.values.filter { it.league.id == l.id }.flatMap { listOf(it.home, it.away) } + standings(l).value.flatMap { it.rows.map { r -> r.team } })
            .distinctBy { it.id }.map { it.copy(score = null) }
    }.orEmpty()
    suspend fun form(l: League, teams: Set<String>): Map<String, String> = safely {
        val base = feed()?.let { games(it.value, l) }.orEmpty()
        if (base.isEmpty() && l.slug.startsWith("fiba-")) {
            val date = Calendar.getInstance()
            repeat(7) {
                day(l, dateString(date.timeInMillis, "yyyy-MM-dd"))
                date.add(Calendar.DAY_OF_YEAR, -1)
            }
        }
        val games = (base + knownGames.values.filter { it.league.id == l.id }).distinctBy { it.id }
            .filter { it.state == GameState.POST }.sortedByDescending { it.start }
        teams.associateWith { id -> games.filter { (it.home.id == id || it.away.id == id) && it.home.score?.toIntOrNull() != null && it.away.score?.toIntOrNull() != null }
            .take(5).reversed().joinToString("") { if ((it.home.score!!.toInt() > it.away.score!!.toInt()) == (it.home.id == id)) "W" else "L" } }
    }.orEmpty()
}

private val BASKETBALL_ALIAS_GROUPS = listOf(
    "Partizan|Partizan Mozzart Bet", "Crvena Zvezda|Red Star|Roter Stern", "Buducnost|Budućnost|Buducnost VOLI|Budućnost Podgorica",
    "Cedevita Olimpija|Olimpija Ljubljana", "Bosna|KK Bosna|Bosna Sarajevo|Bosna Visit Sarajevo|KK Bosna Visit Sarajevo|BOSNA BH Telecom Sarajevo",
    "Igokea|Igokea m:tel", "KK Zadar|Zadar", "KK Split|Split", "SC Derby|Studentski centar", "Mega|Mega MIS",
    "Borac|Borac Mozzart|Borac Čačak", "Mornar|Mornar-Barsko zlato", "HKK Široki|Siroki", "Borac Banja Luka|KK Borac Banja Luka",
    "OKK Sloboda|Sloboda Tuzla", "Bosnia and Herzegovina|Bosna i Hercegovina|Bosnien und Herzegowina|BiH|Bosnia",
    "Croatia|Hrvatska|Kroatien", "Serbia|Srbija|Serbien", "Slovenia|Slovenija|Slowenien", "Montenegro|Crna Gora"
).map { it.split('|') }
internal fun basketballAliases(side: Side): List<String> {
    val source = (listOf(side.name, side.short) + euroLeagueAliases(side)).map(::normTeam)
    return BASKETBALL_ALIAS_GROUPS.filter { group -> group.any { normTeam(it) in source } }.flatten()
}
