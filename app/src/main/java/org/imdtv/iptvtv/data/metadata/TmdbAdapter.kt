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

data class MetadataOptions(val enabled: Boolean, val credential: String, val language: String,
    val croatian: Boolean = true, val tvmaze: Boolean = true)

enum class PlotSource { PROVIDER, TMDB }

data class MetadataResult(val plot: String?, val episodes: List<Episode>,
    val plotSource: PlotSource = PlotSource.PROVIDER, val plotLanguage: String? = null,
    val translated: Boolean = false,
    val episodeDescriptions: Map<String, EpisodeDescription> = emptyMap(),
    val tmdbId: Long? = null, val imdbId: String? = null, val originalTitle: String? = null)

data class EpisodeDescription(val source: PlotSource, val language: String?, val original: String)

internal const val TMDB_CACHE_VERSION = "v11"

@Serializable internal data class TmdbSearchSignals(val popularity: Double = 0.0, val vote_count: Long = 0)

@Serializable internal data class TmdbCache(val expires: Long, val body: String)

/** Called on the repository's IO dispatcher. Cache contains raw source responses, never merged provider data. */
class TmdbAdapter(private val directory: File, private val client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://api.themoviedb.org/3/",
    private val context: kotlin.coroutines.CoroutineContext? = null,
    private val cacheOnly: Boolean = false, private val strict: Boolean = false,
    private val cache: MetadataCacheController? = null,
    private val checkActive: () -> Unit = {}) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun request(path: String, params: Map<String, String>, credential: String): String {
        checkActive()
        val url = (endpoint + path).toHttpUrl().newBuilder()
        params.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val bearer = credential.removePrefix("Bearer ").trim()
        val isKey = bearer.matches(Regex("[a-fA-F0-9]{32}"))
        if (isKey) url.addQueryParameter("api_key", bearer)
        val request = Request.Builder().url(url.build())
        if (!isKey) request.header("Authorization", "Bearer $bearer")
        return client.newCall(request.build()).executeCancellable(context).use {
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
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(directory, "$hash.json")
        val atomic = AtomicFile(file)
        val token = cache?.token()
        val old = runCatching {
            val read = { atomic.openRead().bufferedReader().use { json.decodeFromString<TmdbCache>(it.readText()) } }
            if (cache == null) read() else cache.read(read)
        }.getOrNull()
        if (old != null && old.expires > now()) {
            runCatching { json.parseToJsonElement(old.body).jsonObject }.getOrNull()?.let { return it }
        }
        if (cacheOnly) throw CacheMiss()
        val body = load()
        val parsed = try { json.parseToJsonElement(body).jsonObject } catch (_: Exception) { throw IOException("Invalid TMDB response") }
        val entry = TmdbCache(now() + TimeUnit.DAYS.toMillis(if (complete(parsed)) 7 else 1), body)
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

    private fun resolve(kind: Kind, title: String, year: Int?, imdbId: String?, options: MetadataOptions, detailYear: Int? = null, genre: String? = null): String? {
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        val providerYear = validMetadataYear(year) ?: validMetadataYear(detailYear)
        val titleYear = metadataSearchTitle(title, null).year
        val search = metadataSearchTitle(title, providerYear)
        val name = search.title
        val effectiveYear = search.year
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
                    .maxOfOrNull { titleRank(it, name, effectiveYear != null && actual == effectiveYear) } ?: 0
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
            }, { it.items("results").isNotEmpty() }).items("results")
        fun safeSearch(filterYear: Int?, language: String, query: String = name): List<JsonObject> = try {
            searchHits(filterYear, language, query)
        } catch (e: CancellationException) { throw e }
        catch (failure: IOException) { if (strict) throw failure; emptyList() }
        val initial = safeSearch(effectiveYear, tmdbLanguageFallbacks(options.language).first())
        choose(initial, effectiveYear != null)?.let { return it }
        val all = initial.toMutableList()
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
        for (query in tmdbSearchQueries(name).drop(1)) {
            for (language in tmdbLanguageFallbacks(options.language)) {
                all += safeSearch(effectiveYear, language, query)
                if (effectiveYear != null) all += safeSearch(null, language, query)
            }
            (choose(all, effectiveYear != null) ?: choose(all, false))?.let { return it }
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
                val seasons = episodes.map { it.season }.filter { it > 0 }.distinct()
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

    internal fun enrichDetail(kind: Kind, title: String, year: Int?, imdbId: String?, plot: String?,
        episodes: List<Episode>, covers: Collection<String?>, options: MetadataOptions, detailYear: Int? = null, genre: String? = null, onPlot: (String?) -> Unit = {}, descriptionOnly: Boolean = false, transformPlot: (MetadataResult) -> MetadataResult = { it }, providerTmdbId: Int? = null): MetadataResult {
        val id = (if (kind == Kind.SERIES) providerSeriesId(providerTmdbId, if (descriptionOnly) emptyList() else episodes, options) else null)
            ?: resolve(kind, title, year, imdbId, options, detailYear, genre) ?: return MetadataResult(plot, episodes)
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        var translatedPlot: String? = null
        var plotLanguage: String? = null
        var resolvedImdb = imdbId?.takeIf { Regex("tt\\d+").matches(it) }
        var originalTitle: String? = null
        for (language in tmdbLanguageFallbacks(options.language)) {
            try {
                val data = cached("$TMDB_CACHE_VERSION|tmdb|$type|$id|detail|$language", {
                    request("$type/$id", mapOf("language" to language, "append_to_response" to "external_ids"), options.credential)
                }, { !it.text("overview").isNullOrBlank() })
                resolvedImdb = data.text("imdb_id")?.takeIf { Regex("tt\\d+").matches(it) } ?: (data["external_ids"] as? JsonObject)?.text("imdb_id")?.takeIf { Regex("tt\\d+").matches(it) } ?: resolvedImdb
                originalTitle = data.text("original_title") ?: data.text("original_name")
                translatedPlot = data.text("overview")?.takeIf { it.isNotBlank() }
                if (translatedPlot != null) { plotLanguage = language; break }
            } catch (e: CancellationException) { throw e }
            catch (failure: IOException) { if (strict) throw failure; /* Try the next language. */ }
        }
        onPlot(translatedPlot ?: plot)
        val selected = transformPlot(MetadataResult(translatedPlot ?: plot, episodes,
            if (translatedPlot != null) PlotSource.TMDB else PlotSource.PROVIDER, plotLanguage, tmdbId = id.toLongOrNull(), imdbId = resolvedImdb, originalTitle = originalTitle))
        val origins = mutableMapOf<String, EpisodeDescription>()
        return selected.copy(episodeDescriptions = origins, episodes =
            if (kind == Kind.SERIES && !descriptionOnly) enrichEpisodes(id, episodes, covers, options, origins) else episodes)
    }

    internal fun enrich(title: String, year: Int?, imdbId: String?, episodes: List<Episode>,
        covers: Collection<String?>, options: MetadataOptions): List<Episode> {
        if (episodes.isEmpty()) return episodes
        val id = resolve(Kind.SERIES, title, year, imdbId, options) ?: return episodes
        return enrichEpisodes(id, episodes, covers, options)
    }

    private fun enrichEpisodes(id: String, episodes: List<Episode>, covers: Collection<String?>,
        options: MetadataOptions, origins: MutableMap<String, EpisodeDescription> = mutableMapOf()): List<Episode> {
        val placeholders = placeholderImageUrls(episodes, covers)
        var result = episodes.map { if (it.thumb?.trim() in placeholders) it.copy(thumb = null) else it }
        val translated = mutableSetOf<Pair<Int, Int>>()
        val languages = tmdbLanguageFallbacks(options.language)
        for (season in episodes.map { it.season }.filter { it > 0 }.distinct()) {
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
