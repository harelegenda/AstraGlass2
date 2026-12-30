package org.imdtv.iptvtv.data.source

import android.util.JsonReader
import android.util.JsonToken
import org.imdtv.iptvtv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import okio.BufferedSource
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.imdtv.iptvtv.data.security.PASS_TOKEN
import org.imdtv.iptvtv.data.security.USER_TOKEN
import okhttp3.OkHttpClient
import okhttp3.Request
import org.imdtv.iptvtv.data.model.Category
import org.imdtv.iptvtv.data.model.Channel
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.episodeCoordinates
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.Movie
import org.imdtv.iptvtv.data.model.MovieDetail
import org.imdtv.iptvtv.data.model.Series
import org.imdtv.iptvtv.data.model.SeriesDetail
import org.imdtv.iptvtv.data.model.StreamFormat
import java.io.IOException

class XtreamAuthException(message: String, @androidx.annotation.StringRes override val resId: Int? = null, override val args: List<Any> = emptyList()) : Exception(message), UiMessage

/** Xtream Codes `player_api.php` source (spec §4.1). Credentials are checked once, on first use. */
class XtreamSource(
    baseUrl: String,
    private val username: String,
    private val password: String,
    private val streamFormat: StreamFormat,
    private val http: OkHttpClient,
    private val json: Json,
    private val userAgent: String?,
) : PlaylistSource {

    private val base = baseUrl.trim().trimEnd('/')
    private val baseHttpUrl by lazy { base.toHttpUrl() }

    private val streamDirs = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** `$base/<kind>/<user>/<pass>/<file>` with every segment percent-encoded. */
    private fun streamUrl(kind: String, file: String): String =
        if (file.isNotEmpty() && file[0] != '.' && file.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' })
            streamDirs.getOrPut(kind) { encodedStreamUrl(kind, "0").dropLast(1) } + file
        else encodedStreamUrl(kind, file)

    private fun encodedStreamUrl(kind: String, file: String): String =
        // Saved without the login (placeholders); the player fills it in, so the database never holds it.
        baseHttpUrl.newBuilder().addPathSegment(kind).addPathSegment(USER_TOKEN).addPathSegment(PASS_TOKEN)
            .addPathSegment(file).build().toString()
    private val authMutex = Mutex()
    private var authenticated = false

    private suspend fun get(action: String?, vararg params: Pair<String, String>): String =
        withBody(action, *params) { it.readUtf8() }

    /** Runs [read] on the response body stream, so large lists are decoded without a full String copy. */
    private suspend fun <T> withBody(
        action: String?, vararg params: Pair<String, String>, logFailures: Boolean = true, read: (BufferedSource) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            val url = "$base/player_api.php".toHttpUrl().newBuilder()
                .addQueryParameter("username", username)
                .addQueryParameter("password", password)
                .apply {
                    action?.let { addQueryParameter("action", it) }
                    params.forEach { (k, v) -> addQueryParameter(k, v) }
                }.build()
            val req = Request.Builder().url(url).apply { userAgent?.let { header("User-Agent", it) } }.build()
            http.newCall(req).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    throw XtreamAuthException("Login rejected by server (HTTP ${resp.code})", R.string.set_b_xt_rejected, listOf(resp.code))
                }
                if (!resp.isSuccessful) {
                    if (logFailures) logRefusal(url, req, resp)
                    throw UiIOException("Xtream request failed: HTTP ${resp.code} ${resp.message}", R.string.set_b_xt_request_failed, listOf(resp.code, resp.message))
                }
                read(resp.body!!.source())
            }
        }

    /**
     * For Send logs: response metadata and network reachability, without logging response bodies, credentials or URLs.
     * A playlist refused on one network but not another (issue: HTTP 512 on a 5G router) points at IPv6 or the user agent.
     */
    private fun logRefusal(url: okhttp3.HttpUrl, req: Request, resp: okhttp3.Response) {
        val server = runCatching { java.net.InetAddress.getAllByName(url.host).joinToString { it.hostAddress.orEmpty() } }.getOrDefault("?")
        val boxV6 = runCatching { java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .any { it is java.net.Inet6Address && !it.isLinkLocalAddress && !it.isLoopbackAddress } }.getOrDefault(false)
        android.util.Log.w("Xtream", "HTTP ${resp.code} '${resp.message}' from ${url.host}:${url.port} [$server], box IPv6 ${if (boxV6) "yes" else "no"}, " +
            "${resp.protocol}, server '${resp.header("Server")}', agent '${req.header("User-Agent") ?: "default"}', response body omitted")
    }

    private suspend fun ensureAuth() = authMutex.withLock {
        if (authenticated) return@withLock
        val info = json.decodeFromString(XAuthResponse.serializer(), get(null)).userInfo
        if (info?.auth != 1) {
            throw info?.message?.let { XtreamAuthException(it) }
                ?: info?.status?.let { XtreamAuthException("Account $it", R.string.set_b_xt_account, listOf(it)) }
                ?: XtreamAuthException("Invalid username or password", R.string.set_b_xt_invalid)
        }
        authenticated = true
    }

    /** The login's stream limit (user_info.max_connections); null when unknown, 0 or the call fails. */
    suspend fun maxConnections(): Int? = try {
        json.decodeFromString(XAuthResponse.serializer(), get(null)).userInfo?.maxConnections?.takeIf { it > 0 }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }

    /** Fetches account details without an action; the response and credential-bearing URL are never logged. */
    suspend fun accountInfo(): XUserInfo {
        val body = withBody(null, logFailures = false) { it.readUtf8() }
        return json.decodeFromString(XAuthResponse.serializer(), body).userInfo
            ?: throw IOException("Xtream account information unavailable")
    }

    /** The server's time zone (server_info.timezone), which catch-up start times are in; null when unknown or the call fails. */
    suspend fun serverTimeZone(): java.util.TimeZone? = try {
        json.decodeFromString(XAuthResponse.serializer(), get(null)).serverInfo?.let { i ->
            serverZone(i.timezone, i.timeNow, i.timestampNow?.toLongOrNull()).also {
                android.util.Log.i("Xtream", "server time zone ${i.timezone}, clock ${i.timeNow} at ${i.timestampNow}: using ${it?.id} (${it?.rawOffset?.div(60_000)} min)")
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }

    private suspend fun <T> call(action: String, strategy: DeserializationStrategy<T>, vararg params: Pair<String, String>): T {
        ensureAuth()
        return json.decodeFromString(strategy, get(action, *params))
    }

    /** List endpoints sometimes return `{}` or `null` instead of `[]`. */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun <T> list(action: String, item: kotlinx.serialization.KSerializer<T>): List<T> {
        ensureAuth()
        return withBody(action) { body ->
            if (firstNonBlankByte(body) == '['.code.toByte()) {
                json.decodeFromStream(ListSerializer(item), body.inputStream())
            } else {
                emptyList()
            }
        }
    }

    /**
     * The big lists: each entry's [fields] as text go straight to [make], with no JSON tree in between (on a TV box a third of the time
     * [list] takes for 156,000 films). As lenient as it: a number or text is text; "", "null", null, an object or a list is null.
     */
    private suspend fun <T : Any> rows(action: String, fields: List<String>, vararg params: Pair<String, String>, make: (Array<String?>) -> T?): List<T> {
        ensureAuth()
        return withBody(action, *params) { body ->
            if (firstNonBlankByte(body) != '['.code.toByte()) return@withBody emptyList()
            val out = ArrayList<T>(); val row = arrayOfNulls<String>(fields.size)
            val r = JsonReader(body.inputStream().bufferedReader()).apply { isLenient = true }
            r.beginArray()
            while (r.hasNext()) {
                if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                row.fill(null)
                r.beginObject()
                while (r.hasNext()) {
                    val i = fields.indexOf(r.nextName())
                    if (i < 0) r.skipValue() else row[i] = when (r.peek()) {
                        JsonToken.STRING, JsonToken.NUMBER -> r.nextString().trim().takeIf { it.isNotEmpty() && it != "null" }
                        JsonToken.BOOLEAN -> r.nextBoolean().toString()
                        else -> { r.skipValue(); null }
                    }
                }
                r.endObject()
                make(row)?.let(out::add)
            }
            r.endArray()
            out
        }
    }

    private fun String.int() = toIntOrNull() ?: toDoubleOrNull()?.toInt() // as LenientIntSerializer

    private suspend fun liveRows() = rows("get_live_streams", listOf("num", "name", "stream_id", "stream_icon", "epg_channel_id", "category_id", "tv_archive", "tv_archive_duration", "stream_type", "direct_source", "id", "radio_id")) { v ->
        XLiveStream(v[0]?.int(), v[1], v[2] ?: v[10] ?: v[11], v[3], v[4], v[5], v[8], v[6]?.int(), v[7]?.int(), v[9])
    }

    /** Peeks past leading whitespace without consuming the body. */
    private fun firstNonBlankByte(body: BufferedSource): Byte? {
        val peek = body.peek()
        while (!peek.exhausted()) {
            val b = peek.readByte()
            if (!b.toInt().toChar().isWhitespace()) return b
        }
        return null
    }

    private suspend fun categories(action: String, kind: Kind) =
        list(action, XCategory.serializer()).mapNotNull { c ->
            c.categoryId?.let { Category(it, c.categoryName ?: it, kind) }
        }

    private val liveMutex = Mutex()
    private var cachedLive: List<XLiveStream>? = null
    private var cachedLiveCategories: List<Category> = emptyList()
    private var radioCategoryIds: Set<String> = emptySet()
    private var radioOnlyStreamIds: Set<String> = emptySet()
    private val xtreamJson = xtreamJson()
    private val radioCategoryPattern = Regex("""(?:^|[^a-zA-Z0-9])(web)?radio(?:[^a-zA-Z0-9]|$)""", RegexOption.IGNORE_CASE)

    private fun isRadioCategoryName(name: String?): Boolean =
        name != null && radioCategoryPattern.containsMatchIn(name)

    private suspend fun fetchRadioStreams(): List<XLiveStream> = try {
        withBody("get_radio_streams", logFailures = false) { body ->
            val text = body.readUtf8()
            val elements = when (val root = xtreamJson.parseToJsonElement(text)) {
                is JsonArray -> root
                is JsonObject -> (root["data"] as? JsonArray)
                    ?: (root["streams"] as? JsonArray)
                    ?: root.values.filterIsInstance<JsonObject>()
                else -> emptyList()
            }
            elements.mapNotNull { element ->
                runCatching { xtreamJson.decodeFromJsonElement(XLiveStream.serializer(), element) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrNull()
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun liveStreams(): List<XLiveStream> = liveMutex.withLock {
        cachedLive ?: run {
            val categories = categories("get_live_categories", Kind.LIVE)
            val radioIdsByCategory = categories.filter { isRadioCategoryName(it.name) }.map { it.remoteId }.toSet()
            val live = liveRows()
            val radio = fetchRadioStreams()
            val radioIds = radio.mapNotNull { it.streamId }.toSet()
            val liveIds = live.mapNotNull { it.streamId }.toSet()
            (live + radio).map { stream ->
                if (stream.streamId in radioIds || stream.streamType?.contains("radio", ignoreCase = true) == true ||
                    stream.categoryId in radioIdsByCategory)
                    stream.copy(categoryId = RADIO_CATEGORY_ID)
                else stream
            }.distinctBy { it.streamId }.also {
                cachedLiveCategories = categories
                radioCategoryIds = radioIdsByCategory
                radioOnlyStreamIds = radioIds - liveIds
                cachedLive = it
            }
        }
    }

    override suspend fun liveCategories(): List<Category> {
        val streams = liveStreams()
        return if (streams.any { it.streamId != null && it.categoryId == RADIO_CATEGORY_ID })
            cachedLiveCategories.filterNot { it.remoteId in radioCategoryIds || it.remoteId == RADIO_CATEGORY_ID } +
                Category(RADIO_CATEGORY_ID, RADIO_CATEGORY_NAME, Kind.LIVE)
        else cachedLiveCategories
    }
    override suspend fun vodCategories() = categories("get_vod_categories", Kind.MOVIE)
    override suspend fun seriesCategories() = categories("get_series_categories", Kind.SERIES)

    private val liveExt get() = if (streamFormat == StreamFormat.HLS) "m3u8" else "ts"

    override suspend fun liveChannels() =
        liveStreams().mapNotNull { s ->
            val id = s.streamId ?: return@mapNotNull null
            Channel(
                remoteId = id,
                categoryRemoteId = s.categoryId,
                name = s.name ?: id,
                logo = s.streamIcon,
                number = s.num,
                tvgId = s.epgChannelId,
                streamUrl = s.directSource?.takeIf { it.isNotBlank() }
                    ?: streamUrl(if (id in radioOnlyStreamIds) "radio" else "live", "$id.$liveExt"),
                archiveDays = s.tvArchiveDuration?.takeIf { s.tvArchive == 1 && it > 0 },
            )
        }

    /** Xtream dates are unix seconds as text; 0 or junk = none. */
    private fun unixMs(s: String?): Long? = s?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)

    private fun XVodStream.toMovie(): Movie? {
        val id = streamId ?: return null
        return Movie(
            remoteId = id,
            categoryRemoteId = categoryId,
            name = name ?: id,
            poster = streamIcon,
            year = year,
            rating = rating,
            streamUrl = streamUrl("movie", "$id.${containerExtension ?: "mp4"}"),
            added = unixMs(added),
        )
    }

    override suspend fun movies() = rows("get_vod_streams", listOf("name", "stream_id", "stream_icon", "rating", "year", "category_id", "container_extension", "added")) { v ->
        XVodStream(v[0], v[1], v[2], v[3]?.let(::quickDouble), v[4]?.int(), v[5], v[6], v[7]).toMovie()
    }

    override suspend fun movieDetail(id: String): MovieDetail {
        val r = call("get_vod_info", XVodInfo.serializer(), "vod_id" to id)
        val info = r.info.asObjectOrNull()?.let { json.decodeFromJsonElement(XVodInfoInfo.serializer(), it) }
        val movie = (r.movieData ?: XVodStream(streamId = id)).let { it.copy(streamId = it.streamId ?: id) }.toMovie()!!
            .let { m ->
                m.copy(
                    name = if (m.name == id) info?.name ?: m.name else m.name,
                    poster = m.poster ?: info?.movieImage,
                    year = m.year ?: yearOf(info?.releasedate),
                    rating = m.rating ?: info?.rating,
                )
            }
        return MovieDetail(
            movie = movie,
            backdrop = validImageUrl(firstUrl(info?.backdropPath), "$base/"),
            plot = info?.plot,
            genre = info?.genre,
            director = info?.director,
            cast = info?.cast ?: info?.actors,
            durationSecs = info?.durationSecs,
            height = videoHeight(info?.video),
            tmdbId = info?.tmdb?.takeIf { it > 0 } ?: info?.tmdbId?.takeIf { it > 0 },
            imdbId = info?.imdbId?.takeIf { Regex("tt\\d+").matches(it) },
            metadataTitle = info?.name?.takeIf { it.isNotBlank() },
        )
    }

    override suspend fun series() =
        rows("get_series", listOf("series_id", "category_id", "name", "cover", "releaseDate", "rating", "last_modified")) { v ->
            v[0]?.let { id -> Series(id, v[1], v[2] ?: id, seriesImage(v[3]), yearOf(v[4]), v[5]?.let(::quickDouble), unixMs(v[6])) }
        }

    /** Try the next field when the provider sends an empty, sentinel or invalid image URL. */
    private fun seriesImage(vararg candidates: String?): String? =
        candidates.firstNotNullOfOrNull { validImageUrl(it, "$base/") }

    override suspend fun seriesDetail(id: String): SeriesDetail {
        val r = call("get_series_info", XSeriesInfo.serializer(), "series_id" to id)
        val info = r.info.asObjectOrNull()?.let { json.decodeFromJsonElement(XSeriesInfoInfo.serializer(), it) }
        // `episodes` is normally {"1":[…],"2":[…]} but may be a flat array or [] when empty.
        val groups: List<Pair<Int?, JsonElement>> = when (val e = r.episodes) {
            is JsonObject -> e.entries.map { (season, eps) -> season.trim().removePrefix("S").removePrefix("s").toIntOrNull() to eps }
            is JsonArray -> listOf(null to e)
            else -> emptyList()
        }
        val episodes = groups.flatMap { (seasonKey, eps) ->
            (eps as? JsonArray).orEmpty().mapNotNull { el ->
                val ep = (el as? JsonObject)?.let { json.decodeFromJsonElement(XEpisode.serializer(), it) } ?: return@mapNotNull null
                val epId = ep.id ?: return@mapNotNull null
                val epInfo = ep.info.asObjectOrNull()?.let { json.decodeFromJsonElement(XEpisodeInfo.serializer(), it) }
                val title = ep.title ?: "Episode ${ep.episodeNum ?: ""}".trim()
                val coordinates = episodeCoordinates(ep.season ?: seasonKey ?: 1, ep.episodeNum ?: 0, title)
                Episode(
                    remoteId = epId,
                    season = coordinates.first,
                    number = coordinates.second,
                    title = title,
                    plot = epInfo?.plot,
                    thumb = seriesImage(
                        epInfo?.movieImage, ep.movieImage,
                        epInfo?.stillPath, ep.stillPath,
                        epInfo?.coverBig, ep.coverBig,
                        epInfo?.cover, ep.cover,
                        epInfo?.streamIcon, ep.streamIcon,
                        firstUrl(epInfo?.backdropPath), firstUrl(ep.backdropPath)),
                    durationSecs = epInfo?.durationSecs,
                    streamUrl = streamUrl("series", "$epId.${ep.containerExtension ?: "mp4"}"),
                )
            }
        }.sortedWith(compareBy({ it.season }, { it.number }))
        val series = Series(
            remoteId = id,
            categoryRemoteId = info?.categoryId,
            name = info?.name ?: id,
            poster = seriesImage(info?.cover, info?.coverBig),
            year = yearOf(info?.releaseDate),
            rating = info?.rating,
        )
        // Providers sometimes repeat an episode id; duplicate list keys crash the detail screen.
        return SeriesDetail(series, relativeImageUrl(firstUrl(info?.backdropPath), "$base/"), info?.plot, info?.genre,
            episodes.distinctBy { it.remoteId }, tmdbId = info?.tmdb?.takeIf { it > 0 } ?: info?.tmdbId?.takeIf { it > 0 })
    }

    override fun epgUrls() = listOf(
        baseHttpUrl.newBuilder().addPathSegment("xmltv.php")
            .addQueryParameter("username", USER_TOKEN).addQueryParameter("password", PASS_TOKEN).build().toString()
    )
}
