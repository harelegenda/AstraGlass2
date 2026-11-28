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

data class MetadataResult(val plot: String?, val episodes: List<Episode>)

@Serializable internal data class TmdbCache(val expires: Long, val body: String)

/** Called on the repository's IO dispatcher. Cache contains raw source responses, never merged provider data. */
class TmdbAdapter(private val directory: File, private val client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://api.themoviedb.org/3/",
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
        return client.newCall(request.build()).execute().use {
            checkActive()
            if (it.code == 404) "{}" else {
                if (!it.isSuccessful) throw IOException("TMDB HTTP ${it.code}")
                it.body?.string() ?: throw IOException("Empty TMDB response")
            }
        }
    }
    private fun cached(key: String, load: () -> String, complete: (JsonObject) -> Boolean): JsonObject {
        checkActive()
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(directory, "$hash.json")
        val atomic = AtomicFile(file)
        val old = runCatching {
            atomic.openRead().bufferedReader().use { json.decodeFromString<TmdbCache>(it.readText()) }
        }.getOrNull()
        if (old != null && old.expires > now()) {
            runCatching { json.parseToJsonElement(old.body).jsonObject }.getOrNull()?.let { return it }
        }
        val body = load()
        val parsed = try { json.parseToJsonElement(body).jsonObject } catch (_: Exception) { throw IOException("Invalid TMDB response") }
        val entry = TmdbCache(now() + TimeUnit.DAYS.toMillis(if (complete(parsed)) 7 else 1), body)
        runCatching {
            directory.mkdirs()
            val output = atomic.startWrite()
            try {
                output.write(json.encodeToString(TmdbCache.serializer(), entry).toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (e: Exception) {
                atomic.failWrite(output)
                throw e
            }
            directory.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }?.drop(400)?.forEach { it.delete() }
        }
        return parsed
    }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.items(key: String) = (get(key) as? JsonArray)?.map { it.jsonObject }.orEmpty()

    private fun resolve(kind: Kind, title: String, year: Int?, imdbId: String?, options: MetadataOptions, detailYear: Int? = null, genre: String? = null): String? {
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        val providerYear = validMetadataYear(year) ?: validMetadataYear(detailYear)
        val titleYear = metadataSearchTitle(title, null).year
        val search = metadataSearchTitle(title, providerYear)
        val name = search.title
        val effectiveYear = search.year
        if (imdbId?.matches(Regex("tt\\d+")) == true) {
            try {
                val mapping = cached("v3|tmdb|$type|find|$imdbId", {
                    request("find/$imdbId", mapOf("external_source" to "imdb_id"), options.credential)
                }, { it.items("${type}_results").isNotEmpty() })
                mapping.items("${type}_results").singleOrNull()?.text("id")?.let { return it }
            } catch (e: CancellationException) { throw e }
            catch (_: IOException) { /* Fall back to a conservative title search. */ }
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
            val ranked = hits.distinctBy { it.text("id") }.filter {
                it.text("id") != null && (cleanSeriesTitle(it.text(titleKey).orEmpty()) == cleanSeriesTitle(name) ||
                    cleanSeriesTitle(it.text("original_$titleKey").orEmpty()) == cleanSeriesTitle(name))
            }.filter {
                !requireCloseYear || yearRank(it.text(dateKey)?.take(4)?.toIntOrNull(), effectiveYear) > 0
            }.map { hit ->
                val actual = hit.text(dateKey)?.take(4)?.toIntOrNull()
                val ids = (hit["genre_ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                hit to listOf(yearRank(actual, providerYear),
                    yearRank(actual, validMetadataYear(detailYear)), yearRank(actual, titleYear),
                    if (ids.any { it in genres }) 1 else 0)
            }
            val comparator = Comparator<Pair<JsonObject, List<Int>>> { left, right ->
                left.second.zip(right.second).firstOrNull { it.first != it.second }
                    ?.let { it.first.compareTo(it.second) } ?: 0
            }
            val best = ranked.maxWithOrNull(comparator) ?: return null
            return best.first.text("id").takeIf { ranked.count { comparator.compare(it, best) == 0 } == 1 }
        }
        fun searchHits(filterYear: Int?): List<JsonObject> = cached(
            "v5|tmdb|$type|search|$name|$filterYear|${options.language}", {
                request("search/$type", buildMap {
                    put("query", name)
                    put("language", options.language)
                    if (filterYear != null) put(if (type == "movie") "primary_release_year" else "first_air_date_year", filterYear.toString())
                }, options.credential)
            }, { it.items("results").isNotEmpty() }).items("results")
        val initial = searchHits(effectiveYear)
        choose(initial, effectiveYear != null)?.let { return it }
        return if (effectiveYear != null) choose(initial + searchHits(null), false) else null
    }

    internal fun enrichDetail(kind: Kind, title: String, year: Int?, imdbId: String?, plot: String?,
        episodes: List<Episode>, covers: Collection<String?>, options: MetadataOptions, detailYear: Int? = null, genre: String? = null): MetadataResult {
        val id = resolve(kind, title, year, imdbId, options, detailYear, genre) ?: return MetadataResult(plot, episodes)
        val type = if (kind == Kind.MOVIE) "movie" else "tv"
        var translatedPlot: String? = null
        for (language in languageFallbacks(options.language)) {
            try {
                val data = cached("v3|tmdb|$type|$id|detail|$language", {
                    request("$type/$id", mapOf("language" to language), options.credential)
                }, { !it.text("overview").isNullOrBlank() })
                translatedPlot = data.text("overview")?.takeIf { it.isNotBlank() }
                if (translatedPlot != null) break
            } catch (e: CancellationException) { throw e }
            catch (_: IOException) { /* Try the next language. */ }
        }
        return MetadataResult(translatedPlot ?: plot,
            if (kind == Kind.SERIES) enrichEpisodes(id, episodes, covers, options) else episodes)
    }

    internal fun enrich(title: String, year: Int?, imdbId: String?, episodes: List<Episode>,
        covers: Collection<String?>, options: MetadataOptions): List<Episode> {
        if (episodes.isEmpty()) return episodes
        val id = resolve(Kind.SERIES, title, year, imdbId, options) ?: return episodes
        return enrichEpisodes(id, episodes, covers, options)
    }

    private fun enrichEpisodes(id: String, episodes: List<Episode>, covers: Collection<String?>,
        options: MetadataOptions): List<Episode> {
        val placeholders = placeholderImageUrls(episodes, covers)
        var result = episodes.map { if (it.thumb?.trim() in placeholders) it.copy(thumb = null) else it }
        val translated = mutableSetOf<Pair<Int, Int>>()
        for (season in episodes.map { it.season }.filter { it > 0 }.distinct()) {
            for (language in languageFallbacks(options.language, options.croatian)) {
                if (result.none { it.season == season &&
                    ((it.season to it.number) !in translated ||
                        (language == options.language && it.thumb.isNullOrBlank())) }) continue
                try {
                    val data = cached("v3|tmdb|tv|$id|season|$season|$language", {
                        request("tv/$id/season/$season", mapOf("language" to language), options.credential)
                    }, { it.items("episodes").isNotEmpty() && it.items("episodes").all { ep -> !ep.text("overview").isNullOrBlank() } })
                    val byNumber = data.items("episodes").groupBy { it.text("episode_number")?.toIntOrNull() }
                    result = result.map { ep ->
                        val match = if (ep.season == season) byNumber[ep.number]?.singleOrNull() else null
                        val overview = match?.text("overview")?.takeIf { it.isNotBlank() }
                        val key = ep.season to ep.number
                        val preferTranslation = key !in translated && overview != null
                        if (preferTranslation) translated += key
                        if (match == null) ep else ep.copy(
                            plot = if (preferTranslation) overview else ep.plot?.takeIf { it.isNotBlank() } ?: overview,
                            thumb = ep.thumb?.takeIf { it.isNotBlank() } ?: match.text("still_path")?.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w500$it" })
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: IOException) { /* Another language or source may still work. */ }
            }
        }
        return result
    }
}
