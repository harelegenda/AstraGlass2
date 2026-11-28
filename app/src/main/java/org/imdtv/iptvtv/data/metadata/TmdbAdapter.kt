package org.imdtv.iptvtv.data.metadata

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

data class MetadataOptions(val enabled: Boolean, val credential: String, val language: String,
    val croatian: Boolean = true, val tvmaze: Boolean = true)

@Serializable internal data class TmdbCache(val expires: Long, val body: String)

/** Called on the repository's IO dispatcher. Cache contains raw source responses, never merged provider data. */
class TmdbAdapter(private val directory: File, private val client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://api.themoviedb.org/3/") {
    private val json = Json { ignoreUnknownKeys = true }
    private fun request(path: String, params: Map<String, String>, credential: String): String {
        val url = (endpoint + path).toHttpUrl().newBuilder()
        params.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val bearer = credential.removePrefix("Bearer ").trim()
        val isKey = bearer.matches(Regex("[a-fA-F0-9]{32}"))
        if (isKey) url.addQueryParameter("api_key", bearer)
        val request = Request.Builder().url(url.build())
        if (!isKey) request.header("Authorization", "Bearer $bearer")
        return client.newCall(request.build()).execute().use {
            if (it.code == 404) "{}" else {
                if (!it.isSuccessful) throw IOException("TMDB HTTP ${it.code}")
                it.body?.string() ?: throw IOException("Empty TMDB response")
            }
        }
    }
    private fun cached(key: String, load: () -> String, complete: (JsonObject) -> Boolean): JsonObject {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(directory, "$hash.json")
        val old = runCatching { json.decodeFromString<TmdbCache>(file.readText()) }.getOrNull()
        if (old != null && old.expires > now()) return json.parseToJsonElement(old.body).jsonObject
        val body = load()
        val parsed = try { json.parseToJsonElement(body).jsonObject } catch (_: Exception) { throw IOException("Invalid TMDB response") }
        val entry = TmdbCache(now() + TimeUnit.DAYS.toMillis(if (complete(parsed)) 7 else 1), body)
        runCatching {
            directory.mkdirs()
            val temp = File.createTempFile(hash, ".tmp", directory)
            temp.writeText(json.encodeToString(TmdbCache.serializer(), entry))
            java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            directory.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }?.drop(400)?.forEach { it.delete() }
        }
        return parsed
    }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.items(key: String) = (get(key) as? JsonArray)?.map { it.jsonObject }.orEmpty()

    internal fun enrich(title: String, year: Int?, imdbId: String?, episodes: List<Episode>,
        covers: Collection<String?>, options: MetadataOptions): List<Episode> {
        if (episodes.isEmpty()) return episodes
        val name = seriesPrefix(title).first
        val mapping = cached("v2|tmdb|lookup|$name|$year|$imdbId", {
            if (imdbId?.matches(Regex("tt\\d+")) == true)
                request("find/$imdbId", mapOf("external_source" to "imdb_id"), options.credential)
            else request("search/tv", buildMap { put("query", name); if (year != null) put("first_air_date_year", year.toString()) }, options.credential)
        }, { it.items("tv_results").isNotEmpty() || it.items("results").isNotEmpty() })
        val hits = if (imdbId?.matches(Regex("tt\\d+")) == true) mapping.items("tv_results") else mapping.items("results").filter {
            (cleanSeriesTitle(it.text("name").orEmpty()) == cleanSeriesTitle(name) || cleanSeriesTitle(it.text("original_name").orEmpty()) == cleanSeriesTitle(name)) &&
                (year == null || it.text("first_air_date")?.take(4) == year.toString())
        }
        val id = hits.singleOrNull()?.text("id") ?: return episodes
        val placeholders = placeholderImageUrls(episodes, covers)
        var result = episodes.map { if (it.thumb?.trim() in placeholders) it.copy(thumb = null) else it }
        val translated = mutableSetOf<Pair<Int, Int>>()
        for (season in episodes.map { it.season }.filter { it > 0 }.distinct()) {
            for (language in languageFallbacks(options.language, options.croatian)) {
                val localized = language != "en-US" || options.language == "en-US"
                if (result.none { it.season == season &&
                    ((localized && (it.season to it.number) !in translated) || it.plot.isNullOrBlank() ||
                        (language == options.language && it.thumb.isNullOrBlank())) }) continue
                try {
                    val data = cached("v2|tmdb|$id|$season|$language", {
                        request("tv/$id/season/$season", mapOf("language" to language), options.credential)
                    }, { it.items("episodes").isNotEmpty() && it.items("episodes").all { ep -> !ep.text("overview").isNullOrBlank() } })
                    val byNumber = data.items("episodes").groupBy { it.text("episode_number")?.toIntOrNull() }
                    result = result.map { ep ->
                        val match = if (ep.season == season) byNumber[ep.number]?.singleOrNull() else null
                        val overview = match?.text("overview")?.takeIf { it.isNotBlank() }
                        val key = ep.season to ep.number
                        val preferTranslation = localized && key !in translated && overview != null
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
