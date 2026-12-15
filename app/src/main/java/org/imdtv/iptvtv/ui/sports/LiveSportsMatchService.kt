package org.imdtv.iptvtv.ui.sports

import androidx.room.InvalidationTracker
import kotlinx.coroutines.CancellationException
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
import org.imdtv.iptvtv.data.sports.gameMatch
import org.imdtv.iptvtv.data.sports.sdbMatch
import org.imdtv.iptvtv.data.sports.raceMatch
import org.imdtv.iptvtv.data.sports.teamNames
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.GuideRepository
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
    runCatching { pickedChannelsJson.decodeFromString<Map<String, PickedEventChannel>>(raw) }.getOrDefault(emptyMap())

fun encodePickedEventChannels(channels: Map<String, PickedEventChannel>): String =
    runCatching { pickedChannelsJson.encodeToString(channels) }.getOrDefault("{}")

/** Stable playlist identity first; every fallback stays within that playlist. */
internal fun PickedEventChannel.resolve(channels: List<ChannelEntity>): ChannelEntity? {
    val candidates = channels.filter { it.providerId == providerId }
    return candidates.firstOrNull { it.remoteId == remoteId }
        ?: candidates.firstOrNull { channelId != 0L && it.id == channelId }
        ?: tvgId?.takeIf { it.isNotBlank() }?.let { id -> candidates.filter { it.tvgId == id }.singleOrNull() }
        ?: name.takeIf { it.isNotBlank() }?.let { n -> candidates.filter { it.name.equals(n, ignoreCase = true) }.singleOrNull() }
}

data class MatchedLiveGame(val game: Game, val onTv: OnTv, val isEpgProgramMatch: Boolean)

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
        val matchTvLanguage: Boolean,
        val epgOffsetMin: Int,
        val generation: Long,
        val sportsEventChannelsJson: String,
    )
    private data class LookupKey(val gameId: String, val context: SearchContext)
    private data class TvCache(val loadedAt: Long, val matches: List<MatchedChannel>)
    private val tvCache = HashMap<LookupKey, TvCache>()
    private val inFlight = HashMap<LookupKey, Deferred<List<MatchedChannel>>>()
    private val cacheLock = Any()
    private var generation = 0L
    private val refreshMutex = Mutex()
    private var refreshedContext: SearchContext? = null
    private var refreshedAt = 0L
    private val _liveMatches = MutableStateFlow(LiveSportsSnapshot())
    val liveMatches: StateFlow<LiveSportsSnapshot> = combine(_liveMatches, settings.settings) { snapshot, preferences ->
        if (preferences.spoilerFree) snapshot.copy(matches = snapshot.matches.map { it.copy(game = it.game.spoilerFree()) })
        else snapshot
    }.stateIn(scope, SharingStarted.Eagerly, LiveSportsSnapshot())

    init {
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(
            arrayOf("programme", "epg_link", "epg_source", "channel", "provider", "category"),
        ) {
            override fun onInvalidated(tables: Set<String>) = invalidate()
        })
        scope.launch { providers.activeProviderId.drop(1).collect { invalidate() } }
        scope.launch {
            settings.settings.map { it.sportsEventChannelsJson }.distinctUntilChanged().drop(1).collect { invalidate() }
        }
    }

    fun invalidate() = synchronized(cacheLock) {
        generation++
        tvCache.clear()
        refreshedContext = null
        _liveMatches.value = LiveSportsSnapshot()
    }

    private suspend fun searchContext(strip: List<String>, preferences: AppSettings): SearchContext {
        val version = synchronized(cacheLock) { generation }
        val active = providers.activeProviderId.first()
        val playlists = db.providerDao().all().filter { it.enabled && !it.type.mediaServer && it.loads(Kind.LIVE) }
            .sortedWith(compareBy({ it.id != active }, { it.name }, { it.id }))
            .map { Playlist(it.id, if (it.id == active) strip.toList() else channelStrip(it.nameStrip, preferences.removeNameSymbols)) }
        return SearchContext(playlists, preferences.matchTvLanguage, preferences.epgTimeOffsetMinutes, version, preferences.sportsEventChannelsJson)
    }

    private data class MatchedChannel(val onTv: OnTv, val isEpgProgramMatch: Boolean)

    suspend fun onTv(game: Game, strip: List<String>): OnTv? =
        whereToWatch(game, strip).firstOrNull()

    suspend fun whereToWatch(game: Game, strip: List<String>): List<OnTv> {
        if (over(game) && game.id !in parsePickedEventChannels(settings.settings.first().sportsEventChannelsJson)) return emptyList()
        return whereToWatchDetailed(game, searchContext(strip, settings.settings.first())).map { it.onTv }
    }

    private suspend fun whereToWatchDetailed(game: Game, context: SearchContext): List<MatchedChannel> {
        val key = LookupKey(game.id, context)
        val now = System.currentTimeMillis()
        val pending = synchronized(cacheLock) {
            tvCache[key]?.takeIf { now - it.loadedAt < CACHE_MS }?.let { return it.matches }
            inFlight[key] ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    val picked = parsePickedEventChannels(context.sportsEventChannelsJson)[game.id]?.let { selection ->
                        if (context.playlists.none { it.id == selection.providerId }) null
                        else selection.resolve(db.channelDao().byProvider(selection.providerId))
                    }?.let { channel ->
                        val programme = searchOrEmpty {
                            GuideRepository(db).programmes(channel.providerId, listOf(channel), now, now + 1,
                                context.epgOffsetMin)[channel.id].orEmpty()
                        }.firstOrNull() ?: GuideProgramme(channel.name, null, null, game.start, usualEnd(game))
                        MatchedChannel(OnTv(channel, programme), false)
                    }
                    val automatic = if (over(game)) emptyList() else context.playlists.flatMap { playlist ->
                        lookup(game, playlist.id, playlist.strip, context, now)
                    }
                    val found = (listOfNotNull(picked) + automatic).distinctBy { it.onTv.ch.providerId to it.onTv.ch.remoteId }
                    synchronized(cacheLock) {
                        if (generation == context.generation) {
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
        return pending.await()
    }

    /**
     * Refreshes only when requested by an open Guide/OSD, at most once per five minutes.
     * SportsHub and Live TV share the same per-game lookup cache.
     */
    suspend fun refreshLiveMatchesIfStale(strip: List<String>) {
        refreshMutex.withLock {
            val preferences = settings.settings.first()
            val context = searchContext(strip, preferences)
            synchronized(cacheLock) {
                if (refreshedContext == context && System.currentTimeMillis() - refreshedAt < CACHE_MS) return
            }
            val active = activeSports(preferences.sports).toSet()
            val leagues = LEAGUES.filter { it.sport in active && (!it.optIn || it.id in preferences.sportsLeagues) }
            val fetched = sports.day(leagues, LocalDate.now())
                ?: throw IllegalStateException("Live sports results are unavailable")
            val now = System.currentTimeMillis()
            val games = fetched.value.filter { it.state == GameState.IN }.distinctBy { it.id }
            val found = buildList {
                for (game in games) {
                    for (match in whereToWatchDetailed(game, context)) {
                        add(MatchedLiveGame(game, match.onTv, match.isEpgProgramMatch))
                    }
                }
            }
            synchronized(cacheLock) {
                if (generation == context.generation) {
                    _liveMatches.value = LiveSportsSnapshot(loaded = true, matches = found)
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

    private suspend fun lookup(
        game: Game, providerId: Long, strip: List<String>, context: SearchContext, now: Long,
    ): List<MatchedChannel> {
        val at = maxOf(now, game.start)
        val hits = LinkedHashMap<Long, Pair<GuideHit, Int>>()
        val syntheticChannels = HashSet<Long>()
        val regional = org.imdtv.iptvtv.data.sports.regionalTvNames(game.league)
        val race = game.race
        val sdb = game.league.sdbWords?.takeIf { race != null }
        val names = when {
            sdb != null -> sdb.toSet()
            race != null -> listOf("formula 1", "f1", "grand prix")
            else -> teamNames(game.home, regional, game.league.sport == org.imdtv.iptvtv.data.sports.Sport.BASKETBALL)
        }
        fun strength(text: String) = when {
            sdb != null -> sdbMatch(text, game)
            race != null -> raceMatch(text, race)
            else -> gameMatch(text, game.home, game.away, regional, game.league.sport == org.imdtv.iptvtv.data.sports.Sport.BASKETBALL)
        }
        for (query in names) {
            searchOrEmpty {
                search.guide(providerId, strip, query, at, cap = 300, inDesc = true,
                    startsBy = at + 10 * 60_000, sports = regional, globalOffsetMinutes = context.epgOffsetMin)
            }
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
            val key = org.imdtv.iptvtv.data.logos.logoKey(hit.ch.name)?.key ?: continue
            sameName.getOrPut(key) {
                searchOrEmpty {
                    search.universal(providerId, strip, key.replace('-', ' '), cap = 100, vod = { emptyList() }).channels.items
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
            searchOrEmpty {
                search.universal(providerId, strip, query, cap = 100, vod = { emptyList() }, sports = regional).channels.items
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
        val categoryNames = HashMap<Long, String?>()
        suspend fun place(channel: ChannelEntity): Int {
            val category = channel.categoryId?.let { id ->
                if (categoryNames.containsKey(id)) categoryNames[id]
                else db.categoryDao().get(id)?.name.also { categoryNames[id] = it }
            }
            val country = org.imdtv.iptvtv.data.catalogue.detectCountry(channel.name)
                ?: category?.let { org.imdtv.iptvtv.data.catalogue.detectCountry(it) }
            return when {
                country != null && country == home -> 0
                org.imdtv.iptvtv.data.catalogue.languageOf(country) == lang -> 1
                else -> 2
            }
        }
        return hits.values
            .filter { (hit, _) ->
                !context.matchTvLanguage || org.imdtv.iptvtv.data.catalogue.matchesLanguage(
                    org.imdtv.iptvtv.data.catalogue.detectCountry(hit.ch.name), lang,
                )
            }
            .map { (hit, match) -> Triple(hit, match, place(hit.ch)) }
            .sortedWith(compareBy({ it.second }, { it.first.p.start > now }, { it.third }, { it.first.p.start }))
            .also { ranked ->
                android.util.Log.i(
                    "SportsHub",
                    "${game.home.name} v ${game.away.name}: " +
                        ranked.joinToString { "${it.first.ch.name} (match ${it.second}, place ${it.third})" }
                            .ifEmpty { "no channel" },
                )
            }
            .map { (hit, _, _) ->
                MatchedChannel(OnTv(hit.ch, hit.p), hit.ch.id !in syntheticChannels)
            }
    }

    private companion object {
        const val CACHE_MS = 5 * 60_000L
    }
}
