package org.imdtv.iptvtv.ui.sports

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.search.GuideHit
import org.imdtv.iptvtv.data.search.SearchRepository
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.SportsRepository
import org.imdtv.iptvtv.data.sports.activeSports
import org.imdtv.iptvtv.data.sports.gameMatch
import org.imdtv.iptvtv.data.sports.sdbMatch
import org.imdtv.iptvtv.data.sports.raceMatch
import org.imdtv.iptvtv.data.sports.teamNames
import java.time.LocalDate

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
    private data class TvCache(val loadedAt: Long, val version: Long, val globalOffsetMinutes: Int, val matches: List<MatchedChannel>)
    private val tvCache = HashMap<String, TvCache>()
    private val categoryNames = HashMap<Long, String?>()
    private val inFlight = HashMap<String, Deferred<List<MatchedChannel>>>()
    private val cacheMutex = Mutex()
    private val inFlightMutex = Mutex()
    private val refreshMutex = Mutex()
    @Volatile
    private var refreshedAt = 0L
    private val _liveMatches = MutableStateFlow(LiveSportsSnapshot())
    val liveMatches: StateFlow<LiveSportsSnapshot> = _liveMatches.asStateFlow()

    private data class MatchedChannel(val onTv: OnTv, val isEpgProgramMatch: Boolean)

    suspend fun onTv(game: Game, strip: List<String>): OnTv? =
        whereToWatch(game, strip).firstOrNull()

    suspend fun whereToWatch(game: Game, strip: List<String>): List<OnTv> =
        whereToWatchDetailed(game, strip).map { it.onTv }

    private suspend fun whereToWatchDetailed(game: Game, strip: List<String>): List<MatchedChannel> {
        if (over(game)) return emptyList()
        val pending = inFlightMutex.withLock {
            inFlight[game.id] ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    lookup(game, strip)
                } finally {
                    inFlightMutex.withLock { inFlight.remove(game.id) }
                }
            }.also { inFlight[game.id] = it }
        }
        return pending.await()
    }

    /**
     * Refreshes only when requested by an open Guide/OSD, at most once per five minutes.
     * SportsHub and Live TV share the same per-game lookup cache.
     */
    suspend fun refreshLiveMatchesIfStale(strip: List<String>) {
        if (System.currentTimeMillis() - refreshedAt < CACHE_MS) return
        refreshMutex.withLock {
            if (System.currentTimeMillis() - refreshedAt < CACHE_MS) return
            val preferences = settings.settings.first()
            val active = activeSports(preferences.sports).toSet()
            val leagues = LEAGUES.filter { it.sport in active && (!it.optIn || it.id in preferences.sportsLeagues) }
            val fetched = sports.day(leagues, LocalDate.now())
                ?: throw IllegalStateException("Live sports results are unavailable")
            val now = System.currentTimeMillis()
            val games = fetched.value.filter { it.state == GameState.IN }.distinctBy { it.id }
            val found = buildList {
                for (game in games) {
                    for (match in whereToWatchDetailed(game, strip)) {
                        add(MatchedLiveGame(game, match.onTv, match.isEpgProgramMatch))
                    }
                }
            }
            _liveMatches.value = LiveSportsSnapshot(loaded = true, matches = found)
            refreshedAt = now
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

    private suspend fun lookup(game: Game, strip: List<String>): List<MatchedChannel> {
        val now = System.currentTimeMillis()
        val globalOffset = settings.settings.first().epgTimeOffsetMinutes
        val version = search.writesTo("category")
        cacheMutex.withLock {
            tvCache[game.id]?.takeIf {
                now - it.loadedAt < CACHE_MS && it.version == version && it.globalOffsetMinutes == globalOffset
            }?.matches
        }?.let { return it }
        val providerId = providers.activeProviderId.first() ?: return emptyList()
        val at = maxOf(now, game.start)
        val hits = LinkedHashMap<Long, Pair<GuideHit, Int>>()
        val syntheticChannels = HashSet<Long>()
        val regional = org.imdtv.iptvtv.data.sports.regionalTvNames(game.league)
        val race = game.race
        val sdb = game.league.sdbWords?.takeIf { race != null }
        val names = when {
            sdb != null -> sdb.toSet()
            race != null -> listOf("formula 1", "f1", "grand prix")
            else -> teamNames(game.home, regional)
        }
        fun strength(text: String) = when {
            sdb != null -> sdbMatch(text, game)
            race != null -> raceMatch(text, race)
            else -> gameMatch(text, game.home, game.away, regional)
        }
        for (query in names) {
            searchOrEmpty {
                search.guide(providerId, strip, query, at, cap = 300, inDesc = true,
                    startsBy = at + 10 * 60_000, sports = regional, globalOffsetMinutes = globalOffset)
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
        suspend fun place(channel: ChannelEntity): Int {
            val category = channel.categoryId?.let { id ->
                val cached = synchronized(categoryNames) {
                    if (categoryNames.containsKey(id)) true to categoryNames[id] else false to null
                }
                if (cached.first) cached.second
                else db.categoryDao().get(id)?.name.also { name ->
                    synchronized(categoryNames) { categoryNames[id] = name }
                }
            }
            val country = org.imdtv.iptvtv.data.catalogue.detectCountry(channel.name)
                ?: category?.let { org.imdtv.iptvtv.data.catalogue.detectCountry(it) }
            return when {
                country != null && country == home -> 0
                org.imdtv.iptvtv.data.catalogue.languageOf(country) == lang -> 1
                else -> 2
            }
        }
        val keepLanguage = settings.settings.first().matchTvLanguage
        val found = hits.values
            .filter { (hit, _) ->
                !keepLanguage || org.imdtv.iptvtv.data.catalogue.matchesLanguage(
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
        cacheMutex.withLock { tvCache[game.id] = TvCache(now, version, globalOffset, found) }
        return found
    }

    private companion object {
        const val CACHE_MS = 5 * 60_000L
    }
}
