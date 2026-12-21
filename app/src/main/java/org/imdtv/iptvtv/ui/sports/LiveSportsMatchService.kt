package org.imdtv.iptvtv.ui.sports

import androidx.room.InvalidationTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.catalogue.channelStrip
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.search.GuideHit
import org.imdtv.iptvtv.data.search.SearchRepository
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.spoilerFree
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.SportsRepository
import org.imdtv.iptvtv.data.sports.activeSports
import org.imdtv.iptvtv.data.sports.fetchDaily
import org.imdtv.iptvtv.data.sports.gameMatch
import org.imdtv.iptvtv.data.sports.sdbMatch
import org.imdtv.iptvtv.data.sports.raceMatch
import org.imdtv.iptvtv.data.sports.isF1
import org.imdtv.iptvtv.data.sports.scheduleMatch
import org.imdtv.iptvtv.data.sports.teamNames
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.sports.usualEnd

@Serializable
data class PickedEventChannel(
    val providerId: Long,
    val remoteId: String,
    val channelId: Long = 0L,
    val tvgId: String? = null,
    val name: String = "",
)

private val pickedChannelsJson = Json { ignoreUnknownKeys = true }

fun parsePickedEventChannels(raw: String): Map<String, PickedEventChannel> =
    runCatching { pickedChannelsJson.decodeFromString<Map<String, PickedEventChannel>>(raw) }.onFailure { android.util.Log.e("SportsHub", "Cannot decode event channel assignments", it) }.getOrDefault(emptyMap())

fun encodePickedEventChannels(channels: Map<String, PickedEventChannel>): String =
    runCatching { pickedChannelsJson.encodeToString(channels) }
        .onFailure { android.util.Log.e("SportsHub", "Cannot encode event channel assignments", it) }.getOrThrow()

/** Stable playlist identity first; every fallback stays within that playlist. */
internal fun PickedEventChannel.resolve(channels: List<ChannelEntity>): ChannelEntity? {
    val candidates = channels.filter { it.providerId == providerId }
    return candidates.firstOrNull { it.remoteId == remoteId }
        ?: candidates.firstOrNull { channelId != 0L && it.id == channelId }
        ?: tvgId?.takeIf { it.isNotBlank() }?.let { id -> candidates.filter { it.tvgId == id }.singleOrNull() }
        ?: name.takeIf { it.isNotBlank() }?.let { n -> candidates.filter { it.name.equals(n, ignoreCase = true) }.singleOrNull() }
}

data class MatchedLiveGame(val game: Game, val onTv: OnTv, val isEpgProgramMatch: Boolean, val manuallyAssigned: Boolean = false, val languages: Set<String> = emptySet())

data class LiveSportsSnapshot(val loaded: Boolean = false, val matches: List<MatchedLiveGame> = emptyList())

/** Shares SportsHub's channel lookup with Live TV without starting a background polling loop. */
class LiveSportsMatchService(
    private val sports: SportsRepository,
    private val search: SearchRepository,
    private val providers: org.imdtv.iptvtv.data.repo.ProviderRepository,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val scope: CoroutineScope,
) {
    private data class Playlist(val id: Long, val strip: List<String>)
    private data class SearchContext(
        val playlists: List<Playlist>,
        val requestStrip: List<String>,
        val matchTvLanguage: Boolean,
        val language: String,
        val languageRevision: Long,
        val epgOffsetMin: Int,
        val epgOffsetSeconds: Int,
        val generation: Long,
        val sportsEventChannelsJson: String,
    )
    private data class LookupKey(val gameId: String, val context: SearchContext)
    private data class TvCache(val loadedAt: Long, val matches: List<MatchedChannel>)
    private data class PlaylistLookup(
        val context: SearchRepository.SportsContext,
        val guide: Map<SearchRepository.SportsQuery, List<GuideHit>>,
    )
    private data class RefreshLookup(
        val now: Long,
        val playlists: Map<Long, PlaylistLookup>,
        val picked: Map<String, PickedEventChannel>,
        val ranks: MutableMap<Long, ChannelRank> = HashMap(),
        val fallbackChannels: MutableMap<Long, List<ChannelEntity>> = HashMap(),
    )
    private data class ChannelRank(val preferred: Boolean, val unknown: Boolean, val place: Int)
    private val tvCache = HashMap<LookupKey, TvCache>()
    private val inFlight = HashMap<LookupKey, Deferred<List<MatchedChannel>>>()
    private val cacheLock = Any()
    private val pauseLock = Any()
    private var manualSearchUsers = 0
    private val manualSearchPaused = MutableStateFlow(false)

    /** Balanced by each manual picker's lifetime; shared searches are never cancelled. */
    fun setManualSearchPaused(paused: Boolean) = synchronized(pauseLock) {
        manualSearchUsers = if (paused) manualSearchUsers + 1 else (manualSearchUsers - 1).coerceAtLeast(0)
        manualSearchPaused.value = manualSearchUsers > 0
    }

    private suspend fun awaitAutomaticSearch() {
        manualSearchPaused.first { !it }
    }
    private var generation = 0L
    private val refreshMutex = Mutex()
    private var refreshedContext: SearchContext? = null
    private var refreshedAt = 0L
    private val _switcherMatches = MutableStateFlow(LiveSportsSnapshot())
    val switcherMatches: StateFlow<LiveSportsSnapshot> = combine(
        _switcherMatches, settings.settings, org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage,
    ) { snapshot, preferences, language ->
        snapshot.copy(matches = snapshot.matches.sortedBy {
            when { it.manuallyAssigned -> 0; language in it.languages -> 1; else -> 2 }
        }.map { if (preferences.spoilerFree) it.copy(game = it.game.spoilerFree()) else it })
    }.stateIn(scope, SharingStarted.Eagerly, LiveSportsSnapshot())
    private val _liveMatches = MutableStateFlow(LiveSportsSnapshot())
    val liveMatches: StateFlow<LiveSportsSnapshot> = combine(_liveMatches, settings.settings) { snapshot, preferences ->
        if (preferences.spoilerFree) snapshot.copy(matches = snapshot.matches.map { it.copy(game = it.game.spoilerFree()) })
        else snapshot
    }.stateIn(scope, SharingStarted.Eagerly, LiveSportsSnapshot())

    init {
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(
            // Import batches write programme; epg_source publishes the completed generation.
            arrayOf("epg_link", "epg_source", "channel", "provider", "category"),
        ) {
            override fun onInvalidated(tables: Set<String>) = invalidate()
        })
        scope.launch { providers.activeProviderId.drop(1).collect { invalidate() } }
        scope.launch {
            settings.settings.map { Triple(it.sportsEventChannelsJson, it.epgTimeOffsetMinutes, it.epgTimeOffsetSeconds) }
                .distinctUntilChanged().drop(1).collect { invalidate() }
        }
    }

    /** Reads completed current-generation matches without starting or awaiting a search. */
    fun cachedMatchChannels(gameId: String): Set<Pair<Long, String>> = synchronized(cacheLock) {
        val now = System.currentTimeMillis()
        tvCache.entries.filter { (key, value) ->
            key.gameId == gameId && key.context.generation == generation &&
                key.context.language == org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage.value && now - value.loadedAt < CACHE_MS
        }.flatMap { it.value.matches }.map { it.onTv.ch.providerId to it.onTv.ch.remoteId }.toSet()
    }

    fun invalidate() = synchronized(cacheLock) {
        generation++
        tvCache.clear()
        refreshedContext = null
        _liveMatches.value = LiveSportsSnapshot()
        _switcherMatches.value = LiveSportsSnapshot()
    }

    private suspend fun searchContext(strip: List<String>, preferences: AppSettings): SearchContext {
        val languageRevision = org.imdtv.iptvtv.ui.AppLanguage.changes.value
        val language = org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage.value
        val version = synchronized(cacheLock) { generation }
        val active = providers.activeProviderId.first()
        val playlists = db.providerDao().all().filter { it.enabled && !it.type.mediaServer && it.loads(Kind.LIVE) }
            .sortedWith(compareBy({ it.id != active }, { it.name }, { it.id }))
            .map { Playlist(it.id, if (it.id == active) strip.toList() else channelStrip(it.nameStrip, preferences.removeNameSymbols)) }
        return SearchContext(playlists, strip.toList(), preferences.matchTvLanguage, language, languageRevision, preferences.epgTimeOffsetMinutes, preferences.epgTimeOffsetSeconds, version, preferences.sportsEventChannelsJson)
    }

    private data class MatchedChannel(
        val onTv: OnTv, val isEpgProgramMatch: Boolean,
        val strength: Int = 0, val preferred: Boolean = false, val place: Int = 2,
        val languages: Set<String> = emptySet(), val manuallyAssigned: Boolean = false,
    )

    suspend fun onTv(game: Game, strip: List<String>): OnTv? =
        whereToWatch(game, strip).firstOrNull()

    suspend fun whereToWatch(game: Game, strip: List<String>): List<OnTv> {
        awaitAutomaticSearch()
        if (over(game) && game.id !in parsePickedEventChannels(settings.settings.first().sportsEventChannelsJson)) return emptyList()
        return whereToWatchDetailed(game, searchContext(strip, settings.settings.first())).map { it.onTv }
    }

    suspend fun whereToWatchBatch(games: List<Game>, strip: List<String>): Map<String, List<OnTv>> {
        awaitAutomaticSearch()
        val context = searchContext(strip, settings.settings.first())
        val loaded = refreshLookup(games, context, System.currentTimeMillis())
        val result = games.associate { game ->
            game.id to if (over(game) && game.id !in loaded.picked) emptyList()
                else whereToWatchDetailed(game, context, loaded).map { it.onTv }
        }
        currentCoroutineContext().ensureActive()
        return if (isCurrent(context)) result else whereToWatchBatch(games, strip)
    }

    private fun isCurrent(context: SearchContext): Boolean = synchronized(cacheLock) {
        generation == context.generation &&
            context.language == org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage.value &&
            context.languageRevision == org.imdtv.iptvtv.ui.AppLanguage.changes.value
    }

    /** Local-only selection; independent of automatic matching and its pause gate. */
    suspend fun pickedOnTv(game: Game, selection: PickedEventChannel?): OnTv? {
        selection ?: return null
        val provider = db.providerDao().get(selection.providerId) ?: return null
        if (!provider.enabled || provider.type.mediaServer || !provider.loads(Kind.LIVE)) return null
        db.channelDao().visibleEventChannel(selection.providerId, selection.remoteId)?.let { channel ->
            return OnTv(channel, GuideProgramme(channel.name, null, null, game.start, usualEnd(game)))
        }
        // A reimport can change the remote identity; retain the existing ID/TVG/name fallbacks.
        val visibleCategories = db.categoryDao().all(selection.providerId, Kind.LIVE)
            .filter { !it.hidden }.map { it.id }.toSet()
        val channels = db.channelDao().byProvider(selection.providerId)
            .filter { !it.hidden && it.mergedInto == null && it.categoryId in visibleCategories }
        val channel = selection.resolve(channels) ?: return null
        return OnTv(channel, GuideProgramme(channel.name, null, null, game.start, usualEnd(game)))
    }

    private suspend fun whereToWatchDetailed(game: Game, context: SearchContext, refresh: RefreshLookup? = null): List<MatchedChannel> {
        currentCoroutineContext().ensureActive()
        val key = LookupKey(game.id, context)
        val now = System.currentTimeMillis()
        val pending = synchronized(cacheLock) {
            tvCache[key]?.takeIf { now - it.loadedAt < CACHE_MS && isCurrent(context) }?.let { return it.matches }
            inFlight[key] ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    awaitAutomaticSearch()
                    val loaded = refresh ?: refreshLookup(listOf(game), context, now)
                    val picked = loaded.picked[game.id]?.let { selection ->
                        if (context.playlists.none { it.id == selection.providerId }) null
                        else {
                            selection.resolve(loaded.playlists.getValue(selection.providerId).context.channels.values.toList())
                        }
                    }?.let { channel ->
                        val programme = searchOrEmpty {
                            listOfNotNull(search.sportsProgramme(loaded.playlists.getValue(channel.providerId).context, channel, now))
                        }.firstOrNull() ?: GuideProgramme(channel.name, null, null, game.start, usualEnd(game))
                        MatchedChannel(OnTv(channel, programme), false, manuallyAssigned = true)
                    }
                    val automatic = if (over(game)) emptyList() else context.playlists.flatMap { playlist ->
                        lookup(game, loaded.playlists.getValue(playlist.id), loaded, context, loaded.now)
                    }
                    awaitAutomaticSearch()
                    val playlistOrder = context.playlists.withIndex().associate { it.value.id to it.index }
                    val ranked = automatic.sortedWith(compareBy<MatchedChannel>(
                        { it.strength }, { it.onTv.p.start > loaded.now }, { !it.preferred },
                        { it.place }, { playlistOrder[it.onTv.ch.providerId] }, { it.onTv.p.start },
                    ))
                    val found = (listOfNotNull(picked) + ranked).distinctBy { it.onTv.ch.providerId to it.onTv.ch.remoteId }
                    synchronized(cacheLock) {
                        if (isCurrent(context)) {
                            tvCache.entries.removeAll { now - it.value.loadedAt >= CACHE_MS }
                            tvCache[key] = TvCache(now, found)
                        }
                    }
                    found
                } finally {
                    synchronized(cacheLock) { inFlight.remove(key) }
                }
            }.also { inFlight[key] = it }
        }
        val result = pending.await()
        currentCoroutineContext().ensureActive()
        val current = isCurrent(context)
        // A shared search can outlive the language context of its caller.
        return if (current) result else whereToWatchDetailed(game,
            searchContext(context.requestStrip, settings.settings.first()))
    }

    /**
     * Refreshes only when requested by an open Guide/OSD, at most once per fifteen minutes.
     * SportsHub and Live TV share the same per-game lookup cache.
     */
    suspend fun refreshLiveMatchesIfStale(strip: List<String>) {
        awaitAutomaticSearch()
        refreshMutex.withLock {
            awaitAutomaticSearch()
            val preferences = settings.settings.first()
            val context = searchContext(strip, preferences)
            synchronized(cacheLock) {
                if (refreshedContext == context && System.currentTimeMillis() - refreshedAt < CACHE_MS) return
            }
            val active = activeSports(preferences.sports).toSet()
            val leagues = LEAGUES.filter { it.sport in active && it.fetchDaily(preferences.sportsLeagues) }
            val fetched = sports.day(leagues, LocalDate.now())
                ?: throw IllegalStateException("Live sports results are unavailable")
            val now = System.currentTimeMillis()
            val games = fetched.value.filter { it.state == GameState.IN && it.schedule == null }.distinctBy { it.id }
            val loaded = refreshLookup(games, context, now)
            val found = buildList {
                for (game in games) {
                    for (match in whereToWatchDetailed(game, context.copy(matchTvLanguage = false), loaded)) {
                        add(MatchedLiveGame(game, match.onTv, match.isEpgProgramMatch, match.manuallyAssigned, match.languages))
                    }
                }
            }
            awaitAutomaticSearch()
            synchronized(cacheLock) {
                if (isCurrent(context)) {
                    _switcherMatches.value = LiveSportsSnapshot(loaded = true, matches = found)
                    _liveMatches.value = LiveSportsSnapshot(loaded = true, matches = found.filter {
                        !context.matchTvLanguage || it.manuallyAssigned || it.languages.isEmpty() || context.language in it.languages
                    })
                    refreshedContext = context
                    refreshedAt = now
                }
            }
        }
    }

    private fun over(game: Game) = game.state == GameState.POST &&
        System.currentTimeMillis() > org.imdtv.iptvtv.data.sports.usualEnd(game) + 3_600_000L

    private inline fun <T> searchOrEmpty(block: () -> List<T>): List<T> =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

    private fun queries(game: Game): Collection<String> {
        val regional = org.imdtv.iptvtv.data.sports.regionalTvNames(game.league)
        return when {
            game.schedule != null -> listOf(game.schedule.title)
            game.race != null && game.league.sdbWords != null -> game.league.sdbWords!!.toSet()
            game.isF1 && game.race != null -> listOf("formula 1", "f1", "grand prix")
            else -> teamNames(game.home, regional, game.league.sport == org.imdtv.iptvtv.data.sports.Sport.BASKETBALL)
        }
    }

    private fun guideQuery(game: Game, query: String, now: Long): SearchRepository.SportsQuery {
        val at = maxOf(now, game.start)
        return SearchRepository.SportsQuery(query, at, at + 10 * 60_000,
            sports = org.imdtv.iptvtv.data.sports.regionalTvNames(game.league))
    }

    private suspend fun refreshLookup(games: List<Game>, context: SearchContext, now: Long): RefreshLookup {
        val requests = games.filterNot { over(it) }.flatMap { game -> queries(game).map { guideQuery(game, it, now) } }.distinct()
        val playlists = context.playlists.associate { playlist ->
            awaitAutomaticSearch()
            val metadata = search.sportsContext(playlist.id, playlist.strip, context.epgOffsetMin, context.epgOffsetSeconds)
            awaitAutomaticSearch()
            val guide = searchOrEmpty { listOf(search.sportsGuide(metadata, requests)) }.firstOrNull().orEmpty()
            playlist.id to PlaylistLookup(metadata, guide)
        }
        return RefreshLookup(now, playlists, parsePickedEventChannels(context.sportsEventChannelsJson))
    }

    private suspend fun lookup(
        game: Game, playlist: PlaylistLookup, refresh: RefreshLookup, context: SearchContext, now: Long,
    ): List<MatchedChannel> {
        awaitAutomaticSearch()
        val at = maxOf(now, game.start)
        val hits = LinkedHashMap<Long, Pair<GuideHit, Int>>()
        val syntheticChannels = HashSet<Long>()
        val regional = org.imdtv.iptvtv.data.sports.regionalTvNames(game.league)
        val race = game.race?.takeIf { game.isF1 }
        val sdb = game.league.sdbWords?.takeIf { game.race != null }
        val names = queries(game)
        fun strength(text: String) = when {
            game.schedule != null -> scheduleMatch(text, game)
            sdb != null -> sdbMatch(text, game)
            race != null -> raceMatch(text, race)
            else -> gameMatch(text, game.home, game.away, regional, game.league.sport == org.imdtv.iptvtv.data.sports.Sport.BASKETBALL)
        }
        for (query in names) {
            awaitAutomaticSearch()
            playlist.guide[guideQuery(game, query, now)].orEmpty()
                .filter { it.p.start <= at + 10 * 60_000 && it.p.stop > at }
                .also { on ->
                    android.util.Log.i(
                        "SportsHub",
                        "${game.home.name} v ${game.away.name} \"$query\": ${on.size} on at kick-off; " +
                            on.take(8).joinToString(" / ") { "${it.ch.name}: ${it.p.title} — ${it.p.desc.orEmpty().take(80)}" },
                    )
                }
                .forEach { hit ->
                    val match = strength(hit.p.title + " " + hit.p.desc.orEmpty()) ?: return@forEach
                    if (hits[hit.ch.id].let { it == null || match < it.second }) hits[hit.ch.id] = hit to match
                }
        }
        val sameName = HashMap<String, List<ChannelEntity>>()
        for ((hit, match) in hits.values.toList()) {
            awaitAutomaticSearch()
            val key = org.imdtv.iptvtv.data.logos.logoKey(hit.ch.name)?.key ?: continue
            sameName.getOrPut(key) {
                searchOrEmpty {
                    search.sportsChannels(playlist.context, key.replace('-', ' '), sports = false)
                }
            }
                .filter {
                    !hits.containsKey(it.id) &&
                        org.imdtv.iptvtv.data.logos.logoKey(it.name)?.key == key &&
                        sameCountry(
                            org.imdtv.iptvtv.data.catalogue.detectCountry(it.name),
                            org.imdtv.iptvtv.data.catalogue.detectCountry(hit.ch.name),
                        )
                }
                .forEach { hits[it.id] = GuideHit(it, hit.p) to match }
        }
        for (query in names) {
            awaitAutomaticSearch()
            searchOrEmpty {
                search.sportsChannels(playlist.context, query, sports = regional)
            }
                .filter { !hits.containsKey(it.id) }
                .forEach { channel ->
                    val match = strength(channel.name) ?: return@forEach
                    hits[channel.id] = GuideHit(
                        channel,
                        GuideProgramme(channel.name, null, null, game.start, game.start + 3 * 3_600_000L),
                    ) to match
                    syntheticChannels += channel.id
                }
        }
        val lang = org.imdtv.iptvtv.data.catalogue.tvLanguage()
        val home = java.util.Locale.getDefault().country
        fun rank(channel: ChannelEntity): ChannelRank = refresh.ranks.getOrPut(channel.id) {
            val category = playlist.context.categoryNames[channel.categoryId].orEmpty()
            val languages = sportsTvDetectedLanguages(channel.name, category)
            val country = org.imdtv.iptvtv.data.catalogue.detectCountry(channel.name)
                ?: org.imdtv.iptvtv.data.catalogue.detectCountry(category)
            val place = when {
                country != null && country == home -> 0
                org.imdtv.iptvtv.data.catalogue.languageOf(country) == lang -> 1
                else -> 2
            }
            ChannelRank(context.language in languages, languages.isEmpty(), place)
        }
        return hits.values.mapNotNull { (hit, match) ->
            val rank = rank(hit.ch)
            if (context.matchTvLanguage && !rank.preferred && !rank.unknown) null
            else MatchedChannel(OnTv(hit.ch, hit.p), hit.ch.id !in syntheticChannels,
                match, rank.preferred, rank.place,
                sportsTvDetectedLanguages(hit.ch.name, playlist.context.categoryNames[hit.ch.categoryId].orEmpty()))
        }
    }

    private companion object {
        const val CACHE_MS = 15 * 60_000L
    }
}
