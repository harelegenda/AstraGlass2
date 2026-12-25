package org.imdtv.iptvtv.ui.home

import android.app.Application
import android.os.SystemClock
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import org.imdtv.iptvtv.data.db.ProgressEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.catalogue.channelStrip
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.source.validImageUrl
import org.imdtv.iptvtv.data.repo.GuideRepository
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.sports.*
import org.imdtv.iptvtv.ui.vod.*
import org.imdtv.iptvtv.ui.sports.OnTv
import org.imdtv.iptvtv.ui.sports.parsePickedEventChannels
import org.imdtv.iptvtv.ui.sports.isSportsCategoryOrChannel
import org.imdtv.iptvtv.ui.PlaylistLanguages
import org.imdtv.iptvtv.ui.AppLanguage
import java.time.LocalDate
import java.util.Locale

private data class HeroInputs(
    val version: Long,
    val settings: AppSettings,
    val providers: List<ProviderEntity>,
    val language: String,
)

data class HomeResume(val item: VodItem, val rows: List<ProgressEntity>) {
    val key get() = "resume:${item.providerId}:${item.kind}:${item.id}"
}

/** Home owns bounded selections, never the Movies/Series tab's mutable kind or SportsHub filters. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(private val app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    val homeResumePosterSize = c.settings.settings.map { it.homeResumePosterSize }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), org.imdtv.iptvtv.data.settings.HomeResumePosterSize.STANDARD)
    val homeHeaderSize = c.settings.settings.map { it.homeHeaderSize }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), org.imdtv.iptvtv.data.settings.HomeHeaderSize.LARGE)
    private val liveRevision = MutableStateFlow(0L)
    private val liveObserver = object : androidx.room.InvalidationTracker.Observer(arrayOf("provider", "category", "channel")) {
        override fun onInvalidated(tables: Set<String>) { liveRevision.update { it + 1 } }
    }
    init {
        c.db.invalidationTracker.addObserver(liveObserver)
        viewModelScope.launch(Dispatchers.IO) { c.metadata.platformIndex.scan() }
    }
    override fun onCleared() {
        c.db.invalidationTracker.removeObserver(liveObserver)
        super.onCleared()
    }
    private data class LivePreferences(val excluded: Set<String>, val epgTimeOffsetMinutes: Int, val epgTimeOffsetSeconds: Int)
    private var cachedLiveRevision = -1L
    private var cachedExcluded: Set<String>? = null
    private var cachedLive = emptyList<ChannelEntity>()
    private var cachedLiveById = emptyMap<Long, ChannelEntity>()
    private var cachedLiveGroups = emptyList<List<ChannelEntity>>()

    val providerStrips: StateFlow<Map<Long, List<String>>> = combine(
        c.db.providerDao().observeAll(), c.settings.settings,
    ) { providers, settings ->
        providers.associate { it.id to channelStrip(it.nameStrip, settings.removeNameSymbols) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun displayNameFor(ch: ChannelEntity): String = ch.displayName(providerStrips.value[ch.providerId].orEmpty())

    val platforms = c.settings.settings.map { it.showHomePlatforms to it.parentalOn }.distinctUntilChanged()
        .combine(AppLanguage.effectiveLanguage) { settings, language -> settings to language }
        .flatMapLatest { (settings, language) ->
            if (!settings.first) flowOf(emptyList()) else c.vodPlatforms.observe(settings.second, language)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyList())

    val heroes = MutableStateFlow<List<VodItem>>(emptyList())
    private val headerStore = HomeHeaderStore(app)
    data class Header(val item: VodItem, val plot: String?, val image: java.io.File)
    val header = MutableStateFlow<Header?>(null)
    private var headerInputs: HeroInputs? = null

    private suspend fun restoreHeader(inputs: HeroInputs) = withContext(Dispatchers.IO) {
        val entry = headerStore.read() ?: return@withContext
        val data = entry.data
        if (data.optString("language") != inputs.language ||
            data.optString("genres") != inputs.settings.homeGenres.sorted().joinToString(",")) return@withContext
        val kind = runCatching { Kind.valueOf(data.getString("kind")) }.getOrNull() ?: return@withContext
        if (!HomeContentFilter.allows(inputs.settings.homeContentType, kind)) return@withContext
        val id = data.optLong("id")
        val item = when (kind) {
            Kind.MOVIE -> c.db.movieDao().byIds(listOf(id)).firstOrNull()?.item()
            Kind.SERIES -> c.db.seriesDao().byIds(listOf(id)).firstOrNull()?.item()
            else -> null
        } ?: return@withContext
        if (item.providerId != data.optLong("provider") || item.remoteId != data.optString("remote")) return@withContext
        if (inputs.providers.none { it.id == item.providerId && it.enabled && it.loads(kind) }) return@withContext
        val category = item.categoryId?.let { c.db.categoryDao().get(it) } ?: return@withContext
        if (category.hidden || inputs.settings.parentalOn && category.parentalLock ||
            PlaylistLanguages.heroTier(inputs.language, item.name, category.name) == null) return@withContext
        header.value = Header(item, data.optString("plot"), entry.image)
        if (heroes.value.isEmpty()) heroes.value = listOf(item)
        openingDataReady.value = true
    }

    /** Sequential and size bounded: no parallel preloading or extra retained bitmap. */
    suspend fun prepareHeader(item: VodItem, detail: VodDetail?) {
        val inputs = headerInputs ?: return
        if (header.value?.let { it.item == item && it.plot == detail?.plot } == true) return
        val urls = listOfNotNull(detail?.backdrop, detail?.poster, item.poster).distinct()
        withContext(Dispatchers.IO) {
            for (url in urls) {
                try {
                    val result = app.imageLoader.execute(coil.request.ImageRequest.Builder(app)
                        .data(url).size(960, 540).allowHardware(false).build())
                    val drawable = (result as? coil.request.SuccessResult)?.drawable ?: continue
                    val width = drawable.intrinsicWidth.coerceAtLeast(1)
                    val height = drawable.intrinsicHeight.coerceAtLeast(1)
                    val scale = minOf(1.0, 960.0 / width, 540.0 / height)
                    val bitmap = drawable.toBitmap((width * scale).toInt().coerceAtLeast(1),
                        (height * scale).toInt().coerceAtLeast(1))
                    try {
                        ensureActive()
                        if (headerInputs != inputs) return@withContext
                        val entry = headerStore.write(item, inputs.language, inputs.settings.homeGenres, detail?.plot, bitmap)
                        app.imageLoader.execute(coil.request.ImageRequest.Builder(app)
                            .data(entry.image).size(960, 540).build())
                        ensureActive()
                        if (headerInputs == inputs) header.value = Header(item, detail?.plot, entry.image)
                    } finally {
                        if (drawable !is android.graphics.drawable.BitmapDrawable || bitmap !== drawable.bitmap) bitmap.recycle()
                    }
                    return@withContext
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Keep the last complete header on failure. */ }
            }
        }
    }
    fun removeFailedHero(item: VodItem) {
        // Retain the final title with the local gradient when all remote images fail.
        heroes.update { current -> if (current.size > 1) current.filterNot { it.detailKey == item.detailKey } else current }
    }
    fun removeFromLiveRow(ch: ChannelEntity) {
        viewModelScope.launch {
            c.settings.update { it.copy(excludedHomeLiveChannels = it.excludedHomeLiveChannels + "${ch.providerId}|${ch.remoteId}") }
        }
    }

    val channels = MutableStateFlow<List<ChannelEntity>>(emptyList())
    val programmes = MutableStateFlow<Map<Long, List<GuideProgramme>>>(emptyMap())
    private val automaticGames = MutableStateFlow<List<Pair<Game, OnTv?>>>(emptyList())
    private val assignments = c.settings.settings.map { it.sportsEventChannelsJson }.distinctUntilChanged()
    private val matchedChannels = combine(automaticGames.map { cards -> cards.map { it.first } }.distinctUntilChanged(),
        c.settings.settings.map { Triple(it.sportsEventChannelsJson, it.epgTimeOffsetMinutes, it.epgTimeOffsetSeconds) }.distinctUntilChanged(),
        AppLanguage.effectiveLanguage, liveRevision
    ) { cards, preferences, _, _ -> cards to preferences }.mapLatest { (cards, preferences) ->
        val matches = try { c.liveSportsMatches.whereToWatchBatch(cards, emptyList()) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyMap() }
        preferences.first to matches
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "" to emptyMap<String, List<OnTv>>())
    private val pickedCards = mutableMapOf<Triple<Game, org.imdtv.iptvtv.ui.sports.PickedEventChannel, Long>, OnTv?>()
    val games = combine(automaticGames, assignments, matchedChannels, liveRevision
    ) { cards, assignments, matched, revision -> Triple(cards, assignments, matched) to revision }
        .mapLatest { (input, revision) ->
        val (cards, assignments, matched) = input
        val picked = parsePickedEventChannels(assignments)
        val matchedPicked = parsePickedEventChannels(matched.first)
        val keys = cards.mapNotNull { (game, _) -> picked[game.id]?.let { Triple(game, it, revision) } }.toSet()
        pickedCards.keys.retainAll(keys)
        cards.map { (game, _) ->
            val key = picked[game.id]?.let { Triple(game, it, revision) }
            val manual = if (key == null) null else {
                if (!pickedCards.containsKey(key)) pickedCards[key] = c.liveSportsMatches.pickedOnTv(game, key.second)
                pickedCards[key]
            }
            game to (manual ?: matched.second.takeIf { matchedPicked[game.id] == picked[game.id] }?.get(game.id)?.firstOrNull())
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    suspend fun channelForGame(game: Game): ChannelEntity? {
        val picked = parsePickedEventChannels(c.settings.settings.first().sportsEventChannelsJson)
        val matched = matchedChannels.value
        return c.liveSportsMatches.pickedOnTv(game, picked[game.id])?.ch
            ?: matched.second.takeIf { parsePickedEventChannels(matched.first)[game.id] == picked[game.id] }
                ?.get(game.id)?.firstOrNull()?.ch
    }
    val spoilerFree = c.settings.settings.map { it.spoilerFree }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private data class SportsInputs(val enabled: Boolean, val sports: Set<String>, val leagues: Set<String>,
        val teams: Set<String>, val hideScores: Boolean)
    private var sportsDate: LocalDate? = null
    private val gamesByLeague = mutableMapOf<String, List<Game>>()
    private val sessionSeed = kotlin.random.Random.nextInt()
    private val heroRefreshInterval = 2 * 60 * 60 * 1000L
    private var lastHeroRefresh: Long? = null
    private var lastHeroInputs: HeroInputs? = null

    var lastFocusedKey: String? = null
    var pendingReturnKey: String? = null
        private set
    var returnNeighbours: List<String> = emptyList()
        private set
    var savedVerticalIndex: Int = 0
        private set
    var savedVerticalOffset: Int = 0
        private set
    var savedRowOffsets: Map<String, Pair<Int, Int>> = emptyMap()
        private set
    var savedHeroIndex: Int = 0
        private set
    var focusEntryVersion: Int = 0
        private set
    private var savedLiveOrder: List<Long> = emptyList()

    fun savePosition(verticalIndex: Int, verticalOffset: Int,
                     rowOffsets: Map<String, Pair<Int, Int>>, heroIndex: Int) {
        savedVerticalIndex = verticalIndex
        savedVerticalOffset = verticalOffset
        savedRowOffsets = savedRowOffsets + rowOffsets
        savedHeroIndex = heroIndex
    }

    fun setReturnKey(key: String, rowKeys: List<String>, verticalIndex: Int, verticalOffset: Int,
                     rowOffsets: Map<String, Pair<Int, Int>>) {
        savedVerticalIndex = verticalIndex
        savedVerticalOffset = verticalOffset
        savedRowOffsets = rowOffsets.toMap()
        savedLiveOrder = channels.value.map { it.id }
        lastFocusedKey = key
        pendingReturnKey = key
        val column = rowKeys.indexOf(key)
        returnNeighbours = rowKeys.sortedBy { kotlin.math.abs(rowKeys.indexOf(it) - column) }
    }

    fun consumeReturnKey() {
        pendingReturnKey = null
        returnNeighbours = emptyList()
    }

    fun resetFocusEntry() {
        focusEntryVersion++
        consumeReturnKey()
        lastFocusedKey = null
        savedVerticalIndex = 0
        savedVerticalOffset = 0
        savedRowOffsets = emptyMap()
        savedHeroIndex = 0
        savedLiveOrder = emptyList()
    }
    private val resumeRows = c.providerRepository.activeProviderId.flatMapLatest { active ->
        if (active == null) flowOf(emptyList()) else c.db.progressDao().observeShown(active)
    }
    private fun resume(kind: Kind): StateFlow<List<HomeResume>> = combine(
        resumeRows, c.search.version, c.settings.settings, c.db.providerDao().observeAll(),
        c.providerRepository.activeProviderId,
    ) { rows, _, settings, providers, active ->
        withContext(Dispatchers.IO) {
            val allowed = providers.filter { (it.enabled || it.id == active) && it.loads(kind) }.map { it.id }.toSet()
            val cutoff = System.currentTimeMillis() - 30L * 24 * 3_600_000
            val newest = rows.filter { it.kind == kind && it.providerId in allowed }
                .distinctBy { it.itemId }
                .filter { !it.completed || kind == Kind.SERIES && it.updatedAt > cutoff }
            val items = newest.map { it.itemId }.chunked(200).flatMap { chunk ->
                if (kind == Kind.MOVIE) c.db.movieDao().byIds(chunk).map { it.item() }
                else c.db.seriesDao().byIds(chunk).map { it.item() }
            }.associateBy { it.id }
            val categories = allowed.flatMap { c.db.categoryDao().all(it, kind) }.associateBy { it.id }
            newest.mapNotNull { latest ->
                val item = items[latest.itemId] ?: return@mapNotNull null
                val category = item.categoryId?.let(categories::get)
                if (category?.hidden == true || settings.parentalOn && category?.parentalLock == true) null
                else HomeResume(item, rows.filter { it.kind == kind && it.itemId == item.id && it.providerId == item.providerId })
            }.take(12)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val continueMovies = resume(Kind.MOVIE)
    val continueSeries = resume(Kind.SERIES)

    private val openingDataReady = MutableStateFlow(false)
    private val openingLiveReady = MutableStateFlow(false)
    // Opening preparation and Home briefly overlap. Share one observer tree across that hand-off.
    private val observation = flow<Unit> { observeData() }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 0)

    suspend fun observe(): Unit { observation.collect {} }

    /** Bounded by the opening's deadline. Empty home selections are valid completed results. */
    suspend fun prepareOpening(vod: VodViewModel) = coroutineScope {
        val observers = listOf(
            launch { observe() },
            launch { platforms.collect {} },
            launch { continueMovies.collect {} },
            launch { continueSeries.collect {} },
            launch { providerStrips.collect {} },
        )
        try {
            combine(openingDataReady, openingLiveReady) { hero, live -> hero && live }.first { it }
            val hero = heroes.value.firstOrNull() ?: return@coroutineScope
            header.value?.let { stored ->
                app.imageLoader.execute(coil.request.ImageRequest.Builder(app)
                    .data(stored.image).size(960, 540).build())
            }
            vod.loadDetail(hero)
            // Warm the shared image cache, using the same loader as the eventual Home images.
            val detail = withTimeoutOrNull(600L) { vod.details.first { hero.detailKey in it } }?.get(hero.detailKey)
            val urls = (listOfNotNull(detail?.backdrop, detail?.poster, hero.poster).take(2) +
                (continueMovies.value + continueSeries.value).take(3).mapNotNull { it.item.poster }).distinct()
            urls.forEach { url ->
                launch {
                    app.imageLoader.execute(coil.request.ImageRequest.Builder(app)
                        .data(url).size(960, 540).build())
                }
            }
        } finally {
            observers.forEach { it.cancel() }
        }
    }

    private suspend fun observeData() = coroutineScope {
        launch {
            combine(c.providerRepository.activeProviderId, c.db.providerDao().observeAll()) { active, providers ->
                providers.filter { (it.enabled || it.id == active) && it.type.mediaServer &&
                    (it.loads(Kind.MOVIE) || it.loads(Kind.SERIES)) }.map { it.id }
            }.distinctUntilChanged().collectLatest { ids ->
                while (true) {
                    ids.forEach { c.providerRepository.importResume(it) }
                    delay(5 * 60_000L)
                }
            }
        }
        launch {
            combine(c.search.version, c.settings.settings, c.db.providerDao().observeAll(), AppLanguage.effectiveLanguage) { version, s, providers, language ->
                HeroInputs(version, s, providers, language)
            }
                .collectLatest { inputs ->
                    headerInputs = inputs
                    header.value = null
                    restoreHeader(inputs)
                    if (lastHeroInputs?.language != inputs.language) {
                        heroes.value = header.value?.let { listOf(it.item) }.orEmpty()
                        lastHeroInputs = null
                        lastHeroRefresh = null
                    }
                    val (_, s, providers) = inputs
                    while (true) {
                        val elapsed = lastHeroRefresh?.let { SystemClock.elapsedRealtime() - it }
                        if (inputs == lastHeroInputs && elapsed != null && elapsed < heroRefreshInterval) {
                            delay(heroRefreshInterval - elapsed)
                            continue
                        }
                        val picks = withContext(Dispatchers.IO) {
                            val currentYear = LocalDate.now().year
                            val qualityPatterns = listOf(
                                listOf("neu", "new", "latest", "novi", "novo", "nouveau", "nuevo", "nuovi", "nieuw", "nowe", "nou", "nytt", "yeni", "νεα", "νέα", currentYear.toString(), (currentYear - 1).toString()),
                                listOf("kino", "cinema", "premiere", "premieres", "blockbuster"),
                                listOf("netflix", "prime", "amazon", "hbo", "max", "disney+", "disney", "apple tv", "apple+"),
                                listOf("popular", "trending", "top"),
                            ).map { terms ->
                                Regex("(?<![\\p{L}\\p{N}])(?:${terms.joinToString("|") { Regex.escape(it) }})(?![\\p{L}\\p{N}])",
                                    RegexOption.IGNORE_CASE)
                            }
                            val categories = providers.filter { it.enabled }.flatMap { p ->
                                listOf(Kind.MOVIE, Kind.SERIES).filter { p.loads(it) && HomeContentFilter.allows(s.homeContentType, it) }.flatMap { k ->
                                    c.db.categoryDao().all(p.id, k)
                                        .filter { !it.hidden && !(s.parentalOn && it.parentalLock) }
                                }
                            }
                            val candidateCache = mutableMapOf<Long, List<Pair<VodItem, String?>>>()
                            val queues = categories.filter { cat ->
                                // Unmarked categories may contain explicitly marked titles.
                                PlaylistLanguages.categoryLanguages(cat.name).isEmpty() ||
                                    PlaylistLanguages.heroTier(inputs.language, "", cat.name) != null
                            }.sortedBy { cat ->
                                qualityPatterns.indexOfFirst { it.containsMatchIn(cat.name) }
                                    .let { if (it < 0) qualityPatterns.size else it }
                            }
                            suspend fun select(
                                genres: Set<String>, tier: Int, initial: List<VodItem> = emptyList(),
                            ): List<VodItem> {
                                val selected = linkedMapOf<Pair<Kind, Long>, VodItem>()
                                initial.forEach { selected[it.detailKey] = it }
                                val limit = 16
                                if (selected.size >= limit) return initial
                                val iterators = mutableMapOf<Long, Iterator<VodItem>>()
                                // Exhaust the best eight before expanding within this language tier.
                                for (batch in queues.chunked(8)) {
                                    if (selected.size == limit) break
                                    var added: Boolean
                                    do {
                                        added = false
                                        for (cat in batch) {
                                            if (selected.size == limit) break
                                            val items = iterators.getOrPut(cat.id) {
                                                candidateCache.getOrPut(cat.id) {
                                                    if (cat.kind == Kind.MOVIE) c.db.movieDao().inCategory(cat.id, 24, "ADDED").map { it.item() to it.genre }
                                                    else c.db.seriesDao().inCategory(cat.id, 24, "ADDED").map { it.item() to it.genre }
                                                }.filter { (item, genre) ->
                                                    PlaylistLanguages.heroTier(inputs.language, item.name, cat.name) == tier &&
                                                        validImageUrl(item.poster) != null &&
                                                        HomeContentFilter.matches(genres, genre, cat.name)
                                                }.map { it.first }.iterator()
                                            }
                                            while (items.hasNext()) {
                                                val item = items.next()
                                                if (item.detailKey !in selected) {
                                                    selected[item.detailKey] = item
                                                    if (heroes.value.isEmpty() && tier == 0 && initial.isEmpty() && genres == s.homeGenres)
                                                        heroes.value = selected.values.toList()
                                                    added = true
                                                    break
                                                }
                                            }
                                        }
                                    } while (added && selected.size < limit)
                                }
                                return selected.values.toList()
                            }
                            // Exhaust the app language before falling back to MULTI/subtitles or English.
                            // No regional-language or unmarked-content fallback is permitted.
                            var picks = select(s.homeGenres, 0)
                            val genreMatches = picks.size
                            if (picks.size < 16 && s.homeGenres.isNotEmpty())
                                picks = select(emptySet(), 0, picks)
                            val appLanguageCount = picks.size
                            for (tier in 1..2) {
                                if (picks.size >= 16) break
                                picks = select(s.homeGenres, tier, picks)
                                if (picks.size < 16 && s.homeGenres.isNotEmpty())
                                    picks = select(emptySet(), tier, picks)
                            }
                            android.util.Log.i("HomeHero", "language=${inputs.language} genres=${s.homeGenres.sorted()} " +
                                "genreMatches=$genreMatches appLanguage=$appLanguageCount " +
                                "fallback=${picks.size - appLanguageCount} total=${picks.size}")
                            picks.shuffled()
                        }
                        val retained = header.value?.item
                        heroes.value = if (retained == null) picks else
                            (listOf(retained) + picks.filterNot { it.detailKey == retained.detailKey }).take(16)
                        openingDataReady.value = true
                        lastHeroInputs = inputs
                        lastHeroRefresh = SystemClock.elapsedRealtime()
                    }
                }
        }
        launch {
            val preferences = c.settings.settings.map {
                LivePreferences(it.excludedHomeLiveChannels, it.epgTimeOffsetMinutes, it.epgTimeOffsetSeconds)
            }.distinctUntilChanged()
            combine(c.db.recentDao().observeRecent(), c.db.channelDao().observeFavourites(), liveRevision, preferences) { recent, fav, revision, prefs ->
                Triple(recent to fav, revision, prefs)
            }.distinctUntilChanged().collectLatest { (personalRows, revision, s) ->
                    val selected = withContext(Dispatchers.IO) {
                        if (cachedLiveRevision != revision || cachedExcluded != s.excluded) {
                            val eligible = buildList {
                                for (p in c.db.providerDao().all()) {
                                    if (!p.enabled || !p.loads(Kind.LIVE)) continue
                                    val cats = c.db.categoryDao().all(p.id, Kind.LIVE).filter { !it.hidden }.associateBy { it.id }
                                    for (ch in c.db.channelDao().byProvider(p.id)) {
                                        val cat = cats[ch.categoryId] ?: continue
                                        if (!ch.hidden && ch.mergedInto == null &&
                                            !isSportsCategoryOrChannel(cat.name, ch.name) &&
                                            "${ch.providerId}|${ch.remoteId}" !in s.excluded) add(ch)
                                    }
                                }
                            }
                            val byId = eligible.associateBy { it.id }
                            val groups = eligible.groupBy { it.categoryId }.values.toList()
                            ensureActive()
                            cachedLive = eligible
                            cachedLiveById = byId
                            cachedLiveGroups = groups
                            cachedExcluded = s.excluded
                            cachedLiveRevision = revision
                        }
                        val picks = LinkedHashMap<Long, ChannelEntity>(12)
                        fun add(id: Long) {
                            if (picks.size < 12) cachedLiveById[id]?.let { picks.putIfAbsent(id, it) }
                        }
                        savedLiveOrder.forEach(::add)
                        personalRows.first.forEach { add(it.id) }
                        personalRows.second.forEach { add(it.id) }
                        val random = kotlin.random.Random(sessionSeed)
                        // Shuffle category indices only; never duplicate the full channel catalogue.
                        for (index in cachedLiveGroups.indices.shuffled(random)) {
                            if (picks.size == 12) break
                            cachedLiveGroups[index].randomOrNull(random)?.let { add(it.id) }
                        }
                        if (picks.size < 12 && cachedLive.isNotEmpty()) {
                            val start = random.nextInt(cachedLive.size)
                            for (offset in cachedLive.indices) {
                                add(cachedLive[(start + offset) % cachedLive.size].id)
                                if (picks.size == 12) break
                            }
                        }
                        picks.values.toList()
                    }
                    channels.value = selected
                    combine(c.db.epgDao().observeGuideVersion(), flow { while (true) { emit(System.currentTimeMillis()); delay(30_000) } }) { _, now -> now }
                        .collectLatest { now ->
                            programmes.value = withContext(Dispatchers.IO) {
                                selected.groupBy { it.providerId }.flatMap { (id, list) ->
                                    GuideRepository(c.db).programmes(id, list, now, now + 1, s.epgTimeOffsetMinutes, s.epgTimeOffsetSeconds).entries
                                }.associate { it.key to it.value }
                            }
                            openingLiveReady.value = true
                        }
                }
        }
        launch {
            c.settings.settings.map { SportsInputs(it.sportsTab, it.homeSports, it.sportsLeagues, it.sportsTeams, it.spoilerFree) }
                .distinctUntilChanged().combine(AppLanguage.effectiveLanguage) { preferences, language -> preferences to language }
                .collectLatest { (s, _) ->
                if (!s.enabled) { gamesByLeague.clear(); automaticGames.value = emptyList(); return@collectLatest }
                val leagues = HomeSportsFilter.leagues(s.sports, s.leagues)
                val leagueIds = leagues.map { it.id }.toSet()
                gamesByLeague.keys.retainAll(leagueIds)
                fun publish() {
                    automaticGames.value = HomeSportsFilter.games(gamesByLeague.values.flatten(), leagues).map { it to null }
                }
                fun currentDate(): LocalDate {
                    val date = LocalDate.now()
                    if (sportsDate != date) { gamesByLeague.clear(); sportsDate = date }
                    publish()
                    return date
                }
                suspend fun refresh(date: LocalDate, cacheOnly: Boolean) = coroutineScope {
                    leagues.filter { !cacheOnly || it.id !in gamesByLeague }.forEach { league -> launch {
                        try {
                            val fetched = c.sports.day(listOf(league), date, cacheOnly) ?: return@launch
                            ensureActive()
                            // A failed request (null/exception) retains this league. A successful
                            // empty response clears it; a stale fallback cannot erase known games.
                            if (LocalDate.now() == date && sportsDate == date &&
                                (!fetched.stale || league.id !in gamesByLeague)) {
                                gamesByLeague[league.id] = fetched.value
                                publish()
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { }
                    } }
                }
                refresh(currentDate(), true)
                while (true) {
                    refresh(currentDate(), false)
                    if (sportsDate != LocalDate.now()) continue
                    val interval = if (automaticGames.value.any { it.first.state == GameState.IN }) 60_000L else 15 * 60_000L
                    val midnight = LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    delay(minOf(interval, (midnight - System.currentTimeMillis()).coerceAtLeast(1L)))
                }
            }
        }
    }
}
