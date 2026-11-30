package org.imdtv.iptvtv.data.subtitles

import kotlin.math.roundToLong

import org.imdtv.iptvtv.BuildConfig
import java.util.Locale
import java.net.URLEncoder
import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.imdtv.iptvtv.R

data class SubtitleSearchContext(val generation: Long, val isEpisode: Boolean, val providerTitle: String,
    val searchTitle: String, val tmdbId: Long?, val imdbId: String?, val year: Int?, val season: Int?,
    val episode: Int?, val appLanguage: String, val originalTitle: String? = null)
data class OnlineSubtitle(val id: String, val language: String, val label: String, val url: String? = null, val downloadCount: Long? = null, val match: String = "title", val fps: Double? = null)
sealed class SubtitleSearchResult {
    data class Matches(val subtitles: List<OnlineSubtitle>) : SubtitleSearchResult()
    data class SetupRequired(val messageRes: Int = R.string.vod_os_setup) : SubtitleSearchResult()
}

class SubtitleHttpException(val code: Int, val serverHint: String) : IOException("Subtitle HTTP $code: $serverHint")

/** IO-only provider access. Search never spends a download; CDN requests never receive credentials. */
class OnlineSubtitleRepository(context: Context, private val client: OkHttpClient,
    private val restBase: String = "https://api.opensubtitles.com/api/v1/",
    private val v3Base: String = "https://opensubtitles-v3.strem.io/",
    private val maxCacheBytes: Long = 20L * 1024 * 1024,
    private val identityResolver: suspend (SubtitleSearchContext) -> String? = { null }) {
    private val directory = File(context.cacheDir, "subtitles")
    private val json = Json { ignoreUnknownKeys = true }
    private val active = mutableSetOf<String>()
    fun setActiveFiles(files: Collection<File>) = synchronized(active) { active.clear(); active.addAll(files.map { it.absolutePath }) }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun request(url: String, key: String = "", body: String? = null, rest: Boolean = false): ByteArray {
        val builder = Request.Builder().url(url).header("User-Agent", "AstraGlass2 v" + BuildConfig.VERSION_NAME)
        if (rest) builder.header("Api-Key", cleanApiKey(key)).header("Accept", "application/json")
        if (body != null) builder.post(body.toRequestBody("application/json".toMediaType()))
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val raw = response.peekBody(8192).string()
                val hint = runCatching {
                    val obj = json.parseToJsonElement(raw).jsonObject
                    obj.text("message") ?: obj.text("error")
                }.getOrNull() ?: raw.takeIf { !it.trimStart().startsWith("<") }.orEmpty()
                throw SubtitleHttpException(response.code, hint.replace(Regex("[\\p{C}]+"), " ").take(500)
                    .let { if (cleanApiKey(key).isEmpty()) it else it.replace(cleanApiKey(key), "***") })
            }
            val input = response.body?.byteStream() ?: throw IOException("Empty subtitle response")
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) { val n = input.read(buffer); if (n < 0) break; if (out.size() + n > 2 * 1024 * 1024) throw IOException("Subtitle response too large"); out.write(buffer, 0, n) }
            return out.toByteArray()
        }
    }
    private fun objectAt(url: String, key: String = "", body: String? = null) = json.parseToJsonElement(request(url, key, body, rest = url.startsWith(restBase)).toString(Charsets.UTF_8)).jsonObject
    suspend fun search(context: SubtitleSearchContext, rawApiKey: String = "", preferred: String? = null, query: String? = null, isCurrent: () -> Boolean = { true }): SubtitleSearchResult = withContext(Dispatchers.IO) {
        val apiKey = cleanApiKey(rawApiKey)
        if (!isCurrent()) throw kotlinx.coroutines.CancellationException("Playback changed")
        val imdb = context.imdbId?.takeIf { it.matches(Regex("tt\\d+")) }
            ?: if (apiKey.isBlank()) identityResolver(context)?.takeIf { it.matches(Regex("tt\\d+")) } else null
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw kotlinx.coroutines.CancellationException("Playback changed")
        val rows: List<OnlineSubtitle>
        if (apiKey.isBlank()) {
            if (imdb == null) return@withContext SubtitleSearchResult.SetupRequired()
            if (context.isEpisode && (context.season == null || context.episode == null)) return@withContext SubtitleSearchResult.Matches(emptyList())
            val id = if (context.isEpisode) "$imdb:${context.season}:${context.episode}" else imdb
            val url = v3Base.toHttpUrl().newBuilder().addPathSegment("subtitles").addPathSegment(if (context.isEpisode) "series" else "movie").addPathSegment("$id.json").build()
            rows = objectAt(url.toString())["subtitles"]?.jsonArray.orEmpty().mapNotNull { element ->
                val o = element.jsonObject
                val link = o.text("url") ?: return@mapNotNull null
                OnlineSubtitle("v3:" + (o.text("id") ?: link), normalizeLanguage(o.text("lang").orEmpty()), o.text("id").orEmpty(), link, match = "imdb")
            }
        } else {
            val url = (restBase + "subtitles").toHttpUrl().newBuilder()
            val prefix = if (context.isEpisode) "parent_" else ""
            if (query != null) url.addQueryParameter("query", query)
            else if (imdb != null) url.addQueryParameter(prefix + "imdb_id", imdb.removePrefix("tt").trimStart('0'))
            else if (context.tmdbId != null) url.addQueryParameter(prefix + "tmdb_id", context.tmdbId.toString())
            else { url.addQueryParameter("query", context.searchTitle); if (!context.isEpisode) context.year?.let { url.addQueryParameter("year", it.toString()) } }
            if (context.isEpisode) {
                if (context.season == null || context.episode == null) return@withContext SubtitleSearchResult.Matches(emptyList())
                url.addQueryParameter("season_number", context.season.toString()).addQueryParameter("episode_number", context.episode.toString())
            }
            url.addQueryParameter("languages", languages(preferred).sorted().joinToString(","))
            val canonical = url.build().let { built ->
                val queryString = (0 until built.querySize).map { built.queryParameterName(it) to built.queryParameterValue(it).orEmpty().lowercase(Locale.ROOT) }
                    .sortedBy { it.first }.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, "UTF-8") }
                built.newBuilder().encodedQuery(queryString).build()
            }
            rows = objectAt(canonical.toString(), apiKey)["data"]?.jsonArray.orEmpty().flatMap { element ->
                val a = element.jsonObject["attributes"]?.jsonObject ?: return@flatMap emptyList()
                a["files"]?.jsonArray.orEmpty().mapNotNull { file ->
                    val id = file.jsonObject.text("file_id") ?: return@mapNotNull null
                    OnlineSubtitle(id, normalizeLanguage(a.text("language").orEmpty()), a.text("release") ?: file.jsonObject.text("file_name").orEmpty(), downloadCount = a.text("download_count")?.toLongOrNull(), fps = a.text("fps")?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 },
                        match = if (a.text("moviehash_match") == "true") "hash" else if (query == null && (imdb != null || context.tmdbId != null)) "id" else "title")
                }
            }
        }
        val priority = languages(preferred)
        SubtitleSearchResult.Matches(rows.filter { it.language in priority }.filter {
            apiKey.isNotBlank() || query.isNullOrBlank() ||
                (it.label + " " + context.searchTitle + " " + context.providerTitle + " " + context.originalTitle.orEmpty()).contains(query.trim(), ignoreCase = true)
        }.distinctBy { it.id }.sortedBy { priority.indexOf(it.language) })
    }
    suspend fun download(subtitle: OnlineSubtitle, apiKey: String = ""): File = withContext(Dispatchers.IO) {
        synchronized(this@OnlineSubtitleRepository) {
            directory.mkdirs()
            val hash = MessageDigest.getInstance("SHA-256").digest(subtitle.id.toByteArray()).joinToString("") { "%02x".format(it) }
            val existing = listOf(File(directory, "$hash.srt"), File(directory, "$hash.vtt")).firstOrNull { it.isFile }
            if (existing != null) { existing.setLastModified(System.currentTimeMillis()); return@synchronized existing }
            val link = subtitle.url ?: objectAt(restBase + "download", apiKey,
                buildJsonObject { put("file_id", subtitle.id.toLong()); put("sub_format", "srt") }.toString()).text("link") ?: throw IOException("Missing subtitle link")
            val normalized = normalizeSubtitle(request(link))
            val file = File(directory, "$hash.${if (normalized.startsWith("WEBVTT")) "vtt" else "srt"}")
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try { output.write(normalized.toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
            catch (failure: Throwable) { atomic.failWrite(output); throw failure }
            
            pruneCache(setOf(file.absolutePath))
            file
        }
    }
    private fun pruneCache(keep: Set<String>) {
        var size = directory.listFiles().orEmpty().sumOf { it.length() }
        directory.listFiles().orEmpty().sortedBy { it.lastModified() }.forEach { candidate ->
            if (size > maxCacheBytes && candidate.absolutePath !in keep && synchronized(active) { candidate.absolutePath !in active }) {
                val length = candidate.length(); if (candidate.delete()) size -= length
            }
        }
    }
    /** Always derive from the unchanged original, so repeated adjustments never accumulate rounding errors. */
    suspend fun shiftedFile(original: File, delayMs: Long, factor: Double = 1.0, mode: SubtitleFpsMode = SubtitleFpsMode.NORMAL): File = withContext(Dispatchers.IO) {
        synchronized(this@OnlineSubtitleRepository) {
            require(factor.isFinite() && factor > 0)
            if (delayMs == 0L && factor == 1.0) return@synchronized original
            require(original.parentFile?.canonicalFile == directory.canonicalFile)
            val target = File(directory, original.nameWithoutExtension + "_${mode.name}_${java.lang.Double.doubleToLongBits(factor)}_delay_$delayMs." + original.extension)
            val atomic = AtomicFile(target)
            val stream = atomic.startWrite()
            try { stream.write(shiftSubtitle(original.readText(Charsets.UTF_8), delayMs, factor).toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
            catch (failure: Throwable) { atomic.failWrite(stream); throw failure }
            pruneCache(setOf(original.absolutePath, target.absolutePath))
            target
        }
    }
    companion object {
        fun parseCues(input: String): List<SubtitleCue> {
            val timing = Regex("""(?m)^((?:\d{2,}:)?\d{2}:\d{2}[,.]\d{3})[ \t]+-->[ \t]+((?:\d{2,}:)?\d{2}:\d{2}[,.]\d{3})[^\n]*\n([\s\S]*)""")
            fun ms(value: String): Long {
                val parts = value.replace(',', '.').split(':', '.')
                return parts.dropLast(1).fold(0L) { total, part -> total * 60 + part.toLong() } * 1000 + parts.last().toLong()
            }
            return input.replace("\r\n", "\n").split(Regex("\n[ \t]*\n")).mapNotNull { block ->
                val m = timing.find(block) ?: return@mapNotNull null
                SubtitleCue(ms(m.groupValues[1]), ms(m.groupValues[2]), m.groupValues[3].replace(Regex("<[^>]*>"), "").trim())
            }.sortedBy { it.startMs }
        }
        fun cleanApiKey(value: String): String = value.replace(Regex("[\\s\\p{C}]"), "")
        fun shiftSubtitle(input: String, delayMs: Long, factor: Double = 1.0): String {
            require(factor.isFinite() && factor > 0)
            val timing = Regex("""(?m)^((?:\d{2,}:)?\d{2}:\d{2}[,.]\d{3})([ \t]+-->[ \t]+)((?:\d{2,}:)?\d{2}:\d{2}[,.]\d{3})([^\n]*)$""")
            fun millis(value: String): Long {
                val parts = value.replace(',', '.').split(':', '.')
                return if (parts.size == 4) parts[0].toLong() * 3600000 + parts[1].toLong() * 60000 + parts[2].toLong() * 1000 + parts[3].toLong()
                else parts[0].toLong() * 60000 + parts[1].toLong() * 1000 + parts[2].toLong()
            }
            fun stamp(ms: Long, sample: String): String {
                val separator = if (',' in sample) ',' else '.'
                return java.lang.String.format(java.util.Locale.ROOT, "%02d:%02d:%02d%c%03d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, separator, ms % 1000)
            }
            return input.replace("\r\n", "\n").trimStart('\uFEFF').trim().split(Regex("""
[ \t]*
""")).mapNotNull { block ->
                val match = timing.find(block) ?: return@mapNotNull block
                val start = (millis(match.groupValues[1]) * factor).roundToLong() + delayMs
                val end = (millis(match.groupValues[3]) * factor).roundToLong() + delayMs
                if (end <= 0) null else block.replaceRange(match.range, stamp(start.coerceAtLeast(0), match.groupValues[1]) +
                    match.groupValues[2] + stamp(end, match.groupValues[3]) + match.groupValues[4])
            }.joinToString("\n\n") + "\n"
        }
        fun normalizeLanguage(code: String): String = when (code.lowercase()) { "bos" -> "bs"; "hrv", "scr" -> "hr"; "srp", "scc" -> "sr"; "deu", "ger" -> "de"; "eng" -> "en"; else -> code.lowercase().substringBefore('-') }
        fun languages(preferred: String?) = (listOfNotNull(preferred?.takeIf { it.isNotBlank() }?.let(::normalizeLanguage)) + listOf("bs", "hr", "sr", "de", "en")).distinct()
        fun normalizeSubtitle(input: ByteArray): String {
            val bytes = if (input.size >= 2 && input[0] == 0x1f.toByte() && input[1] == 0x8b.toByte()) {
                java.util.zip.GZIPInputStream(input.inputStream()).use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) { val n = stream.read(buffer); if (n < 0) break
                        if (out.size() + n > 2 * 1024 * 1024) throw IOException("Subtitle too large")
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
            } else input
            val text = when {
                bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> String(bytes, Charsets.UTF_16LE)
                bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> String(bytes, Charsets.UTF_16BE)
                else -> String(bytes, Charsets.UTF_8)
            }.trimStart('\uFEFF').replace("\r\n", "\n").trim()
            if (text.contains('\uFFFD') || text.startsWith("<") || text.startsWith("{") || text.startsWith("[") ||
                !Regex("(?:\\d{2}:)?\\d{2}:\\d{2}[,.]\\d{3}\\s+-->\\s+(?:\\d{2}:)?\\d{2}:\\d{2}[,.]\\d{3}").containsMatchIn(text)) throw IOException("Invalid subtitle content")
            return text + "\n"
        }
    }
}
