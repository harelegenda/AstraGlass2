package org.imdtv.iptvtv.data.sports

import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private fun JsonElement?.field(k: String) = (this as? JsonObject)?.get(k)
private fun JsonElement?.text(k: String) = (field(k) as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.items() = (this as? JsonArray).orEmpty()
internal fun openLigaSeasonCandidates(root: JsonElement, date: LocalDate): List<Int> = root.items()
    .filter { it.text("leagueShortcut") == "bl3" }
    .mapNotNull { it.text("leagueSeason")?.toIntOrNull() }.distinct().filter { it <= date.year }.sortedDescending()

private fun openLigaSide(t: JsonElement?, score: String? = null): Side? {
    val id = t.text("teamId") ?: t.text("teamInfoId") ?: return null
    val name = t.text("teamName") ?: return null
    return Side("oldb-$id", name, t.text("shortName")?.takeIf { it.isNotBlank() } ?: name,
        t.text("tla").orEmpty(), t.text("teamIconUrl"), score)
}

/** Semantic result types take precedence; legacy type IDs are used only when no kind is supplied. */
internal fun openLigaResult(match: JsonElement): JsonElement? = match.field("matchResults").items().maxByOrNull {
    when (it.text("resultTypeKind")) {
        "AfterPenalties" -> 5; "AfterExtraTime" -> 4; "After90Minutes" -> 3; "HalfTime" -> 1
        null, "Unknown" -> when (it.text("resultTypeID")) { "2" -> 3; "1" -> 1; else -> 0 }
        else -> 0
    }
}?.takeIf { it.text("pointsTeam1") != null && it.text("pointsTeam2") != null }

fun parseOpenLigaGames(root: JsonElement, league: League, now: Long): List<Game> = root.items().mapNotNull { m ->
    val id = m.text("matchID") ?: return@mapNotNull null
    val start = m.text("matchDateTimeUTC")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        ?: return@mapNotNull null
    val result = openLigaResult(m)
    val finished = m.text("matchIsFinished") == "true"
    // A past kickoff alone cannot prove that a delayed/postponed match is live.
    val live = !finished && now - start in 0..4 * 3_600_000L && result != null
    val state = when { finished -> GameState.POST; live -> GameState.IN; else -> GameState.PRE }
    val home = openLigaSide(m.field("team1"), result.text("pointsTeam1")) ?: return@mapNotNull null
    val away = openLigaSide(m.field("team2"), result.text("pointsTeam2")) ?: return@mapNotNull null
    Game("oldb-$id", league, league.name, null, start, state,
        when (state) { GameState.POST -> "FT"; GameState.IN -> "LIVE"; else -> "" }, home, away, emptyList())
}

internal fun openLigaEvents(raw: JsonElement?, game: Game): List<KeyEvent> {
    var home = 0; var away = 0
    return raw.field("goals").items().distinctBy { it.text("goalID") ?: it.toString() }
        .sortedWith(compareBy({ it.text("scoreTeam1")?.toIntOrNull()?.let { h -> it.text("scoreTeam2")?.toIntOrNull()?.plus(h) } ?: Int.MAX_VALUE }, { it.text("matchMinute")?.toIntOrNull() ?: 0 }))
        .map { goal ->
            val h = goal.text("scoreTeam1")?.toIntOrNull(); val a = goal.text("scoreTeam2")?.toIntOrNull()
            val inferred = when { h == home + 1 && a == away -> game.home.id; a == away + 1 && h == home -> game.away.id; else -> null }
            val team = goal.text("scoringTeamId")?.let { "oldb-$it" }?.takeIf { it == game.home.id || it == game.away.id } ?: inferred
            if(h != null && a != null) { home=h; away=a }
            KeyEvent(EventKind.GOAL, goal.text("matchMinute")?.let { "$it'" }.orEmpty(), team, listOf(goal.text("goalGetterName").orEmpty()))
        }.sortedByDescending { it.minute.removeSuffix("'").toIntOrNull() ?: -1 }
}

fun parseOpenLigaTable(root: JsonElement): List<Table> {
    val rows = root.items().mapIndexedNotNull { index, row ->
        val side = openLigaSide(row) ?: return@mapIndexedNotNull null
        val fields = listOf("gamesPlayed" to "matches", "wins" to "won", "ties" to "draw", "losses" to "lost",
            "pointsFor" to "goals", "pointsAgainst" to "opponentGoals", "pointDifferential" to "goalDiff", "points" to "points")
        TableRow(index + 1, side, fields.mapNotNull { (k, v) -> row.text(v)?.let { k to it } }.toMap())
    }
    return if (rows.isEmpty()) emptyList() else listOf(Table("3. Liga", rows))
}

/** Persist reservations before a wire request; restarts cannot reset the rolling-minute allowance. */
internal class OpenLigaRateGate(private val file: File, private val now: () -> Long) {
    @Synchronized fun reserve() {
        val atomic = AtomicFile(file)
        val time = now()
        val prior = if (file.exists() || File(file.path + ".bak").exists())
            Json.parseToJsonElement(atomic.openRead().use { it.reader().readText() }).items().map { it.jsonPrimitive.long }
            else emptyList()
        if (prior.any { it > time }) throw IOException("Clock moved backwards")
        val recent = prior.filter { time - it < 60_000 }
        if (recent.size >= 20) throw IOException("Local request allowance exhausted")
        file.parentFile!!.mkdirs()
        val out = atomic.startWrite()
        try {
            out.write(JsonArray((recent + time).map(::JsonPrimitive)).toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        } catch (e: Exception) { atomic.failWrite(out); throw e }
    }
}

/** All access is serialized by the app-wide client; this also deduplicates concurrent misses. */
internal class OpenLigaCache(private val dir: File, private val now: () -> Long) {
    private data class Entry(val body: JsonElement, val at: Long, val expires: Long)
    private val ram = object : LinkedHashMap<String, Entry>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 32
    }
    private val failures = mutableMapOf<String, Pair<Int, Long>>()
    suspend fun get(key: String, ttl: Long, only: Boolean = false,
                    expiry: (JsonElement, Long) -> Long = { _, t -> t + ttl },
                    fetch: suspend (JsonElement?) -> JsonElement): Fetched<JsonElement> {
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = AtomicFile(File(dir, "$name.json"))
        val saved = ram[key] ?: runCatching {
            val root = Json.parseToJsonElement(file.openRead().use { it.reader().readText() })
            require(root.text("schema") == "1")
            Entry(root.field("body")!!, root.text("at")!!.toLong(), root.text("expires")!!.toLong())
        }.getOrNull()?.also { ram[key] = it }
        val time = now()
        if (!only && saved != null && time >= saved.at && time < saved.expires)
            return Fetched(saved.body, saved.at, false)
        if (!only && time < (failures[key]?.second ?: 0))
            return saved?.let { Fetched(it.body, it.at, true) } ?: throw IOException("OpenLigaDB backoff")
        try {
            check(!only)
            val body = fetch(saved?.body)
            val entry = Entry(body, time, expiry(body, time))
            dir.mkdirs()
            val out = file.startWrite()
            try {
                out.write(buildJsonObject {
                    put("schema", 1); put("at", time); put("expires", entry.expires); put("body", body)
                }.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(out)
            } catch (e: Exception) { file.failWrite(out); throw e }
            ram[key] = entry; failures.remove(key)
            return Fetched(body, time, false)
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            if (!only) {
                val count = ((failures[key]?.first ?: 0) + 1).coerceAtMost(5)
                failures[key] = count to (time + minOf(3_600_000L, 300_000L * (1L shl (count - 1))))
            }
            return saved?.let { Fetched(it.body, it.at, true) } ?: throw IOException("OpenLigaDB data unavailable")
        }
    }
}

class OpenLigaDbClient(
    cacheDir: File, rateFile: File, private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val baseUrl: String = "https://api.openligadb.de"
) {
    private val lock = Mutex()
    private val cache = OpenLigaCache(cacheDir, now)
    private val gate = OpenLigaRateGate(rateFile, now)
    private val league get() = leagueById("soccer/ger.3")!!
    private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val once = chain.request().tag(AtomicBoolean::class.java)!!
            if (!once.compareAndSet(false, true)) throw IOException("Automatic repeat blocked")
            gate.reserve()
            chain.proceed(chain.request())
        }.build()
    private suspend fun request(path: String): JsonElement {
        return http.newCall(Request.Builder().url(baseUrl + path).tag(AtomicBoolean::class.java, AtomicBoolean(false))
            .header("User-Agent", "AstraGlass2/" + org.imdtv.iptvtv.BuildConfig.VERSION_NAME).build()).execute().use {
            if (!it.isSuccessful) throw IOException("OpenLigaDB HTTP ${it.code}")
            Json.parseToJsonElement(it.body?.string() ?: throw IOException("Empty response"))
        }
    }
    private suspend fun metadata(only: Boolean) = cache.get("leagues", 24 * 3_600_000L, only) {
        request("/getavailableleagues").also { require(it is JsonArray && it.isNotEmpty()) }
    }
    private suspend fun fixtures(season: Int, date: LocalDate, only: Boolean): Fetched<JsonElement> =
        cache.get("fixtures/$season", 60_000L, only, expiry = { body, time ->
            val games = parseOpenLigaGames(body.field("matches")!!, league, time)
            val ttl = if (games.any { it.state == GameState.IN }) 60_000L else 15 * 60_000L
            minOf(time + ttl, games.filter { it.state == GameState.PRE && it.start > time }.minOfOrNull { it.start } ?: Long.MAX_VALUE)
        }) { previous ->
            val old = previous.field("matches")
            val candidates = old.items().filter {
                it.text("matchDateTimeUTC")?.let { iso -> runCatching {
                    Instant.parse(iso).atZone(zone()).toLocalDate() == date
                }.getOrDefault(false) } == true
            }.ifEmpty { old.items().sortedBy { m ->
                m.text("matchDateTimeUTC")?.let { runCatching { kotlin.math.abs(Instant.parse(it).toEpochMilli() - now()) }.getOrDefault(Long.MAX_VALUE) } ?: Long.MAX_VALUE
            }.take(1) }
            val groups = candidates.mapNotNull { it.field("group").text("groupOrderID")?.toIntOrNull() }.distinct().take(3)
            val markers = buildJsonObject { for (group in groups) {
                val changed = request("/getlastchangedate/bl3/$season/$group")
                require(changed is JsonPrimitive && changed.contentOrNull != null)
                put(group.toString(), changed)
            } }
            val unchanged = groups.isNotEmpty() && markers == previous.field("markers") &&
                now() - (previous.text("loadedAt")?.toLongOrNull() ?: 0) < 6 * 3_600_000L
            if (unchanged) previous!! else {
                val matches = request("/getmatchdata/bl3/$season")
                require(matches is JsonArray && matches.isNotEmpty())
                buildJsonObject { put("matches", matches); put("markers", markers); put("loadedAt", now()) }
            }
        }
    private suspend fun load(date: LocalDate, only: Boolean): Pair<Int, Fetched<JsonElement>> {
        val meta = metadata(only)
        val candidates = openLigaSeasonCandidates(meta.value, date)
        val first = candidates.firstOrNull() ?: throw IOException("No 3. Liga season")
        var year = first
        var data = fixtures(year, date, only)
        // A season announced in advance is not yet the season of a January/June fixture.
        val earliest = parseOpenLigaGames(data.value.field("matches")!!, league, now()).minOfOrNull { it.start }
        if (earliest != null && date < Instant.ofEpochMilli(earliest).atZone(zone()).toLocalDate() && candidates.size > 1) {
            year = candidates[1]; data = fixtures(year, date, only)
        }
        return year to data.copy(stale = data.stale || meta.stale)
    }
    suspend fun day(date: LocalDate, cacheOnly: Boolean = false): Fetched<List<Game>> = withContext(Dispatchers.IO) { lock.withLock {
        val (_, data) = load(date, cacheOnly)
        Fetched(parseOpenLigaGames(data.value.field("matches")!!, league, now()).filter {
            Instant.ofEpochMilli(it.start).atZone(zone()).toLocalDate() == date
        }, data.updatedAt, data.stale)
    } }
    suspend fun standings(): Fetched<List<Table>> = withContext(Dispatchers.IO) { lock.withLock {
        val (season, data) = load(Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate(), false)
        val table = cache.get("table/$season", 12 * 3_600_000L) {
            request("/getbltable/bl3/$season").also { require(it is JsonArray && it.isNotEmpty()) }
        }
        Fetched(parseOpenLigaTable(table.value), table.updatedAt, table.stale || data.stale)
    } }
    suspend fun teams(): List<Side> = withContext(Dispatchers.IO) { lock.withLock {
        val (_, data) = load(Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate(), false)
        parseOpenLigaGames(data.value.field("matches")!!, league, now()).flatMap { listOf(it.home, it.away) }
            .distinctBy { it.id }.map { it.copy(score = null) }
    } }
    suspend fun form(teams: Set<String>): Map<String, String> = withContext(Dispatchers.IO) { lock.withLock {
        val (_, data) = load(Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate(), true)
        val games = parseOpenLigaGames(data.value.field("matches")!!, league, now()).filter { it.state == GameState.POST && it.start <= now() }
            .sortedByDescending { it.start }
        teams.associateWith { id -> games.filter { it.home.id == id || it.away.id == id }.take(5).mapNotNull { g ->
            val h = g.home.score?.toIntOrNull(); val a = g.away.score?.toIntOrNull()
            if (h == null || a == null) null else if (h == a) "D" else if ((h > a) == (g.home.id == id)) "W" else "L"
        }.reversed().joinToString("") }
    } }
    suspend fun match(g: Game): Fetched<Match> = withContext(Dispatchers.IO) { lock.withLock {
        val (_, data) = load(Instant.ofEpochMilli(g.start).atZone(zone()).toLocalDate(), true)
        val game = parseOpenLigaGames(data.value.field("matches")!!, league, now()).find { it.id == g.id } ?: g
        val raw = data.value.field("matches").items().find { "oldb-" + it.text("matchID") == g.id }
        Fetched(Match(game, emptyList(), emptyList(), raw.field("location").text("locationStadium"), openLigaEvents(raw, game)), data.updatedAt, data.stale)
    } }
}
