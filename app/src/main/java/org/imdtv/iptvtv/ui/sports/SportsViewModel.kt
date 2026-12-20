package org.imdtv.iptvtv.ui.sports

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import org.imdtv.iptvtv.data.catalogue.channelStrip
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.sports.Fetched
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.GameState
import org.imdtv.iptvtv.data.sports.LEAGUES
import org.imdtv.iptvtv.data.sports.League
import org.imdtv.iptvtv.data.sports.Match
import org.imdtv.iptvtv.data.sports.Side
import org.imdtv.iptvtv.data.sports.Sport
import org.imdtv.iptvtv.data.sports.Table
import org.imdtv.iptvtv.data.sports.favouritesFirst
import org.imdtv.iptvtv.data.sports.fetchDaily
import java.time.LocalDate

data class SportsRowContext(val key: String, val games: List<Game>, val selectedId: String)

enum class SportsPage { GAMES, TEAMS, LEAGUES, STANDINGS, SETTINGS }

data class PickableChannel(val channel: ChannelEntity, val categoryName: String, val providerName: String)

private val sportsChannelKeywords = listOf(
    "sport", "arena", "dazn", "eurosport", "bein", "espn", "viaplay", "sky sport",
    "tnt sports", "bt sport", "sportklub", "max sport", "polsat sport", "nova sport",
    "telekom sport", "fussball", "fußball", "football", "soccer", "basketball", "nba",
    "tennis", "f1", "formula", "motogp", "ufc", "boxing", "hockey", "nhl", "nfl", "handball",
)

internal fun isSportsCategoryOrChannel(categoryName: String, channelName: String): Boolean =
    sportsChannelKeywords.any { categoryName.contains(it, ignoreCase = true) || channelName.contains(it, ignoreCase = true) }

/** Where a game is on: the channel and the programme that names both teams. */
data class OnTv(val ch: ChannelEntity, val p: GuideProgramme) { fun liveAt(t: Long) = p.start <= t && t < p.stop }

/** Two copies of a channel name can be the same channel unless both name a country and they differ ("VIP:" names none). */
internal fun sameCountry(a: String?, b: String?) = a == null || b == null || a == b

/** The preview pane: a game, and the channel playing it (null = the score card). */
data class Pane(val game: Game, val tv: OnTv?, val looked: Boolean, val resolving: Boolean = !looked)

const val REMIND_BEFORE_GAME = 5 * 60_000L

/** A game worth a reminder: still to start, at a known time, one of [keys]' teams playing (race weekends left out: every session would remind). */
internal fun remindable(g: Game, keys: Set<String>) = g.state == GameState.PRE && g.timed && g.race == null && keys.any(g::has)

class SportsViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    val providerStrips: StateFlow<Map<Long, List<String>>> = combine(
        c.db.providerDao().observeAll(), c.settings.settings,
    ) { providers, settings ->
        providers.associate { it.id to channelStrip(it.nameStrip, settings.removeNameSymbols) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    private val sports get() = c.sports
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    // Kept here, so Back from a match page returns to the same page, day and card.
    var page = MutableStateFlow(SportsPage.GAMES)
    val dayOffset = MutableStateFlow(0)
    val homeMode = MutableStateFlow(SportsHomeMode.MY_SPORT)
    // A null filter means all enabled sports; sportsSport remains the concrete management context.
    val sportFilter = MutableStateFlow<Sport?>(null)
    val leagueFilter = MutableStateFlow<String?>(null)
    var lastFocusedGame: String? = null
    /** Set when a match page opens: on return the screen puts focus back on [lastFocusedGame]. */
    var returning = false

    /** The day's games for the sport; null before the first answer. [failed]: no answer and no cache. */
    val games = MutableStateFlow<Fetched<List<Game>>?>(null)
    val failed = MutableStateFlow(false)
    val pane = MutableStateFlow<Pane?>(null)
    /** True once the user picked a preview: auto-play then leaves the pane alone until the day or sport changes. */
    var paneManual by mutableStateOf(false)
        private set
    private var shownKey: Pair<List<String>, Int>? = null

    fun sport(s: AppSettings = settings.value): Sport =
        org.imdtv.iptvtv.data.sports.activeSports(s.sports).let { known -> known.find { it.key == s.sportsSport } ?: known.first() }

    fun leagues(s: Sport) = LEAGUES.filter { it.sport == s }

    /** Opt-in competitions contribute daily games only when followed. */
    private fun dayLeagues(s: Sport) = leagues(s).filter { it.fetchDaily(settings.value.sportsLeagues) }

    fun day(): LocalDate = LocalDate.now().plusDays(dayOffset.value.toLong())

    val dueGame = MutableStateFlow<Game?>(null)
    // shortcut: kept in memory, so a restart before kick-off reminds again; persist it if that annoys anyone.
    private val reminded = HashSet<String>()

    /** While the app is open with reminders on: today's games of followed teams, each one's popup [REMIND_BEFORE_GAME] before it starts. */
    suspend fun watchReminders() {
        while (true) {
            val keys = settings.value.sportsTeams.map { org.imdtv.iptvtv.data.sports.favouriteTeamKey(it) }.toSet()
            val sports = Sport.entries.filter { sp -> keys.any { it.startsWith(sp.key + ":") } }
            val now = System.currentTimeMillis()
            val next = (if (keys.isEmpty()) null else runCatching { this.sports.day(sports.flatMap { dayLeagues(it) }, LocalDate.now()) }.getOrNull())?.value.orEmpty()
                .filter { g -> remindable(g, keys) && g.start > now && g.id !in reminded }.sortedBy { it.start }
            next.firstOrNull { it.start - REMIND_BEFORE_GAME <= now }?.takeIf { dueGame.value == null }?.let { reminded += it.id; dueGame.value = it }
            val wait = next.firstOrNull { it.id !in reminded }?.let { it.start - REMIND_BEFORE_GAME - now } ?: (30 * 60_000L)
            delay(wait.coerceIn(30_000L, 30 * 60_000L))
        }
    }

    suspend fun warm(strip: List<String>) {
        c.providerRepository.activeProviderId.first()?.let { c.search.warm(it, strip, listOf(org.imdtv.iptvtv.data.model.Kind.LIVE)) }
    }

    fun update(change: (AppSettings) -> AppSettings) { viewModelScope.launch { c.settings.update(change) } }

    /** Includes followed rows even on days without fixtures; never changes the favorites themselves. */
    fun personalizedRowKeys(s: AppSettings = settings.value): List<String> {
        val active = (s.sportsTeams.sorted().map { "team:${org.imdtv.iptvtv.data.sports.favouriteTeamKey(it)}" } +
            LEAGUES.filter { it.id in s.sportsLeagues }.map { "league:${it.id}" }).distinct()
        return s.sportsRowOrder.filter { it in active }.distinct() + active.filter { it !in s.sportsRowOrder }
    }

    fun moveSportsRow(key: String, direction: Int) = update { current ->
        val order = personalizedRowKeys(current).toMutableList()
        val from = order.indexOf(key)
        val to = from + direction
        if (from >= 0 && to in order.indices) {
            order.add(to, order.removeAt(from))
            current.copy(sportsRowOrder = order + current.sportsRowOrder.filter { it !in order })
        } else current
    }

    val tvNow = MutableStateFlow<List<SportsTvProgramme>?>(null)
    val tvNowFailed = MutableStateFlow(false)
    val tvNowLoading = MutableStateFlow(false)
    val tvGuideRevision = MutableStateFlow(0L)
    val channelRevision = MutableStateFlow(0L)
    private var pickerCacheRevision = -1L
    private var pickerCache = emptyList<PickableChannel>()
    private val pickerMutex = kotlinx.coroutines.sync.Mutex()
    private var assignmentGeneration = 0L
    private var assignmentJob: kotlinx.coroutines.Job? = null
    private val tvObserver = object : androidx.room.InvalidationTracker.Observer(
        arrayOf("provider", "category", "channel", "epg_source", "epg_link", "programme")
    ) {
        override fun onInvalidated(tables: Set<String>) {
            synchronized(this) {
                tvGuideRevision.value += 1
                if (tables.any { it.equals("provider", true) || it.equals("category", true) || it.equals("channel", true) }) channelRevision.value += 1
            }
            tvNowLoading.value = true
            tvNow.value = null
        }
    }
    val matchLanguage = org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage
    private var matchStrip: List<String> = emptyList()
    init {
        c.db.invalidationTracker.addObserver(tvObserver)
        viewModelScope.launch {
            matchLanguage.drop(1).collectLatest {
                val current = pane.value ?: return@collectLatest
                val pending = current.copy(tv = null, looked = false, resolving = true)
                pane.value = pending
                try {
                    val tv = onTv(pending.game, matchStrip)
                    if (pane.value === pending) pane.value = pending.copy(tv = tv, looked = true, resolving = false)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    android.util.Log.e("SportsViewModel", "Cannot refresh channel language", e)
                    if (pane.value === pending) pane.value = pending.copy(looked = true, resolving = false)
                }
            }
        }
    }
    override fun onCleared() {
        c.db.invalidationTracker.removeObserver(tvObserver)
        super.onCleared()
    }
    var lastFocusedTvKey: String? = null
    var tvFocusControl: String? = null
    var selectedTvKey: String? = null

    private data class TvSnapshotKey(val language: String, val revision: Long, val minutes: Int, val seconds: Int)
    private var tvSnapshotKey: TvSnapshotKey? = null
    private var tvJob: kotlinx.coroutines.Job? = null
    @Volatile private var tvGeneration = 0L

    fun startTvNow(language: String) {
        val preferences = settings.value
        val key = TvSnapshotKey(language, tvGuideRevision.value,
            preferences.epgTimeOffsetMinutes, preferences.epgTimeOffsetSeconds)
        if (tvJob?.isActive == true && tvSnapshotKey == key) return
        tvJob?.cancel()
        val generation = ++tvGeneration
        tvNowLoading.value = true
        tvNowFailed.value = false
        tvNow.value = if (tvSnapshotKey == key) tvNow.value?.filter { it.tv.liveAt(System.currentTimeMillis()) } else null
        tvSnapshotKey = key
        tvJob = viewModelScope.launch { pollTvNow(key, generation) }
    }

    fun stopTvNow() {
        ++tvGeneration
        tvJob?.cancel()
        tvJob = null
        tvNowLoading.value = false
    }

    /** Local EPG first; score caches enrich stable programme keys afterwards. */
    private suspend fun pollTvNow(key: TvSnapshotKey, generation: Long) {
        val guide = org.imdtv.iptvtv.data.repo.GuideRepository(c.db)
        while (true) {
            tvNowLoading.value = true
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val preferences = settings.value
                    val now = System.currentTimeMillis()
                    val candidates = sportsTvCandidates(allEnabledLiveChannels(), key.language)
                    val collected = mutableListOf<SportsTvProgramme>()
                    var enriched = false
                    suspend fun publish(final: Boolean = false) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        if (generation == tvGeneration && key.revision == tvGuideRevision.value) {
                            val previous = tvNow.value.orEmpty().filter { it.tv.liveAt(System.currentTimeMillis()) }
                            val fresh = collected.distinctBy { it.key }.map { entry ->
                                if (enriched) entry else entry.copy(game = previous.find { it.key == entry.key }?.game)
                            }.filter { it.tv.liveAt(System.currentTimeMillis()) }
                            val byKey = fresh.associateBy { it.key }
                            val retained = previous.mapNotNull { old -> byKey[old.key] ?: old.takeUnless { final } }
                            val retainedKeys = retained.map { it.key }.toSet()
                            tvNow.value = retained + fresh.filter { it.key !in retainedKeys }
                        }
                    }
                    suspend fun load(batch: List<PickableChannel>, matcher: SportsTvMatcher? = null): List<SportsTvProgramme> {
                        val current = batch.groupBy { it.channel.providerId }.flatMap { (provider, list) ->
                            guide.programmes(provider, list.map { it.channel }, now, now + 1,
                                key.minutes, key.seconds).entries
                        }.associate { it.key to it.value }
                        return batch.mapNotNull { channel ->
                            val programme = current[channel.channel.id]
                                ?.lastOrNull { it.start <= now && now < it.stop } ?: return@mapNotNull null
                            val game = matcher?.match(programme)
                            if (game == null && !isSportsCategoryOrChannel(channel.categoryName, channel.channel.name) &&
                                !isSportsCategoryOrChannel("", programme.title)) null
                            else SportsTvProgramme(OnTv(channel.channel, programme), game)
                        }.distinctBy { it.key }
                    }
                    for (batch in candidates.preferred.chunked(25)) {
                        collected += load(batch)
                        publish()
                    }
                    if (collected.size < 12) for (batch in candidates.fallback.chunked(25)) {
                        collected += load(batch)
                        publish()
                    }
                    // Cache clients cannot delay the first EPG results.
                    val leagues = LEAGUES.filter { it.fetchDaily(preferences.sportsLeagues, leagueFilter.value) }
                    val today = LocalDate.now()
                    val cached = listOf(today, today.minusDays(1)).flatMap { date ->
                        try { sports.day(leagues, date, cacheOnly = true)?.value.orEmpty() }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    }
                    val matcher = SportsTvMatcher((cached + games.value?.value.orEmpty()).distinctBy { it.league.id to it.id })
                    for (i in collected.indices) collected[i] = collected[i].let { it.copy(game = matcher.match(it.tv.p)) }
                    enriched = true
                    publish()
                    if (collected.size < 6) for (batch in candidates.general.chunked(25)) {
                        collected += load(batch, matcher)
                        publish()
                    }
                    publish(final = true)
                }
                if (generation == tvGeneration) tvNowFailed.value = false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == tvGeneration) tvNowFailed.value = true
            } finally {
                if (generation == tvGeneration && key.revision == tvGuideRevision.value) tvNowLoading.value = false
            }
            delay(60_000L)
        }
    }

    /** Polls while the caller (the screen's LaunchedEffect) is alive: every 60 s with a live game, else at the next kick-off or 15 min. */
    suspend fun poll(sportFilter: Sport?, offset: Int, strip: List<String>) {
        // One union request for every home row. Repository caches and provider rate limits stay shared.
        val followedSports = settings.value.sportsTeams.map { it.substringBefore(':') }.toSet()
        val selectedSports = sportFilter?.let { listOf(it) }
            ?: org.imdtv.iptvtv.data.sports.activeSports(settings.value.sports)
        val requestedLeagues = (selectedSports.flatMap { dayLeagues(it) } + LEAGUES.filter {
            it.fetchDaily(settings.value.sportsLeagues, leagueFilter.value) &&
                (it.id in settings.value.sportsLeagues || it.sport.key in followedSports || it.id == leagueFilter.value)
        }).distinctBy { it.id }
        // Same sport and day as last time (back from a match page or full screen): keep what's shown, refresh in place.
        val key = requestedLeagues.map { it.id } to offset
        if (shownKey != key) { games.value = null; failed.value = false; paneManual = false; pane.value = null }
        shownKey = key
        // Nothing shown yet: the last saved games at once ("Updated hh:mm"), and the preview's channel lookup starts from them
        // (teams and kick-off don't change) while ESPN answers.
        if (games.value == null) sports.day(requestedLeagues, LocalDate.now().plusDays(offset.toLong()), cacheOnly = true)?.let {
            games.value = it
            viewModelScope.launch { autoPane(strip) }
        }
        while (true) {
            val got = sports.day(requestedLeagues, LocalDate.now().plusDays(offset.toLong()))
            if (got != null) games.value = got
            failed.value = got == null && games.value == null
            autoPane(strip)
            val list = games.value?.value.orEmpty()
            val heroes = heroes(list)
            checkLineups(heroes)
            val now = System.currentTimeMillis()
            val nextKickOff = list.filter { it.state == GameState.PRE && it.start > now }.minOfOrNull { it.start }
            delay(when {
                got == null -> 60_000L // offline: try again soon
                list.any { it.state == GameState.IN } -> 60_000L
                heroes.any { sports.supportsLineups(it.league) && it.state == GameState.PRE && now >= it.start - 90 * 60_000 && lineupsOut.value[it.id] != true } -> minOf(5 * 60_000L, nextKickOff?.let { (it - now + 30_000).coerceAtLeast(60_000L) } ?: 5 * 60_000L)
                nextKickOff != null -> (nextKickOff - now + 30_000).coerceIn(60_000L, 15 * 60_000L)
                else -> 15 * 60_000L
            })
        }
    }

    /** Favourite teams' games: each gets the big card at the top of the favourites box. */
    fun heroes(list: List<Game>, s: AppSettings = settings.value): List<Game> {
        val keys = s.sportsTeams.map { org.imdtv.iptvtv.data.sports.favouriteTeamKey(it) }
        return favouritesFirst(list, s.sportsTeams, emptySet(), s.sportsTeamResults).first.filter { g -> keys.any(g::has) && (s.sportsTeamResults || g.state != GameState.POST) }
    }

    /** Favourite team's game first; the first favourite whose programme is on now plays, else the first favourite's score card. */
    private suspend fun autoPane(strip: List<String>) {
        val s = settings.value
        val favs = favouritesFirst(games.value?.value.orEmpty(), s.sportsTeams, s.sportsLeagues, s.sportsTeamResults).first
        val shown = pane.value
        if (paneManual && shown != null) {
            // Keep the picked game, with its fresh score.
            pane.value = shown.copy(game = games.value?.value?.find { it.id == shown.game.id } ?: shown.game)
            return
        }
        val now = System.currentTimeMillis()
        // The first favourite's card at once; a channel lookup only for games on now or about to start (one per game, in turn:
        // every favourite took ~30 s with cups followed, and the preview switched game when one turned up).
        if (shown == null) pane.value = favs.firstOrNull()?.let { Pane(it, null, false) }
        val pending = pane.value
        val live = favs.filter { it.state == GameState.IN || it.state == GameState.PRE && it.start - now < 15 * 60_000 }
        for (g in live) {
            val tv = onTv(g, strip)
            if (pane.value !== pending) return
            if (tv != null && tv.liveAt(now)) { pane.value = Pane(g, tv, true); return }
        }
        pane.value = favs.firstOrNull()?.let { Pane(it, null, true) }
    }

    /** Preview button: that game in the pane (playing if a channel shows it now). */
    fun preview(g: Game, strip: List<String>) {
        paneManual = true
        pane.value = Pane(g, null, false)
        val pending = pane.value
        viewModelScope.launch {
            val tv = onTv(g, strip)
            if (pane.value === pending) pane.value = Pane(g, tv, true)
        }
    }

    /** SportsHub retains its Where to watch API; matching and its five-minute cache are shared with Live TV. */
    suspend fun onTv(g: Game, strip: List<String>): OnTv? = whereToWatch(g, strip).firstOrNull()
    suspend fun whereToWatch(g: Game, strip: List<String>): List<OnTv> {
        matchStrip = strip.toList()
        while (true) {
            val language = matchLanguage.value
            val revision = org.imdtv.iptvtv.ui.AppLanguage.changes.value
            val result = c.liveSportsMatches.whereToWatch(g, strip)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (language == matchLanguage.value && revision == org.imdtv.iptvtv.ui.AppLanguage.changes.value) return result
        }
    }

    fun pickedChannelFor(gameId: String): PickedEventChannel? =
        parsePickedEventChannels(settings.value.sportsEventChannelsJson)[gameId]

    suspend fun pickedOnTv(game: Game, selection: PickedEventChannel?): OnTv? =
        c.liveSportsMatches.pickedOnTv(game, selection)

    suspend fun setPickedChannel(gameId: String, channel: ChannelEntity?, strip: List<String> = emptyList()) {
        val generation = ++assignmentGeneration
        val selection = channel?.let { PickedEventChannel(it.providerId, it.remoteId, it.id, it.tvgId, it.name) }
        c.settings.update { current ->
            val picked = parsePickedEventChannels(current.sportsEventChannelsJson).toMutableMap()
            if (channel == null) picked.remove(gameId)
            else picked[gameId] = selection!!
            current.copy(sportsEventChannelsJson = encodePickedEventChannels(picked))
        }
        if (generation != assignmentGeneration) return
        assignmentJob?.cancel()
        c.liveSportsMatches.invalidate()
        val currentPane = pane.value
        if (currentPane?.game?.id == gameId) {
            val pending = currentPane.copy(tv = null, looked = false, resolving = true)
            pane.value = pending
            assignmentJob = viewModelScope.launch {
                try {
                    val tv = if (selection != null) pickedOnTv(pending.game, selection)
                        else whereToWatch(pending.game, strip).firstOrNull()
                    if (generation == assignmentGeneration && pane.value === pending)
                        pane.value = pending.copy(tv = tv, looked = true, resolving = false)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    android.util.Log.e("SportsViewModel", "Cannot resolve assigned channel", e)
                    if (generation == assignmentGeneration && pane.value === pending)
                        pane.value = pending.copy(looked = true, resolving = false)
                }
            }
        }
    }

    fun cachedMatchChannels(gameId: String): Set<Pair<Long, String>> = c.liveSportsMatches.cachedMatchChannels(gameId)

    suspend fun currentPickerProgrammes(channels: List<ChannelEntity>): Map<Long, GuideProgramme> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val preferences = settings.value
            val now = System.currentTimeMillis()
            val guide = org.imdtv.iptvtv.data.repo.GuideRepository(c.db)
            channels.groupBy { it.providerId }.flatMap { (provider, batch) ->
                guide.programmes(provider, batch, now, now + 1,
                    preferences.epgTimeOffsetMinutes, preferences.epgTimeOffsetSeconds).mapNotNull { (id, programmes) ->
                    programmes.lastOrNull { it.start <= now && now < it.stop }?.let { id to it }
                }
            }.toMap()
        }

    fun setManualSearchPaused(paused: Boolean) = c.liveSportsMatches.setManualSearchPaused(paused)

    suspend fun allEnabledLiveChannels(): List<PickableChannel> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        pickerMutex.withLock {
        val revision = channelRevision.value
        if (pickerCacheRevision == revision) return@withLock pickerCache
        val loaded = c.db.providerDao().all()
            .filter { it.enabled && !it.type.mediaServer && it.loads(Kind.LIVE) }
            .sortedBy { it.name }
            .flatMap { provider ->
                val visibleCategories = c.db.categoryDao().all(provider.id, Kind.LIVE)
                    .filter { !it.hidden }.associateBy { it.id }
                c.db.channelDao().byProvider(provider.id)
                    .filter { ch -> !ch.hidden && ch.mergedInto == null && ch.categoryId != null && visibleCategories.containsKey(ch.categoryId) }
                    .map { ch ->
                        val category = visibleCategories.getValue(ch.categoryId!!)
                        PickableChannel(ch, category.name, provider.name) to category
                    }
            }
            .sortedWith(compareByDescending<Pair<PickableChannel, CategoryEntity>> {
                isSportsCategoryOrChannel(it.first.categoryName, it.first.channel.name)
            }.thenBy { it.second.sortOrder }
                .thenBy { it.second.name.lowercase() }
                .thenBy { it.first.channel.number ?: Int.MAX_VALUE }
                .thenBy { it.first.channel.name.lowercase() })
            .map { it.first }
        pickerCache = loaded
        pickerCacheRevision = revision
        loaded
        }
    }

    /** The favourite team's card focused: its game in the preview (playing if on now, else its score card). */
    fun focusHero(g: Game, strip: List<String>) {
        if (pane.value?.game?.id == g.id) return
        paneManual = false
        pane.value = Pane(g, null, false)
        val pending = pane.value
        viewModelScope.launch { onTv(g, strip).let { if (pane.value === pending) pane.value = Pane(g, it, true) } }
    }

    /** A card held in focus: its score card in the preview at once, then its channel if one shows it now. */
    suspend fun focusPreview(g: Game, strip: List<String>) {
        paneManual = true
        if (pane.value?.game?.id == g.id) return
        pane.value = Pane(g, null, false)
        val pending = pane.value
        val tv = onTv(g, strip)
        if (pane.value === pending) pane.value = Pane(g, tv, true)
    }

    /** Favourite team's game: whether ESPN has its lineups yet (checked from 90 min before kick-off). */
    val lineupsOut = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    private suspend fun checkLineups(heroes: List<Game>) {
        val now = System.currentTimeMillis()
        for (g in heroes.filter { sports.supportsLineups(it.league) && it.race == null && it.state == GameState.PRE && now >= it.start - 90 * 60_000 && lineupsOut.value[it.id] != true }) {
            val out = runCatching { sports.lineups(g) }.getOrNull() ?: continue
            lineupsOut.value = lineupsOut.value + (g.id to out)
        }
    }

    // --- Match page ---
    val match = MutableStateFlow<Fetched<Match>?>(null)
    val matchFailed = MutableStateFlow(false)

    suspend fun pollMatch(g: Game) {
        match.value = null; matchFailed.value = false
        while (true) {
            // F1 has no summary: the session comes back with its weekend.
            val m = runCatching {
                if (g.league.id != "racing/f1" && g.race == null) sports.match(g)
                else sports.day(listOf(g.league), java.time.Instant.ofEpochMilli(g.start).atZone(java.time.ZoneId.systemDefault()).toLocalDate())
                    ?.let { f -> f.value.find { it.id == g.id }?.let { Fetched(org.imdtv.iptvtv.data.sports.Match(it, emptyList(), emptyList(), null), f.updatedAt, f.stale) } }
            }.getOrNull()
            if (m != null) match.value = m
            matchFailed.value = m == null && match.value == null
            val shown = m?.value?.game ?: g
            delay(when {
                shown.state == GameState.IN -> 60_000L
                shown.state == GameState.PRE -> (shown.start - System.currentTimeMillis() + 30_000).coerceIn(60_000L, 15 * 60_000L) // wake at kick-off
                else -> 15 * 60_000L
            })
        }
    }

    // --- Standings and team picker: fetched when their page opens. ---
    suspend fun standings(l: League): Fetched<List<Table>> = sports.standings(l)

    /**
     * Each team's last five (oldest first) from its latest result; the standings feed has no form. A week at a time, up to
     * four, until every team in [teams] has one (European cups play every other week).
     */
    suspend fun form(l: League, teams: Set<String>): Map<String, String> =
        runCatching { sports.form(l, teams) }.getOrDefault(emptyMap())
    suspend fun teams(l: League): List<Side>? = runCatching {
        if (l.sport == Sport.TENNIS) {
            val loaded = games.value?.value.orEmpty().filter { it.league == l }
            val matches = loaded.ifEmpty { sports.day(listOf(l), day())?.value.orEmpty() }
            matches.flatMap { listOf(it.home, it.away) }.distinctBy { it.id }
        } else sports.teams(l)
    }.getOrNull()

    /** F1 drivers' teams: fetched once, when an F1 page first needs them. */
    val driverTeams = MutableStateFlow<List<org.imdtv.iptvtv.data.sports.DriverTeam>>(emptyList())
    private var driverTeamsAsked = false
    fun loadDriverTeams() {
        if (driverTeamsAsked) return
        driverTeamsAsked = true
        viewModelScope.launch { runCatching { sports.driverTeams() }.onSuccess { driverTeams.value = it }.onFailure { driverTeamsAsked = false } }
    }
}
