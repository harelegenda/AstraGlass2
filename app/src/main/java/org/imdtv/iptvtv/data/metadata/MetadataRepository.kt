package org.imdtv.iptvtv.data.metadata

import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.episodeCoordinates
import org.imdtv.iptvtv.data.source.validImageUrl
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable internal data class MazeImage(val medium: String? = null, val original: String? = null)
@Serializable internal data class MazeEpisode(
    val season: Int = 0, val number: Int? = null, val image: MazeImage? = null,
    val summary: String? = null, val name: String? = null,
)
@Serializable internal data class MazeShow(
    val id: Int, val name: String, val premiered: String? = null, val image: MazeImage? = null,
    val network: MazeNetwork? = null, val webChannel: MazeNetwork? = null, val externals: MazeExternals? = null,
)
@Serializable internal data class MazeNetwork(val name: String? = null)
@Serializable internal data class MazeExternals(val imdb: String? = null)
@Serializable internal data class MetadataEntry(
    val expires: Long, val showId: Int? = null, val episodes: List<MazeEpisode> = emptyList(),
    val posterUrl: String? = null, val episodesCached: Boolean = false,
    val name: String? = null, val premiered: String? = null,
    val network: MazeNetwork? = null, val webChannel: MazeNetwork? = null, val externals: MazeExternals? = null,
)

internal fun MetadataEntry.platformMetadata(): PlatformSeriesMetadata? = showId?.let { id ->
    PlatformSeriesMetadata(tvmazeId = id, imdbId = externals?.imdb,
        names = listOfNotNull(name).toSet(), year = premiered?.take(4)?.toIntOrNull(),
        networkNames = listOfNotNull(network?.name, webChannel?.name).toSet())
}

internal fun plainSummary(value: String?): String? = value?.let {
    HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim().ifEmpty { null }
}

/** Compare trimmed URLs only: query parameters may identify different provider images. */
internal fun placeholderImageUrls(episodes: List<Episode>, seriesImageUrls: Collection<String?>): Set<String> {
    val repeated = episodes.mapNotNull { it.thumb?.trim()?.takeIf(String::isNotEmpty) }
        .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    return repeated + seriesImageUrls.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
}

internal fun mergeMetadata(original: List<Episode>, metadata: List<MazeEpisode>,
                           seriesImageUrls: Collection<String?> = emptyList()): List<Episode> {
    val placeholders = placeholderImageUrls(original, seriesImageUrls)
    val byNumber = metadata.mapNotNull { entry ->
        val coordinates = episodeCoordinates(entry.season, entry.number ?: 0, entry.name.orEmpty())
        coordinates.takeIf { it.first > 0 && it.second > 0 }?.let { it to entry }
    }.groupBy({ it.first }, { it.second })
    return original.map { ep ->
        val coordinates = episodeCoordinates(ep.season, ep.number, ep.title)
        val match = byNumber[coordinates]?.singleOrNull()
            ?: return@map ep.copy(season = coordinates.first, number = coordinates.second)
        val image = match.image?.medium?.takeIf { it.isNotBlank() }
            ?: match.image?.original?.takeIf { it.isNotBlank() }
        val replaceImage = ep.thumb.isNullOrBlank() || ep.thumb.trim() in placeholders
        ep.copy(season = coordinates.first, number = coordinates.second,
            thumb = if (replaceImage) image ?: ep.thumb else ep.thumb,
            plot = ep.plot?.takeIf { it.isNotBlank() } ?: plainSummary(match.summary))
    }
}

/** Dedicated, bounded IO; one lock deduplicates concurrent requests and limits TVmaze traffic. */
class MetadataRepository(
    private val directory: File,
    http: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://api.tvmaze.com/",
    private val tmdbEndpoint: String = "https://api.themoviedb.org/3/",
    translationDirectory: File = File(directory.parentFile, "metadata-translations"),
    private val cache: MetadataCacheController? = null,
    translationEndpoint: String = "https://translate.googleapis.com/translate_a/single",
) {
    val platformIndex = PlatformNetworkIndex(directory)
    private val json = Json { ignoreUnknownKeys = true }
    private val client = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS).build()
    private val translator = DescriptionTranslator(translationDirectory, client, now, translationEndpoint, cache)
    private val lock = Mutex()
    private var lastRequestNanos = 0L
    private var blockedUntil = 0L
    private var rateBackoff = 60_000L

    private suspend fun get(path: String, compact: Boolean = false, allowed: suspend () -> Boolean = { true }): String? {
        val blocked = blockedUntil - android.os.SystemClock.elapsedRealtime()
        if (blocked > 0) throw PlatformRateLimit(blocked)
        // Also bound request rate when many detail screens are opened in quick succession.
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastRequestNanos)
        val interval = if (compact) 3_000L else 550L
        if (elapsed < interval) kotlinx.coroutines.delay(interval - elapsed)
        if (!allowed()) return null
        lastRequestNanos = System.nanoTime()
        val url = endpoint.toHttpUrl().resolve(path) ?: throw IOException("Invalid metadata endpoint")
        return client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).executeCancellable(currentCoroutineContext()).use {
            if (it.code == 429) {
                val retry = it.header("Retry-After")
                val retryMillis = retry?.toLongOrNull()?.coerceIn(0, 86_400)?.times(1000)
                    ?: retry?.let { value -> runCatching {
                        java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse(value)?.time?.minus(now())
                    }.getOrNull() }
                val wait = maxOf(rateBackoff, retryMillis ?: 0).coerceAtMost(86_400_000L)
                blockedUntil = android.os.SystemClock.elapsedRealtime() + wait
                rateBackoff = (rateBackoff * 2).coerceAtMost(3_600_000L)
                throw PlatformRateLimit(wait)
            }
            if (it.code == 404) null else {
                if (!it.isSuccessful) throw IOException("TVmaze HTTP ${it.code}")
                rateBackoff = 60_000L
                val body = it.body ?: throw IOException("Empty TVmaze response")
                if (!compact) body.string() else body.byteStream().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (output.size() + n > 512 * 1024) throw IOException("TVmaze show response too large")
                        output.write(buffer, 0, n)
                    }
                    output.toString("UTF-8")
                }
            }
        }
    }

    private fun mazeKey(title: String, year: Int?, imdbId: String?, detailTitle: String?): String {
        val names = seriesSearchTitles(title, detailTitle)
        val expectedYear = year ?: detailTitle?.let { metadataSearchTitle(it, null).year }
        val keyText = "v2|${names.joinToString("|")}|$expectedYear|$imdbId"
        return MessageDigest.getInstance("SHA-256").digest(keyText.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** Show-only requests: no episode endpoint, embedded data, translations or image downloads. */
    suspend fun reconcilePlatforms(db: org.imdtv.iptvtv.data.db.AppDatabase,
        policy: suspend () -> Pair<Boolean, Boolean>) {
        platformIndex.reconcile(db, policy) { row, hint ->
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            lock.withLock {
                val legacyId = hint.tvmazeId ?: listOf(hint.imdbId, null).distinct().firstNotNullOfOrNull { imdb ->
                    platformIndex.legacyMazeId(mazeKey(row.name, row.year, imdb, null))
                }
                if (legacyId == null && hint.imdbId == null && row.year == null) return@withLock null
                val path = when {
                    legacyId != null -> "shows/$legacyId"
                    hint.imdbId != null -> "lookup/shows?imdb=${hint.imdbId}"
                    else -> endpoint.toHttpUrl().newBuilder().addPathSegments("search/shows")
                        .addQueryParameter("q", seriesSearchTitles(row.name, null).firstOrNull() ?: row.name).build().toString()
                }
                val body = get(path, compact = true, allowed = {
                    val current = policy()
                    current.first && db.seriesDao().visiblePlatformIdentity(row.id, current.second) == row &&
                        (hint.onRequest?.invoke() != false)
                }) ?: return@withLock null
                val show = if (legacyId != null || hint.imdbId != null) json.decodeFromString<MazeShow>(body) else {
                    val names = seriesSearchTitles(row.name, null).map(::cleanSeriesTitle)
                    json.parseToJsonElement(body).jsonArray.map {
                        json.decodeFromJsonElement<MazeShow>(it.jsonObject.getValue("show"))
                    }.distinctBy { it.id }.filter { cleanSeriesTitle(it.name) in names &&
                        row.year != null && it.premiered?.take(4)?.toIntOrNull() == row.year }.singleOrNull()
                } ?: return@withLock null
                if (legacyId != null && show.id != legacyId) return@withLock null
                if (hint.imdbId != null && show.externals?.imdb != null && hint.imdbId != show.externals.imdb) return@withLock null
                MetadataEntry(expires = now() + TimeUnit.DAYS.toMillis(7), showId = show.id,
                    name = show.name, premiered = show.premiered, network = show.network,
                    webChannel = show.webChannel, externals = show.externals).platformMetadata()
            }
        }
    }

    private suspend fun tmdbAdapter(cacheOnly: Boolean = false, strict: Boolean = false): TmdbAdapter {
        val context = currentCoroutineContext()
        return TmdbAdapter(directory.resolve("tmdb"), client, now, tmdbEndpoint, context, cacheOnly, strict, cache,
            { context.ensureActive() }, onDetail = { platformIndex.record(it) }, onIdentity = { platformIndex.record(it) })
    }

    /** Identity/alias lookup only: no descriptions, episode enrichment or provider playback IO. */
    suspend fun resolvePlatformContent(kind: Kind, row: org.imdtv.iptvtv.data.db.PlatformSeriesIdentityRow,
        options: MetadataOptions, knownId: Long? = null): Long? = withContext(Dispatchers.IO) {
        if (!options.enabled || options.credential.isBlank()) return@withContext null
        tmdbAdapter(strict = true).resolveContentIdentity(kind, row.name, row.year,
            row.remoteId.takeIf { Regex("tt\\d+").matches(it) }, options, knownId)
    }

    /** null means absent/disabled; IOException remains a retryable network failure. */
    suspend fun collection(id: Long, options: MetadataOptions): TmdbCollection? = withContext(Dispatchers.IO) {
        if (!options.enabled || options.credential.isBlank() || id <= 0) return@withContext null
        tmdbAdapter(strict = true).collection(id, options)
    }

    suspend fun movieTmdbId(imdbId: String, options: MetadataOptions): Long? = withContext(Dispatchers.IO) {
        if (!options.enabled || options.credential.isBlank()) return@withContext null
        tmdbAdapter(strict = true).movieTmdbId(imdbId, options)
    }

    suspend fun resolveSubtitleImdb(search: org.imdtv.iptvtv.data.subtitles.SubtitleSearchContext,
        settings: org.imdtv.iptvtv.data.settings.AppSettings): String? = withContext(Dispatchers.IO) {
        val credential = settings.tmdbCredential.ifBlank { org.imdtv.iptvtv.BuildConfig.TMDB_API_TOKEN }
        if (!settings.tmdbEnabled || credential.isBlank()) return@withContext null
        try {
            tmdbAdapter().resolveImdb(if (search.isEpisode) Kind.SERIES else Kind.MOVIE,
                search.providerTitle, search.year, search.tmdbId, search.imdbId,
                MetadataOptions(true, credential, search.appLanguage))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: IOException) { null }
    }

    suspend fun enrichDetail(kind: Kind, title: String, year: Int?, imdbId: String?, plot: String?,
        episodes: List<Episode>, covers: Collection<String?> = emptyList(), options: MetadataOptions, detailYear: Int? = null, genre: String? = null, onPlot: suspend (String?) -> Unit = {}, allowTranslation: Boolean = false, providerTmdbId: Int? = null, detailTitle: String? = null,
        onCollection: suspend (TmdbCollectionRef?, Long?) -> Unit = { _, _ -> }): MetadataResult =
        withContext(Dispatchers.IO) {
            val requestContext = currentCoroutineContext()
            var result = MetadataResult(plot, episodes)
            if (options.enabled && options.credential.isNotBlank()) {
                try {
                    result = run {
                        tmdbAdapter()
                            .enrichDetail(kind, title, year, imdbId, plot, episodes, covers, options, detailYear, genre,
                                providerTmdbId = providerTmdbId,
                                detailTitle = detailTitle,
                                onCollection = { ref, id -> kotlinx.coroutines.runBlocking(requestContext) { onCollection(ref, id) } },
                                onPlot = { value -> if (!allowTranslation) kotlinx.coroutines.runBlocking(requestContext) { onPlot(value) } },
                                transformPlot = { selected ->
                                    if (!allowTranslation) selected else kotlinx.coroutines.runBlocking(requestContext) {
                                        val translated = translator.translate(selected, options.language)
                                        onPlot(translated.plot)
                                        translated
                                    }
                                })
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: IOException) { /* Provider content remains available. */ }
            }
            if (kind == Kind.SERIES && options.tvmaze) {
                try {
                    val entry = mazeEntry(title, year, result.imdbId ?: imdbId, detailTitle, includeEpisodes = true)
                    if (result.imdbId != null && result.imdbId == entry.externals?.imdb)
                        entry.platformMetadata()?.let { platformIndex.record(it.copy(tmdbId = result.tmdbId)) }
                    result = result.copy(
                        episodes = mergeMetadata(result.episodes, entry.episodes, covers),
                        posterUrl = result.posterUrl ?: entry.posterUrl,
                        imdbId = result.imdbId ?: entry.externals?.imdb,
                    )
                }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: IOException) { }
            }
            if (allowTranslation) {
                // Also localize provider-only results and early TMDB lookup failures.
                result = translator.translate(result, options.language)
                val origins = result.episodes.associate { ep ->
                    ep.remoteId to (result.episodeDescriptions[ep.remoteId]
                        ?: EpisodeDescription(PlotSource.PROVIDER, null, ep.plot.orEmpty()))
                }
                result = result.copy(episodeDescriptions = origins, episodes = result.episodes.map { ep ->
                    val origin = origins[ep.remoteId]
                    ep.copy(plot = ep.plot.takeIf {
                        origin?.language?.let(DescriptionTranslator::targetCode) == DescriptionTranslator.targetCode(options.language)
                    })
                })
                onPlot(result.plot)
            }
            result
        }

    suspend fun translateEpisodeDescription(description: EpisodeDescription, language: String): String? =
        translator.translate(MetadataResult(description.original, emptyList(), description.source, description.language), language).plot

    suspend fun prefetch(kind: Kind, title: String, year: Int?, imdbId: String?, options: MetadataOptions) = withContext(Dispatchers.IO) {
        org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
        if (!options.enabled || options.credential.isBlank()) return@withContext
        try {
            tmdbAdapter(cacheOnly = true).enrichDetail(kind, title, year, imdbId, null, emptyList(), emptyList(), options, descriptionOnly = true)
        } catch (_: CacheMiss) {
            tmdbAdapter(strict = true).enrichDetail(kind, title, year, imdbId, null, emptyList(), emptyList(), options, descriptionOnly = true)
        }
    }

    suspend fun resolveSeriesPoster(title: String, year: Int?, imdbId: String?, options: MetadataOptions,
                                    detailTitle: String? = null): String? = withContext(Dispatchers.IO) {
        if (options.enabled && options.credential.isNotBlank()) {
            try {
                tmdbAdapter().resolvePoster(title, year, imdbId, options, detailTitle)
                    ?.let { validImageUrl(it) }?.let { return@withContext it }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: IOException) { }
        }
        if (!options.tvmaze) return@withContext null
        mazeEntry(title, year, imdbId, detailTitle, includeEpisodes = false).posterUrl?.let { validImageUrl(it) }
    }

    suspend fun enrich(title: String, year: Int?, imdbId: String?, episodes: List<Episode>,
                       seriesImageUrls: Collection<String?> = emptyList(),
                       options: MetadataOptions? = null,
                       detailTitle: String? = null): List<Episode> = withContext(Dispatchers.IO) {
        if (options != null) {
            var result = episodes
            if (options.enabled && options.credential.isNotBlank()) {
                try {
                    result = run { tmdbAdapter().enrich(title, year, imdbId, episodes, seriesImageUrls, options, detailTitle) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: IOException) { /* Continue with TVMaze. Never log credentials. */ }
            }
            if (options.tvmaze) {
                try { result = enrich(title, year, imdbId, result, seriesImageUrls, detailTitle = detailTitle) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: IOException) { }
            }
            return@withContext result
        }
        val placeholders = placeholderImageUrls(episodes, seriesImageUrls)
        if (episodes.none { it.thumb.isNullOrBlank() || it.thumb.trim() in placeholders || it.plot.isNullOrBlank() }) return@withContext episodes
        val entry = mazeEntry(title, year, imdbId, detailTitle, includeEpisodes = true)
        mergeMetadata(episodes, entry.episodes, seriesImageUrls)
    }

    private suspend fun mazeEntry(title: String, year: Int?, imdbId: String?, detailTitle: String?,
                                  includeEpisodes: Boolean): MetadataEntry = lock.withLock {
        val names = seriesSearchTitles(title, detailTitle)
        val expectedYear = year ?: detailTitle?.let { metadataSearchTitle(it, null).year }
        val key = mazeKey(title, year, imdbId, detailTitle)
        val file = File(directory, "$key.json")
        val token = cache?.token()
        val cached = runCatching {
            val read = { json.decodeFromString<MetadataEntry>(file.readText()) }
            if (cache == null) read() else cache.read(read)
        }.getOrNull()
        if (cached != null && cached.expires > now() && (!includeEpisodes || cached.episodesCached)) {
            cached.platformMetadata()?.let(platformIndex::record)
            return@withLock cached
        }

        var show: MazeShow? = null
        try {
            show = cached?.showId?.takeIf { cached.expires > now() }?.let { id ->
                get("shows/$id")?.let { json.decodeFromString<MazeShow>(it) }
            } ?: imdbId?.takeIf { Regex("tt\\d+").matches(it) }?.let { id ->
                get("lookup/shows?imdb=$id")?.let { json.decodeFromString<MazeShow>(it) }
            }
            if (show == null && names.isNotEmpty()) {
                val hits = names.flatMap { name ->
                    val query = endpoint.toHttpUrl().newBuilder().addPathSegments("search/shows")
                        .addQueryParameter("q", name).build()
                    get(query.toString())?.let { body -> json.parseToJsonElement(body).jsonArray.map {
                        json.decodeFromJsonElement<MazeShow>(it.jsonObject.getValue("show"))
                    } }.orEmpty()
                }.distinctBy { it.id }.filter { cleanSeriesTitle(it.name) in names.map(::cleanSeriesTitle) }
                val sameTitle = hits.distinctBy { it.id }
                // Never guess between remakes sharing a title.
                show = (if (expectedYear != null) sameTitle.filter { it.premiered?.take(4)?.toIntOrNull() == expectedYear } else sameTitle)
                    .singleOrNull()
            }
            val found = if (includeEpisodes) show?.let {
                get("shows/${it.id}/episodes")?.let { body -> json.decodeFromString<List<MazeEpisode>>(body) }
            }.orEmpty() else cached?.episodes.orEmpty()
            val poster = show?.let { validImageUrl(it.image?.original) ?: validImageUrl(it.image?.medium) }
                ?: cached?.posterUrl?.let { validImageUrl(it) }
            val entry = MetadataEntry(
                expires = now() + TimeUnit.DAYS.toMillis(if (show == null) 0 else 7) +
                    if (show == null) TimeUnit.HOURS.toMillis(12) else 0,
                showId = show?.id ?: cached?.showId,
                episodes = found,
                posterUrl = poster,
                episodesCached = includeEpisodes || cached?.episodesCached == true,
                name = show?.name ?: cached?.name, premiered = show?.premiered ?: cached?.premiered,
                network = if (show != null) show.network else cached?.network,
                webChannel = if (show != null) show.webChannel else cached?.webChannel,
                externals = if (show != null) show.externals else cached?.externals,
            )
            saveMazeEntry(key, file, token, entry)
            entry.platformMetadata()?.let(platformIndex::record)
            entry
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            saveMazeEntry(key, file, token, cached?.copy(expires = now() + TimeUnit.HOURS.toMillis(12)) ?: MetadataEntry(
                expires = now() + TimeUnit.HOURS.toMillis(12),
                showId = cached?.showId,
                episodes = cached?.episodes.orEmpty(),
                posterUrl = cached?.posterUrl,
                episodesCached = cached?.episodesCached == true,
            ))
            throw e
        }
    }

    private fun saveMazeEntry(key: String, file: File, token: Long?, entry: MetadataEntry) {
        val save: () -> Unit = {
            directory.mkdirs()
            val temp = File(directory, "$key.tmp")
            temp.writeText(json.encodeToString(MetadataEntry.serializer(), entry))
            if (!temp.renameTo(file)) { file.writeText(temp.readText()); temp.delete() }
            directory.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }
                ?.drop(200)?.forEach { it.delete() }
        }
        runCatching { if (cache == null) save() else cache.write(token!!, save) }
    }
}
