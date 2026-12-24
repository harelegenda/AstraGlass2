package org.imdtv.iptvtv.data.metadata

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.episodeCoordinates

data class MetadataOptions(val enabled: Boolean, val credential: String, val language: String,
    val croatian: Boolean = true, val tvmaze: Boolean = true)

enum class PlotSource { PROVIDER, TMDB }

data class MetadataResult(val plot: String?, val episodes: List<Episode>,
    val plotSource: PlotSource = PlotSource.PROVIDER, val plotLanguage: String? = null,
    val translated: Boolean = false,
    val episodeDescriptions: Map<String, EpisodeDescription> = emptyMap(),
    val tmdbId: Long? = null, val imdbId: String? = null, val originalTitle: String? = null,
    val posterUrl: String? = null, val collection: TmdbCollectionRef? = null)

data class TmdbCollectionRef(val id: Long, val name: String?, val posterPath: String?)
data class TmdbCollectionPart(val id: Long, val title: String, val originalTitle: String?,
    val releaseDate: String?, val posterPath: String?) {
    val year: Int? get() = releaseDate?.take(4)?.toIntOrNull()
    val posterUrl: String? get() = posterPath?.takeIf { it.startsWith("/") && it.length > 1 }
        ?.let { "https://image.tmdb.org/t/p/w500$it" }
}
data class TmdbCollection(val id: Long, val name: String?, val parts: List<TmdbCollectionPart>)

data class EpisodeDescription(val source: PlotSource, val language: String?, val original: String)

internal const val TMDB_CACHE_VERSION = "v12"

@Serializable internal data class TmdbSearchSignals(val popularity: Double = 0.0, val vote_count: Long = 0)

@Serializable internal data class TmdbCache(val expires: Long, val body: String)

/** Detail objects only: IDs of movies, seasons and episodes must never become show IDs. */
internal fun tmdbSeriesMetadata(data: JsonObject): PlatformSeriesMetadata? {
    if (data["first_air_date"] == null || data["seasons"] !is JsonArray) return null
    fun text(key: String) = (data[key] as? JsonPrimitive)?.contentOrNull
    val id = (data["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return null
    val external = data["external_ids"] as? JsonObject
    val imdb = sequenceOf(text("imdb_id"), (external?.get("imdb_id") as? JsonPrimitive)?.contentOrNull)
        .filterNotNull().firstOrNull { Regex("tt\\d+").matches(it) }
    return PlatformSeriesMetadata(tmdbId = id, imdbId = imdb,
        names = listOfNotNull(text("name"), text("original_name")).toSet(),
        year = text("first_air_date")?.take(4)?.toIntOrNull(),
        networkIds = (data["networks"] as? JsonArray).orEmpty().mapNotNull {
            ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.intOrNull
        }.toSet())
}

/** Called on the repository's IO dispatcher. Cache contains raw source responses, never merged provider data. */
class TmdbAdapter(private val directory: File, private val client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://api.themoviedb.org/3/",
    private val context: kotlin.coroutines.CoroutineContext? = null,
    private val cacheOnly: Boolean = false, private val strict: Boolean = false,
    private val cache: MetadataCacheController? = null,
    private val checkActive: () -> Unit = {},
    private val onDetail: (JsonObject) -> Unit = {},
    private val onIdentity: (PlatformSeriesMetadata) -> Unit = {}) {
    private val json = Json { ignoreUnknownKeys = true }
    private class SearchBudgetExpired : RuntimeException()
    private var searchDeadlineNanos: Long? = null
    private fun publish(data: JsonObject) {
        onDetail(data)
        tmdbSeriesMetadata(data)?.let(onIdentity)
    }
    private fun remainingSearchNanos(): Long? = searchDeadlineNanos?.let {
        (it - System.nanoTime()).also { remaining -> if (remaining <= 0L) throw SearchBudgetExpired() }
    }
    private fun request(path: String, params: Map<String, String>, credential: String): String {
        checkActive()
        val url = (endpoint + path).toHttpUrl().newBuilder()
        params.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val bearer = credential.removePrefix("Bearer ").trim()
        val isKey = bearer.matches(Regex("[a-fA-F0-9]{32}"))
        if (isKey) url.addQueryParameter("api_key", bearer)
        val request = Request.Builder().url(url.build())
        if (!isKey) request.header("Authorization", "Bearer $bearer")
        val call = client.newCall(request.build())
        remainingSearchNanos()?.let { call.timeout().timeout(it, TimeUnit.NANOSECONDS) }
        return call.executeCancellable(context).use {
            checkActive()
            if (it.code == 404) "{}" else {
                if (!it.isSuccessful) throw IOException("TMDB HTTP ${it.code}")
                it.body?.string() ?: throw IOException("Empty TMDB response")
            }
        }
    }
    companion object {
        private val gates = java.util.concurrent.ConcurrentHashMap<String, Any>()
        private val eviction = Any()
        internal fun trim(directory: File) = synchronized(eviction) {
            var bytes = 0L
            directory.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }
                ?.forEachIndexed { index, file ->
                    if (index >= 3000 || bytes + file.length() > 64L * 1024 * 1024) file.delete()
                    else bytes += file.length()
                }
        }
    }
    private fun cached(key: String, load: () -> String, complete: (JsonObject) -> Boolean): JsonObject =
        synchronized(gates.getOrPut(directory.absolutePath + key) { Any() }) {
        checkActive()
        remainingSearchNanos()
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(directory, "$hash.json")
        val atomic = AtomicFile(file)
        val token = cache?.token()
        val old = runCatching {
            val read = { atomic.openRead().bufferedReader().use { json.decodeFromString<TmdbCache>(it.readText()) } }
            if (cache == null) read() else cache.read(read)
        }.getOrNull()
        if (old != null && old.expires > now()) {
            runCatching { json.parseToJsonElement(old.body).jsonObject }.getOrNull()?.let { runCatching { publish(it) }; return it }
        }
        if (cacheOnly) throw CacheMiss()
        var networkFailure = false
        val body = try { load() } catch (e: IOException) {
            remainingSearchNanos()
            if (strict) throw e
            networkFailure = true
            "{}"
        }
        val parsed = try { json.parseToJsonElement(body).jsonObject } catch (_: Exception) { throw IOException("Invalid TMDB response") }
        runCatching { publish(parsed) }
        val ttl = when {
            networkFailure -> TimeUnit.HOURS.toMillis(6)
            complete(parsed) -> TimeUnit.DAYS.toMillis(7)
            else -> TimeUnit.HOURS.toMillis(12)
        }
        val entry = TmdbCache(now() + ttl, body)
        val save: () -> Unit = { synchronized(eviction) {
            directory.mkdirs()
            val output = atomic.startWrite()
            try {
                output.write(json.encodeToString(TmdbCache.serializer(), entry).toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (e: Exception) {
                atomic.failWrite(output)
                throw e
            }
            trim(directory)
        } }
        runCatching { if (cache == null) save() else cache.write(token!!, save) }
        return parsed
    }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.items(key: String) = (get(key) as? JsonArray)?.map { it.jsonObject }.orEmpty()

    private fun titleRank(candidate: String, query: String, exactYear: Boolean): Int {
        val left = tmdbTitleVariants(candidate)
        val right = tmdbTitleVariants(query)
        left.keys.intersect(right.keys).maxOfOrNull { minOf(left.getValue(it), right.getValue(it)) }
            ?.let { return it }
        if (!exactYear) return 0
        fun main(value: String) = value.split(Regex(":|\\s+[-\u2013\u2014]\\s+"), limit = 2).first()
        fun sequel(value: String) = Regex("\\b\\d+\\b").findAll(
            tmdbNumbers(cleanSeriesTitle(tmdbWithoutEditions(value)))).map { it.value }.toList()
        val common = tmdbTitleVariants(main(candidate)).keys.intersect(tmdbTitleVariants(main(query)).keys)
        return if (common.isNotEmpty() && sequel(candidate) == sequel(query)) 1 else 0
    }

    private fun resolve(kind: Kind, title: String, year: Int?, imdbId: String?, options: MetadataOptions,
                        detailYear: Int? = null, genre: String? = null, detailTitle: String? = null, tmdbId: Int? = null): String? {
        if (kind == Kind.MOVIE) tmdbId?.takeIf { it > 0 }?.let { return it.toString() }
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        val providerYear = validMetadataYear(year) ?: validMetadataYear(detailYear)
        val detailTitleYear = detailTitle?.let { metadataSearchTitle(it, null).year }
        val titleYear = metadataSearchTitle(title, null).year ?: detailTitleYear
        val search = metadataSearchTitle(title, providerYear ?: detailTitleYear)
        val name = search.title
        val effectiveYear = search.year
        val comparisonTitles = if (kind == Kind.SERIES) seriesSearchTitles(title, detailTitle) else listOf(name)
        if (imdbId?.matches(Regex("tt\\d+")) == true) {
            try {
                val mapping = cached("$TMDB_CACHE_VERSION|tmdb|$type|find|$imdbId", {
                    request("find/$imdbId", mapOf("external_source" to "imdb_id"), options.credential)
                }, { it.items("${type}_results").isNotEmpty() })
                mapping.items("${type}_results").singleOrNull()?.text("id")?.let { return it }
            } catch (e: CancellationException) { throw e }
            catch (failure: IOException) { if (strict) throw failure; /* Fall back to a conservative title search. */ }
        }
        if (name.isBlank()) return null
        val titleKey = if (type == "movie") "title" else "name"
        val dateKey = if (type == "movie") "release_date" else "first_air_date"
        val genres = metadataGenres(genre, kind)
        fun yearRank(actual: Int?, expected: Int?): Int = when {
            actual == null || expected == null -> 0
            actual == expected -> 2
            kotlin.math.abs(actual - expected) == 1 -> 1
            else -> 0
        }
        fun choose(hits: List<JsonObject>, requireCloseYear: Boolean): String? {
            val ranked = hits.filter { it.text("id") != null }.filter {
                !requireCloseYear || yearRank(it.text(dateKey)?.take(4)?.toIntOrNull(), effectiveYear) > 0
            }.map { hit ->
                val actual = hit.text(dateKey)?.take(4)?.toIntOrNull()
                val matchRank = listOfNotNull(hit.text(titleKey), hit.text("original_$titleKey"))
                    .maxOfOrNull { candidate -> comparisonTitles.maxOfOrNull {
                        titleRank(candidate, it, effectiveYear != null && actual == effectiveYear)
                    } ?: 0 } ?: 0
                val ids = (hit["genre_ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                hit to listOf(matchRank, yearRank(actual, providerYear),
                    yearRank(actual, validMetadataYear(detailYear)), yearRank(actual, titleYear),
                    if (ids.any { it in genres }) 1 else 0)
            }.filter { it.second.first() > 0 }
            val comparator = Comparator<Pair<JsonObject, List<Int>>> { left, right ->
                left.second.zip(right.second).firstOrNull { it.first != it.second }
                    ?.let { it.first.compareTo(it.second) } ?: run {
                    fun signals(hit: JsonObject) = json.decodeFromJsonElement<TmdbSearchSignals>(
                        JsonObject(hit.filterKeys { it == "popularity" || it == "vote_count" }))
                    val l = signals(left.first)
                    val r = signals(right.first)
                    compareValuesBy(l, r, { it.popularity.takeIf { n -> n.isFinite() } ?: 0.0 }, { it.vote_count })
                        .takeIf { it != 0 } ?: compareValues(right.first.text("id"), left.first.text("id"))
                }
            }
            // A later language may expose a stronger title for the same ID.
            val candidates = ranked.groupBy { it.first.text("id") }.values.mapNotNull { it.maxWithOrNull(comparator) }
            val best = candidates.maxWithOrNull(comparator) ?: return null
            return best.first.text("id")
        }
        fun searchHits(filterYear: Int?, language: String, query: String = name): List<JsonObject> = cached(
            "$TMDB_CACHE_VERSION|tmdb|$type|search|$query|$filterYear|$language", {
                request("search/$type", buildMap {
                    put("query", query)
                    put("language", language)
                    if (filterYear != null) put(if (type == "movie") "primary_release_year" else "first_air_date_year", filterYear.toString())
                }, options.credential)
            }, { data -> data.items("results").any { hit ->
                listOfNotNull(hit.text(titleKey), hit.text("original_$titleKey")).any { candidate ->
                    titleRank(candidate, query, false) > 0
                }
            } }).items("results")
        fun safeSearch(filterYear: Int?, language: String, query: String = name): List<JsonObject> = try {
            searchHits(filterYear, language, query)
        } catch (e: CancellationException) { throw e }
        catch (failure: IOException) { if (strict) throw failure; emptyList() }
        val initial = safeSearch(effectiveYear, tmdbLanguageFallbacks(options.language).first())
        choose(initial, effectiveYear != null)?.let { return it }
        val all = initial.toMutableList()
        // Bound all secondary searches together, including in-flight response bodies.
        searchDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(4_500L)
        try {
        if (effectiveYear != null) {
            all += safeSearch(null, tmdbLanguageFallbacks(options.language).first())
            choose(all, false)?.let { return it }
        }
        for (language in tmdbLanguageFallbacks(options.language).drop(1)) {
            try {
                all += searchHits(effectiveYear, language)
                if (effectiveYear != null) all += searchHits(null, language)
            } catch (e: CancellationException) { throw e }
            catch (failure: IOException) { if (strict) throw failure; /* Continue with the remaining search languages. */ }
        }
        (choose(all, effectiveYear != null) ?: choose(all, false))?.let { return it }
        val queries = (tmdbSearchQueries(name) + comparisonTitles + detailTitle?.let(::tmdbSearchQueries).orEmpty())
            .filter { it.isNotBlank() && it != name }.distinct()
        for (query in queries) {
            for (language in tmdbLanguageFallbacks(options.language)) {
                all += safeSearch(effectiveYear, language, query)
                if (effectiveYear != null) all += safeSearch(null, language, query)
            }
            (choose(all, effectiveYear != null) ?: choose(all, false))?.let { return it }
        }
        return null
        } catch (_: SearchBudgetExpired) {
            return choose(all, effectiveYear != null) ?: choose(all, false)
        } finally {
            searchDeadlineNanos = null
        }
    }

    internal fun resolvePoster(title: String, year: Int?, imdbId: String?, options: MetadataOptions,
                               detailTitle: String? = null): String? {
        val id = resolve(Kind.SERIES, title, year, imdbId, options, detailTitle = detailTitle) ?: return null
        for (language in tmdbLanguageFallbacks(options.language)) {
            try {
                val data = cached("$TMDB_CACHE_VERSION|tmdb|tv|$id|detail|$language", {
                    request("tv/$id", mapOf("language" to language), options.credential)
                }, { !it.text("poster_path").isNullOrBlank() || !it.text("overview").isNullOrBlank() })
                data.text("poster_path")?.takeIf { it.startsWith("/") && it.length > 1 }?.let {
                    return "https://image.tmdb.org/t/p/w500$it"
                }
            } catch (e: CancellationException) { throw e }
            catch (e: IOException) { if (strict) throw e }
        }
        return null
    }

    /** Identity lookup deliberately does not fetch plots, translations or seasons. */
    internal fun resolveImdb(kind: Kind, title: String, year: Int?, tmdbId: Long?, imdbId: String?, options: MetadataOptions): String? {
        imdbId?.takeIf { it.matches(Regex("tt\\d+")) }?.let { return it }
        val id = tmdbId?.takeIf { it > 0 }?.toString() ?: resolve(kind, title, year, null, options) ?: return null
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        val data = cached("$TMDB_CACHE_VERSION|tmdb|$type|$id|identity", {
            request("$type/$id", mapOf("append_to_response" to "external_ids"), options.credential)
        }, { !it.text("imdb_id").isNullOrBlank() || !(it["external_ids"] as? JsonObject)?.text("imdb_id").isNullOrBlank() })
        return sequenceOf(data.text("imdb_id"), (data["external_ids"] as? JsonObject)?.text("imdb_id"))
            .filterNotNull().firstOrNull { it.matches(Regex("tt\\d+")) }
    }

    /** Validate a provider identity before bypassing IMDb/title resolution. Reuse the normal caches. */
    private fun providerSeriesId(providerTmdbId: Int?, episodes: List<Episode>, options: MetadataOptions): String? {
        val id = providerTmdbId?.takeIf { it > 0 }?.toString() ?: return null
        for (language in tmdbLanguageFallbacks(options.language)) {
            try {
                val data = cached("$TMDB_CACHE_VERSION|tmdb|tv|$id|detail|$language", {
                    request("tv/$id", mapOf("language" to language, "append_to_response" to "external_ids"), options.credential)
                }, { !it.text("overview").isNullOrBlank() })
                if (data.text("id") != id) continue
                val seasons = episodes.map { episodeCoordinates(it.season, it.number, it.title).first }.filter { it > 0 }.distinct()
                if (seasons.isEmpty()) return id
                for (season in seasons) {
                    val seasonData = cached("$TMDB_CACHE_VERSION|tmdb|tv|$id|season|$season|$language", {
                        request("tv/$id/season/$season", mapOf("language" to language, "append_to_response" to "external_ids"), options.credential)
                    }, { it.items("episodes").isNotEmpty() && it.items("episodes").all { ep ->
                        !ep.text("overview").isNullOrBlank() && ep.text("still_path")?.startsWith("/") == true
                    } })
                    if ((seasonData["episodes"] as? JsonArray)?.any {
                        (it as? JsonObject)?.text("episode_number")?.toIntOrNull()?.let { number -> number > 0 } == true
                    } == true) return id
                }
            } catch (e: CancellationException) { throw e }
            catch (_: IOException) { /* Fall back to the existing identity resolution if unusable. */ }
        }
        return null
    }

    /** Identity-only lookup: no title fallback or movie-detail requests. */
    internal fun movieTmdbId(imdbId: String, options: MetadataOptions): Long? {
        if (!Regex("tt\\d+").matches(imdbId)) return null
        val mapping = cached("$TMDB_CACHE_VERSION|tmdb|movie|find|$imdbId", {
            request("find/$imdbId", mapOf("external_source" to "imdb_id"), options.credential)
        }, { it.items("movie_results").isNotEmpty() })
        return mapping.items("movie_results").singleOrNull()?.text("id")?.toLongOrNull()?.takeIf { it > 0 }
    }

    /** Strict requests distinguish transport failures from an absent collection. */
    internal fun collection(id: Long, options: MetadataOptions): TmdbCollection? {
        val data = cached("$TMDB_CACHE_VERSION|tmdb|collection|$id|${options.language}", {
            request("collection/$id", mapOf("language" to options.language), options.credential)
        }, { it.items("parts").isNotEmpty() })
        if (data.text("id")?.toLongOrNull() != id) return null
        val parts = data.items("parts").mapNotNull { part ->
            val partId = part.text("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            TmdbCollectionPart(partId, part.text("title") ?: part.text("original_title").orEmpty(),
                part.text("original_title"), part.text("release_date")?.takeIf {
                    it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
                }, part.text("poster_path"))
        }.distinctBy { it.id }.sortedWith(compareBy<TmdbCollectionPart> { it.releaseDate == null }
            .thenBy { it.releaseDate }.thenBy { it.id })
        return TmdbCollection(id, data.text("name"), parts)
    }

    internal fun resolveContentIdentity(kind: Kind, title: String, year: Int?, imdbId: String?,
        options: MetadataOptions, knownId: Long? = null): Long? {
        val resolved = knownId?.takeIf { it > 0 }?.toString() ?: resolve(kind, title, year, imdbId, options)
        val id = resolved ?: run {
            val variants = editionSearchTitles(title, year).drop(1)
            val matches = variants.mapNotNull { resolve(kind, it, year, imdbId, options) }
            // A fragment of a normal hyphenated title is never enough to bind the entire entry.
            if (matches.size < 2) return null
            matches.distinct().singleOrNull() ?: return null
        }
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        val data = cached("content_aliases_v1|$type|$id|${options.language}", {
            request("$type/$id", mapOf("language" to options.language,
                "append_to_response" to "external_ids,translations,alternative_titles"), options.credential)
        }, { it["translations"] is JsonObject && it.text("id") == id })
        return data.text("id")?.toLongOrNull()?.takeIf { it.toString() == id }
    }

    internal fun enrichDetail(kind: Kind, title: String, year: Int?, imdbId: String?, plot: String?,
        episodes: List<Episode>, covers: Collection<String?>, options: MetadataOptions, detailYear: Int? = null, genre: String? = null, onPlot: (String?) -> Unit = {}, descriptionOnly: Boolean = false, transformPlot: (MetadataResult) -> MetadataResult = { it }, providerTmdbId: Int? = null, detailTitle: String? = null,
        onCollection: (TmdbCollectionRef?, Long?) -> Unit = { _, _ -> }): MetadataResult {
        val id = (if (kind == Kind.SERIES) providerSeriesId(providerTmdbId, if (descriptionOnly) emptyList() else episodes, options) else null)
            ?: resolve(kind, title, year, imdbId, options, detailYear, genre, detailTitle, providerTmdbId) ?: return MetadataResult(plot, episodes)
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        var translatedPlot: String? = null
        var plotLanguage: String? = null
        var resolvedImdb = imdbId?.takeIf { Regex("tt\\d+").matches(it) }
        var originalTitle: String? = null
        var posterUrl: String? = null
        var collection: TmdbCollectionRef? = null
        // Refresh movie details once for belongs_to_collection without expiring other caches.
        val detailCacheVersion = if (kind == Kind.MOVIE) "movie_detail_v3_aliases" else "${TMDB_CACHE_VERSION}_aliases"
        for (language in tmdbLanguageFallbacks(options.language)) {
            try {
                val data = cached("$detailCacheVersion|tmdb|$type|$id|detail|$language", {
                    request("$type/$id", mapOf("language" to language,
                        "append_to_response" to "external_ids,translations,alternative_titles"), options.credential)
                }, { !it.text("overview").isNullOrBlank() || !it.text("poster_path").isNullOrBlank() })
                if (kind == Kind.MOVIE) {
                    val ref = data["belongs_to_collection"] as? JsonObject
                    collection = ref?.text("id")?.toLongOrNull()?.takeIf { it > 0 }?.let {
                        TmdbCollectionRef(it, ref.text("name"), ref.text("poster_path"))
                    }
                    onCollection(collection, id.toLongOrNull())
                }
                resolvedImdb = data.text("imdb_id")?.takeIf { Regex("tt\\d+").matches(it) } ?: (data["external_ids"] as? JsonObject)?.text("imdb_id")?.takeIf { Regex("tt\\d+").matches(it) } ?: resolvedImdb
                originalTitle = data.text("original_title") ?: data.text("original_name")
                posterUrl = data.text("poster_path")?.takeIf { it.startsWith("/") && it.length > 1 }
                    ?.let { "https://image.tmdb.org/t/p/w500$it" } ?: posterUrl
                translatedPlot = data.text("overview")?.takeIf { it.isNotBlank() }
                if (translatedPlot != null) { plotLanguage = language; break }
            } catch (e: CancellationException) { throw e }
            catch (failure: IOException) { if (strict) throw failure; /* Try the next language. */ }
        }
        onPlot(translatedPlot ?: plot)
        val selected = transformPlot(MetadataResult(translatedPlot ?: plot, episodes,
            if (translatedPlot != null) PlotSource.TMDB else PlotSource.PROVIDER, plotLanguage, tmdbId = id.toLongOrNull(), imdbId = resolvedImdb,
            originalTitle = originalTitle, posterUrl = posterUrl, collection = collection))
        val origins = mutableMapOf<String, EpisodeDescription>()
        return selected.copy(episodeDescriptions = origins, episodes =
            if (kind == Kind.SERIES && !descriptionOnly) enrichEpisodes(id, episodes, covers, options, origins) else episodes)
    }

    internal fun enrich(title: String, year: Int?, imdbId: String?, episodes: List<Episode>,
        covers: Collection<String?>, options: MetadataOptions, detailTitle: String? = null): List<Episode> {
        if (episodes.isEmpty()) return episodes
        val id = resolve(Kind.SERIES, title, year, imdbId, options, detailTitle = detailTitle) ?: return episodes
        return enrichEpisodes(id, episodes, covers, options)
    }

    private fun enrichEpisodes(id: String, episodes: List<Episode>, covers: Collection<String?>,
        options: MetadataOptions, origins: MutableMap<String, EpisodeDescription> = mutableMapOf()): List<Episode> {
        val placeholders = placeholderImageUrls(episodes, covers)
        var result = episodes.map { episode ->
            val (season, number) = episodeCoordinates(episode.season, episode.number, episode.title)
            episode.copy(season = season, number = number,
                thumb = if (episode.thumb?.trim() in placeholders) null else episode.thumb)
        }
        val translated = mutableSetOf<Pair<Int, Int>>()
        val languages = tmdbLanguageFallbacks(options.language)
        for (season in result.map { it.season }.filter { it > 0 }.distinct()) {
            for (language in languages) {
                val needsText = result.any { it.season == season && (it.season to it.number) !in translated }
                val needsImage = result.any { it.season == season && it.thumb.isNullOrBlank() }
                if (!needsText && !needsImage) break
                try {
                    val data = cached("$TMDB_CACHE_VERSION|tmdb|tv|$id|season|$season|$language", {
                        request("tv/$id/season/$season", mapOf("language" to language, "append_to_response" to "external_ids"), options.credential)
                    }, { it.items("episodes").isNotEmpty() && it.items("episodes").all { ep ->
                        !ep.text("overview").isNullOrBlank() && ep.text("still_path")?.startsWith("/") == true
                    } })
                    val byNumber = data.items("episodes").groupBy { it.text("episode_number")?.toIntOrNull() }
                    result = result.map { ep ->
                        val match = if (ep.season == season) byNumber[ep.number]?.singleOrNull() else null
                        val overview = match?.text("overview")?.takeIf { it.isNotBlank() }
                        val key = ep.season to ep.number
                        val preferTranslation = key !in translated && overview != null
                        if (preferTranslation) {
                            translated += key
                            origins[ep.remoteId] = EpisodeDescription(PlotSource.TMDB, language, overview!!)
                        }
                        if (match == null) ep else ep.copy(
                            plot = if (preferTranslation) overview else ep.plot?.takeIf { it.isNotBlank() } ?: overview,
                            thumb = ep.thumb?.takeIf { it.isNotBlank() } ?: match.text("still_path")?.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w500$it" })
                    }
                } catch (e: CancellationException) { throw e }
                catch (failure: IOException) { if (strict) throw failure; /* Another language or source may still work. */ }
            }
        }
        return result
    }
}
