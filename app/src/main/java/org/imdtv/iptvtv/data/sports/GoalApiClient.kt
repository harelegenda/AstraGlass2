package org.imdtv.iptvtv.data.sports

import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.*

internal val goalLeagues = mapOf("soccer/cro.1" to "cmr77dwa300hcrx06k4a5z7z4", "soccer/bih.1" to "cmr77dxi400w7rx06lxedeerx")
internal fun usesGoal(l: League) = l.id in goalLeagues
private fun JsonElement?.field(k: String) = (this as? JsonObject)?.get(k)
private fun JsonElement?.text(k: String) = (field(k) as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.items() = (this as? JsonArray).orEmpty()
private fun writeAtomic(file: File, body: String) {
    file.parentFile!!.mkdirs()
    val a = AtomicFile(file); val out = a.startWrite()
    try { out.write(body.toByteArray(Charsets.UTF_8)); a.finishWrite(out) }
    catch (e: Exception) { a.failWrite(out); throw e }
}

class GoalApiRateGate(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private fun read(): JsonElement? = try { Json.parseToJsonElement(AtomicFile(file).openRead().bufferedReader().use { it.readText() }) }
        catch (e: java.io.FileNotFoundException) { if (file.exists()) throw IOException("GOAL budget unavailable") else null }
    @Synchronized fun reserve() {
        val time = now(); val day = Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC).toLocalDate().toString()
        val old = read()
        if (time < (old.text("at")?.toLongOrNull() ?: 0) || time < (old.text("blocked")?.toLongOrNull() ?: 0)) throw IOException("GOAL budget blocked")
        val count = if (old.text("day") == day) old.text("count")!!.toInt() else 0
        if (count >= 850) throw IOException("GOAL daily budget exhausted")
        writeAtomic(file, buildJsonObject { put("day", day); put("count", count + 1); put("at", time); put("blocked", 0) }.toString())
    }
    @Synchronized fun observe(remaining: String?, retry: String?) {
        val old = read() as? JsonObject ?: return
        val time = now()
        val until = retry?.toLongOrNull()?.let { time + it.coerceIn(0, 86400) * 1000 }
            ?: retry?.let { runCatching { ZonedDateTime.parse(it, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() }
        val exhausted = remaining?.toLongOrNull()?.let { it <= 0 } == true
        val midnight = Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        writeAtomic(file, JsonObject(old + ("blocked" to JsonPrimitive(maxOf(old.text("blocked")?.toLongOrNull() ?: 0, until ?: 0, if (exhausted) midnight else 0)))).toString())
    }
}

class GoalApiCache(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    // One app-wide lock shares both successful misses and failure backoff across concurrent callers.
    private val lock = Mutex()
    private data class Entry(val body: JsonElement, val at: Long, val expires: Long)
    private val ram = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Entry>?) = size > 32
    }
    private val failures = mutableMapOf<String, Long>()
    private val failureCounts = mutableMapOf<String, Int>()
    suspend fun get(key: String, ttl: Long, only: Boolean = false, expiry: (JsonElement, Long) -> Long = { _, t -> t + ttl }, merge: (JsonElement?, JsonElement) -> JsonElement = { _, fresh -> fresh }, fetch: suspend () -> JsonElement): Fetched<JsonElement> = withContext(Dispatchers.IO) { lock.withLock {
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(dir, "$name.json")
        val saved = ram[key] ?: runCatching {
            val r = Json.parseToJsonElement(AtomicFile(file).openRead().bufferedReader().use { it.readText() })
            require(r.text("schema") == "1")
            Entry(r.field("body")!!, r.text("at")!!.toLong(), r.text("expires")!!.toLong())
        }.getOrNull()?.also { ram[key] = it }
        val time = now()
        if (!only && saved != null && time >= saved.at && time < saved.expires) return@withLock Fetched(saved.body, saved.at, false)
        try {
            if (only || time < (failures[key] ?: 0)) throw IOException("GOAL cache only")
            val body = merge(saved?.body, fetch()); val at = now(); val e = Entry(body, at, expiry(body, at))
            writeAtomic(file, buildJsonObject { put("schema", 1); put("at", at); put("expires", e.expires); put("body", body) }.toString())
            ram[key] = e; failures.remove(key); failureCounts.remove(key); Fetched(body, at, false)
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            if (!only && time >= (failures[key] ?: 0)) {
                val count = ((failureCounts[key] ?: 0) + 1).coerceAtMost(4)
                failureCounts[key] = count; failures[key] = time + minOf(3_600_000L, 600_000L * (1L shl (count - 1)))
            }
            saved?.let { Fetched(it.body, it.at, true) } ?: throw IOException("GOAL data unavailable")
        }
    } }
}

internal fun parseGoalGames(root: JsonElement, league: League): List<Game> = root.items().mapNotNull { m ->
    val id = m.text("id")?.takeIf { it.isNotBlank() && ':' !in it } ?: return@mapNotNull null
    val start = runCatching { Instant.parse(m.text("kickoffUtc")).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
    fun side(prefix: String): Side? {
        val team = m.field(prefix + "Team")
        val tid = (m.text(prefix + "TeamId") ?: team.text("id"))?.takeIf { it.isNotBlank() && ':' !in it } ?: return null
        val name = m.text(prefix + "TeamName") ?: team.text("name") ?: return null
        return Side("ga-$tid", name, name, "", team.text("badge") ?: m.text(if (prefix == "home") "teamHomeBadge" else "teamAwayBadge"), m.text(prefix + "TeamScore"))
    }
    val status = m.text("matchStatus").orEmpty().uppercase()
    val period = m.text("matchPeriod").orEmpty().uppercase()
    val state = when (status) { "FINISHED", "FT", "AFTER_EXTRA_TIME", "AFTER_PENALTIES", "AFTER_ET", "AFTER_PEN", "AWARDED" -> GameState.POST; "LIVE", "IN_PLAY", "HALFTIME" -> GameState.IN; else -> GameState.PRE }
    val detail = when { state == GameState.POST -> "FT"; state != GameState.IN -> status.takeIf { it in setOf("POSTPONED", "CANCELLED", "SUSPENDED") }.orEmpty(); period == "HALF_TIME" || period == "HALFTIME" -> "HT"; else -> m.text("matchElapsed")?.let { it + (m.text("matchExtra")?.let { x -> "+$x" } ?: "") + "'" } ?: "LIVE" }
    Game("ga-$id", league, league.name, m.text("leagueLogo"), start, state, detail, side("home") ?: return@mapNotNull null, side("away") ?: return@mapNotNull null, emptyList())
}
internal fun goalForm(games: List<Game>, teams: Set<String>, now: Long): Map<String, String> = teams.associateWith { id ->
    games.filter { it.state == GameState.POST && it.start <= now && (it.home.id == id || it.away.id == id) }.distinctBy { it.id }.sortedByDescending { it.start }.take(5).mapNotNull {
        val h = it.home.score?.toIntOrNull(); val a = it.away.score?.toIntOrNull()
        if (h == null || a == null) null else if (h == a) "D" else if ((h > a) == (it.home.id == id)) "W" else "L"
    }.reversed().joinToString("")
}
internal fun parseGoalTable(root: JsonElement, league: League): List<Table> = root.items().groupBy { (it.text("season") ?: "") + " " + (it.text("stageName") ?: "") + " " + (it.text("leagueRound") ?: "") }.mapNotNull { (stage, entries) ->
    val rows = entries.mapNotNull { r ->
        val id = r.text("teamId")?.takeIf { it.isNotBlank() && ':' !in it } ?: return@mapNotNull null
        val name = r.text("teamName") ?: return@mapNotNull null
        val keys = listOf("gamesPlayed" to "overallLeaguePlayed", "wins" to "overallLeagueW", "ties" to "overallLeagueD", "losses" to "overallLeagueL", "pointsFor" to "overallLeagueGF", "pointsAgainst" to "overallLeagueGA", "points" to "overallLeaguePTS")
        val stats = keys.mapNotNull { (k,v) -> r.text(v)?.let { k to it } }.toMap().toMutableMap()
        val gf = stats["pointsFor"]?.toIntOrNull(); val ga = stats["pointsAgainst"]?.toIntOrNull()
        if (gf != null && ga != null) stats["pointDifferential"] = (gf-ga).toString()
        TableRow(r.text("overallLeaguePosition")?.toIntOrNull() ?: return@mapNotNull null, Side("ga-$id", name, name, "", r.field("team").text("badge"), null), stats)
    }.sortedBy { it.rank }
    if (rows.isEmpty()) null else Table((league.name + " " + stage.trim()).trim(), rows)
}

private fun mergeGoalDetail(old: JsonElement?, fresh: JsonElement): JsonElement {
    if (fresh is JsonNull || fresh is JsonPrimitive && fresh.content.isBlank()) return old ?: fresh
    if (fresh is JsonObject && old is JsonObject) return JsonObject(old + fresh.mapValues { (k,v) -> mergeGoalDetail(old[k],v) })
    // Explicit empty event/lineup arrays remain authoritative (provider corrections).
    return fresh
}

// Detail adapters are deliberately separate from list parsing: opening a match is the only caller.
private fun JsonElement?.clean(k: String) = text(k)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
private fun JsonElement?.firstText(vararg keys: String): String? = keys.firstNotNullOfOrNull { clean(it) }
private fun JsonElement?.person(): String? = (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: firstText("name", "playerName", "displayName")
private fun goalMinute(e: JsonElement): Pair<Int, Int> {
    val parts = Regex("[0-9]+").findAll(e.firstText("minute", "matchMinute", "time") ?: e.field("time").text("elapsed").orEmpty()).map { it.value.toIntOrNull() ?: 0 }.toList()
    return (parts.firstOrNull() ?: 0) to (e.firstText("extraMinute", "extra", "injuryTime")?.toIntOrNull() ?: e.field("time").text("extra")?.toIntOrNull() ?: parts.getOrNull(1) ?: 0)
}
internal fun parseGoalMatch(raw: JsonElement, base: Game): Match {
    // Supply missing fixture identity fields before using the established game parser.
    val defaults = buildJsonObject {
        put("id", base.id.removePrefix("ga-")); put("kickoffUtc", Instant.ofEpochMilli(base.start).toString())
        put("homeTeamId", base.home.id.removePrefix("ga-")); put("homeTeamName", base.home.name)
        put("awayTeamId", base.away.id.removePrefix("ga-")); put("awayTeamName", base.away.name)
        put("matchStatus", when(base.state) { GameState.IN -> "LIVE"; GameState.POST -> "FINISHED"; else -> "SCHEDULED" })
    }
    val supplied = (raw as? JsonObject).orEmpty().filterValues { it !is JsonNull && (it !is JsonPrimitive || it.content.isNotBlank()) }
    val parsed = parseGoalGames(JsonArray(listOf(JsonObject(defaults + supplied))), base.league).singleOrNull()
    fun merge(old: Side, new: Side) = old.copy(score = new.score ?: old.score, logo = new.logo ?: old.logo)
    val game = parsed?.let { base.copy(start=it.start, state=it.state, detail=if (raw.clean("matchStatus") == null && raw.clean("matchElapsed") == null && raw.clean("matchPeriod") == null) base.detail else it.detail, home=merge(base.home,it.home), away=merge(base.away,it.away)) } ?: base
    val ordered = raw.field("events").items().withIndex().sortedWith(compareByDescending<IndexedValue<JsonElement>> { goalMinute(it.value).first }.thenByDescending { goalMinute(it.value).second }.thenBy { it.index })
    val events = ordered.mapNotNull { (_, e) ->
        val type = e.firstText("type", "eventType", "event")?.lowercase()?.replace('_','-')?.replace(' ','-').orEmpty()
        val detail = e.firstText("detail", "cardType").orEmpty().lowercase()
        val kind = when {
            "goal" in type -> EventKind.GOAL
            "red" in type || "second-yellow" in type || "yellow-red" in type || "red" in detail || "second yellow" in detail -> EventKind.RED
            "yellow" in type || "yellow" in detail -> EventKind.YELLOW
            "sub" in type -> EventKind.SUB
            else -> return@mapNotNull null
        }
        val (minute, extra) = goalMinute(e)
        val who = if (kind == EventKind.SUB) listOf(e.field("playerIn").person() ?: e.clean("playerInName").orEmpty(), e.field("playerOut").person() ?: e.clean("playerOutName").orEmpty())
            else listOf(e.field("player").person() ?: e.firstText("playerName", "goalGetterName").orEmpty())
        val tid = e.clean("teamId") ?: e.field("team").clean("id")
        val team = tid?.let { "ga-" + it.removePrefix("ga-") }?.takeIf { it == game.home.id || it == game.away.id }
        e.clean("id") to KeyEvent(kind, "$minute" + (if(extra > 0) "+$extra" else "") + "'", team, who)
    }.distinctBy { it.first ?: it.second }.map { it.second }
    val sheets = listOf(game.home,game.away).map { side ->
        val prefix = if(side.id == game.home.id) "home" else "away"
        val all = raw.field("lineups")
        val sheet = all.items().find { "ga-" + (it.clean("teamId") ?: it.field("team").clean("id")) == side.id }
            ?: all.field(prefix) ?: all.field(prefix + "Team")
        fun players(key: String, starter: Boolean) = sheet.field(key).items().mapNotNull { p ->
            val player = p.field("player") ?: p
            val name = player.person() ?: return@mapNotNull null
            val pos = p.firstText("position") ?: player.clean("position").orEmpty()
            Player(p.firstText("number", "jersey") ?: player.firstText("number", "jersey").orEmpty(), name,
                if(pos.uppercase() in setOf("GK", "GOALKEEPER", "G")) "G" else pos.uppercase(), starter,
                p.firstText("formationPlace", "place")?.toIntOrNull() ?: 0,
                p.text("subbedIn") == "true" || events.any { it.kind == EventKind.SUB && it.teamId == side.id && it.who.firstOrNull() == name },
                p.text("subbedOut") == "true" || events.any { it.kind == EventKind.SUB && it.teamId == side.id && it.who.getOrNull(1) == name })
        }
        TeamSheet(side, sheet.clean("formation"), players(if(sheet.field("starters") != null) "starters" else "startXI",true),
            players(if(sheet.field("subs") != null) "subs" else "substitutes",false).take(10), emptyList())
    }
    val statistics = raw.field("statistics")
    fun number(v: String?) = v?.trim()?.removeSuffix("%")?.trim()?.takeIf { it.toDoubleOrNull()?.isFinite() == true }
    val definitions = listOf("Ball possession" to listOf("ballPossession","possession","Ball Possession"), "Shots" to listOf("totalShots","shots","Total Shots"),
        "Shots on target" to listOf("shotsOnTarget","shotsOnGoal","Shots on Goal"), "Corners" to listOf("corners","cornerKicks","Corner Kicks"),
        "Fouls" to listOf("fouls","Fouls"), "Offsides" to listOf("offsides","Offsides"), "Saves" to listOf("saves","goalkeeperSaves","Goalkeeper Saves"))
    fun value(prefix: String, keys: List<String>): String? {
        val side = if(prefix == "home") game.home else game.away
        val team = statistics.items().find { "ga-" + (it.clean("teamId") ?: it.field("team").clean("id")) == side.id }
        val obj = statistics.field(prefix) ?: team
        return keys.firstNotNullOfOrNull { k -> number(obj.clean(k))
            ?: number(obj.field("statistics").items().find { it.firstText("type","name") == k }.clean("value"))
            ?: number(statistics.items().find { it.firstText("type","name") == k }.clean(prefix)) }
    }
    val stats = definitions.mapNotNull { (label,keys) -> val h=value("home",keys); val a=value("away",keys); if(h != null && a != null) StatLine(label,h,a) else null }
    return Match(game,sheets,stats,raw.clean("matchStadium"),events)
}

internal fun goalDetailExpiry(raw: JsonElement, g: Game, at: Long): Long {
    val game = parseGoalMatch(raw,g).game ?: g
    return when(game.state) {
        GameState.IN -> at + 180_000L
        GameState.PRE -> if(game.start > at) minOf(at + 1_800_000L,game.start) else at + 180_000L
        GameState.POST -> at + if(at - game.start > 86_400_000L) 30L * 86_400_000L else 3_600_000L
    }
}

class GoalApiClient(private val key: String, private val cache: GoalApiCache, private val gate: GoalApiRateGate,
    private val now: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val once = chain.request().tag(java.util.concurrent.atomic.AtomicBoolean::class.java)!!
            if (!once.compareAndSet(false, true)) throw IOException("GOAL repeat blocked")
            chain.proceed(chain.request())
        }.build()) {
    companion object { fun disabled() = GoalApiClient("", GoalApiCache(File("unused-goal-cache")), GoalApiRateGate(File("unused-goal-rate"))) }
    private suspend fun request(path: String): JsonElement {
        check(key.isNotBlank())
        gate.reserve()
        return http.newCall(Request.Builder().tag(java.util.concurrent.atomic.AtomicBoolean::class.java, java.util.concurrent.atomic.AtomicBoolean(false)).url("https://api.goal-api.com/v1/$path").header("Authorization", "Bearer ${key.trim()}").build()).execute().use { r ->
            gate.observe(r.header("X-RateLimit-Remaining"), r.header("Retry-After"))
            if (!r.isSuccessful) throw IOException("GOAL HTTP ${r.code}")
            val root = Json.parseToJsonElement(r.body?.string() ?: throw IOException("GOAL empty response"))
            require(root.text("success") == "true" && (root.field("data") is JsonArray || root.field("data") is JsonObject))
            root
        }
    }
    private suspend fun pages(path: String): JsonElement {
        val all = mutableListOf<JsonElement>(); var offset = 0
        do {
            val r = request("$path?limit=100&offset=$offset"); require(r.field("data") is JsonArray); val data = r.field("data").items(); all.addAll(data)
            if (r.field("pagination").text("hasMore") != "true") break
            require(data.isNotEmpty()); offset += data.size; require(offset <= 10000)
        } while (true)
        return JsonArray(all)
    }
    private suspend fun fixtures(l: League, only: Boolean = false) = cache.get("fixtures/${goalLeagues.getValue(l.id)}", 3 * 3_600_000L, only || key.isBlank(), expiry = { b,t ->
        val games = parseGoalGames(b,l)
        minOf(t + if (games.any { it.state == GameState.IN }) 10 * 60_000L else 3 * 3_600_000L, games.filter { it.state == GameState.PRE && it.start > t }.minOfOrNull { it.start } ?: Long.MAX_VALUE)
    }) { pages("leagues/${goalLeagues.getValue(l.id)}/fixtures") }
    suspend fun day(l: League, date: LocalDate, cacheOnly: Boolean = false): Fetched<List<Game>> = withContext(Dispatchers.IO) {
        val f = fixtures(l, cacheOnly)
        var games = parseGoalGames(f.value,l).distinctBy { it.id }; var stale = f.stale; var at = f.updatedAt
        if (!cacheOnly && key.isNotBlank() && date == Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate() && games.any { it.state == GameState.IN || it.state == GameState.PRE && now() >= it.start && now() - it.start < 4 * 3_600_000 }) {
            try {
                val live = cache.get("live", 10 * 60_000L) { pages("fixtures/live") }
                val updates = parseGoalGames(JsonArray(live.value.items().filter { it.text("leagueId") == goalLeagues[l.id] }),l).associateBy { it.id }
                games = games.map { updates[it.id] ?: it } + updates.values.filter { x -> games.none { it.id == x.id } }
                stale = stale || live.stale; at = minOf(at,live.updatedAt)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { stale = true }
        }
        val forms = goalForm(games, games.flatMap { listOf(it.home.id,it.away.id) }.toSet(),now())
        Fetched(games.filter { Instant.ofEpochMilli(it.start).atZone(zone()).toLocalDate() == date }.map { it.copy(home=it.home.copy(form=forms[it.home.id]?.reversed()),away=it.away.copy(form=forms[it.away.id]?.reversed())) },at,stale)
    }
    suspend fun standings(l: League): Fetched<List<Table>> = withContext(Dispatchers.IO) {
        val f = cache.get("table/${goalLeagues.getValue(l.id)}", 12 * 3_600_000L, key.isBlank()) { pages("standings/${goalLeagues.getValue(l.id)}") }
        Fetched(parseGoalTable(f.value,l),f.updatedAt,f.stale)
    }
    suspend fun teams(l: League) = standings(l).value.flatMap { it.rows }.map { it.team }.distinctBy { it.id }
    /** Derived locally: never spends requests on the provider's aggregate form ranking. */
    suspend fun form(l: League, teams: Set<String>): Map<String,String> = withContext(Dispatchers.IO) {
        val fixtures = fixtures(l, true)
        val games = parseGoalGames(fixtures.value,l)
        val f = cache.get("form/${goalLeagues.getValue(l.id)}", 12 * 3_600_000L) {
            JsonObject(goalForm(games,games.flatMap { listOf(it.home.id,it.away.id) }.toSet(),now()).mapValues { JsonPrimitive(it.value) })
        }
        teams.mapNotNull { id -> f.value.text(id)?.let { id to it } }.toMap()
    }
    suspend fun match(g: Game): Fetched<Match> = withContext(Dispatchers.IO) {
        val prior = try { fixtures(g.league,true).value.items().find { "ga-" + it.text("id") == g.id } }
            catch(e: CancellationException) { throw e } catch (_: Exception) { null }
        try {
            val id = g.id.removePrefix("ga-")
            require(g.id.startsWith("ga-") && id.matches(Regex("[A-Za-z0-9_-]+")))
            val f = cache.get("fixture-detail/v1/$id", 180_000L, key.isBlank(), expiry = { b,t -> goalDetailExpiry(b,g,t) }, merge = ::mergeGoalDetail) {
                request("fixtures/$id").field("data").also { require(it is JsonObject && it.clean("id") == id) }!!
            }
            val supplied = f.value.jsonObject.filterValues { it !is JsonNull && (it !is JsonPrimitive || it.content.isNotBlank()) }
            val raw = JsonObject((prior as? JsonObject).orEmpty() + supplied)
            Fetched(parseGoalMatch(raw,g),f.updatedAt,f.stale)
        } catch(e: CancellationException) { throw e } catch (_: Exception) {
            Fetched(parseGoalMatch(prior ?: JsonObject(emptyMap()),g),now(),true)
        }
    }
}
