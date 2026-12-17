package org.imdtv.iptvtv.data.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.model.Category
import org.imdtv.iptvtv.data.model.Channel
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.Movie
import org.imdtv.iptvtv.data.model.MovieDetail
import org.imdtv.iptvtv.data.model.Series
import org.imdtv.iptvtv.data.model.SeriesDetail
import java.util.Locale

/** [code] is the API's error code (3 = wrong password); [text] its message. */
class StremioException(val code: Int, val text: String) : java.io.IOException("Stremio: $code $text"), UiMessage {
    override val resId: Int? get() = if (code == 3) R.string.set_b_stremio_wrong_login else R.string.set_b_stremio_failed
    override val args: List<Any> get() = if (code == 3) emptyList() else listOf(text)
}

/** Saved instead of a stream link: the stream is looked up when it plays (add-ons answer per title). "stremio:movie/tt123". */
const val STREMIO_PLAY = "stremio:"

private fun JsonElement?.str(key: String) = (this as? JsonObject)?.get(key)?.let { it as? JsonPrimitive }?.contentOrNull
private fun JsonElement?.arr(key: String) = ((this as? JsonObject)?.get(key) as? JsonArray).orEmpty()

/** Language markers in raw add-on metadata; punctuation (including underscores) separates words. */
private object StremioLanguageMatcher {
    private fun markers(words: String, vararg flags: String): Regex {
        val aliases = words.split(' ').joinToString("|") { Regex.escape(it) }
        val flagPattern = flags.joinToString("|") { Regex.escape(it) }
        return Regex("(?<![\\p{L}\\p{M}\\p{N}])(?:$aliases)(?![\\p{L}\\p{M}\\p{N}])|$flagPattern", RegexOption.IGNORE_CASE)
    }

    private val languages = mapOf(
        "en" to markers("en eng english", "🇬🇧", "🇺🇸"),
        "bs" to markers("bs bos bosnian bosanski hr hrv croatian hrvatski sr srp serbian srpski balkan ex-yu exyu", "🇧🇦", "🇭🇷", "🇷🇸"),
        "de" to markers("de deu ger german deutsch", "🇩🇪", "🇦🇹", "🇨🇭"),
        "el" to markers("el ell gre greek ελληνικά ελληνικα", "🇬🇷", "🇨🇾"),
        "es" to markers("es spa spanish español espanol castellano latino", "🇪🇸", "🇲🇽"),
        "fr" to markers("fr fra fre french français francais", "🇫🇷"),
        "it" to markers("it ita italian italiano", "🇮🇹"),
        "nl" to markers("nl nld dut dutch nederlands flemish vlaams", "🇳🇱", "🇧🇪"),
        "pl" to markers("pl pol polish polski", "🇵🇱"),
        "pt" to markers("pt por portuguese português portugues brazilian brasileiro", "🇵🇹", "🇧🇷"),
        "ro" to markers("ro ron rum romanian română romana", "🇷🇴", "🇲🇩"),
        "sq" to markers("sq sqi alb albanian shqip", "🇦🇱", "🇽🇰"),
        "sv" to markers("sv swe swedish svenska", "🇸🇪"),
        "tr" to markers("tr tur turkish türkçe turkce", "🇹🇷"),
    )

    fun priority(language: String, fields: List<String>): Int {
        fun matches(code: String) = languages[code]?.let { pattern -> fields.any { pattern.containsMatchIn(it) } } == true
        return when {
            matches(language.lowercase(Locale.ROOT)) -> 0
            matches("en") -> 1
            else -> 2
        }
    }
}

private data class PrioritizedStremioStream(val label: String, val url: String, val priority: Int)

private suspend fun OkHttpClient.json(json: Json, r: Request): JsonElement = withContext(Dispatchers.IO) {
    try {
        newCall(r).execute().use { resp ->
            if (!resp.isSuccessful) throw StremioException(resp.code, "HTTP ${resp.code}")
            json.parseToJsonElement(resp.body!!.string())
        }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: StremioException) { throw e }
    catch (_: Exception) {
        // Network and JSON exceptions can contain an authenticated URL or response body.
        throw StremioException(0, "add-on request failed")
    }
}

/** Sign-in: a link code (link.stremio.com, approved where the user is signed in) or email + password. */
class StremioAuth(private val http: OkHttpClient, private val json: Json, private val api: String = "https://api.strem.io", private val link: String = "https://link.stremio.com") {
    /** The result object, or throws the API's error. */
    private suspend fun call(r: Request): JsonElement {
        val e = http.json(json, r)
        (e as? JsonObject)?.get("error")?.takeIf { it is JsonObject }?.let { throw StremioException(it.jsonObject["code"]?.jsonPrimitive?.intOrNull ?: 0, it.str("message").orEmpty()) }
        return (e as? JsonObject)?.get("result") ?: e
    }
    private fun post(path: String, vararg kv: Pair<String, Any>) = Request.Builder().url("$api/api/$path")
        .post(JsonObject(kv.associate { (k, v) -> k to when (v) { is JsonElement -> v; is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) } }).toString().toRequestBody("application/json".toMediaType())).build()

    /** A code to enter (or a QR to scan) at [StremioLink.url]. */
    suspend fun createLink(): StremioLink = call(Request.Builder().url("$link/api/v2/create?type=Create").build()).let { StremioLink(it.str("code").orEmpty(), it.str("link").orEmpty()) }

    // shortcut: the read reply before approval wasn't seen (it errors "Invalid or expired token"), so any error means "not yet"; the caller makes a new code after a while.
    /** The account's key once [code] was approved; null while waiting. */
    suspend fun readLink(code: String): String? =
        runCatching { call(Request.Builder().url("$link/api/v2/read?type=Read&code=$code").build()).str("authKey") }.getOrNull()

    suspend fun withPassword(email: String, password: String): String =
        call(post("login", "type" to "Login", "email" to email, "password" to password, "facebook" to false)).str("authKey")
            ?: throw StremioException(0, "no authKey")

    /** The add-ons installed on the account, in its order (each one's address is all it needs, settings included). */
    suspend fun addons(authKey: String): List<StremioAddon> = addonUrls(authKey)?.let { urls ->
        coroutineScope { urls.map { u -> async { try { addon(u) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { android.util.Log.w("Stremio", "Add-on not loaded"); null } } }.awaitAll() }
            .filterNotNull().ifEmpty { throw StremioException(0, "no add-on answered") }
    } ?: account(authKey)

    /** One add-on, from its manifest's address (#42). */
    suspend fun addon(url: String): StremioAddon = StremioAddon.of(url, http.json(json, Request.Builder().url(url).header("Accept", "application/json").build()))
        .also { if (it.id.isEmpty()) throw StremioException(0, "not an add-on") }

    private suspend fun account(authKey: String): List<StremioAddon> =
        call(post("addonCollectionGet", "type" to "AddonCollectionGet", "authKey" to authKey, "update" to true)).arr("addons").mapNotNull { a ->
            runCatching {
                val url = a.str("transportUrl") ?: return@runCatching null
                StremioAddon.of(url, (a as? JsonObject)?.get("manifest") ?: return@runCatching null)
            }.getOrNull()
        }

    /**
     * The account's Continue watching, from its library: as Stremio's own rule, an item with a position that's still in the
     * library or only watched (temp). A series' position is on its last video ("tt…:season:episode").
     */
    suspend fun continueWatching(authKey: String): List<ResumePoint> = if (addonUrls(authKey) != null) emptyList() else
        call(post("datastoreGet", "type" to "DatastoreGet", "authKey" to authKey, "collection" to "libraryItem", "ids" to JsonArray(emptyList()), "all" to true))
            .let { it as? JsonArray ?: JsonArray(emptyList()) }.mapNotNull { i ->
                val o = i as? JsonObject ?: return@mapNotNull null
                val st = o["state"] as? JsonObject ?: return@mapNotNull null
                val off = st["timeOffset"]?.jsonPrimitive?.longOrNull ?: 0
                val removed = o["removed"]?.jsonPrimitive?.booleanOrNull == true
                if (off <= 0 || (removed && o["temp"]?.jsonPrimitive?.booleanOrNull != true)) return@mapNotNull null
                val id = o.str("_id") ?: return@mapNotNull null
                val at = st.str("lastWatched")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0
                val dur = st["duration"]?.jsonPrimitive?.longOrNull ?: 0
                when (o.str("type")) {
                    "movie" -> ResumePoint(Kind.MOVIE, id, "", off, dur, at)
                    "series" -> st.str("video_id")?.let { ResumePoint(Kind.SERIES, id, it, off, dur, at) }
                    else -> null
                }
            }

    /**
     * Saves where [p] was left in the account's library, as Stremio's apps do: the existing item with its state updated, or
     * a new temp item (watched, not added to the library) with every field Stremio's apps expect.
     */
    suspend fun saveProgress(authKey: String, p: ProgressReport, now: Long = System.currentTimeMillis()) {
        if (addonUrls(authKey) != null) return // no account to save to
        val old = call(post("datastoreGet", "type" to "DatastoreGet", "authKey" to authKey, "collection" to "libraryItem",
            "ids" to JsonArray(listOf(JsonPrimitive(p.remoteId))), "all" to false)).let { (it as? JsonArray)?.firstOrNull() as? JsonObject }
        val iso = java.time.Instant.ofEpochMilli(now).toString()
        val was = old?.get("state") as? JsonObject
        fun n(k: String) = was?.get(k)?.jsonPrimitive?.longOrNull ?: 0
        val state = JsonObject((was ?: JsonObject(mapOf("timeWatched" to JsonPrimitive(0), "overallTimeWatched" to JsonPrimitive(0),
            "watched" to kotlinx.serialization.json.JsonNull, "noNotif" to JsonPrimitive(false)))) + mapOf(
            "lastWatched" to JsonPrimitive(iso),
            "timeOffset" to JsonPrimitive(if (p.watched) 0 else p.positionMs),
            "duration" to JsonPrimitive(p.durationMs.takeIf { it > 0 } ?: n("duration")),
            "video_id" to JsonPrimitive(p.episode.ifEmpty { p.remoteId }),
            "timesWatched" to JsonPrimitive(n("timesWatched") + if (p.watched) 1 else 0),
            "flaggedWatched" to JsonPrimitive(if (p.watched) 1 else if (p.positionMs == 0L) 0 else n("flaggedWatched")),
        ))
        val item = JsonObject((old ?: JsonObject(mapOf(
            "_id" to JsonPrimitive(p.remoteId), "name" to JsonPrimitive(p.title), "type" to JsonPrimitive(if (p.kind == Kind.MOVIE) "movie" else "series"),
            "poster" to (p.poster?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull), "posterShape" to JsonPrimitive("poster"),
            "removed" to JsonPrimitive(true), "temp" to JsonPrimitive(true), "_ctime" to JsonPrimitive(iso),
            "behaviorHints" to JsonObject(mapOf("defaultVideoId" to kotlinx.serialization.json.JsonNull, "featuredVideoId" to kotlinx.serialization.json.JsonNull,
                "hasScheduledVideos" to JsonPrimitive(false))),
        ))) + mapOf("_mtime" to JsonPrimitive(iso), "state" to state))
        call(post("datastorePut", "type" to "DatastorePut", "authKey" to authKey, "collection" to "libraryItem", "changes" to JsonArray(listOf(item))))
    }

    /** Movie and series catalogs as (key, "Catalog · Add-on", kind): one needing a search or genre to answer is left out. */
    fun catalogs(addons: List<StremioAddon>): List<Triple<String, String, Kind>> = addons.flatMap { a -> a.catalogs.map { Triple(it.key, "${it.name} · ${a.name}", it.kind) } }
}

/** Saved in place of an account key: add-ons added by their addresses (#42, for Nuvio users), which may hold keys of their own. */
const val STREMIO_ADDONS = "addons:"
fun addonUrls(authKey: String): List<String>? = authKey.takeIf { it.startsWith(STREMIO_ADDONS) }?.removePrefix(STREMIO_ADDONS)?.lines()?.filter { it.isNotBlank() }

/** Stremio's own title catalog: with stream add-ons only there would be nothing to list. */
const val CINEMETA = "https://v3-cinemeta.strem.io/manifest.json"

/** "stremio://host/…/manifest.json", a host or a configure page → its manifest's address; null if it can't be one. */
fun addonManifest(typed: String): String? {
    val text = typed.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    val address = when {
        text.startsWith("stremio://", true) -> "https://" + text.substringAfter("://")
        text.startsWith("http://", true) || text.startsWith("https://", true) -> text
        "://" in text -> return null
        else -> "https://$text"
    }
    val parsed = address.toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    val path = parsed.encodedPath.trimEnd('/').removeSuffix("/configure")
    val manifest = if (path.endsWith("/manifest.json")) path else "$path/manifest.json"
    return parsed.newBuilder().encodedPath(manifest).fragment(null).build().toString()
}

data class StremioLink(val code: String, val url: String)

data class StremioCatalog(val key: String, val type: String, val id: String, val name: String, val kind: Kind)

/** One add-on: where it lives, what it lists and whether it answers streams / details for a type and id. */
data class StremioAddon(val base: String, val id: String, val name: String, val catalogs: List<StremioCatalog>,
                        private val resources: List<Triple<String, Set<String>?, List<String>?>>,
                        private val query: String? = null) {
    fun resourceUrl(path: String): String = (base + path).toHttpUrlOrNull()!!.newBuilder().encodedQuery(query).build().toString()
    /** Answers [resource] ("stream", "meta") for [type] and [id] (its idPrefixes, when it lists any). */
    fun serves(resource: String, type: String, id: String) = resources.any { (name, types, prefixes) ->
        name == resource && (types == null || type in types) && (prefixes == null || prefixes.any { id.startsWith(it) })
    }

    companion object {
        fun of(transportUrl: String, m: JsonElement): StremioAddon {
            if (m !is JsonObject || m.str("id").isNullOrBlank() || m.str("name").isNullOrBlank() ||
                m.str("version").isNullOrBlank() || m["types"] !is JsonArray || m["resources"] !is JsonArray)
                throw StremioException(0, "incomplete add-on manifest")
            val types = m.arr("types").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
            val prefixes = m.arr("idPrefixes").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.ifEmpty { null }
            // A resource is "stream", or {name, types, idPrefixes} narrowing the manifest's own.
            val res = m.arr("resources").mapNotNull { r ->
                if (r is JsonPrimitive) Triple(r.content, types, prefixes)
                else r.str("name")?.let { n -> Triple(n, r.arr("types").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet().ifEmpty { types }, r.arr("idPrefixes").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.ifEmpty { prefixes }) }
            }
            val id = m.str("id").orEmpty()
            val cats = m.arr("catalogs").mapNotNull { c ->
                val kind = when (c.str("type")) { "movie" -> Kind.MOVIE; "series" -> Kind.SERIES; else -> return@mapNotNull null }
                val required = c.arr("extra").any { e -> (e as? JsonObject)?.get("isRequired")?.jsonPrimitive?.contentOrNull == "true" } || c.arr("extraRequired").isNotEmpty()
                if (required) return@mapNotNull null
                val cid = c.str("id") ?: return@mapNotNull null
                StremioCatalog("$id/${c.str("type")}/$cid", c.str("type")!!, cid, c.str("name") ?: cid, kind)
            }
            val address = addonManifest(transportUrl)?.toHttpUrlOrNull() ?: throw StremioException(0, "invalid add-on address")
            val base = address.newBuilder().encodedPath(address.encodedPath.trimEnd('/').removeSuffix("/manifest.json").trimEnd('/'))
                .query(null).fragment(null).build().toString().trimEnd('/')
            return StremioAddon(base, id, m.str("name") ?: id, cats, res, address.encodedQuery)
        }
    }
}

/**
 * A Stremio account's add-ons as a playlist's VOD (no live): their movie and series catalogs (capped, they are open-ended)
 * as categories. Links are [STREMIO_PLAY] ids; [stream] asks the stream add-ons at play time and takes the first direct
 * link (torrent-only answers can't play: no torrent engine, a known limitation).
 */
class StremioSource(private val authKey: String, private val skip: Set<String>, private val auth: StremioAuth,
                    private val http: OkHttpClient, private val json: Json,
                    private val languageProvider: () -> String = { Locale.getDefault().language }) : PlaylistSource {
    private var addonCache: List<StremioAddon>? = null
    private suspend fun addons() = addonCache ?: auth.addons(authKey).let { loaded ->
        if (addonUrls(authKey) == null && loaded.isNotEmpty() && loaded.all { it.catalogs.isEmpty() })
            loaded + auth.addon(CINEMETA) else loaded
    }.also { addonCache = it }
    private suspend fun catalogs(kind: Kind) = addons().flatMap { a -> a.catalogs.filter { it.kind == kind && it.key !in skip }.map { a to it } }

    private suspend fun get(url: String) = http.json(json, Request.Builder().url(url).header("Accept", "application/json").build())

    /** Every page of a catalog, up to [MAX] titles (Cinemeta's Popular never ends). */
    private suspend fun items(a: StremioAddon, c: StremioCatalog, fetched: (Int, Int?) -> Unit = { _, _ -> }): List<JsonElement> {
        val out = ArrayList<JsonElement>()
        while (out.size < MAX) {
            val page = get(a.resourceUrl("/catalog/${c.type}/${c.id}" + (if (out.isEmpty()) "" else "/skip=${out.size}") + ".json")).arr("metas")
            if (page.isEmpty()) break
            out += page
            fetched(minOf(out.size, MAX), null)
            if (page.size < 10) break // a short page is the last
        }
        return out.take(MAX)
    }

    private fun year(m: JsonElement?) = (m.str("releaseInfo") ?: m.str("year"))?.take(4)?.toIntOrNull()
    private fun rating(m: JsonElement?) = (m as? JsonObject)?.get("imdbRating")?.let { (it as? JsonPrimitive)?.doubleOrNull ?: it.jsonPrimitive.contentOrNull?.toDoubleOrNull() }
    private fun movie(m: JsonElement, cat: String?) = Movie(m.str("id")!!, cat, m.str("name").orEmpty(), m.str("poster"), year(m), rating(m), "${STREMIO_PLAY}movie/${m.str("id")}")
    private fun series(m: JsonElement, cat: String?) = Series(m.str("id")!!, cat, m.str("name").orEmpty(), m.str("poster"), year(m), rating(m))

    /** The same title in several catalogs is kept once, in the first (a title has one category). */
    private suspend fun <T> list(kind: Kind, make: (JsonElement, String) -> T): List<T> = coroutineScope {
        catalogs(kind).map { (a, c) -> async { c.key to runCatching { items(a, c) }.getOrElse { android.util.Log.w("Stremio", "Add-on request failed"); emptyList() } } }.awaitAll()
            .flatMap { (key, metas) -> metas.filter { it.str("id") != null }.map { it.str("id")!! to make(it, key) } }
            .distinctBy { it.first }.map { it.second }
    }

    override suspend fun liveCategories(): List<Category> = emptyList()
    override suspend fun liveChannels(): List<Channel> = emptyList()
    override fun epgUrls(): List<String> = emptyList()
    override suspend fun vodCategories() = catalogs(Kind.MOVIE).map { (a, c) -> Category(c.key, "${c.name} · ${a.name}", Kind.MOVIE) }
    override suspend fun seriesCategories() = catalogs(Kind.SERIES).map { (a, c) -> Category(c.key, "${c.name} · ${a.name}", Kind.SERIES) }
    override suspend fun movies() = list(Kind.MOVIE) { m, cat -> movie(m, cat) }
    override suspend fun series() = list(Kind.SERIES) { m, cat -> series(m, cat) }
    // Catalogs are rankings (Popular, New…) with no "changed since": always the whole catalog (up to MAX).
    override suspend fun moviesIn(cat: String, since: Long?, fetched: (Int, Int?) -> Unit) = catalog(Kind.MOVIE, cat, fetched) { m, c -> movie(m, c) }
    override suspend fun seriesIn(cat: String, since: Long?, fetched: (Int, Int?) -> Unit) = catalog(Kind.SERIES, cat, fetched) { m, c -> series(m, c) }
    private suspend fun <T> catalog(kind: Kind, cat: String, fetched: (Int, Int?) -> Unit, make: (JsonElement, String) -> T): LibraryPage<T> {
        val (a, c) = catalogs(kind).first { it.second.key == cat }
        val metas = runCatching { items(a, c, fetched) }.getOrElse { android.util.Log.w("Stremio", "Add-on request failed"); emptyList() }
        return metas.filter { it.str("id") != null }.map { make(it, cat) }.let { LibraryPage(it, it.size, changesOnly = false) }
    }

    private suspend fun meta(type: String, id: String): JsonElement? =
        addons().filter { it.serves("meta", type, id) }.firstNotNullOfOrNull { a -> runCatching { (get(a.resourceUrl("/meta/$type/$id.json")) as? JsonObject)?.get("meta") }.getOrNull() }

    private fun List<JsonElement>.names() = mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString().ifEmpty { null }

    override suspend fun movieDetail(id: String): MovieDetail {
        val m = meta("movie", id) ?: throw StremioException(404, "no details for $id")
        val mins = m.str("runtime")?.takeWhile { it.isDigit() }?.toIntOrNull()
        return MovieDetail(movie(m, null), m.str("background"), m.str("description"), m.arr("genres").names(), m.arr("director").names(),
            m.arr("cast").take(6).names(), mins?.times(60))
    }

    override suspend fun seriesDetail(id: String): SeriesDetail {
        val m = meta("series", id) ?: throw StremioException(404, "no details for $id")
        val eps = m.arr("videos").mapNotNull { v ->
            val vid = v.str("id") ?: return@mapNotNull null
            val season = (v as JsonObject)["season"]?.jsonPrimitive?.intOrNull ?: 0
            val number = (v["episode"] ?: v["number"])?.jsonPrimitive?.intOrNull ?: 0
            Episode(vid, season, number, v.str("name") ?: v.str("title").orEmpty(), v.str("overview") ?: v.str("description"), v.str("thumbnail"), null, "${STREMIO_PLAY}series/$vid")
        }.filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.number })) // season 0: specials and trailers
        return SeriesDetail(series(m, null), m.str("background"), m.str("description"), m.arr("genres").names(), eps)
    }

    /** The first language-prioritized direct link for [play]; null if none. */
    suspend fun stream(play: String): String? = streams(play).firstOrNull()?.second

    /** Direct links as (label, url): app language, English, then others; original order within each tier. */
    suspend fun streams(play: String): List<Pair<String, String>> {
        val (type, id) = play.removePrefix(STREMIO_PLAY).split('/', limit = 2).takeIf { it.size == 2 } ?: return emptyList()
        val language = languageProvider()
        return addons().filter { it.serves("stream", type, id) }.flatMap { a ->
            val streams = runCatching { get(a.resourceUrl("/stream/$type/$id.json")).arr("streams") }
                .onFailure { android.util.Log.w("Stremio", "Add-on request failed") }.getOrNull().orEmpty()
            streams.mapNotNull { s ->
                val url = s.str("url")?.takeIf { it.toHttpUrlOrNull() != null } ?: return@mapNotNull null
                val hints = (s as? JsonObject)?.get("behaviorHints") as? JsonObject
                val headers = (((hints?.get("proxyHeaders") as? JsonObject)?.get("request")) as? JsonObject)
                    ?.entries?.mapNotNull { (name, value) ->
                        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { name to it }
                    }?.toMap().orEmpty()
                val filename = hints?.get("filename")
                    ?.let { it as? JsonPrimitive }?.takeIf { it.isString }?.content
                val priority = StremioLanguageMatcher.priority(language,
                    listOfNotNull(s.str("name"), s.str("title"), s.str("description"), filename, a.name))
                val label = listOfNotNull(s.str("name"), s.str("title") ?: s.str("description")).joinToString(" · ").replace(Regex("""\s*\n\s*"""), " ").trim()
                PrioritizedStremioStream(label.ifEmpty { a.name }.take(140), withStreamHeaders(url, headers), priority)
            }
        }.sortedBy { it.priority }.map { it.label to it.url }
    }

    // shortcut: only titles in the chosen catalogs can show (the rest have no row here); add them to a category if people ask.
    override suspend fun resumePoints() = auth.continueWatching(authKey)
    override suspend fun reportProgress(p: ProgressReport) = auth.saveProgress(authKey, p)

    companion object { const val MAX = 500 }
}
