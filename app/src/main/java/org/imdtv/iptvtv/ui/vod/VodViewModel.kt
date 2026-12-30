package org.imdtv.iptvtv.ui.vod

import org.imdtv.iptvtv.data.db.login
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.metadata.vodDisplayTitle

import androidx.room.withTransaction
import kotlinx.coroutines.sync.withLock
import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.data.parental.parentalLocked
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.MutableStateFlow
import org.imdtv.iptvtv.data.catalogue.cleaned
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.VodWatchlistEntity
import org.imdtv.iptvtv.data.db.FavouriteEntity
import org.imdtv.iptvtv.data.db.MovieEntity
import org.imdtv.iptvtv.data.db.MovieCandidate
import org.imdtv.iptvtv.data.db.ProgressEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.db.SeriesEntity
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.source.PlaylistSource
import org.imdtv.iptvtv.data.source.validImageUrl
import org.imdtv.iptvtv.ui.live.RailCategory
import org.imdtv.iptvtv.data.settings.favoriteVodCategoryKeys
import org.imdtv.iptvtv.data.settings.withFavoriteVodCategoryKeys

/** A movie or a series, as shown on posters and in the hero. */
data class VodItem(
    val id: Long, val kind: Kind, val remoteId: String, val name: String, val poster: String?,
    val year: Int?, val rating: Double?, val categoryId: Long?, val streamUrl: String?,
    /** Its playlist: Continue watching and Favourites show every playlist's. */
    val providerId: Long,
)

/** Movie and series tables can contain the same id. */
val VodItem.detailKey get() = kind to id

data class CollectionCard(val part: org.imdtv.iptvtv.data.metadata.TmdbCollectionPart, val item: VodItem?,
    val checkingAvailability: Boolean = false)
data class VodCollection(val name: String?, val cards: List<CollectionCard>)

/** Fetched on demand from the provider (Xtream get_vod_info / get_series_info). */
data class VodDetail(
    val backdrop: String?, val plot: String?, val genre: String?, val director: String?, val cast: String?,
    val durationSecs: Int?, val episodes: List<Episode> = emptyList(), val height: Int? = null,
    val poster: String? = null,
    val year: Int? = null,
    val tmdbId: Int? = null,
    val metadataTitle: String? = null,
    val imdbId: String? = null,
    val descriptionLoading: Boolean = false,
    val descriptionUnavailable: Boolean = false,
    val localizedDescriptions: Boolean = false,
    val translatingEpisode: String? = null,
)

fun MovieEntity.item() = VodItem(id, Kind.MOVIE, remoteId, name, poster, year, rating, categoryId, streamUrl, providerId)
fun MovieCandidate.item() = VodItem(id, Kind.MOVIE, remoteId, name, poster, year, rating, categoryId, null, providerId)
fun org.imdtv.iptvtv.data.db.CollectionMovieCandidate.item() = VodItem(id, Kind.MOVIE, remoteId, name, poster, year, rating, categoryId, null, providerId)
fun SeriesEntity.item() = VodItem(id, Kind.SERIES, remoteId, name, poster, year, rating, categoryId, null, providerId)

/** In-category matches: null for a blank query (normal view), else [search] of the scope (kind, category or null = all) after a 300 ms pause. */
@OptIn(kotlinx.coroutines.FlowPreview::class, ExperimentalCoroutinesApi::class)
fun vodMatches(query: kotlinx.coroutines.flow.Flow<String>, scope: kotlinx.coroutines.flow.Flow<Pair<Kind, Long?>>,
               version: kotlinx.coroutines.flow.Flow<Long> = flowOf(0L),
               search: suspend (Kind, Long?, String) -> List<VodItem>): kotlinx.coroutines.flow.Flow<List<VodItem>?> =
    combine(query, scope) { q, s -> q to s }
        .debounce { (q, _) -> if (org.imdtv.iptvtv.data.search.queryWords(q).isEmpty()) 0L else 300L }
        .distinctUntilChanged()
        .combine(version) { qs, _ -> qs } // a catalogue write re-runs the same query
        .mapLatest { (q, s) -> if (org.imdtv.iptvtv.data.search.queryWords(q).isEmpty()) null else search(s.first, s.second, q) }

/** A new kind or category starts with an empty search bar. */
suspend fun clearQueryOnScopeChange(scope: kotlinx.coroutines.flow.Flow<Pair<Kind, Long?>>, query: MutableStateFlow<String>) =
    scope.distinctUntilChanged().drop(1).collect { query.value = "" }

/** How far the latest play of [item] got (0–1), for a poster bar; null if never played or watched. [rows] newest first. */
fun progressFraction(item: VodItem, rows: List<ProgressEntity>): Float? =
    rows.firstOrNull { it.kind == item.kind && it.itemId == item.id }?.takeIf { !it.completed && it.durationMs > 0 }
        ?.let { (it.positionMs.toFloat() / it.durationMs).coerceIn(0f, 1f) }

@OptIn(ExperimentalCoroutinesApi::class)
class VodViewModel(private val app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    val player get() = c.playerManager
    val seriesPlayback = SeriesPlaybackController(viewModelScope, player) { playNextEpisode(autoCompleted = true) }
    val seriesOverlayState get() = seriesPlayback.state
    var onPlayerTitleChanged: (String) -> Unit = {}
    private var playRequestGeneration = 0L
    private var playJob: kotlinx.coroutines.Job? = null

    data class StremioPlaybackContext(
        val item: VodItem, val episode: String, val playUrl: String, val streamUrl: String,
        val generation: Long, val sources: List<Pair<String, String>>? = null,
    )
    private val _stremioPlayback = MutableStateFlow<StremioPlaybackContext?>(null)
    val stremioPlayback: StateFlow<StremioPlaybackContext?> = _stremioPlayback

    private fun isActive(context: StremioPlaybackContext) =
        _stremioPlayback.value?.generation == context.generation && player.currentUrl == context.streamUrl &&
            player.playbackOwner.value?.providerId == context.item.providerId &&
            player.playbackOwner.value?.purpose == org.imdtv.iptvtv.player.PlaybackPurpose.NORMAL

    suspend fun activeSourceChoices(generation: Long): List<Pair<String, String>> {
        val context = _stremioPlayback.value?.takeIf { it.generation == generation && isActive(it) }
            ?: return emptyList()
        val request = playRequestGeneration
        val choices = context.sources ?: sourceChoices(context.playUrl, context.item)
        if (!isActive(context) || request != playRequestGeneration) return emptyList()
        if (choices.isNotEmpty()) _stremioPlayback.value = context.copy(sources = choices)
        return choices
    }

    fun switchSource(url: String, generation: Long) {
        val context = _stremioPlayback.value?.takeIf { it.generation == generation && isActive(it) } ?: return
        if (url == context.streamUrl || context.sources?.none { it.second == url } != false) return
        val request = ++playRequestGeneration
        playJob?.cancel()
        playJob = viewModelScope.launch {
            try {
                val p = providerOf(context.item) ?: return@launch
                fun current() = request == playRequestGeneration && isActive(context)
                if (!current()) return@launch
                c.watchProgress.save()
                val position = player.player.currentPosition.coerceAtLeast(0L)
                player.play(url, p.userAgent, p.login(), vod = true, startMs = position,
                    subtitleContext = player.subtitleSearchContext.value, providerId = p.id,
                    forceRestart = true, canStart = ::current, onStarted = {
                        seriesPlayback.updateSource(context.streamUrl, url)
                        c.watchProgress.start(p.id, context.item.kind, context.item.id, context.episode, url)
                        _stremioPlayback.value = context.copy(streamUrl = url, generation = request)
                    })
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Log.w("IptvVod", "Source change failed") }
        }
    }

    fun setSeriesPlayerVisible(visible: Boolean) = seriesPlayback.setFullScreen(visible)
    fun setDialogOpen(open: Boolean) = seriesPlayback.setDialogOpen(open)
    fun clearSeriesPlayback() {
        playRequestGeneration++
        playJob?.cancel()
        cancelPreview()
        _stremioPlayback.value = null
        seriesPlayback.setFullScreen(false)
        seriesPlayback.clear()
    }
    fun dismissNextEpisode() = seriesPlayback.dismissNextEpisode()
    fun skipIntro() = seriesPlayback.skipIntro()
    fun dismissIntro() = seriesPlayback.dismissIntro()

    fun playNextEpisode(autoCompleted: Boolean) {
        val session = seriesPlayback.beginNext() ?: return
        val next = seriesPlayback.nextEpisode(session) ?: return
        launchPlay(next.streamUrl, session.item, next.remoteId, 0L, session, autoCompleted)
    }

    private val provider: StateFlow<ProviderEntity?> = c.providerRepository.activeProviderId
        .flatMapLatest { id -> id?.let { c.db.providerDao().observe(it) } ?: flowOf(null) } // an edit applies at once
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // One source per provider row: Xtream checks credentials once per instance; an edited row gets a new one.
    private var source: Pair<ProviderEntity, PlaylistSource>? = null
    private fun source(p: ProviderEntity) = source?.takeIf { it.first == p }?.second
        ?: c.sourceFor(p).also { source = p to it }

    /** The playlist in use: the rail's section header for its categories. */
    val activeProvider: StateFlow<ProviderEntity?> get() = provider
    val kind = MutableStateFlow(Kind.MOVIE)
    // Rows key on the id only: the provider row also changes on every sync and name clean-up edit.
    private val providerId = provider.filterNotNull().map { it.id }.distinctUntilChanged()

    private val categoryStrip = provider.map { org.imdtv.iptvtv.data.catalogue.parseStripList(it?.categoryStrip.orEmpty()) }.distinctUntilChanged()

    /** The playlist is updating and hasn't finished this tab's kind yet (it is loaded, and kinds sync in order). */
    val updating: StateFlow<Boolean> = combine(provider, c.providerRepository.syncing, kind) { p, s, k ->
        p != null && p.loads(k) && (s[p.id]?.let { it.ordinal <= k.ordinal } ?: false)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Every progress row of the playlists in use (movies and episodes; small), newest first. Item ids are unique across playlists. */
    val progress: StateFlow<List<ProgressEntity>> = providerId.flatMapLatest { c.db.progressDao().observeShown(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Movies left part-way, and series with an episode in progress or one watched in the last 30 days (the next is due). */
    val continueWatching: StateFlow<List<VodItem>> = combine(progress, kind) { rows, k -> rows to k }
        .mapLatest { (rows, k) ->
            val recent = System.currentTimeMillis() - 30L * 24 * 3600_000
            items(k, rows.filter { it.kind == k }.distinctBy { it.itemId } // newest row per movie/series
                .filter { !it.completed || (k == Kind.SERIES && it.updatedAt > recent) }.map { it.itemId })
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val categories: StateFlow<List<RailCategory>> = combine(providerId, kind) { p, k -> p to k }
        .flatMapLatest { (p, k) ->
            val counts = if (k == Kind.MOVIE) c.db.movieDao().observeCounts(p) else c.db.seriesDao().observeCounts(p)
            combine(c.db.categoryDao().observeVisible(p, k), counts, categoryStrip, continueWatching) { cats, n, strip, cont ->
                val byId = n.associate { it.categoryId to it.n }
                // Continue watching is a category too, so every theme's rows, rails and lists show it first.
                listOfNotNull(cont.takeIf { it.isNotEmpty() }?.let { RailCategory(CategoryEntity(CONTINUE_ID, p, k, "", app.getString(R.string.vod_continue_watching)), it.size) }) +
                    cats.map { RailCategory(it.cleaned(strip), byId[it.id] ?: 0) }.filter { it.count > 0 }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val watchlistDao = c.db.vodWatchlistDao()
    val watchlist = combine(providerId, kind) { p, k -> p to k }
        .flatMapLatest { (p, k) ->
            if (k == Kind.MOVIE) watchlistDao.observeMovie(p).map { movies -> movies.map { it.item() } }
            else watchlistDao.observeSeries(p).map { series -> series.map { it.item() } }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val themeCategories = combine(categories, watchlist, providerId, kind) { cats, listed, p, k ->
        val count = listed.count { it.kind == k }
        if (count == 0) cats else listOf(
            RailCategory(CategoryEntity(WATCHLIST_ID, p, k, "", app.getString(R.string.vod_watchlist)), count)
        ) + cats
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun watchlistStatus(item: VodItem) = watchlistDao.contains(item.providerId, item.kind, item.remoteId)

    fun setWatchlisted(item: VodItem, listed: Boolean) {
        viewModelScope.launch {
            if (listed) watchlistDao.add(VodWatchlistEntity(item.providerId, item.kind, item.remoteId, System.currentTimeMillis()))
            else watchlistDao.remove(item.providerId, item.kind, item.remoteId)
        }
    }

    val favourites: StateFlow<List<VodItem>> = combine(providerId, kind) { p, k -> p to k }
        .flatMapLatest { (p, k) -> c.db.favouriteDao().observeShown(p, k) }
        .mapLatest { favs -> items(kind.value, favs.map(FavouriteEntity::itemId)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Category shown as a full poster grid (picked from the rail); null = home rows. */
    val gridCategory = MutableStateFlow<CategoryEntity?>(null)

    /** The rail's sections for the other playlists (this tab's kind on), and which are opened (this session only). */
    val otherPlaylists: StateFlow<List<org.imdtv.iptvtv.data.repo.OtherPlaylist>> =
        org.imdtv.iptvtv.data.repo.otherPlaylists(c.db, c.providerRepository.activeProviderId, kind)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList()) // only while a rail shows: counts re-run on every sync write
    val expandedPlaylists = MutableStateFlow<Set<Long>>(emptySet())
    val favoriteCategorySettings = c.settings.settings.map { it.favoriteVodCategoriesJson }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    private fun favoriteKey(cat: CategoryEntity) = "${cat.providerId}|${cat.kind.name}|${cat.remoteId}"
    private fun canFavorite(cat: CategoryEntity) = cat.id > 0 && cat.kind != Kind.LIVE

    fun isFavoriteCategory(cat: CategoryEntity): Boolean = canFavorite(cat) &&
        favoriteKey(cat) in favoriteVodCategoryKeys(favoriteCategorySettings.value, cat.kind)

    fun toggleFavoriteCategory(cat: CategoryEntity) {
        if (!canFavorite(cat)) return
        viewModelScope.launch {
            c.settings.update { settings ->
                val keys = favoriteVodCategoryKeys(settings.favoriteVodCategoriesJson, cat.kind).toMutableList()
                val key = favoriteKey(cat)
                if (!keys.remove(key)) keys.add(key)
                settings.copy(favoriteVodCategoriesJson = withFavoriteVodCategoryKeys(settings.favoriteVodCategoriesJson, cat.kind, keys))
            }
        }
    }

    fun moveFavoriteCategory(cat: CategoryEntity, delta: Int) {
        if (!canFavorite(cat) || delta !in listOf(-1, 1)) return
        val queuedMove = _categoryMove.value
        viewModelScope.launch {
            categoryMoveLock.withLock {
                if (queuedMove != null && queuedMove !== _categoryMove.value) return@withLock
                updateFavoritePosition(cat, delta = delta)
            }
        }
    }

    private suspend fun updateFavoritePosition(cat: CategoryEntity, delta: Int = 0, restoreTo: Int? = null) {
        c.settings.update { settings ->
            val keys = favoriteVodCategoryKeys(settings.favoriteVodCategoriesJson, cat.kind).toMutableList()
            val from = keys.indexOf(favoriteKey(cat))
            if (from < 0) settings else {
                val to = (restoreTo ?: (from + delta)).coerceIn(0, keys.lastIndex)
                keys.add(to, keys.removeAt(from))
                settings.copy(favoriteVodCategoriesJson = withFavoriteVodCategoryKeys(settings.favoriteVodCategoriesJson, cat.kind, keys))
            }
        }
    }

    val favoriteCategories: StateFlow<List<RailCategory>> = combine(
        categories, otherPlaylists, favoriteCategorySettings, kind, provider
    ) { own, others, json, k, active ->
        val available = (own.filter { active?.enabled == true && active.loads(k) && it.category.providerId == active.id } +
            others.flatMap { playlist -> playlist.categories.map { RailCategory(it.first, it.second) } })
            .filter { canFavorite(it.category) && it.category.kind == k && it.count > 0 }
            .associateBy { favoriteKey(it.category) }
        favoriteVodCategoryKeys(json, k).mapNotNull(available::get)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private var pendingGrid: CategoryEntity? = null

    /** Opens [cat]'s grid once its playlist (being switched to) has loaded its categories. */
    fun openAfterSwitch(cat: CategoryEntity) { pendingGrid = cat; gridCategory.value = null; focused.value = null }

    private var serverGrid: Long? = null // the media-server grid openOther opened, kept when the rail's categories change
    /**
     * OK on another playlist's category. A media server's grid opens right here: switching to it made it the active
     * playlist, which emptied Live TV and moved the open-source guide sync onto it (Reddit / Thomson report, 0.7.0).
     * True = the caller switches to that playlist (IPTV playlists, as before).
     */
    fun openOther(cat: CategoryEntity): Boolean {
        if (otherPlaylists.value.find { it.provider.id == cat.providerId }?.provider?.type?.mediaServer != true) {
            openAfterSwitch(cat); return true
        }
        serverGrid = cat.id; gridCategory.value = cat; focused.value = null
        return false
    }
    val grid: StateFlow<List<VodItem>> = gridCategory
        .flatMapLatest { cat -> when (cat?.id) {
            WATCHLIST_ID -> watchlist
            CONTINUE_ID -> continueWatching
            else -> kotlinx.coroutines.flow.flow { emit(cat?.let { inCategory(it.id, GRID_LIMIT) } ?: emptyList()) }
        } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The in-category search bar's text; [matches] null = no query, show the normal rows/grid. */
    val query = MutableStateFlow("")
    private val searchScope = combine(kind, gridCategory) { k, g -> k to g?.id }
    val matches: StateFlow<List<VodItem>?> = searchScope.flatMapLatest { scope ->
        if (scope.second == WATCHLIST_ID) combine(query, watchlist) { q, listed ->
            val words = org.imdtv.iptvtv.data.search.queryWords(q)
            if (words.isEmpty()) null else listed.filter {
                it.kind == scope.first && org.imdtv.iptvtv.data.search.matchesAll(org.imdtv.iptvtv.data.search.foldForSearch(it.name), words)
            }
        } else vodMatches(query, flowOf(scope), c.search.version) { k, cat, q ->
            val p = provider.value ?: return@vodMatches emptyList()
            // All searches every playlist in use (this one's matches first); a category, only its own playlist.
            if (cat == null) inUse(k).flatMap { c.search.inCategory(it, k, null, q) }
            else c.search.inCategory(gridCategory.value?.takeIf { it.id == cat }?.providerId ?: p.id, k, cat.takeIf { it != CONTINUE_ID }, q)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private suspend fun inUse(k: Kind): List<Long> = provider.value?.id?.let { c.providerRepository.inUse(it, k) } ?: emptyList()

    /** Media servers' own part-watched titles into Continue watching (each at most every 5 min). */
    fun refreshResume() { viewModelScope.launch { inUse(kind.value).forEach { c.providerRepository.importResume(it) } } }

    fun warmSearch() { viewModelScope.launch { inUse(kind.value).forEach { c.search.warm(it, emptyList(), listOf(kind.value)) } } }

    val focused = MutableStateFlow<VodItem?>(null)
    /** #55: the title opened from the rows/grid, so Back lands on it (the screen is rebuilt after the detail page). */
    data class Reopen(val kind: Kind, val gridId: Long?, val row: Any?, val index: Int, val listIndex: Int, val listOffset: Int)
    var reopen: Reopen? = null
    data class CategoryReturn(val kind: Kind, val row: Any, val index: Int, val listIndex: Int,
        val listOffset: Int, val sideIndex: Int, val sideOffset: Int, val ready: Boolean = false)
    var categoryReturn: CategoryReturn? = null
    data class RowPosition(val index: Int, val sideIndex: Int, val sideOffset: Int)
    val rowPositions = mutableMapOf<String, RowPosition>()
    fun closeCategory() {
        categoryReturn = categoryReturn?.copy(ready = true)
        gridCategory.value = null
    }
    val details = MutableStateFlow<Map<Pair<Kind, Long>, VodDetail>>(emptyMap())
    private fun providerDetailKey(item: VodItem) = Triple(item.providerId, item.kind, item.remoteId)
    private val providerDetails = mutableMapOf<Triple<Long, Kind, String>, VodDetail>()
    private val providerDetailRequests = ProviderDetailRequests(viewModelScope)
    private val detailRequests = DetailRequests(viewModelScope)
    val collection = MutableStateFlow<VodCollection?>(null)
    private var collectionJob: kotlinx.coroutines.Job? = null
    private var collectionGeneration = 0L
    private data class CollectionIndex(val version: Long, val providers: List<Long>,
        val titles: Map<Pair<String, Int>, List<VodItem>>, val items: Map<Long, VodItem>,
        val tmdbIds: Map<Long, List<VodItem>>,
        val allTitles: Map<String, List<VodItem>>)
    private var collectionIndex: CollectionIndex? = null
    private val knownMovieTmdbIds = mutableMapOf<Long, Long>()
    private var collectionOptions: org.imdtv.iptvtv.data.metadata.MetadataOptions? = null
    private val collectionResolutionMutex = kotlinx.coroutines.sync.Mutex()

    private fun collectionTitles(part: org.imdtv.iptvtv.data.metadata.TmdbCollectionPart) =
        listOfNotNull(part.title, part.originalTitle).map { org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(it) }
            .filter { it.isNotBlank() }.toSet()

    /** Only exact-title candidates of an unresolved part may cause IMDb requests. */
    private suspend fun resolveCollectionPart(part: org.imdtv.iptvtv.data.metadata.TmdbCollectionPart,
        parts: List<org.imdtv.iptvtv.data.metadata.TmdbCollectionPart>, index: CollectionIndex,
        owner: VodItem, options: org.imdtv.iptvtv.data.metadata.MetadataOptions, generation: Long): VodItem? {
        val titles = collectionTitles(part)
        val uniqueTitle = parts.none { it.id != part.id && collectionTitles(it).intersect(titles).isNotEmpty() }
        val candidates = (index.tmdbIds[part.id].orEmpty() +
            titles.flatMap { index.allTitles[it].orEmpty() }).distinctBy { it.id }.sortedWith(
            compareBy<VodItem> {
                when {
                    it.providerId == owner.providerId && it.categoryId == owner.categoryId -> 0
                    it.providerId == owner.providerId -> 1
                    else -> 2
                }
            }.thenBy { it.id })
        var requests = 0
        val resolved = mutableMapOf<String, Long?>()
        for (candidate in candidates) {
            if (generation != collectionGeneration) return null
            val known = knownMovieTmdbIds[candidate.id]
            if (known != null) {
                if (known == part.id) return candidate
                continue
            }
            if (Regex("tt\\d+").matches(candidate.remoteId)) {
                // Bound network work even for providers with many duplicate editions.
                val id = if (resolved.containsKey(candidate.remoteId)) resolved[candidate.remoteId] else {
                    if (requests >= 6) continue
                    requests++
                    val value = try { c.metadata.movieTmdbId(candidate.remoteId, options) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: java.io.IOException) { null }
                    resolved[candidate.remoteId] = value
                    value
                }
                if (generation != collectionGeneration) return null
                if (id != null) rememberMovieTmdbId(candidate, id)
                if (id == part.id) return candidate
                continue
            }
            val year = org.imdtv.iptvtv.data.metadata.metadataSearchTitle(candidate.name, candidate.year).year
            if ((year == null && uniqueTitle) ||
                (year != null && part.year?.let { kotlin.math.abs(year.toLong() - it.toLong()) <= 1 } == true)) {
                rememberMovieTmdbId(candidate, part.id)
                return candidate
            }
        }
        return null
    }

    suspend fun resolveCollectionCard(card: CollectionCard): VodItem? = collectionResolutionMutex.withLock {
        val snapshot = collection.value ?: return@withLock null
        val owner = lastDetailItem ?: return@withLock null
        val options = collectionOptions ?: return@withLock null
        val generation = collectionGeneration
        val current = snapshot.cards.firstOrNull { it.part.id == card.part.id } ?: return@withLock null
        if (current.checkingAvailability) return@withLock null
        val active = provider.value?.id ?: return@withLock null
        val index = prepareCollectionIndex(c.search.version.value, active)
        val match = current.item ?: resolveCollectionPart(card.part, snapshot.cards.map { it.part }, index, owner, options, generation)
        if (generation != collectionGeneration) return@withLock null
        val full = match?.let { selectedMovie(it) } ?: return@withLock null
        if (generation != collectionGeneration) return@withLock null
        rememberMovieTmdbId(full, card.part.id)
        collection.value = collection.value?.let { value -> value.copy(cards = value.cards.map {
            if (it.part.id == card.part.id) it.copy(item = full, checkingAvailability = false) else it
        }) }
        full
    }

    private fun rememberMovieTmdbId(item: VodItem, tmdbId: Long) {
        if (knownMovieTmdbIds.put(item.id, tmdbId) == tmdbId) return
        collectionIndex = collectionIndex?.let { index ->
            val movie = index.items[item.id] ?: return@let index
            index.copy(tmdbIds = index.tmdbIds.mapValues { (_, movies) -> movies.filter { it.id != item.id } }
                .let { it + (tmdbId to (it[tmdbId].orEmpty() + movie)) })
        }
    }

    private suspend fun prepareCollectionIndex(version: Long, active: Long): CollectionIndex {
        val providers = c.providerRepository.inUse(active, Kind.MOVIE)
        collectionIndex?.takeIf { it.version == version && it.providers == providers }?.let { return it }
        val movies = withContext(Dispatchers.IO) { c.db.movieDao().collectionCandidates(providers).map { it.item() } }
        val titles = withContext(Dispatchers.Default) {
            movies.mapNotNull { movie ->
                val title = org.imdtv.iptvtv.data.metadata.metadataSearchTitle(movie.name, movie.year)
                title.year?.let { (org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(title.title) to it) to movie }
            }.groupBy({ it.first }, { it.second })
        }
        val allTitles = withContext(Dispatchers.Default) {
            movies.groupBy { org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(it.name) }
        }
        // Snapshot identities after suspending work, so newly resolved identities are included.
        return CollectionIndex(version, providers, titles, movies.associateBy { it.id },
            movies.mapNotNull { movie -> knownMovieTmdbIds[movie.id]?.let { it to movie } }
                .groupBy({ it.first }, { it.second }), allTitles)
            .also { collectionIndex = it }
    }

    fun leaveCollection(item: VodItem) {
        if (lastDetailItem?.detailKey != item.detailKey) return
        detailRequests.invalidate()
        lastDetailItem = null
        collectionGeneration++
        collectionJob?.cancel()
        collection.value = null
    }

    private fun loadCollection(item: VodItem, ref: org.imdtv.iptvtv.data.metadata.TmdbCollectionRef?,
        options: org.imdtv.iptvtv.data.metadata.MetadataOptions) {
        val generation = ++collectionGeneration
        collectionOptions = options
        collectionJob?.cancel()
        collection.value = null
        if (item.kind != Kind.MOVIE || ref == null || !options.enabled || options.credential.isBlank()) return
        collectionJob = viewModelScope.launch {
            try {
                coroutineScope {
                    val remote = async { c.metadata.collection(ref.id, options) }
                    val local = async { provider.filterNotNull().first().let { prepareCollectionIndex(c.search.version.value, it.id) } }
                    val data = remote.await() ?: return@coroutineScope
                    if (data.parts.size <= 1 || generation != collectionGeneration) return@coroutineScope
                    val currentTmdbId = knownMovieTmdbIds[item.id]
                    collection.value = VodCollection(data.name ?: ref.name, data.parts.map { part ->
                        val current = item.takeIf { part.id == currentTmdbId }
                        CollectionCard(part, current, checkingAvailability = current == null)
                    })
                    local.await()
                combine(c.search.version, provider) { version, active -> version to active?.id }
                    .collectLatest { (version, active) ->
                        if (active == null) return@collectLatest
                        val index = prepareCollectionIndex(version, active)
                        // Keep the fast identity / exact title-and-year pass first.
                        val knownIds = knownMovieTmdbIds.toMap()
                        val cards = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            data.parts.map { part ->
                                val exact = index.tmdbIds[part.id].orEmpty()
                                val candidates = exact + part.year?.let { year ->
                                    listOfNotNull(part.title, part.originalTitle).flatMap { title ->
                                        index.titles[org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(title) to year].orEmpty()
                                    }.filter { knownIds[it.id] == null || knownIds[it.id] == part.id }
                                }.orEmpty()
                                CollectionCard(part, item.takeIf { knownIds[item.id] == part.id } ?: candidates.distinctBy { it.id }.sortedWith(
                                    compareBy<VodItem> {
                                        when {
                                            it.providerId == item.providerId && it.categoryId == item.categoryId -> 0
                                            it.providerId == item.providerId -> 1
                                            else -> 2
                                        }
                                    }.thenBy { it.id }).firstOrNull())
                            }
                        }
                        if (generation == collectionGeneration) collection.value = VodCollection(data.name ?: ref.name,
                            cards.map { if (it.item == null) it.copy(checkingAvailability = true) else it })
                        val resolvedCards = cards.toMutableList()
                        for ((position, card) in cards.withIndex()) {
                            if (card.item != null) continue
                            val match = resolveCollectionPart(card.part, data.parts, index, item, options, generation)
                            if (generation != collectionGeneration) return@collectLatest
                            resolvedCards[position] = card.copy(item = match)
                            collection.value = VodCollection(data.name ?: ref.name, resolvedCards.mapIndexed { i, entry ->
                                if (i > position && entry.item == null) entry.copy(checkingAvailability = true) else entry
                            })
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: java.io.IOException) { /* Retry on the next detail request. */ }
        }
    }
    val posterOverrides = MutableStateFlow<Map<Long, String>>(emptyMap())
    private val posterRequests = mutableMapOf<Long, kotlinx.coroutines.Job>()
    private val episodeThumbnailRequests = mutableSetOf<Pair<Long, String>>()

    val previewController = VodPreviewController(viewModelScope, player, ::prefetchPreview, ::resolvePreview)
    val previewState get() = previewController.state
    fun cancelPreview() = previewController.cancelPreview()

    /** Provider IO is shared independently of both preview and translated detail generations. */
    suspend fun ensureProviderDetail(item: VodItem): ProviderDetailResult {
        fun result(d: VodDetail): ProviderDetailResult =
            if (item.kind == Kind.SERIES && d.episodes.isEmpty()) ProviderDetailResult.Empty else ProviderDetailResult.Ready(d)
        providerDetails[providerDetailKey(item)]?.let { return result(it) }
        return providerDetailRequests.await(item) {
            try {
                val p = providerOf(item) ?: return@await ProviderDetailResult.Empty
                val d = if (item.kind == Kind.MOVIE) {
                    if (p.type != ProviderType.XTREAM && !p.type.mediaServer) return@await ProviderDetailResult.Empty
                    source(p).movieDetail(item.remoteId).let {
                        VodDetail(it.backdrop, it.plot, it.genre, it.director, it.cast, it.durationSecs, height = it.height, year = it.movie.year,
                            poster = validImageUrl(it.movie.poster), tmdbId = it.tmdbId, imdbId = it.imdbId, metadataTitle = it.metadataTitle ?: it.movie.name)
                    }
                } else source(p).seriesDetail(item.remoteId).let {
                    VodDetail(it.backdrop, it.plot, it.genre, null, null, null, it.episodes, poster = it.series.poster,
                        year = it.series.year, tmdbId = it.tmdbId, metadataTitle = it.series.name)
                }
                providerDetails[providerDetailKey(item)] = d
                result(d)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                Log.w("IptvVod", "Provider details unavailable")
                ProviderDetailResult.Failed(e)
            }
        }
    }

    /** Warm only provider data; this never acquires a playback permit or starts playback. */
    private suspend fun prefetchPreview(target: VodPreviewTarget, current: () -> Boolean) {
        val item = target.item
        if (item.kind != Kind.SERIES || !current()) return
        val p = providerOf(item)
        if (!current() || p?.type != ProviderType.XTREAM) return
        ensureProviderDetail(item)
        if (!current()) return
    }

    private suspend fun resolvePreview(target: VodPreviewTarget, id: org.imdtv.iptvtv.player.PreviewSessionId,
        mode: org.imdtv.iptvtv.data.settings.VodPreviewMode, current: () -> Boolean): org.imdtv.iptvtv.player.VodPreviewRequest? {
        val item = target.item
        val p = providerOf(item)
        if (!current() || p?.type != ProviderType.XTREAM) return null
        val url: String
        val durationSecs: Int?
        if (item.kind == Kind.SERIES) {
            val result = ensureProviderDetail(item)
            if (!current()) return null
            val episodes = (result as? ProviderDetailResult.Ready)?.detail?.episodes ?: return null
            val ep = if (target.episodeRemoteId != null) {
                // An episode card must never fall back to another episode.
                episodes.firstOrNull { it.remoteId == target.episodeRemoteId }
            } else {
                episodes.firstOrNull { it.season == 1 && it.number == 1 }
                    ?: episodes.filter { it.season > 0 && it.number > 0 }
                        .minWithOrNull(compareBy<Episode> { it.season }.thenBy { it.number })
            } ?: return null
            url = ep.streamUrl
            durationSecs = ep.durationSecs
        } else {
            url = item.streamUrl ?: return null
            durationSecs = (providerDetails[providerDetailKey(item)] ?: details.value[item.detailKey])?.durationSecs
        }
        if (!current() || !(url.startsWith("http://", true) || url.startsWith("https://", true))) return null
        // Read controls once, after provider IO; previews never ask for a PIN.
        val settings = c.settings.settings.first()
        if (!current() || settings.vodPreviewMode != mode) return null
        val category = item.categoryId?.let { c.db.categoryDao().get(it) }
        if (!current()) return null
        val allowed = c.parental.allow(settings.parentalOn && settings.parentalLocked(category?.parentalLock == true, null),
            "v${item.kind}${item.id}", Long.MAX_VALUE, ask = false)
        if (!current() || !allowed) return null
        return org.imdtv.iptvtv.player.VodPreviewRequest(id, p.id, url, p.userAgent, p.login(),
            startMs = 180_000L,
            muted = mode == org.imdtv.iptvtv.data.settings.VodPreviewMode.MUTED,
            episodeRemoteId = target.episodeRemoteId)
    }

    init {
        viewModelScope.launch {
            org.imdtv.iptvtv.player.VodPlaybackWork.active.collect { active ->
                if (active) {
                    collectionIndex = null
                    similarCategory = null
                    c.search.releaseVodCaches()
                }
            }
        }
        viewModelScope.launch { c.settings.settings.collect(seriesPlayback::setSettings) }
        viewModelScope.launch { c.settings.settings.map { it.vodPreviewMode }.distinctUntilChanged().collect(previewController::setMode) }
        viewModelScope.launch { searchScope.drop(1).collect { cancelPreview() } }
        viewModelScope.launch { providerId.drop(1).collect { cancelPreview() } }
        viewModelScope.launch { clearQueryOnScopeChange(searchScope, query) }
        // Leave a grid whose category vanished or belongs to a previously active provider.
        viewModelScope.launch {
            themeCategories.collect { list ->
                pendingGrid?.let { p -> list.find { it.category.id == p.id }?.let { gridCategory.value = it.category; pendingGrid = null } }
                // shortcut: a media server's grid (openOther) stays open even if that server is removed meanwhile; check otherPlaylists if that bites.
                gridCategory.value?.let { g -> if (g.id != serverGrid && list.none { it.category.id == g.id }) gridCategory.value = null }
            }
        }
    }

    fun setKind(k: Kind) {
        if (kind.value == k) return
        cancelPreview()
        categoryReturn = null
        kind.value = k
        gridCategory.value = null
        focused.value = null
    }

    suspend fun inCategory(categoryId: Long, limit: Int = ROW_LIMIT): List<VodItem> {
        if (categoryId == CONTINUE_ID) return continueWatching.value.take(limit)
        val sort = c.settings.settings.first().vodSort.name // Settings › Movies & Series › Sort by
        return if (kind.value == Kind.MOVIE) c.db.movieDao().inCategory(categoryId, limit, sort).map { it.item() }
        else c.db.seriesDao().inCategory(categoryId, limit, sort).map { it.item() }
    }

    val similarCatalogGeneration: StateFlow<Long> get() = c.search.version
    private data class SimilarScoring(val year: Int?, val title: String?, val genre: String?, val director: String?, val cast: String?)
    private fun VodDetail.scoring() = SimilarScoring(year, metadataTitle, genre?.takeIf(String::isNotBlank),
        director?.takeIf(String::isNotBlank), cast?.takeIf(String::isNotBlank))
    private data class SimilarCandidate(val movie: MovieCandidate, val title: Pair<String, Int?>,
        val metadataTitle: Pair<String, Int?>?, val words: Set<String>, val genres: Set<String>,
        val directors: Set<String>, val cast: Set<String>)
    private data class SimilarRankKey(val title: Pair<String, Int?>, val genres: Set<String>,
        val directors: Set<String>, val cast: Set<String>, val year: Int?)
    private class SimilarCategory(val id: Long, val generation: Long, val rows: List<MovieCandidate>) {
        var inputs: List<SimilarScoring?>? = null
        var normalized: List<SimilarCandidate> = emptyList()
        var rankKey: SimilarRankKey? = null
        var ranked: List<SimilarCandidate> = emptyList()
    }
    // Bounded to the last category/ranking; serialize cancelled UI producers.
    private val similarMutex = kotlinx.coroutines.sync.Mutex()
    private var similarCategory: SimilarCategory? = null

    /** Local recommendations only: never resolve provider or TMDB details for candidates. */
    suspend fun similarMovies(item: VodItem, detail: VodDetail?, collection: VodCollection?): List<VodItem> = similarMutex.withLock {
        val categoryId = item.categoryId ?: return@withLock emptyList()
        if (item.kind != Kind.MOVIE) return@withLock emptyList()
        // This cache is owned by the main thread. Only immutable snapshots cross dispatchers.
        val cachedDetails = withContext(Dispatchers.Main.immediate) { providerDetails.toMap() }
        val generation = c.search.version.value
        val category = similarCategory?.takeIf { it.id == categoryId && it.generation == generation }
            ?: SimilarCategory(categoryId, generation, withContext(Dispatchers.IO) {
                // Preserve PLAYLIST order; never truncate before scoring.
                c.db.movieDao().similarCandidates(categoryId)
            }).also { similarCategory = it }
        val candidates = category.rows
        withContext(Dispatchers.Default) {
            val punctuation = Regex("[^\\p{L}\\p{N}]+")
            val combiningMarks = Regex("\\p{M}+")
            val separators = Regex("[,;/|]+")
            val genreSeparators = Regex("[,;/|&]+")
            fun normalize(value: String): String = punctuation.replace(
                java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
                    .replace(combiningMarks, "").lowercase(java.util.Locale.ROOT), " ").trim()
            fun title(value: String, year: Int?): Pair<String, Int?> {
                val parsed = org.imdtv.iptvtv.data.metadata.metadataSearchTitle(value, year)
                return normalize(parsed.title) to parsed.year?.takeIf { it > 0 }
            }
            fun names(value: String?, limit: Int = Int.MAX_VALUE): Set<String> =
                value.orEmpty().split(separators).map(::normalize).filter(String::isNotBlank).take(limit).toSet()
            fun genres(value: String?): Set<String> = value.orEmpty().split(genreSeparators)
                .map(::normalize).filter(String::isNotBlank).toSet()
            val stopWords = setOf("the", "a", "an", "and", "of", "in", "to", "der", "die", "das", "ein", "eine", "und", "von")
            fun words(value: String): Set<String> = value.split(' ')
                .filter { it.length > 1 && it !in stopWords }.toSet()
            fun overlap(a: Set<String>, b: Set<String>): Double {
                if (a.isEmpty() || b.isEmpty()) return 0.0
                return a.intersect(b).size.toDouble() / a.union(b).size
            }
            fun present(value: String?): String? = value?.takeIf(String::isNotBlank)

            val currentRow = candidates.firstOrNull { it.id == item.id }
            val currentCache = cachedDetails[providerDetailKey(item)]
            val currentTitle = title(detail?.metadataTitle ?: item.name, detail?.year ?: item.year)
            val currentWords = words(currentTitle.first)
            val currentGenres = genres(present(detail?.genre) ?: present(currentCache?.genre) ?: currentRow?.genre)
            val currentDirectors = names(present(detail?.director) ?: present(currentCache?.director) ?: currentRow?.director)
            val currentCast = names(present(detail?.cast) ?: present(currentCache?.cast) ?: currentRow?.cast, 5)
            val currentYear = currentTitle.second ?: currentCache?.year ?: currentRow?.year

            val excludedIds = collection?.cards.orEmpty().mapNotNull { it.item?.id }.toSet() + item.id
            // Exact normalized title AND known year only; preserve sequel numbers and subtitles.
            val excludedTitles = buildSet<Pair<String, Int>>() {
                fun addTitle(value: String, year: Int?) {
                    val key = title(value, year)
                    key.second?.let { if (key.first.isNotBlank()) add(key.first to it) }
                }
                collection?.cards.orEmpty().forEach { card ->
                    addTitle(card.part.title, card.part.year)
                    card.part.originalTitle?.let { addTitle(it, card.part.year) }
                    card.item?.let { addTitle(it.name, it.year ?: card.part.year) }
                }
            }
            val inputs = candidates.map { cachedDetails[Triple(it.providerId, item.kind, it.remoteId)]?.scoring() }
            if (category.inputs != inputs || category.normalized.size != candidates.size) {
                category.normalized = candidates.mapIndexed { index, candidate ->
                    ensureActive()
                    val cached = inputs[index]
                    val candidateYear = cached?.year ?: candidate.year
                    val candidateTitle = title(candidate.name, candidateYear)
                    val metadataTitle = cached?.title?.let { title(it, candidateYear) }
                    SimilarCandidate(candidate, candidateTitle, metadataTitle,
                        words(metadataTitle?.first ?: candidateTitle.first),
                        genres(present(cached?.genre) ?: candidate.genre),
                        names(present(cached?.director) ?: candidate.director),
                        names(present(cached?.cast) ?: candidate.cast, 5))
                }
                category.inputs = inputs
                category.rankKey = null
            }
            val key = SimilarRankKey(currentTitle, currentGenres, currentDirectors, currentCast, currentYear)
            if (category.rankKey != key) {
                val ranked = category.normalized.mapIndexed { index, candidate ->
                ensureActive()
                val candidateTitle = candidate.title
                val candidateGenres = candidate.genres
                val candidateDirectors = candidate.directors
                val candidateCast = candidate.cast
                val titleScore = if (currentTitle.first.isNotBlank() && currentTitle.first == candidateTitle.first) 1.0
                    else overlap(currentWords, candidate.words)
                val releaseYear = candidateTitle.second
                val yearScore = if (currentYear != null && releaseYear != null)
                    (10L - kotlin.math.abs(currentYear.toLong() - releaseYear.toLong())).coerceAtLeast(0L) / 2.0
                    else 0.0
                val score = 100.0 * overlap(currentGenres, candidateGenres) +
                    (if (currentDirectors.intersect(candidateDirectors).isNotEmpty()) 90.0 else 0.0) +
                    25.0 * currentCast.intersect(candidateCast).size.coerceAtMost(3) +
                    40.0 * titleScore + yearScore
                Triple(candidate, score, index)
                }.sortedWith(compareByDescending<Triple<SimilarCandidate, Double, Int>> { it.second }.thenBy { it.third })
                    .map { it.first }
                ensureActive()
                category.ranked = ranked
                category.rankKey = key
            }
            // Apply collection exclusions to the complete ranking before the original limit.
            category.ranked.asSequence().filter { candidate ->
                candidate.movie.id !in excludedIds &&
                    listOfNotNull(candidate.title, candidate.metadataTitle).none { (name, year) ->
                        year != null && (name to year) in excludedTitles
                    }
            }.take(30).map { it.movie.item() }.toList().also { ensureActive() }
        }
    }

    /** Hydrate only the selected card: candidate projections intentionally omit playback URLs. */
    suspend fun selectedMovie(item: VodItem): VodItem? = withContext(Dispatchers.IO) {
        c.db.movieDao().byIds(listOf(item.id)).firstOrNull()?.item()
    }

    private suspend fun items(k: Kind, ids: List<Long>): List<VodItem> {
        if (ids.isEmpty()) return emptyList()
        val byId = if (k == Kind.MOVIE) c.db.movieDao().byIds(ids).associate { it.id to it.item() }
        else c.db.seriesDao().byIds(ids).associate { it.id to it.item() }
        return ids.mapNotNull { byId[it] }
    }

    private val episodeRequests = EpisodeRequests(viewModelScope)
    private var episodeJob: kotlinx.coroutines.Job? = null
    private var episodeGeneration = 0L
    private var selection: Pair<Long, String>? = null
    private val episodeOrigins = mutableMapOf<Pair<Kind, Long>, Map<String, org.imdtv.iptvtv.data.metadata.EpisodeDescription>>()
    private val translatedEpisodes = mutableMapOf<Pair<Long, String>, String>()
    fun leaveEpisodes() { episodeRequests.cancel(); selection = null; episodeGeneration++; episodeJob?.cancel() }
    fun selectEpisode(item: VodItem, remoteId: String) {
        val key = item.id to remoteId
        if (selection == key && episodeJob?.isActive == true) return
        episodeRequests.cancel()
        episodeJob?.cancel()
        episodeGeneration++
        selection = key
        val origin = episodeOrigins[item.detailKey]?.get(remoteId) ?: return
        if (translatedEpisodes.containsKey(key)) return
        episodeJob?.cancel()
        val generation = ++episodeGeneration
        episodeJob = episodeRequests.select(key) { current ->
            val settings = c.settings.settings.first()
            if (!settings.autoTranslateDescriptions) return@select
            val language = metadataAppLanguage.value
            val category = item.categoryId?.let { c.db.categoryDao().get(it) }?.name
            val target = org.imdtv.iptvtv.data.metadata.metadataLanguage(item.name, "auto", language, category)
            details.value[item.detailKey]?.let { d ->
                details.value = details.value + (item.detailKey to d.copy(translatingEpisode = remoteId))
            }
            val text = try {
                c.metadata.translateEpisodeDescription(origin, target)
            } finally {
                if (current() && generation == episodeGeneration && language == currentAppLanguage()) {
                    details.value[item.detailKey]?.let { d ->
                        details.value = details.value + (item.detailKey to d.copy(translatingEpisode = null))
                    }
                }
            } ?: return@select
            if (!current() || generation != episodeGeneration || selection != key || language != currentAppLanguage() ||
                !c.settings.settings.first().autoTranslateDescriptions) return@select
            if (translatedEpisodes.size >= 128) translatedEpisodes.remove(translatedEpisodes.keys.first())
            translatedEpisodes[key] = text
            details.value[item.detailKey]?.let { d -> details.value = details.value + (item.detailKey to d.copy(
                episodes = d.episodes.map { if (it.remoteId == remoteId) it.copy(plot = text) else it })) }
        }
    }

    private val subtitleMetadata = mutableMapOf<Pair<Kind, Long>, org.imdtv.iptvtv.data.metadata.MetadataResult>()
    val subtitleSearchContext get() = player.subtitleSearchContext
    private var lastDetailItem: VodItem? = null
    private fun currentAppLanguage(): String = org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage.value
    private val metadataAppLanguage = MutableStateFlow(currentAppLanguage())

    /** Also called for system locale changes, which need not change AppLanguage's stored tag. */
    fun refreshMetadataLanguage() { metadataAppLanguage.value = currentAppLanguage() }

    init {
        viewModelScope.launch {
            org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage.collect { refreshMetadataLanguage() }
        }
        viewModelScope.launch {
            combine(c.settings.settings.map { listOf(it.tmdbEnabled, it.tmdbCredential, it.tvmazeImages, it.autoTranslateDescriptions, it.cacheMetadataLocally) }
                .distinctUntilChanged(), metadataAppLanguage) { settings, language -> settings to language }
                .distinctUntilChanged().collect {
                    detailRequests.invalidate()
                    collectionGeneration++; collectionJob?.cancel(); collection.value = null
                    knownMovieTmdbIds.clear()
                    collectionIndex = null
                    episodeRequests.cancel(); episodeGeneration++; episodeJob?.cancel(); translatedEpisodes.clear(); episodeOrigins.clear()
                    // Cached provider data is the stable base for each language, never an old translation.
                    details.value = emptyMap()
                    lastDetailItem?.let(::loadDetail)
                }
        }
    }

    fun loadDetail(item: VodItem) {
        if (lastDetailItem != item) {
            detailRequests.invalidate()
            collectionGeneration++; collectionJob?.cancel(); collection.value = null
        }
        lastDetailItem = item
        refreshMetadataLanguage()
        detailRequests.load(item.detailKey) { isCurrent ->
            val foreground = c.metadataPrefetch.foreground()
            try {
                val settings = c.settings.settings.first()
                val appLanguage = metadataAppLanguage.value
                val empty = VodDetail(null, null, null, null, null, null)
                val initial = providerDetails[providerDetailKey(item)] ?: empty
                var collectionReported = false
                val (result, options, fast) = coroutineScope {
                    val providerDetail = async {
                        ensureProviderDetail(item).also { result ->
                            val base = (result as? ProviderDetailResult.Ready)?.detail
                            if (base != null && isCurrent() && currentAppLanguage() == appLanguage) {
                                val current = details.value[item.detailKey]
                                details.value = details.value + (item.detailKey to base.copy(
                                    plot = if (settings.autoTranslateDescriptions) current?.plot else current?.plot ?: base.plot,
                                    episodes = if (settings.autoTranslateDescriptions) base.episodes.map { it.copy(plot = null) } else base.episodes,
                                    descriptionLoading = settings.autoTranslateDescriptions,
                                    localizedDescriptions = settings.autoTranslateDescriptions,
                                    poster = current?.poster ?: base.poster))
                            }
                        }
                    }
                    val metadataOptions = async {
                        val categoryName = item.categoryId?.let { c.db.categoryDao().get(it) }
                            ?.takeIf { it.providerId == item.providerId && it.kind == item.kind }?.name
                        org.imdtv.iptvtv.data.metadata.MetadataOptions(
                            settings.tmdbEnabled, settings.tmdbCredential.ifBlank { org.imdtv.iptvtv.BuildConfig.TMDB_API_TOKEN },
                            org.imdtv.iptvtv.data.metadata.metadataLanguage(item.name, "auto", appLanguage, categoryName),
                            tvmaze = settings.tvmazeImages)
                    }
                    val options = metadataOptions.await()
                    // Movies resolve from catalogue identities immediately; provider IO runs independently.
                    val fastMetadata = async {
                        if (item.kind != Kind.MOVIE) return@async null
                        try {
                            c.metadata.enrichDetail(item.kind, item.name, item.year,
                                initial.imdbId ?: item.remoteId.takeIf { Regex("tt\\d+").matches(it) }, initial.plot, emptyList(),
                                covers = listOf(item.poster, initial.poster, initial.backdrop), options = options,
                                allowTranslation = settings.autoTranslateDescriptions, detailYear = initial.year, genre = initial.genre,
                                providerTmdbId = knownMovieTmdbIds[item.id]?.takeIf { item.kind == Kind.MOVIE }?.toInt() ?: initial.tmdbId,
                                detailTitle = initial.metadataTitle,
                                onCollection = { ref, tmdbId -> withContext(Dispatchers.Main.immediate) {
                                    if (!collectionReported && isCurrent() && currentAppLanguage() == appLanguage && lastDetailItem == item) {
                                        collectionReported = true
                                        tmdbId?.let { rememberMovieTmdbId(item, it) }
                                        loadCollection(item, ref, options)
                                    }
                                } },
                                onPlot = { plot -> withContext(Dispatchers.Main.immediate) {
                                    if (isCurrent() && currentAppLanguage() == appLanguage)
                                        details.value = details.value + (item.detailKey to (details.value[item.detailKey] ?: initial).copy(plot = plot))
                                } })
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { Log.w("IptvVod", "Metadata enrichment unavailable"); null }
                    }
                    Triple(providerDetail.await(), options, fastMetadata.await())
                }
                val d = (result as? ProviderDetailResult.Ready)?.detail ?: providerDetails[providerDetailKey(item)] ?: empty
                if (!isCurrent() || currentAppLanguage() != appLanguage) return@load
                if (item.kind == Kind.SERIES && validImageUrl(item.poster) == null)
                    d.poster?.let { persistSeriesPoster(item, it, item.poster) }
                details.value = details.value + (item.detailKey to if (settings.autoTranslateDescriptions)
                    d.copy(plot = null, episodes = d.episodes.map { it.copy(plot = null) },
                        descriptionLoading = true, localizedDescriptions = true) else d)
                try {
                    val newIdentity = (d.tmdbId != null && d.tmdbId != initial.tmdbId) ||
                        (d.imdbId != null && d.imdbId != initial.imdbId) ||
                        (!d.metadataTitle.isNullOrBlank() && d.metadataTitle != initial.metadataTitle &&
                            org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(d.metadataTitle) !=
                            org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(item.name))
                    val quickResult = fast?.takeIf { !settings.autoTranslateDescriptions || it.plot != null || d.plot.isNullOrBlank() }
                    val enriched = quickResult?.takeIf { it.tmdbId != null || !newIdentity } ?: c.metadata.enrichDetail(item.kind, item.name, item.year,
                        d.imdbId ?: item.remoteId.takeIf { Regex("tt\\d+").matches(it) }, d.plot, d.episodes,
                        covers = listOf(item.poster, d.poster, d.backdrop), options = options, allowTranslation = settings.autoTranslateDescriptions, detailYear = d.year, genre = d.genre, providerTmdbId = knownMovieTmdbIds[item.id]?.takeIf { item.kind == Kind.MOVIE }?.toInt() ?: d.tmdbId,
                        detailTitle = d.metadataTitle,
                        onCollection = { ref, tmdbId -> withContext(Dispatchers.Main.immediate) {
                            if (!collectionReported && isCurrent() && currentAppLanguage() == appLanguage && lastDetailItem == item) {
                                collectionReported = true
                                tmdbId?.let { rememberMovieTmdbId(item, it) }
                                loadCollection(item, ref, options)
                            }
                        } },
                        onPlot = { plot -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (isCurrent() && currentAppLanguage() == appLanguage)
                                details.value = details.value + (item.detailKey to (details.value[item.detailKey] ?: d).copy(plot = plot))
                        } })
                    if (isCurrent() && currentAppLanguage() == appLanguage) {
                        if (item.kind == Kind.SERIES && validImageUrl(item.poster) == null)
                            enriched.posterUrl?.let { persistSeriesPoster(item, it, item.poster) }
                        enriched.tmdbId?.let { id -> withContext(Dispatchers.IO) { c.metadata.platformIndex.bind(item, id) } }
                        subtitleMetadata[item.detailKey] = enriched
                        if (item.kind == Kind.MOVIE) enriched.tmdbId?.let { rememberMovieTmdbId(item, it) }
                        if (!collectionReported && lastDetailItem == item) loadCollection(item, enriched.collection, options)
                        episodeOrigins[item.detailKey] = enriched.episodeDescriptions
                        details.value = details.value + (item.detailKey to d.copy(
                            plot = if (settings.autoTranslateDescriptions) enriched.plot else enriched.plot ?: d.plot,
                            descriptionLoading = false,
                            descriptionUnavailable = settings.autoTranslateDescriptions && enriched.plot.isNullOrBlank(),
                            localizedDescriptions = settings.autoTranslateDescriptions,
                            poster = d.poster ?: enriched.posterUrl, episodes = enriched.episodes.map {
                            it.copy(plot = translatedEpisodes[item.id to it.remoteId] ?: it.plot)
                        }))
                        selection?.takeIf { it.first == item.id }?.let { selectEpisode(item, it.second) }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) {
                    Log.w("IptvVod", "Metadata enrichment unavailable")
                    if (isCurrent() && currentAppLanguage() == appLanguage && settings.autoTranslateDescriptions) {
                        details.value[item.detailKey]?.let { current ->
                            details.value = details.value + (item.detailKey to current.copy(
                                plot = null, descriptionLoading = false, descriptionUnavailable = true))
                        }
                    }
                }
            } finally { foreground.close() }
        }
    }

    fun resolveSeriesPoster(item: VodItem, failedPoster: String? = item.poster) {
        if (item.kind != Kind.SERIES || posterRequests[item.id]?.isActive == true) return
        posterRequests[item.id] = viewModelScope.launch {
            try {
                val settings = c.settings.settings.first()
                val categoryName = item.categoryId?.let { c.db.categoryDao().get(it) }
                    ?.takeIf { it.providerId == item.providerId && it.kind == Kind.SERIES }?.name
                val options = org.imdtv.iptvtv.data.metadata.MetadataOptions(
                    settings.tmdbEnabled,
                    settings.tmdbCredential.ifBlank { org.imdtv.iptvtv.BuildConfig.TMDB_API_TOKEN },
                    org.imdtv.iptvtv.data.metadata.metadataLanguage(item.name, "auto", metadataAppLanguage.value, categoryName),
                    tvmaze = settings.tvmazeImages,
                )
                val detail = providerDetails[providerDetailKey(item)] ?: details.value[item.detailKey]
                val poster = c.metadata.resolveSeriesPoster(item.name, item.year,
                    item.remoteId.takeIf { Regex("tt\\d+").matches(it) }, options, detail?.metadataTitle)
                    ?.let { validImageUrl(it) } ?: return@launch
                if (poster == failedPoster) return@launch
                persistSeriesPoster(item, poster, failedPoster)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("IptvVod", "Series poster fallback unavailable", e)
            } finally {
                posterRequests.remove(item.id)
            }
        }
    }

    private suspend fun persistSeriesPoster(item: VodItem, poster: String, failedPoster: String?): Boolean {
        val valid = validImageUrl(poster) ?: return false
        val updated = c.db.seriesDao().saveFallbackPoster(item.id, valid, failedPoster)
        if (updated == 0) return false
        if (posterOverrides.value.size >= 512) posterOverrides.value = posterOverrides.value.entries
            .drop(posterOverrides.value.size - 511).associate { it.toPair() }
        posterOverrides.value = posterOverrides.value + (item.id to valid)
        return true
    }

    fun resolveEpisodeThumbnail(item: VodItem, episode: Episode, failedThumb: String) {
        if (item.kind != Kind.SERIES) return
        val key = item.id to episode.remoteId
        if (!episodeThumbnailRequests.add(key)) return
        viewModelScope.launch {
            try {
                val settings = c.settings.settings.first()
                val detail = providerDetails[providerDetailKey(item)] ?: details.value[item.detailKey]
                val categoryName = item.categoryId?.let { c.db.categoryDao().get(it) }
                    ?.takeIf { it.providerId == item.providerId && it.kind == Kind.SERIES }?.name
                val options = org.imdtv.iptvtv.data.metadata.MetadataOptions(
                    settings.tmdbEnabled,
                    settings.tmdbCredential.ifBlank { org.imdtv.iptvtv.BuildConfig.TMDB_API_TOKEN },
                    org.imdtv.iptvtv.data.metadata.metadataLanguage(item.name, "auto", metadataAppLanguage.value, categoryName),
                    tvmaze = settings.tvmazeImages,
                )
                val source = detail?.episodes?.firstOrNull { it.remoteId == episode.remoteId } ?: episode
                val enriched = c.metadata.enrich(item.name, item.year,
                    item.remoteId.takeIf { Regex("tt\\d+").matches(it) },
                    listOf(source.copy(thumb = null)),
                    listOf(failedThumb, item.poster, detail?.poster, detail?.backdrop),
                    options, detail?.metadataTitle).singleOrNull() ?: return@launch
                val thumbnail = validImageUrl(enriched.thumb) ?: return@launch
                val current = details.value[item.detailKey] ?: return@launch
                details.value = details.value + (item.detailKey to current.copy(episodes = current.episodes.map {
                    if (it.remoteId == episode.remoteId) it.copy(
                        season = enriched.season, number = enriched.number, thumb = thumbnail,
                        plot = if (settings.autoTranslateDescriptions) it.plot else it.plot?.takeIf(String::isNotBlank) ?: enriched.plot,
                    ) else it
                }))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("IptvVod", "Episode thumbnail fallback unavailable", e)
            } finally {
                episodeThumbnailRequests.remove(key)
            }
        }
    }

    /** The item's own playlist (another one's, from Continue watching or Favourites). */
    private suspend fun providerOf(item: VodItem): ProviderEntity? =
        provider.value?.takeIf { it.id == item.providerId } ?: c.db.providerDao().get(item.providerId)

    fun toggleFavourite(item: VodItem) {
        viewModelScope.launch {
            if (favourites.value.any { it.id == item.id }) c.db.favouriteDao().remove(item.providerId, item.kind, item.id)
            else c.db.favouriteDao().add(FavouriteEntity(item.providerId, item.kind, item.id, System.currentTimeMillis()))
        }
    }

    /** This movie's progress row, or one of this series' episodes ([episode] = its remoteId). */
    fun progressOf(item: VodItem, episode: String = ""): ProgressEntity? =
        progress.value.find { it.kind == item.kind && it.itemId == item.id && it.episode == episode }

    /** Mark watched (Play then starts over) or unwatched (forgets the position too). */
    fun setWatched(item: VodItem, watched: Boolean, episode: String = "") {
        viewModelScope.launch {
            val row = ProgressEntity(item.providerId, item.kind, item.id, 0, progressOf(item, episode)?.durationMs ?: 0,
                System.currentTimeMillis(), completed = watched, episode = episode)
            if (watched) c.db.progressDao().upsert(row) else c.db.progressDao().delete(item.providerId, item.kind, item.id, episode)
            c.providerRepository.reportProgress(row) // unwatched: position 0, not completed = the server forgets it too
        }
    }

    // shortcut: learned heights live in a small prefs file, not Room; move them to the DB if the list grows large.
    private val heightPrefs = app.getSharedPreferences("vod_heights", android.content.Context.MODE_PRIVATE)
    private fun heightKey(item: VodItem) = "${item.providerId}:${item.kind}:${item.remoteId}"
    /** Heights read from streams as they played (B1), so the detail page can show them next time. */
    val learnedHeights = MutableStateFlow<Map<String, Int>>(emptyMap())
    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { // a file read: off the main thread
            learnedHeights.value = heightPrefs.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap() + learnedHeights.value
        }
    }
    fun learnedHeight(item: VodItem): Int? = learnedHeights.value[heightKey(item)]
    private var learn: kotlinx.coroutines.Job? = null

    /**
     * Plays [url] from [startMs]; for [item] (the movie, or the series [episode] belongs to: its remoteId) remembers
     * the picture height once known, and where it's left (see WatchProgress).
     */
    fun play(url: String, item: VodItem? = null, episode: String = "", startMs: Long = 0, external: String? = null) {
        launchPlay(url, item, episode, startMs, external = external)
    }

    private fun launchPlay(url: String, item: VodItem?, episode: String, startMs: Long,
                           transition: SeriesPlaybackController.Session? = null, autoCompleted: Boolean = false, external: String? = null) {
        val request = ++playRequestGeneration
        val dismissal = seriesPlayback.dismissalGeneration
        fun current() = request == playRequestGeneration && (transition == null ||
            (seriesPlayback.canTransition(transition, autoCompleted) &&
                (!autoCompleted || dismissal == seriesPlayback.dismissalGeneration)))
        cancelPreview()
        playJob?.cancel()
        playJob = viewModelScope.launch {
            try {
                val p = if (item != null) providerOf(item) else provider.value
                if (item != null && p == null) return@launch
                if (!current()) return@launch
                // Locked categories use the same parental check for manual and automatic playback.
                val cat = item?.categoryId
                if (cat != null) {
                    val locked = c.settings.settings.first().let { s -> s.parentalOn && s.parentalLocked(c.db.categoryDao().get(cat)?.parentalLock == true, null) }
                    if (!c.parental.allow(locked, "v${item.kind}${item.id}", Long.MAX_VALUE, ask = true)) return@launch
                }
                if (!current()) return@launch
                val episodes = if (transition != null) transition.episodes else if (item?.kind == Kind.SERIES) {
                    (ensureProviderDetail(item) as? ProviderDetailResult.Ready)?.detail?.episodes
                        ?: details.value[item.detailKey]?.episodes.orEmpty()
                } else emptyList()
                if (!current()) return@launch
                val real = if (url.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY) && p != null) {
                    runCatching { (source(p) as? org.imdtv.iptvtv.data.source.StremioSource)?.stream(url) }.getOrNull()
                        ?: return@launch run { android.widget.Toast.makeText(app, R.string.vod_stremio_no_stream, android.widget.Toast.LENGTH_LONG).show() }
                } else url
                if (!current()) return@launch
                if (external != null) {
                    val link = if (org.imdtv.iptvtv.data.source.isStalkerLink(real)) runCatching { c.stalkerLinks.resolve(real) }.getOrNull() else real
                    if (!current()) return@launch
                    val request = link?.let { org.imdtv.iptvtv.data.source.streamRequest(it, p?.userAgent, p?.login()) }
                    val opened = request != null && org.imdtv.iptvtv.player.canOpenExternally(request.url) &&
                        org.imdtv.iptvtv.player.openExternally(app, request, external, startMs)
                    if (!opened) android.widget.Toast.makeText(app, R.string.vod_external_none, android.widget.Toast.LENGTH_LONG).show()
                    return@launch
                }
                // #47: Plex keeps sidecar subtitles as separate streams; a failed lookup just plays without them.
                val subs = if (p?.type == org.imdtv.iptvtv.data.db.ProviderType.PLEX && item != null)
                    runCatching { source(p).subtitles(episode.ifEmpty { item.remoteId }) }.getOrDefault(emptyList()) else emptyList()
                if (!current()) return@launch
                if (transition != null && autoCompleted) {
                    if (!c.watchProgress.completeCurrentAndReset()) return@launch
                } else c.watchProgress.save()
                if (!current()) return@launch
                val original = url.takeIf { it.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY) }
                    ?: (if (episode.isNotEmpty()) episodes.find { it.remoteId == episode }?.streamUrl else item?.streamUrl)
                        ?.takeIf { it.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY) }
                startPlay(p, real, item, episode, startMs, subs, episodes, transition != null, ::current,
                    original?.let { origin -> item?.let { StremioPlaybackContext(it, episode, origin, real, request) } })
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Log.w("IptvVod", "Playback start failed") }
            finally { transition?.let(seriesPlayback::finishNext) }
        }
    }

    /** #41: (label, direct link) for each source the Stremio add-ons have for [url]; empty for other playlists or none. */
    suspend fun sourceChoices(url: String, item: VodItem): List<Pair<String, String>> {
        if (!url.startsWith(org.imdtv.iptvtv.data.source.STREMIO_PLAY)) return emptyList()
        return try {
            val p = providerOf(item) ?: provider.value ?: return emptyList()
            (source(p) as? org.imdtv.iptvtv.data.source.StremioSource)?.streams(url).orEmpty()
        }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { emptyList() }
    }

    data class CategoryMove(val category: CategoryEntity, val from: Int, val activeProviderId: Long?, val tab: Kind, val isFavoriteRow: Boolean = false)
    private val categoryMoveLock = kotlinx.coroutines.sync.Mutex()
    private val _categoryMove = MutableStateFlow<CategoryMove?>(null)
    val categoryMove: StateFlow<CategoryMove?> = _categoryMove
    private var categoryMoveGeneration = 0L

    private suspend fun visibleCategoryOrder(cat: CategoryEntity): Pair<List<CategoryEntity>, List<CategoryEntity>> {
        val counts = (if (cat.kind == Kind.MOVIE) c.db.movieDao().observeCounts(cat.providerId)
            else c.db.seriesDao().observeCounts(cat.providerId)).first().filter { it.n > 0 }.map { it.categoryId }.toSet()
        val all = c.db.categoryDao().all(cat.providerId, cat.kind)
        return all to all.filter { !it.hidden && it.id in counts }
    }

    fun beginCategoryMove(cat: CategoryEntity, isFavoriteRow: Boolean = false): kotlinx.coroutines.Job {
        val activeId = provider.value?.id
        val tab = kind.value
        val generation = ++categoryMoveGeneration
        return viewModelScope.launch {
            categoryMoveLock.withLock {
                if (cat.id <= 0 || cat.kind != tab || cat.kind == Kind.LIVE ||
                    activeId != provider.value?.id || tab != kind.value || generation != categoryMoveGeneration) return@withLock
                if (isFavoriteRow) {
                    val keys = favoriteVodCategoryKeys(c.settings.settings.first().favoriteVodCategoriesJson, cat.kind)
                    val from = keys.indexOf(favoriteKey(cat))
                    if (from >= 0 && keys.size > 1 && activeId == provider.value?.id && tab == kind.value && generation == categoryMoveGeneration)
                        _categoryMove.value = CategoryMove(cat, from, activeId, tab, true)
                    return@withLock
                }
                c.db.withTransaction {
                    val visible = visibleCategoryOrder(cat).second
                    val from = visible.indexOfFirst { it.id == cat.id }
                    if (from >= 0 && visible.size > 1 && activeId == provider.value?.id && tab == kind.value && generation == categoryMoveGeneration)
                        _categoryMove.value = CategoryMove(cat, from, activeId, tab)
                }
            }
        }
    }

    /** Each queued key resolves fresh visible order, then translates to the full DB offset. */
    fun moveCategory(category: CategoryEntity, delta: Int): kotlinx.coroutines.Job {
        val queuedMove = _categoryMove.value
        val queuedProvider = provider.value?.id
        val queuedKind = kind.value
        return viewModelScope.launch {
            categoryMoveLock.withLock {
                if (queuedProvider != provider.value?.id || queuedKind != kind.value ||
                    (queuedMove != null && queuedMove !== _categoryMove.value)) return@withLock
                if (category.id <= 0 || category.kind == Kind.LIVE || category.kind != kind.value) return@withLock
                val move = _categoryMove.value
                if (move != null && (move.category.id != category.id || move.activeProviderId != provider.value?.id || move.tab != kind.value)) return@withLock
                c.db.withTransaction { moveCategoryLocked(category, delta) }
            }
        }
    }

    private suspend fun moveCategoryLocked(cat: CategoryEntity, delta: Int, restoreTo: Int? = null) {
        val (all, visible) = visibleCategoryOrder(cat)
        val from = visible.indexOfFirst { it.id == cat.id }
        if (from < 0) return
        val target = visible[(restoreTo ?: (from + delta)).coerceIn(0, visible.lastIndex)]
        org.imdtv.iptvtv.data.repo.CategoryRepository(c.db).move(cat.providerId, cat.kind, cat.id,
            all.indexOfFirst { it.id == target.id } - all.indexOfFirst { it.id == cat.id })
    }

    /** Runs after preceding keys; Back restores from fresh DB order rather than a stale UI index. */
    fun endCategoryMove(cancel: Boolean): kotlinx.coroutines.Job {
        categoryMoveGeneration++ // also invalidates a start still reading its initial DB position
        val move = _categoryMove.value
        return viewModelScope.launch {
            categoryMoveLock.withLock {
                if (move == null || move !== _categoryMove.value) return@withLock
                try {
                    if (cancel) {
                        if (move.isFavoriteRow) updateFavoritePosition(move.category, restoreTo = move.from)
                        else c.db.withTransaction { moveCategoryLocked(move.category, 0, move.from) }
                    }
                } finally { _categoryMove.value = null }
            }
        }
    }

    val parentalOn: StateFlow<Boolean> = c.settings.settings.map { it.parentalOn }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** Hold OK on a category in the rail › Enable / Disable Parental Lock; unlocking takes the PIN. */
    fun setParentalLock(cat: CategoryEntity, on: Boolean) {
        viewModelScope.launch { if (on || c.parental.askPin()) c.db.categoryDao().setParentalLock(cat.id, on) }
    }

    private fun startPlay(p: ProviderEntity?, url: String, item: VodItem?, episode: String, startMs: Long,
                          subs: List<org.imdtv.iptvtv.data.source.SideSubtitle> = emptyList(),
                          episodes: List<Episode> = emptyList(), forceRestart: Boolean = false,
                          canStart: () -> Boolean = { true }, stremioContext: StremioPlaybackContext? = null) {
        val ep = episodes.find { it.remoteId == episode }
        val meta = subtitleMetadata[item?.detailKey]
        val searchContext = item?.let {
            org.imdtv.iptvtv.data.subtitles.SubtitleSearchContext(0, episode.isNotEmpty(), it.name,
                org.imdtv.iptvtv.data.metadata.cleanSeriesTitle(meta?.originalTitle ?: it.name), meta?.tmdbId,
                meta?.imdbId ?: it.remoteId.takeIf { id -> Regex("tt\\d+").matches(id) },
                it.year ?: details.value[it.detailKey]?.year, ep?.season, ep?.number, currentAppLanguage(), meta?.originalTitle)
        }
        player.play(url, p?.userAgent, p?.login(), vod = true, startMs = startMs, subtitles = subs, subtitleContext = searchContext, providerId = p?.id,
            parallel = p?.type == org.imdtv.iptvtv.data.db.ProviderType.PLEX || p?.type == org.imdtv.iptvtv.data.db.ProviderType.JELLYFIN || p?.type == org.imdtv.iptvtv.data.db.ProviderType.EMBY,
            forceRestart = forceRestart, canStart = canStart, onStarted = {
                _stremioPlayback.value = stremioContext
                if (item?.kind == Kind.SERIES && ep != null && p != null) {
                    seriesPlayback.start(p.id, item, ep, episodes, url)
                    if (forceRestart) onPlayerTitleChanged(app.getString(R.string.vod_episode_title, vodDisplayTitle(item.name), ep.season, ep.number))
                } else seriesPlayback.clear()
                if (item != null && p != null) c.watchProgress.start(p.id, item.kind, item.id, episode, url)
            })
        learn?.cancel()
        if (item == null) return
        val key = heightKey(item)
        learn = viewModelScope.launch {
            // Only while this stream is still the one playing: a live channel tuned after a failed start mustn't count.
            val h = player.formats.takeWhile { player.playingUrl.value == url }.firstOrNull { f -> f.height != null }?.height ?: return@launch
            if (learnedHeights.value[key] != h) { heightPrefs.edit().putInt(key, h).apply(); learnedHeights.value = learnedHeights.value + (key to h) }
        }
    }

    companion object {
        fun rowId(cat: CategoryEntity): String = "${cat.kind}:${cat.providerId}:${cat.id}"
        fun favoriteRowId(cat: CategoryEntity): String = "favcat:${cat.providerId}|${cat.kind.name}|${cat.remoteId}"
        const val ROW_LIMIT = 30
        const val GRID_LIMIT = 600
        /** The Continue watching pseudo-category (not a row in the category table). */
        private const val WATCHLIST_ID = -3L
        const val CONTINUE_ID = -2L
    }
}

