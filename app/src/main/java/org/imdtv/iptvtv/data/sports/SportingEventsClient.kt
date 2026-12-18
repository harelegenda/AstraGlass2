package org.imdtv.iptvtv.data.sports

import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** Whole-feed cache: changing days never makes another request while the feed is fresh. */
class SportingEventsClient(private val http: OkHttpClient, private val directory: File) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val permits = Semaphore(2)
    private val rateLock = Any()
    private val diskLock = Any()
    private val ttl = 12 * 60 * 60_000L
    private val backoff = 15 * 60_000L

    private fun read(name: String): JSONObject? = synchronized(diskLock) {
        runCatching {
            JSONObject(AtomicFile(File(directory, name)).openRead().bufferedReader().use { it.readText() })
        }.getOrNull()
    }

    private fun write(name: String, value: JSONObject) = synchronized(diskLock) {
        directory.mkdirs()
        val file = AtomicFile(File(directory, name))
        val stream = file.startWrite()
        try { stream.write(value.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }

    private fun valid(entry: JSONObject?) = entry?.optJSONObject("feed")?.optJSONArray("events") != null

    private fun retryAfter(value: String?, now: Long): Long = value?.toLongOrNull()?.takeIf { it >= 0 }
        ?.coerceAtMost(365 * 24 * 3600L)?.let { now + it * 1000 }
        ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrDefault(0)

    suspend fun day(league: League, day: LocalDate, cacheOnly: Boolean = false): Fetched<List<Game>>? = withContext(Dispatchers.IO) {
        val slug = requireNotNull(league.fixtureSlug)
        require(slug.matches(Regex("[a-z0-9-]+")))
        fun result(entry: JSONObject?): Fetched<List<Game>>? {
            if (!valid(entry)) return null
            val fetched = entry!!.optLong("fetchedAt")
            return Fetched(parse(entry.getJSONObject("feed"), league, day), fetched,
                System.currentTimeMillis() - fetched >= ttl)
        }
        val filename = "$slug.json"
        if (cacheOnly) return@withContext result(read(filename))
        // The second caller rechecks the cache/backoff after the first finishes, including failures.
        locks.getOrPut(slug) { Mutex() }.withLock {
            var entry = read(filename) ?: JSONObject()
            val now = System.currentTimeMillis()
            if (valid(entry) && now - entry.optLong("fetchedAt") < ttl) return@withLock result(entry)
            val globalRetry = synchronized(rateLock) { read("rate.json")?.optLong("retryAt") ?: 0 }
            if (now < maxOf(entry.optLong("retryAt"), globalRetry)) return@withLock result(entry)
            try {
                permits.withPermit {
                    val gate = synchronized(rateLock) { read("rate.json")?.optLong("retryAt") ?: 0 }
                    if (System.currentTimeMillis() < gate) return@withPermit
                    val request = Request.Builder().url("https://sporting-events.org/data/$slug.json")
                    entry.optString("etag").takeIf { it.isNotBlank() }?.let { request.header("If-None-Match", it) }
                    entry.optString("lastModified").takeIf { it.isNotBlank() }?.let { request.header("If-Modified-Since", it) }
                    http.newCall(request.build()).execute().use { response ->
                        val fetchedAt = System.currentTimeMillis()
                        if (response.code == 429 || response.code == 503) {
                            val until = maxOf(fetchedAt + backoff, retryAfter(response.header("Retry-After"), fetchedAt))
                            synchronized(rateLock) {
                                val previous = read("rate.json")?.optLong("retryAt") ?: 0
                                write("rate.json", JSONObject().put("retryAt", maxOf(previous, until)))
                            }
                            error("Calendar rate limited (${response.code})")
                        }
                        if (response.code == 304) {
                            check(valid(entry))
                        } else {
                            check(response.isSuccessful) { "Calendar HTTP ${response.code}" }
                            val feed = JSONObject(requireNotNull(response.body).string())
                            require(feed.optJSONArray("events") != null) { "Missing calendar events" }
                            entry = JSONObject().put("feed", feed).put("generated", feed.optString("generated"))
                        }
                        response.header("ETag")?.let { entry.put("etag", it) }
                        response.header("Last-Modified")?.let { entry.put("lastModified", it) }
                        entry.put("fetchedAt", fetchedAt).put("retryAt", 0)
                        write(filename, entry)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                entry.put("retryAt", System.currentTimeMillis() + backoff)
                runCatching { write(filename, entry) }
            }
            result(entry)
        }
    }

    private fun sourceUrl(raw: String, fallback: String): String = runCatching {
        val uri = java.net.URI(raw)
        if (uri.scheme == "https" && uri.host == "sporting-events.org") raw else fallback
    }.getOrDefault(fallback)

    private fun parse(feed: JSONObject, league: League, day: LocalDate): List<Game> {
        val zone = ZoneId.systemDefault()
        val events = feed.getJSONArray("events")
        val now = System.currentTimeMillis()
        return (0 until events.length()).mapNotNull { index -> runCatching {
            val event = events.getJSONObject(index)
            val date = LocalDate.parse(event.getString("date_utc"))
            val title = event.getString("fixture").trim().also { require(it.isNotEmpty()) }
            val rawTime = if (event.isNull("time_utc")) "" else event.optString("time_utc").trim()
            val time = rawTime.takeIf { it.isNotEmpty() }?.let {
                runCatching { LocalTime.parse(it.removeSuffix("Z")) }.getOrNull()
            }
            val start = if (time == null) date.atStartOfDay(zone).toInstant().toEpochMilli()
                else date.atTime(time).toInstant(ZoneOffset.UTC).toEpochMilli()
            if (Instant.ofEpochMilli(start).atZone(zone).toLocalDate() != day) return@runCatching null
            val source = sourceUrl(event.optString("url"), "https://sporting-events.org/data/${league.fixtureSlug}/")
            val identity = "$source|${league.fixtureSlug}|$date|$title"
            val id = "schedule:" + MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val status = event.optString("status").lowercase(java.util.Locale.ROOT)
            val cancelled = status in setOf("cancelled", "canceled")
            val postponed = status in setOf("postponed", "rescheduled", "delayed")
            val end = runCatching { Instant.parse(event.getString("end_utc")).toEpochMilli() }.getOrNull()
                ?: if (time == null) date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() else start
            val participants = listOf(event.optString("home_team"), event.optString("away_team")).filter { it.isNotBlank() }
            val location = listOf(event.optString("venue"), event.optString("city"), event.optString("country"))
                .filter { it.isNotBlank() }.distinct().joinToString(", ")
            val schedule = ScheduleEvent(title, date, location, participants, source, feed.optString("generated"), cancelled, postponed)
            val side = Side(id, title, title, "", null, null)
            Game(id, league, league.name, null, start,
                if (now >= end || cancelled) GameState.POST else GameState.PRE,
                "", side, side, event.optString("broadcast").split(',').map { it.trim() }.filter { it.isNotEmpty() },
                timed = time != null && !cancelled && !postponed, stateConfirmed = false, schedule = schedule)
        }.getOrNull() }.distinctBy { it.id }
    }
}
