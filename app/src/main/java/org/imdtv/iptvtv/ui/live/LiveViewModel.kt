package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.player.PlaybackContentKind

import org.imdtv.iptvtv.data.settings.encodeChannelDelays
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.data.db.EpgChannelEntity
import org.imdtv.iptvtv.data.epg.SourceChannel
import org.imdtv.iptvtv.data.db.ProgrammeEntity
import org.imdtv.iptvtv.data.epg.sourceChannelChoices
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.catalogue.canonicalCountryCode
import org.imdtv.iptvtv.data.db.login
import org.imdtv.iptvtv.ui.hasCatchUp

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Application
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.data.parental.parentalLocked
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import androidx.room.withTransaction
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.catalogue.parseStripList
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.EpgLinkEntity
import org.imdtv.iptvtv.data.catalogue.isHeaderChannel
import org.imdtv.iptvtv.data.epg.guideDonors
import org.imdtv.iptvtv.data.epg.guideSiblings
import org.imdtv.iptvtv.data.epg.normaliseChannelName
import org.imdtv.iptvtv.data.epg.guideCountrySortKey
import org.imdtv.iptvtv.data.db.CustomGroupEntity
import org.imdtv.iptvtv.data.db.FavouriteEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.repo.CategoryRepository
import org.imdtv.iptvtv.data.repo.GuideRepository
import org.imdtv.iptvtv.data.repo.RailEntry
import org.imdtv.iptvtv.data.repo.RailItem
import org.imdtv.iptvtv.data.repo.RailRepository
import org.imdtv.iptvtv.data.repo.ChannelSort
import org.imdtv.iptvtv.data.db.SortBy
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.sports.Fetched
import org.imdtv.iptvtv.data.sports.Game
import org.imdtv.iptvtv.data.sports.Match

private fun bosniaSourceHint(vararg values: String?): String? =
    "BA".takeIf {
        values.asSequence().filterNotNull()
            .flatMap { value -> value.lowercase().split(Regex("[^a-z0-9]+")).asSequence() }
            .any { token -> token.startsWith("bih") }
    }

data class RailCategory(val category: CategoryEntity, val count: Int)
/** One live playlist section; the active one keeps its full, editable rail. */
internal data class LivePlaylistSection(
    val provider: ProviderEntity,
    val items: List<RailItem>? = null,
    val categories: List<Pair<CategoryEntity, Int>> = emptyList(),
)

private data class GuideQuery(val channels: List<ChannelEntity>, val windowStart: Long, val globalOffsetMinutes: Int, val globalOffsetSeconds: Int, val inPast: Boolean)

/** Where the guide list was scrolled when it was left, so coming back from full screen doesn't move it. */
data class GuidePos(val channelId: Long?, val index: Int, val offset: Int)

enum class GuideFocus { CHANNEL, EPG }

@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    private val guide = GuideRepository(c.db)
    private val railRepo = RailRepository(c.db)
    val player get() = c.playerManager

    private val provider: StateFlow<ProviderEntity?> = c.providerRepository.activeProviderId
        .flatMapLatest { id -> id?.let { c.db.providerDao().observe(it).onStart { emit(null) } } ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Name clean-up list of the active playlist; edits in Settings show up in the guide at once. */
    val strip: StateFlow<List<String>> = combine(provider, c.settings.settings.map { it.removeNameSymbols }.distinctUntilChanged()) { p, sym ->
        org.imdtv.iptvtv.data.catalogue.channelStrip(p?.nameStrip, sym) }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Keyed on the id only: the provider row also changes on every sync (lastSync) and name-strip edit.
    private val providerId = provider.map { it?.id }.distinctUntilChanged().filterNotNull()

    // Counts are observed too: a background re-sync can add categories while the guide is open.
    /** Null until first loaded, so the guide can tell "everything hidden" from "not loaded yet". */
    val userRail: StateFlow<List<RailItem>?> = railRepo.userRail()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private data class LoadedRail(val providerId: Long, val items: List<RailItem>)

    private val loadedRail = provider.map { it?.id }.distinctUntilChanged().flatMapLatest { id ->
        if (id == null) flowOf(null)
        else combine(railRepo.rail(id), userRail.filterNotNull()) { categories, users ->
            LoadedRail(id, users + categories)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val rail = combine(provider, loadedRail) { active, loaded ->
        loaded?.takeIf { it.providerId == active?.id }?.items
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val restoreComplete = MutableStateFlow(false)
    private var selectionRevision = 0L
    private var selectedProvider: Long? = null
    private var pendingProvider: Long? = null

    private fun LoadedRail.restoreEntry(key: String?, channel: ChannelEntity?): RailEntry? {
        val entries = items.map { it.entry }
        return entries.find { it.key == key }
            ?: entries.find { it is RailEntry.Provider && it.category.id == channel?.categoryId }
            ?: entries.find { it is RailEntry.Provider }
    }

    val entry = MutableStateFlow<RailEntry?>(null)
    val guidePickerOpen = MutableStateFlow(false)

    /** The rail's sections for the other playlists (Live on), and which are opened (this session only). */
    val otherPlaylists: StateFlow<List<org.imdtv.iptvtv.data.repo.OtherPlaylist>> =
        org.imdtv.iptvtv.data.repo.otherPlaylists(c.db, c.providerRepository.activeProviderId, flowOf(Kind.LIVE))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList()) // only while a rail shows: counts re-run on every sync write
    val expandedPlaylists = MutableStateFlow<Set<Long>>(emptySet())

    /** All enabled Live playlists in one order, including the active playlist and empty sections. */
    internal val playlistSections: StateFlow<List<LivePlaylistSection>> = provider.flatMapLatest { active ->
        combine(
            active?.let { railRepo.rail(it.id) } ?: flowOf(emptyList()),
            org.imdtv.iptvtv.data.repo.otherPlaylists(c.db, flowOf(active?.id), flowOf(Kind.LIVE)),
            c.db.providerDao().observeAll(),
        ) { current, others, providers ->
            providers.filter { it.enabled && it.loads(Kind.LIVE) }.map { p ->
                if (p.id == active?.id) LivePlaylistSection(p, current)
                else LivePlaylistSection(p, categories = others.firstOrNull { it.provider.id == p.id }?.categories.orEmpty())
            }.sortedWith(compareBy<LivePlaylistSection, String>(String.CASE_INSENSITIVE_ORDER) { it.provider.name }
                .thenBy { it.provider.id })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            providerId.collect { id -> expandedPlaylists.value = expandedPlaylists.value + id }
        }
    }

    /** The rail entry to open once the playlist switched to by [usePlaylistAt] has loaded its rail. */
    private var pendingEntryKey: String? = null

    /** Makes [providerId] the active playlist (as Settings › Use this playlist does) and opens its live category [categoryId]. */
    fun usePlaylistAt(providerId: Long, categoryId: Long?) {
        player.stop()
        resetForPlaylistSwitch()
        pendingProvider = providerId
        pendingEntryKey = categoryId?.let { "c$it" }
        viewModelScope.launch { c.providerRepository.setActive(providerId) }
    }

    /** The selected entry's channels tagged with its key, so the guide can tell a stale list from the new one. */
    // Keyed on the provider too: "fav" is the same key in every playlist.
    private val hideHeaders = c.settings.settings.map { it.hideHeaderChannels }.distinctUntilChanged()

    /** How the selected entry is sorted (Sort by); a channel moves only in a Manual one. */
    val selectedSort: StateFlow<SortBy> = combine(providerId, entry) { p, e -> p to e }
        .flatMapLatest { (p, e) -> if (e == null) flowOf(SortBy.PLAYLIST) else ChannelSort.observe(c.db, c.settings, p, e) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SortBy.PLAYLIST)

    private val unfilteredListing: StateFlow<Pair<String?, List<ChannelEntity>>> = combine(providerId, entry, selectedSort) { p, e, by -> Triple(p, e, by) }
        .distinctUntilChangedBy { (p, e, by) -> Triple(p, e?.key, by) }
        .flatMapLatest { (p, e, by) ->
            if (e == null) flowOf(null to emptyList())
            else combine(railRepo.channels(p, e), hideHeaders, strip) { list, hide, s ->
                e.key to ChannelSort.sorted(if (hide) list.filterNot { isHeaderChannel(it.name) } else list, by, s)
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null to emptyList())

    val catchUpOnly = MutableStateFlow(false)
    private val catchUpEnabled = c.settings.settings.map { it.catchUpOn }.distinctUntilChanged()
    val catchUpCount: StateFlow<Int> = combine(unfilteredListing, catchUpEnabled) { (_, channels), enabled ->
        channels.count { it.hasCatchUp(enabled) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val listing: StateFlow<Pair<String?, List<ChannelEntity>>> = combine(unfilteredListing, catchUpOnly, catchUpEnabled) { list, only, enabled ->
        list.first to if (only && enabled) list.second.filter { it.hasCatchUp(enabled) } else list.second
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null to emptyList())

    /** For the Sort by menu: how [e] is sorted, following changes. */
    fun sortOf(e: RailEntry): kotlinx.coroutines.flow.Flow<SortBy> = providerId.flatMapLatest { ChannelSort.observe(c.db, c.settings, it, e) }

    fun setSort(e: RailEntry, by: SortBy) {
        viewModelScope.launch { moveLock.withLock { ChannelSort.set(c.db, c.settings, providerId.first(), e, by, strip.value) } }
    }

    val channels: StateFlow<List<ChannelEntity>> = listing.map { it.second }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Ticks every 30s for the "now" line and progress bars. */
    val now: StateFlow<Long> = flow { while (true) { emit(System.currentTimeMillis()); delay(30_000) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, System.currentTimeMillis())

    /** Half-hours the guide is scrolled forward from the current half-hour. */
    val timeShift = MutableStateFlow(0)

    val windowStart: StateFlow<Long> = combine(now.map { Timeline.windowStart(it) }.distinctUntilChanged(), timeShift) { w, s ->
        w + s * HALF_HOUR
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Timeline.windowStart(System.currentTimeMillis()))

    /** Covers the visible window and "now" (for the hero) even when scrolled forward. */
    // observeGuideVersion counts links; replacing one channel's link doesn't change it, so Use guide from… bumps this.
    private val guideBump = MutableStateFlow(0)
    /** True while the cursor is on a past programme of a catch-up channel (Left held on now). */
    val inPast = MutableStateFlow(false)
    val guideFocus = MutableStateFlow(GuideFocus.CHANNEL)
    val focused = MutableStateFlow<ChannelEntity?>(null)

    private val focusedCatchUp = combine(inPast, focused) { past, channel ->
        channel?.takeIf { past && it.hasCatchUp }
    }.distinctUntilChangedBy { it?.let { channel -> channel.id to channel.archiveDays } }

    val programmes: StateFlow<Map<Long, List<GuideProgramme>>> =
        combine(channels, windowStart, c.db.epgDao().observeGuideVersion(), guideBump) { ch, w, _, _ -> ch to w }
        .combine(c.settings.settings.map { it.epgTimeOffsetMinutes to it.epgTimeOffsetSeconds }.distinctUntilChanged()) { (ch, w), offset -> Triple(ch, w, offset) }
        .combine(inPast) { (ch, w, offset), past -> GuideQuery(ch, w, offset.first, offset.second, past) }
        .combine(focusedCatchUp) { query, catchUpChannel -> query to catchUpChannel } // reload after an EPG import
        .mapLatest { (query, catchUpChannel) ->
            val (ch, w, globalOffset, globalOffsetSeconds, past) = query
            if (provider.value == null) return@mapLatest emptyMap()
            // In the past, Left needs the programme before the window too.
            val from = minOf(w, System.currentTimeMillis()) - if (past) 6 * 3_600_000L else 0
            // By playlist: Favourites hold other playlists' channels too, each with its own guide sources.
            val visible = ch.groupBy { it.providerId }.map { (p, list) -> guide.programmes(p, list, from, w + WINDOW, globalOffset, globalOffsetSeconds) }
                .fold(emptyMap<Long, List<GuideProgramme>>()) { a, b -> a + b }
            val archive = catchUpChannel?.let { channel ->
                guide.programmes(channel.providerId, listOf(channel),
                    System.currentTimeMillis() - (channel.archiveDays ?: 0) * DAY, w + WINDOW, globalOffset, globalOffsetSeconds)[channel.id]
            }
            if (catchUpChannel != null && archive != null) visible + (catchUpChannel.id to archive) else visible
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val liveSportsSwitcherMatches = c.liveSportsMatches.switcherMatches
    val liveSportsMatches = c.liveSportsMatches.liveMatches
    private val _explicitSportsGame = MutableStateFlow<Pair<Long, Game>?>(null)
    val explicitSportsGame: StateFlow<Pair<Long, Game>?> = _explicitSportsGame.asStateFlow()

    fun setExplicitSportsGame(channelId: Long, game: Game?) {
        _explicitSportsGame.value = game?.let { channelId to it }
    }

    private data class HomeLiveChannel(val id: Long, val providerId: Long, val remoteId: String)
    private data class HomeLiveRow(val channels: List<HomeLiveChannel>, val selectedId: Long)
    private var homeLiveRow: HomeLiveRow? = null
    private var homeLiveGeneration = 0L
    private var homeLiveZapJob: kotlinx.coroutines.Job? = null
    private var homeLivePreviewJob: kotlinx.coroutines.Job? = null

    fun clearHomeLiveRow() {
        homeLiveGeneration++
        homeLiveRow = null
        homeLiveZapJob?.cancel()
        homeLiveZapJob = null
        // Cancel only a preview owned by this row, never an unrelated guide/sports start.
        homeLivePreviewJob?.cancel()
        homeLivePreviewJob = null
    }

    /** Freeze the displayed row; activation happens only after the PIN/source-checked handoff. */
    suspend fun startHomeLiveChannel(ch: ChannelEntity, channels: List<ChannelEntity>,
        canContinue: () -> Boolean = { true }, onStarted: (ChannelEntity) -> Unit) {
        clearHomeLiveRow()
        clearSportsRow()
        resumeAfterUserAction()
        val row = channels.distinctBy { it.id }.map { HomeLiveChannel(it.id, it.providerId, it.remoteId) }
        val selected = row.firstOrNull { it.id == ch.id && it.providerId == ch.providerId && it.remoteId == ch.remoteId } ?: return
        val generation = homeLiveGeneration
        val stopGeneration = sleepStopGeneration
        val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        fun current() = generation == homeLiveGeneration && owner?.isCancelled != true && canContinue() &&
            appForeground && !sleepTimerStopped.value && sleepStopGeneration == stopGeneration
        playHomeLiveChannel(selected, ::current) { ready ->
            homeLiveRow = HomeLiveRow(row, ready.id)
            onStarted(ready)
        }
    }

    /** Return true while this row owns zapping, including empty/unavailable neighbours. */
    fun zapHomeLiveRow(delta: Int): Boolean {
        val row = homeLiveRow ?: return false
        if (delta == 0 || row.channels.size <= 1 || homeLiveZapJob?.isActive == true) return true
        val generation = homeLiveGeneration
        val stopGeneration = sleepStopGeneration
        homeLiveZapJob = viewModelScope.launch {
            val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            fun current() = generation == homeLiveGeneration && owner?.isCancelled != true &&
                appForeground && !sleepTimerStopped.value && sleepStopGeneration == stopGeneration
            try {
                val index = row.channels.indexOfFirst { it.id == row.selectedId }
                if (index < 0) return@launch
                val direction = if (delta < 0) -1 else 1
                for (step in 1 until row.channels.size) {
                    if (!current()) return@launch
                    val next = row.channels[Math.floorMod(index + direction * step, row.channels.size)]
                    if (playHomeLiveChannel(next, ::current) { ready -> homeLiveRow = row.copy(selectedId = ready.id) }) return@launch
                    // A denied PIN is an explicit decision: do not proceed to another channel.
                    if (!current() || lockedChannel.value?.id == next.id) return@launch
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("HomeLive", "Row channel switch failed", e) }
        }
        return true
    }

    /** Retrying a row's blocked channel is not a selection from another playback area. */
    fun retryHomeLiveChannel(): Boolean {
        val row = homeLiveRow ?: return false
        val locked = lockedChannel.value ?: return false
        val identity = row.channels.firstOrNull { it.id == locked.id && it.providerId == locked.providerId && it.remoteId == locked.remoteId } ?: return false
        if (homeLiveZapJob?.isActive == true) return true
        val generation = homeLiveGeneration
        val stopGeneration = sleepStopGeneration
        homeLiveZapJob = viewModelScope.launch {
            val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            fun current() = generation == homeLiveGeneration && owner?.isCancelled != true &&
                appForeground && !sleepTimerStopped.value && sleepStopGeneration == stopGeneration
            try {
                playHomeLiveChannel(identity, ::current) { ready -> homeLiveRow = row.copy(selectedId = ready.id) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("HomeLive", "Row channel retry failed", e) }
        }
        return true
    }

    private suspend fun playHomeLiveChannel(identity: HomeLiveChannel, canContinue: () -> Boolean,
        onStarted: (ChannelEntity) -> Unit): Boolean {
        if (!canContinue()) return false
        val ch = availableHomeLiveChannel(identity) ?: return false
        if (!canContinue()) return false
        selectionRevision++ // Do not let pending guide startup restoration replace this explicit choice.
        focused.value = ch
        var started = false
        // Own row, independent of the guide category and active playlist; preview uses this provider's login.
        preview(ch, key = null, canContinue = canContinue,
            beforeStart = { availableHomeLiveChannel(identity) == ch }, onStarted = {
            if (canContinue() && previewed.value?.id == ch.id && lockedChannel.value == null) {
                started = true
                setExplicitSportsGame(ch.id, null)
                watched(ch, key = null)
                onStarted(ch)
            }
        })
        val job = previewJob
        homeLivePreviewJob = job
        try { job?.join() }
        catch (e: kotlinx.coroutines.CancellationException) { job?.cancel(); throw e }
        finally { if (homeLivePreviewJob === job) homeLivePreviewJob = null }
        return started
    }

    private suspend fun availableHomeLiveChannel(identity: HomeLiveChannel): ChannelEntity? {
        val ch = c.db.channelDao().get(identity.id) ?: return null
        if (ch.providerId != identity.providerId || ch.remoteId != identity.remoteId || ch.hidden || ch.mergedInto != null) return null
        val p = c.db.providerDao().get(ch.providerId) ?: return null
        val cat = ch.categoryId?.let { c.db.categoryDao().get(it) } ?: return null
        return ch.takeIf { p.enabled && p.loads(Kind.LIVE) && !cat.hidden && cat.kind == Kind.LIVE && cat.providerId == p.id }
    }

    private var sportsRow: org.imdtv.iptvtv.ui.sports.SportsRowContext? = null
    private var sportsRowGeneration = 0L
    private var sportsZapJob: kotlinx.coroutines.Job? = null
    private var sportsWarmJob: kotlinx.coroutines.Job? = null
    private val _sportsZapInfo = MutableStateFlow<Game?>(null)
    val sportsZapInfo = _sportsZapInfo.asStateFlow()

    fun clearSportsRow() {
        sportsRowGeneration++
        sportsRow = null
        if (sportsZapJob?.isActive == true) previewJob?.cancel()
        sportsZapJob?.cancel()
        sportsWarmJob?.cancel()
        _sportsZapInfo.value = null
    }

    fun activateSportsRow(row: org.imdtv.iptvtv.ui.sports.SportsRowContext?) {
        clearHomeLiveRow()
        clearSportsRow()
        sportsRow = row?.takeIf { r -> r.games.any { it.id == r.selectedId } }
        warmSportsNeighbours()
    }

    private fun warmSportsNeighbours() {
        sportsWarmJob?.cancel()
        val row = sportsRow ?: return
        sportsWarmJob = viewModelScope.launch {
            val index = row.games.indexOfFirst { it.id == row.selectedId }
            for (i in listOf(index - 1, index + 1).filter { it in row.games.indices }) {
                try { c.liveSportsMatches.whereToWatch(row.games[i], strip.value) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { }
            }
        }
    }

    /** Consume directions even when this row has no playable neighbour. */
    fun zapSportsRow(delta: Int): Boolean {
        val row = sportsRow ?: return false
        if (sportsZapJob?.isActive == true) return true
        val generation = sportsRowGeneration
        sportsZapJob = viewModelScope.launch {
            try {
                var next = row.games.indexOfFirst { it.id == row.selectedId } + delta
                while (next in row.games.indices) {
                    val game = row.games[next]
                    val tv = c.liveSportsMatches.whereToWatch(game, strip.value).firstOrNull { it.liveAt(System.currentTimeMillis()) }
                    if (generation != sportsRowGeneration) return@launch
                    if (tv != null) {
                        startSportsChannel(tv.ch, game) {
                            if (generation == sportsRowGeneration) {
                                sportsRow = row.copy(selectedId = game.id)
                                _sportsZapInfo.value = game
                                warmSportsNeighbours()
                            }
                        }
                        return@launch
                    }
                    next += delta
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { }
        }
        return true
    }

    suspend fun loadLiveMatchDetails(game: Game): Fetched<Match> = c.sports.match(game)
    val multiWatch = kotlinx.coroutines.flow.MutableSharedFlow<ChannelEntity>(extraBufferCapacity = 1)

    fun tilePlayer(): org.imdtv.iptvtv.player.PlayerManager =
        org.imdtv.iptvtv.player.PlayerManager(getApplication()).also {
            it.resolveLink = c.stalkerLinks::resolve
            it.setAudioDecoder(settings.value.audioDecoder)
        }

    suspend fun playInTile(pm: org.imdtv.iptvtv.player.PlayerManager, ch: ChannelEntity): Boolean {
        val on = if (c.settings.settings.first().parentalOn) onNow(ch) else null
        if (!c.parental.allow(lockedNow(ch, on), "c${ch.id}", on?.stop ?: System.currentTimeMillis() + 3_600_000L, ask = true)) return false
        val provider = c.db.providerDao().get(ch.providerId) ?: return false
        val source = if (ch.mergeHead) org.imdtv.iptvtv.data.repo.ChannelMerge.pick(
            c.db, c.http, ch, settings.value.mergeBy, provider.userAgent, provider.login()
        ) else ch
        pm.play(source.streamUrl, provider.userAgent, provider.login(), drm = source.drm(),
            channelAudioDelayMs = channelAudioDelay(ch), providerId = ch.providerId)
        return true
    }

    /** Called only when the Guide or live OSD opens; the shared service enforces its five-minute cache. */
    val immediateGuideStart = MutableStateFlow(0L)
    private var consumedGuideStart = 0L
    fun requestImmediateGuideStart() { immediateGuideStart.value++ }
    fun consumeImmediateGuideStart(): Boolean {
        val request = immediateGuideStart.value
        if (request == consumedGuideStart) return false
        consumedGuideStart = request
        return true
    }
    suspend fun awaitGuidePlayback() {
        previewingId.filterNotNull().first()
        delay(1_000)
    }

    fun refreshLiveMatchesIfStale() {
        viewModelScope.launch {
            try {
                awaitGuidePlayback()
                val activeProvider = provider.filterNotNull().first()
                val currentSettings = c.settings.settings.first()
                val currentStrip = org.imdtv.iptvtv.data.catalogue.channelStrip(
                    activeProvider.nameStrip, currentSettings.removeNameSymbols,
                )
                c.liveSportsMatches.refreshLiveMatchesIfStale(currentStrip)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SportsHub", "Could not refresh live sports matches", e)
            }
        }
    }

    val guideUpdating: StateFlow<Boolean> = org.imdtv.iptvtv.work.EpgRefreshWorker.updating(app).stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val logoSource: StateFlow<List<LogoKind>> = c.settings.settings.map { it.logoOrder }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings().logoOrder)

    private val previewed = MutableStateFlow<ChannelEntity?>(null)
    val playbackChannel: StateFlow<ChannelEntity?> = previewed.asStateFlow()
    val playbackProgrammes: StateFlow<Pair<Long?, List<GuideProgramme>>> = combine(
        playbackChannel, now, c.db.epgDao().observeGuideVersion(),
        c.settings.settings.map { it.epgTimeOffsetMinutes to it.epgTimeOffsetSeconds }.distinctUntilChanged(),
    ) { channel, time, _, offset -> Triple(channel, time, offset) }
        .mapLatest { (channel, time, offset) ->
            channel?.let { ch ->
                ch.id to guide.programmes(ch.providerId, listOf(ch), time, time + 12 * 3_600_000L,
                    offset.first, offset.second)[ch.id].orEmpty()
            } ?: (null to emptyList())
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null to emptyList())
    /** The link [previewed] plays: its own, or one of the channels merged into it. */
    private val previewedUrl = MutableStateFlow<String?>(null)

    /** The channel the player is showing; cleared when the player stops or plays something else (a movie). */
    val previewingId: StateFlow<Long?> = combine(previewed, previewedUrl, player.playingUrl) { ch, u, url -> ch?.id?.takeIf { u == url } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The channel the guide's preview is playing, or null. */
    val previewing: ChannelEntity? get() = previewed.value?.takeIf { it.id == previewingId.value }

    val currentChannelIsRadio: StateFlow<Boolean> = combine(previewed, previewedUrl, player.playingUrl) { channel, expectedUrl, url ->
        channel?.takeIf { url != null && expectedUrl == url }?.categoryId
    }.distinctUntilChanged().mapLatest { categoryId ->
        categoryId?.let { c.db.categoryDao().get(it)?.remoteId == "radio:all" } ?: false
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    var guidePos: GuidePos? = null
    /** Celestial Retro: the guide is open (else its category menu shows). Kept here so full screen and back returns to it. */
    var retroGuideOpen by androidx.compose.runtime.mutableStateOf(false)
    /** An arrow set to Categories (#21) left full screen: the rail themes' guide opens its category rail once. */
    var openRail by androidx.compose.runtime.mutableStateOf(false)
    /** Gamestation: where the XMB is (column, item, open folder). Kept here so full screen, detail and Settings return to it. */
    var xmb by androidx.compose.runtime.mutableStateOf(org.imdtv.iptvtv.ui.xmb.XmbState())
    /** Gamestation has opened at the playing channel once (or the user moved first). */
    var xmbRestored = false

    // The channel search index (2 s on a Chromecast for 47k names) builds in the background once the guide is up, so the
    // first SportsHub lookup or search doesn't wait for it.
    init {
        viewModelScope.launch {
            val p = provider.filterNotNull().first()
            awaitGuidePlayback()
            c.search.warm(p.id, strip.value, listOf(org.imdtv.iptvtv.data.model.Kind.LIVE))
        }
    }

    init {
        viewModelScope.launch {
            provider.map { it?.id }.distinctUntilChanged().collectLatest { id ->
                // A global entry can be picked before the first provider row arrives.
                if (selectedProvider == null && restoreComplete.value) selectedProvider = id
                if (selectedProvider != id) restoreComplete.value = false
                if (id == null) return@collectLatest
                val saved = c.settings.settings.first()
                val playing = player.currentUrl?.let { c.db.channelDao().byStreamUrl(id, it) }?.let { source ->
                    source.mergedInto?.let { c.db.channelDao().get(it) } ?: source
                }
                val channel = playing ?: saved.lastLiveChannelId?.let { c.db.channelDao().get(it) }
                loadedRail.filterNotNull().collect { loaded ->
                    if (loaded.providerId != id || provider.value?.id != id ||
                        (pendingProvider != null && pendingProvider != id)) return@collect
                    val switching = pendingProvider == id
                    val restoring = !restoreComplete.value || selectedProvider != id
                    val key = when {
                        switching -> pendingEntryKey
                        restoring -> saved.lastLiveEntryKey
                        else -> entry.value?.key
                    }
                    val selected = loaded.restoreEntry(key, if (switching) null else channel)
                    if (restoring && !switching && channel != null && selected != null &&
                        (channel.providerId == id || selected.key == saved.lastLiveEntryKey)) {
                        focused.value = channel
                        if (playing != null) {
                            previewedUrl.value = player.currentUrl
                            previewed.value = playing
                        }
                    }
                    if (selected?.key != entry.value?.key) catchUpOnly.value = false
                    entry.value = selected
                    pendingProvider = null
                    pendingEntryKey = null
                    selectedProvider = id
                    restoreComplete.value = true
                }
            }
        }
    }

    /** Before switching playlists: forget the old one's position so the guide opens the new one from the top. */
    fun resetForPlaylistSwitch() {
        clearHomeLiveRow()
        _explicitSportsGame.value = null
        selectionRevision++
        restoreComplete.value = false
        // Entry null until the new rail arrives: keys such as "recent" exist in every playlist and would keep the old list.
        if (entry.value is RailEntry.Provider) entry.value = null
        catchUpOnly.value = false
        focused.value = null
        previewed.value = null
        history.clear()
        guidePos = null
        leavePast()
        retroGuideOpen = false
        xmb = org.imdtv.iptvtv.ui.xmb.XmbState()
    }

    fun select(e: RailEntry) {
        selectionRevision++
        pendingProvider = null
        pendingEntryKey = null
        selectedProvider = provider.value?.id
        restoreComplete.value = true
        entry.value = e
        catchUpOnly.value = false
        leavePast()
    }

    /** Start of the guide's highlighted programme; null = the one on now. Right/Left move it and the window follows. */
    val cursor = MutableStateFlow<Long?>(null)

    /** Back to the programme on now. */
    fun leavePast() { inPast.value = false; cursor.value = null; timeShift.value = 0 }

    /**
     * Right/Left on a guide row ([progs] = its programmes). False when it can't move (Left on now). In the past, Left stops
     * [archiveDays] back and Right onto the programme on now leaves the past.
     */
    fun moveCursor(progs: List<GuideProgramme>, dir: Int, windowMin: Int, archiveDays: Int? = null): Boolean {
        val now = System.currentTimeMillis()
        if (inPast.value) {
            val to = Timeline.stepPast(progs, cursor.value ?: now, now, dir, now - (archiveDays ?: 0) * DAY)
            if (to == null) leavePast() else if (to != cursor.value) showCursor(to, windowMin) else return false // at the archive limit
            return true
        }
        val to = Timeline.stepCursor(progs, cursor.value, now, dir)
        if (to == cursor.value) return false
        return showCursor(to, windowMin)
    }

    /** Left held on now (catch-up channel): the cursor goes to the programme before the one on now. */
    fun enterPast(ch: ChannelEntity, windowMin: Int) {
        viewModelScope.launch {
            val p = catchUpProgrammes(ch).firstOrNull()
            if (p == null) {
                leavePast()
                guideFocus.value = GuideFocus.CHANNEL
                return@launch
            }
            inPast.value = true
            guideFocus.value = GuideFocus.EPG
            showCursor(p.start, windowMin)
        }
    }

    /** "Pick a day": the cursor jumps to the first catch-up programme of the day starting at [dayStart]. */
    fun jumpToDay(ch: ChannelEntity, dayStart: Long, windowMin: Int) {
        viewModelScope.launch {
            val p = catchUpProgrammes(ch).lastOrNull { it.start >= dayStart } ?: return@launch
            inPast.value = true
            showCursor(p.start, windowMin)
        }
    }

    private fun showCursor(to: Long?, windowMin: Int): Boolean {
        val now = System.currentTimeMillis()
        val base = Timeline.windowStart(now)
        val ws = base + timeShift.value * HALF_HOUR
        // Keep the highlighted programme's start on screen, clear of the last half-hour.
        val shift = when {
            to == null -> 0
            to < ws || to >= ws + windowMin * 60_000L - HALF_HOUR -> Math.floorDiv(to - base, HALF_HOUR).toInt()
            else -> timeShift.value
        }
        if (shift > MAX_SHIFT) return false
        cursor.value = to
        timeShift.value = shift
        return true
    }

    // --- Catch-up (Xtream) ---

    /** [ch]'s past programmes still in its catch-up window, newest first. */
    suspend fun catchUpProgrammes(ch: ChannelEntity): List<org.imdtv.iptvtv.data.repo.GuideProgramme> {
        val days = ch.archiveDays?.takeIf { org.imdtv.iptvtv.ui.catchUpOn } ?: return emptyList()
        val now = System.currentTimeMillis()
        val settings = c.settings.settings.first()
        return guide.programmes(ch.providerId, listOf(ch), now - days * 86_400_000L, now,
            settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds)[ch.id].orEmpty()
            .filter { it.stop <= now }.sortedByDescending { it.start }
    }

    /** Title for the full-screen player a catch-up programme opens in (movie controls: it can be paused and seeked). */
    val openCatchUp = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** [startMs] = position in the programme. A programme still on air keeps its full length: the stream ends at now. */
    fun playCatchUp(ch: ChannelEntity, p: org.imdtv.iptvtv.data.repo.GuideProgramme, startMs: Long = 0) {
        startCatchUp(ch, p, startMs)
    }

    private fun startCatchUp(ch: ChannelEntity, p: GuideProgramme, startMs: Long) {
        resumeAfterUserAction()
        jumpBackJob?.cancel()
        val generation = ++playbackGeneration
        val stopGeneration = catchUpStopGeneration
        catchUpJob?.cancel()
        catchUpJob = viewModelScope.launch {
            var screenOpened = false
            if (!c.parental.allow(lockedNow(ch, p), "c${ch.id}@${p.start}", p.stop, ask = true)) return@launch
            if (sleepTimerStopped.value || generation != playbackGeneration || stopGeneration != catchUpStopGeneration) return@launch
            val prov = c.db.providerDao().get(ch.providerId) ?: return@launch
            val urls = c.catchUpLinks(prov, ch, p.start, p.stop)
            if (urls.isEmpty() || sleepTimerStopped.value || generation != playbackGeneration || stopGeneration != catchUpStopGeneration) return@launch
            previewJob?.cancel()
            focused.value = ch
            catchUpChannel = ch
            catchUpTitle = "${ch.displayName(strip.value)} · ${p.title}"
            previewed.value = null
            // vod: seekable, and not the live .ts reconnect path or the live stall watchdog.
            player.play(urls[0], prov.userAgent, prov.login(), vod = true, contentKind = PlaybackContentKind.CATCH_UP, startMs = startMs, fallbackUrl = urls.getOrNull(1), lengthMs = p.stop - p.start,
                channelAudioDelayMs = channelAudioDelay(ch), providerId = ch.providerId, forceRestart = false,
                canStart = { !sleepTimerStopped.value && generation == playbackGeneration && stopGeneration == catchUpStopGeneration },
                onStarted = {
                    if (!screenOpened && generation == playbackGeneration && stopGeneration == catchUpStopGeneration) {
                        screenOpened = true
                        openCatchUp.tryEmit("${ch.displayName(strip.value)} · ${p.title}")
                    }
                })
        }
    }

    /** Full screen, Left held on a catch-up channel: catch-up of the programme on now, 30 s behind live. */
    fun jumpBack(ch: ChannelEntity) {
        jumpBackJob?.cancel()
        jumpBackJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            val settings = c.settings.settings.first()
            val p = guide.programmes(ch.providerId, listOf(ch), now, now + 1,
                settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds)[ch.id].orEmpty()
                .firstOrNull { it.start <= now && now < it.stop } ?: return@launch
            playCatchUp(ch, p, (now - 30_000 - p.start).coerceAtLeast(0))
        }
    }

    /** Channels watched full screen, for the "View Previous Channel With" keys. */
    private val history = ChannelHistory<ChannelEntity> { it.id }

    /** [dir] 1 = one further back (Right/Down), -1 = towards the newest again (Left/Up). */
    fun toPreviousChannel(dir: Int) { history.step(dir)?.let { switchTo(it) } }

    /** Use the normal channel switch (including parental checks), with fresh database data. */
    fun lastChannel(canContinue: () -> Boolean = { true }) {
        val previous = history.previous() ?: return
        viewModelScope.launch {
            val ch = c.db.channelDao().get(previous.id) ?: return@launch
            if (canContinue()) switchTo(ch, canContinue = canContinue)
        }
    }

    private var previewJob: kotlinx.coroutines.Job? = null

    /** Parental controls: whether [ch] showing [on] needs the PIN (its category is locked, or [on] is rated at the limit or above). */
    private suspend fun lockedNow(ch: ChannelEntity, on: GuideProgramme?): Boolean {
        val s = c.settings.settings.first() // not settings.value: at app start it still holds the defaults (parental off)
        if (!s.parentalOn) return false
        return s.parentalLocked(ch.parentalLock || ch.categoryId?.let { c.db.categoryDao().get(it) }?.parentalLock == true, on?.ageRating)
    }
    /** Release our connection before handing a permitted, unencrypted channel to another app. */
    fun openExternally(ch: ChannelEntity) {
        if (ch.drmType != null) return
        viewModelScope.launch {
            val on = onNow(ch)
            if (!c.parental.allow(lockedNow(ch, on), "c${ch.id}", on?.stop ?: (System.currentTimeMillis() + 3_600_000L), ask = true)) return@launch
            val prov = c.db.providerDao().get(ch.providerId)
            val link = if (org.imdtv.iptvtv.data.source.isStalkerLink(ch.streamUrl)) runCatching { c.stalkerLinks.resolve(ch.streamUrl) }.getOrNull() else ch.streamUrl
            player.toBackground()
            val opened = link != null && org.imdtv.iptvtv.player.canOpenExternally(link) && org.imdtv.iptvtv.player.openExternally(c.appContext,
                org.imdtv.iptvtv.data.source.streamRequest(link, prov?.userAgent, prov?.login()), ch.displayName(strip.value))
            if (!opened) { player.toForeground(); android.widget.Toast.makeText(c.appContext, R.string.vod_external_none, android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    private suspend fun onNow(ch: ChannelEntity): GuideProgramme? = System.currentTimeMillis().let { now ->
        val settings = c.settings.settings.first()
        guide.programmes(ch.providerId, listOf(ch), now, now + 1,
            settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds)[ch.id].orEmpty().firstOrNull { it.start <= now && now < it.stop }
    }
    /** The channel and programme start last let through: a new programme on the same channel is checked again. */
    private var allowedOn: Pair<Long, Long?>? = null
    /** A channel parental controls kept from playing (PIN cancelled, or autoplay): full screen says so, OK asks again. */
    val lockedChannel = MutableStateFlow<ChannelEntity?>(null)

    private val _sleepTimerStopped = MutableStateFlow(false)
    val sleepTimerStopped: StateFlow<Boolean> = _sleepTimerStopped.asStateFlow()
    private var playbackGeneration = 0L
    private var appForeground = true
    private var sportsPreviewRequested = false

    fun onAppForeground() {
        appForeground = true
        requestImmediateGuideStart()
    }

    fun onAppBackground() {
        clearHomeLiveRow()
        appForeground = false
        playbackGeneration++
        sleepStopGeneration++
        selectionRevision++
        previewJob?.cancel()
        startupJob?.cancel()
        catchUpJob?.cancel()
        jumpBackJob?.cancel()
        sportsRowGeneration++
        sportsZapJob?.cancel()
        sportsWarmJob?.cancel()
        if (sportsPreviewRequested) {
            previewed.value = null
            previewedUrl.value = null
            sportsPreviewRequested = false
        }
        cancelNumber()
    }
    private var sleepStopGeneration = 0L
    private var startupJob: kotlinx.coroutines.Job? = null
    private var catchUpJob: kotlinx.coroutines.Job? = null
    private var jumpBackJob: kotlinx.coroutines.Job? = null
    private var catchUpStopGeneration = 0L

    private val playbackStopped: () -> Unit = {
        catchUpStopGeneration++
        jumpBackJob?.cancel()
        catchUpJob?.cancel()
    }

    init {
        player.onPlaybackStopped = playbackStopped
    }

    override fun onCleared() {
        onAppBackground()
        playbackGeneration++ // Also retire retries retained by the player's connection guard.
        if (player.onPlaybackStopped === playbackStopped) player.onPlaybackStopped = null
        super.onCleared()
    }

    private var catchUpChannel: ChannelEntity? = null
    var catchUpTitle: String = ""
        private set
    val activeCatchUpChannel: ChannelEntity?
        get() = catchUpChannel?.takeIf {
            player.frameRateSession.value?.let { session ->
                session.kind == PlaybackContentKind.CATCH_UP && !session.ended
            } == true && player.playingUrl.value != null
        }

    /** Return to the live stream of the running archive's channel. */
    fun backToLive(): ChannelEntity? {
        val ch = activeCatchUpChannel ?: return null
        preview(ch, userInitiated = true)
        watched(ch)
        return ch
    }

    fun displayName(ch: ChannelEntity): String = ch.displayName(strip.value)

    fun resumeAfterUserAction() { _sleepTimerStopped.value = false }

    /** Home has no live preview; retire pending starts before stopping the shared player. */
    fun stopForHome() {
        clearHomeLiveRow()
        sportsPlaybackRequest++
        channelSwitchRequest++
        clearSportsDiagnostics()
        sleepStopGeneration++
        playbackGeneration++
        selectionRevision++
        previewJob?.cancel()
        startupJob?.cancel()
        catchUpJob?.cancel()
        jumpBackJob?.cancel()
        clearSportsRow()
        cancelNumber()
        previewed.value = null
        previewedUrl.value = null
        lockedChannel.value = null
        sportsPreviewRequested = false
        _explicitSportsGame.value = null
        player.forgetResume()
    }

    fun suppressPreviewAfterSleepTimer() {
        clearHomeLiveRow()
        _sleepTimerStopped.value = true
        sleepStopGeneration++
        playbackGeneration++
        selectionRevision++
        previewJob?.cancel()
        startupJob?.cancel()
        catchUpJob?.cancel()
        jumpBackJob?.cancel()
        cancelNumber()
        previewed.value = null
        lockedChannel.value = null
    }

    /** Only reuse the resolved stream of this channel after a non-interactive parental check. */
    suspend fun isActivelyPlayingChannel(ch: ChannelEntity): Boolean {
        fun matches(): Boolean = !sleepTimerStopped.value && activeCatchUpChannel == null &&
            previewJob?.isActive != true && lockedChannel.value == null &&
            c.parental.request.value == null && previewed.value == ch &&
            previewedUrl.value != null && previewedUrl.value == player.playingUrl.value &&
            player.isLiveStreamHealthy()
        if (!matches()) return false
        val on = if (c.settings.settings.first().parentalOn) onNow(ch) else null
        val permitted = c.parental.allow(lockedNow(ch, on), "c${ch.id}",
            on?.stop ?: (System.currentTimeMillis() + 3_600_000L), ask = false)
        return permitted && matches()
    }

    /** [ask] false (autoplay while scrolling): a locked channel just doesn't play, the PIN is asked only on OK. */
    fun preview(ch: ChannelEntity, ask: Boolean = true, key: String? = ownListKey(ch), userInitiated: Boolean = false, sportsPreview: Boolean = false, onStarted: (() -> Unit)? = null,
        beforeStart: (suspend () -> Boolean)? = null, canContinue: () -> Boolean = { true }) {
        if (!appForeground) return
        if (!canContinue()) return
        clearSportsDiagnostics()
        if (userInitiated) { clearHomeLiveRow(); resumeAfterUserAction() }
        if (sleepTimerStopped.value || (!ask && !restoreComplete.value)) return
        sportsPreviewRequested = sportsPreview
        // Guide recreation schedules autoplay again; retain the archive session on its row.
        if (!userInitiated && activeCatchUpChannel?.id == ch.id) return
        _explicitSportsGame.value?.let { (channelId, _) ->
            if (channelId != ch.id && channelId != ch.mergedInto) _explicitSportsGame.value = null
        }
        val generation = ++playbackGeneration
        jumpBackJob?.cancel()
        catchUpJob?.cancel()
        previewed.value = ch
        previewJob?.cancel() // a latency check for the channel scrolled past stops here
        previewJob = viewModelScope.launch {
            val on = if (c.settings.settings.first().parentalOn) onNow(ch) else null
            val locked = lockedNow(ch, on)
            val until = on?.stop ?: (System.currentTimeMillis() + 3_600_000L)
            if (!c.parental.allow(locked, "c${ch.id}", until, ask = false)) {
                // Not unlocked yet: stop first, so the locked channel (still playing after the app reopens on it) isn't seen behind the PIN dialog.
                player.stop()
                if (!ask || !c.parental.allow(locked, "c${ch.id}", until, ask = true)) {
                    if (previewed.value?.id == ch.id) { previewed.value = null; lockedChannel.value = ch }
                    return@launch
                }
            }
            lockedChannel.value = null
            allowedOn = ch.id to on?.start
            // The playlist's login fills the link. At app start (last channel) it may not have loaded yet, and a link
            // without it is refused (401) on every retry. Loaded (every other time), this doesn't suspend.
            // Another playlist's channel (Favourites span playlists): its own login, from the database.
            val p = if (ch.providerId == c.providerRepository.activeProviderId.first()) provider.first { it?.id == ch.providerId }!!
                else c.db.providerDao().get(ch.providerId) ?: return@launch
            // Merged channels play their best source (Settings › Channels › Merge by); others play themselves at once.
            val src = if (ch.mergeHead) org.imdtv.iptvtv.data.repo.ChannelMerge.pick(c.db, c.http, ch,
                settings.value.mergeBy, p.userAgent, p.login()) else ch
            // Home-row visibility can change while a PIN dialog or source lookup is pending.
            if (beforeStart != null && (!canContinue() || !beforeStart())) return@launch
            if (canContinue() && appForeground && !sleepTimerStopped.value && generation == playbackGeneration && previewed.value?.id == ch.id) {
                previewedUrl.value = src.streamUrl
                // Guide and full screen share the main live player's fast start and delayed ingest attach.
                player.play(src.streamUrl, p.userAgent, p.login(), drm = src.drm(),
                    channelAudioDelayMs = channelAudioDelay(ch), providerId = ch.providerId,
                    canStart = { canContinue() && appForeground && !sleepTimerStopped.value && generation == playbackGeneration && previewed.value?.id == ch.id },
                    sportsPreview = sportsPreview)
                onStarted?.invoke()
            }
            saveLast(ch, key)
        }
    }

    /** The user's own list (a custom category or Favourites) [ch] plays from, so the guide reopens there (#63). */
    private fun ownListKey(ch: ChannelEntity): String? = entry.value
        ?.takeIf { (it is RailEntry.Custom || it == RailEntry.Favourites) && channels.value.any { c -> c.id == ch.id } }?.key

    private suspend fun saveLast(ch: ChannelEntity, key: String?) = c.settings.update { it.copy(lastLiveChannelId = ch.id, lastLiveEntryKey = key) }

    init {
        // Parental controls: a rated programme starting on the channel being watched is checked like a new channel.
        viewModelScope.launch {
            now.collect {
                val ch = previewed.value ?: return@collect
                if (!settings.value.parentalOn || previewJob?.isActive == true) return@collect
                val on = onNow(ch)
                if (allowedOn == ch.id to on?.start) return@collect
                if (lockedNow(ch, on)) preview(ch, sportsPreview = sportsPreviewRequested) else allowedOn = ch.id to on?.start
            }
        }
    }

    /** Recently watched channels of the active playlist, newest first (spec §4.2). */
    val recents: StateFlow<List<ChannelEntity>> = c.db.recentDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** A channel started full screen (or zapped to): Recents and the last channel. Previews only set the last channel. */
    fun watched(ch: ChannelEntity, key: String? = ownListKey(ch)) {
        history.played(ch)
        viewModelScope.launch {
            c.db.recentDao().record(ch.providerId, ch.id, System.currentTimeMillis())
            saveLast(ch, key)
        }
    }

    /** Now and next for the overlay's Recents cards, which may be outside the selected category. */
    val recentProgrammes: StateFlow<Map<Long, List<GuideProgramme>>> =
        combine(recents, now, c.db.epgDao().observeGuideVersion(),
            c.settings.settings.map { it.epgTimeOffsetMinutes to it.epgTimeOffsetSeconds }.distinctUntilChanged()) { r, n, _, offset -> Triple(r, n, offset) }
            .mapLatest { (r, n, offset) -> r.groupBy { it.providerId }.flatMap { (id, channels) -> guide.programmes(id, channels, n, n + 12 * 3_600_000L, offset.first, offset.second).entries.map { it.key to it.value } }.toMap() } // now and next
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Full screen Up/Down (spec §4.2): the next/previous channel of the selected category, wrapping. */
    fun zapBy(delta: Int) {
        if (zapHomeLiveRow(delta)) return
        if (listing.value.first != entry.value?.key) return // a just-switched category's list hasn't loaded: don't zap in the old one
        val list = channels.value
        val id = zap(list.map { it.id }, focused.value?.id ?: return, delta) ?: return
        val ch = list.first { it.id == id }
        if (ch.id == focused.value?.id) return // a category of one zaps to itself
        zapTo(ch)
    }

    private fun zapTo(ch: ChannelEntity) {
        history.played(ch) // also when zapping Recents, which skips watched()
        focused.value = ch
        preview(ch, userInitiated = true) // also writes lastLiveChannelId
        if (zapRecordsRecent(entry.value)) watched(ch)
    }

    // --- Channel number entry (remote's number keys) ---

    private val digits = DigitBuffer()
    /** The number box's text: digits so far ("75_"), or "No channel 754" for a moment; empty when hidden. */
    val typed = MutableStateFlow("")
    private var typedJob: kotlinx.coroutines.Job? = null
    private var typedFullScreen = false
    private var swallowOkUp = false // the OK that committed must not also open the overlay / click a row on key-up
    /** Guide: a typed number found this channel; the guide moves its focus there. */
    val jumps = kotlinx.coroutines.flow.MutableSharedFlow<ChannelEntity>(extraBufferCapacity = 1)

    /** Displayed number [n] (custom first) among the active playlist's visible channels; the selected list wins, else any category. */
    suspend fun channelByNumber(n: Int): ChannelEntity? {
        val found = c.db.channelDao().byNumber(provider.value?.id ?: return null, n)
        val here = channels.value.mapTo(HashSet()) { it.id }
        return found.firstOrNull { it.id in here } ?: found.firstOrNull()
    }

    /** Number keys for full screen ([fullScreen]) or the guide: true when the key was used. */
    fun numberKey(e: KeyEvent, fullScreen: Boolean): Boolean {
        if (!settings.value.numberButtonsForChannels || org.imdtv.iptvtv.ui.PromptVisibility.textInputFocused ||
            org.imdtv.iptvtv.ui.PromptVisibility.modalCount > 0 || c.parental.request.value != null) {
            cancelNumber()
            return false
        }
        val down = e.type == KeyEventType.KeyDown
        val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
        val d = digitOf(e.key)
        if (d == null) {
            if (!ok) return false
            if (!down && swallowOkUp) { swallowOkUp = false; return true }
            if (!down || !digits.active) return false
            swallowOkUp = true
            commitNumber()
            return true
        }
        if (down && e.nativeKeyEvent.repeatCount == 0) {
            typedFullScreen = fullScreen
            typedJob?.cancel()
            digits.append(d)?.let { commitNumber(it); return true }
            typed.value = digits.text + "_"
            typedJob = viewModelScope.launch { delay(2_000); commitNumber() }
        }
        return true
    }

    fun cancelNumber() { typedJob?.cancel(); digits.cancel(); typed.value = "" }

    init {
        viewModelScope.launch {
            settings.map { it.numberButtonsForChannels }.distinctUntilChanged().collect { enabled ->
                if (!enabled) cancelNumber()
            }
        }
    }

    private fun commitNumber(number: Int? = digits.commit()) {
        typedJob?.cancel()
        if (!numberEntryAllowed()) { cancelNumber(); return }
        val n = number ?: return
        typed.value = "$n"
        typedJob = viewModelScope.launch {
            val ch = channelByNumber(n)
            if (!numberEntryAllowed()) { cancelNumber(); return@launch }
            if (ch == null) { typed.value = getApplication<Application>().getString(R.string.live_no_channel, n); delay(1_500); typed.value = ""; return@launch }
            typed.value = ""
            if (typedFullScreen) {
                clearHomeLiveRow()
                clearSportsRow()
                if (ch.id != focused.value?.id) if (ch.id in channels.value.map { it.id }) zapTo(ch) else switchTo(ch)
            } else {
                selectCategoryOf(ch)
                focused.value = ch
                jumps.tryEmit(ch)
            }
        }
    }

    private fun numberEntryAllowed() = settings.value.numberButtonsForChannels &&
        !org.imdtv.iptvtv.ui.PromptVisibility.textInputFocused &&
        org.imdtv.iptvtv.ui.PromptVisibility.modalCount == 0 && c.parental.request.value == null

    private fun selectCategoryOf(ch: ChannelEntity) {
        if (ch.id in channels.value.map { it.id }) return
        rail.value?.map { it.entry }?.find { it is RailEntry.Provider && it.category.id == ch.categoryId }?.let { select(it) }
    }

    /** A Recents card: play it and select its category, so Up/Down then zaps there and Back lands on it in the guide. */
    fun switchTo(ch: ChannelEntity, userInitiated: Boolean = true, canContinue: () -> Boolean = { true }) {
        if (!canContinue()) return
        if (userInitiated) clearHomeLiveRow()
        if (userInitiated) clearSportsRow()
        selectionRevision++ // explicit selection also invalidates pending startup restoration
        // Picked from the custom category or Favourites already open: stay in it (#63).
        if (ownListKey(ch) == null) rail.value?.map { it.entry }?.find { it is RailEntry.Provider && it.category.id == ch.categoryId }?.let { select(it) }
        focused.value = ch
        preview(ch, userInitiated = userInitiated, canContinue = canContinue)
        watched(ch)
    }

    /** Launch on the last channel full screen: select its category and focus it so Back lands on it in the guide. */
    fun startOn(ch: ChannelEntity) {
        if (selectionRevision != 0L) return
        val revision = selectionRevision
        startupJob?.cancel()
        startupJob = viewModelScope.launch {
            val id = provider.filterNotNull().first().id
            val saved = c.settings.settings.first().let { s -> s.lastLiveEntryKey.takeIf { s.lastLiveChannelId == ch.id } }
            val loaded = loadedRail.filterNotNull().first { it.providerId == id || provider.value?.id != id }
            if (selectionRevision != revision || provider.value?.id != id) return@launch
            val selected = loaded.restoreEntry(saved, ch)
            entry.value = selected
            selectedProvider = id
            restoreComplete.value = true
            focused.value = ch
            preview(ch, key = selected?.key)
            watched(ch, selected?.key)
        }
    }

    // --- Long-press menu actions (spec §4.3) ---

    val favouriteIds: StateFlow<Set<Long>> = c.db.favouriteDao().observeLiveIds().map { it.toHashSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val groups: StateFlow<List<CustomGroupEntity>> = c.db.customGroupDao().observeCustomGroups()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun toggleFavourite(ch: ChannelEntity) {
        viewModelScope.launch {
            val dao = c.db.favouriteDao()
            if (ch.id in favouriteIds.value) dao.remove(ch.providerId, Kind.LIVE, ch.id)
            else dao.add(FavouriteEntity(ch.providerId, Kind.LIVE, ch.id, System.currentTimeMillis()))
        }
    }

    fun addToGroup(ch: ChannelEntity, groupId: Long) { viewModelScope.launch { c.db.customGroupDao().addChannel(groupId, ch.id) } }

    fun removeFromGroup(ch: ChannelEntity, groupId: Long) { viewModelScope.launch { c.db.customGroupDao().removeChannel(groupId, ch.id) } }

    fun addToNewGroup(ch: ChannelEntity, name: String) {
        viewModelScope.launch { c.db.customGroupDao().run { addChannel(create(ch.providerId, name), ch.id) } }
    }

    /** Blank resets to the provider's name. */
    fun rename(ch: ChannelEntity, name: String?) {
        viewModelScope.launch { c.db.channelDao().setCustomName(ch.id, name?.trim()?.takeIf { it.isNotEmpty() }) }
    }

    /** Hold OK on a category › Enable / Disable Parental Lock; unlocking takes the PIN. */
    /** Hold OK on a channel › Enable / Disable Parental Lock; unlocking takes the PIN. */
    fun setChannelLock(ch: ChannelEntity, on: Boolean) {
        viewModelScope.launch { if (on || c.parental.askPin()) c.db.channelDao().setParentalLock(ch.id, on) }
    }

    fun setParentalLock(cat: org.imdtv.iptvtv.data.db.CategoryEntity, on: Boolean) {
        viewModelScope.launch { if (on || c.parental.askPin()) c.db.categoryDao().setParentalLock(cat.id, on) }
    }

    /** Gives [ch] number [n]; a number another channel shows first asks [onTaken] (unless [confirmed]), then swaps. */
    fun changeNumber(ch: ChannelEntity, n: Int, confirmed: Boolean = false, onTaken: (ChannelEntity, Int) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            val dao = c.db.channelDao()
            val holder = dao.numberHolders(ch.providerId, ch.id, n).firstOrNull()
            if (holder != null && !confirmed) onTaken(holder, dao.swapTarget(ch, n)) else dao.changeNumber(ch, n)
        }
    }

    // Change logo… (spec §4.3)
    suspend fun logoCandidates(ch: ChannelEntity): List<String> = c.logos.candidatesFor(ch)
    fun setCustomLogoUrl(ch: ChannelEntity, url: String) { viewModelScope.launch { c.logos.setCustomUrl(ch.id, url) } }
    fun setCustomLogoFile(ch: ChannelEntity, uri: android.net.Uri, ext: String) {
        viewModelScope.launch {
            runCatching { c.logos.setCustomFromFile(ch.id, { getApplication<android.app.Application>().contentResolver.openInputStream(uri)!! }, ext) }
                .onFailure { android.util.Log.w("LiveViewModel", "custom logo: $it") }
        }
    }
    fun useAutomaticLogo(ch: ChannelEntity) { viewModelScope.launch { c.logos.clearCustom(ch.id) } }

    // Use guide from… (spec §5.4)
    /** Donors with their category name, for "<name> · <category>". */
    /** Playlist channels with a guide, then channels of the playlist's EPG sources, labelled by source. */
    suspend fun donors(ch: ChannelEntity, query: String): List<GuideChoice> {
        // The channel list and its same-name siblings (~3 s on a TV box) are worked out once per channel, not per search.
        val pool = donorPool?.takeIf { it.channelId == ch.id } ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            // Only guides with programmes still to come, and not the one this channel already has: offering a linked channel
            // whose guide was empty (often the very same link) meant picking it changed nothing (#19).
            val live = c.db.programmeDao().liveKeys(System.currentTimeMillis()).toHashSet()
            val linkRows = c.db.epgDao().links(ch.providerId)
            val keys = linkRows.associate { it.channelId to ProgrammeEntity.key(it.sourceId, it.xmltvId) }
            val useful = { k: String? -> k != null && k != keys[ch.id] && k in live }
            val list = c.db.channelDao().withGuide(ch.providerId).filter { useful(keys[it.id]) }
            // Every guide of this playlist (its own, open-source, yours), so a name the matcher missed can be searched (#19).
            val sources = c.db.epgDao().sources(ch.providerId)
            val categories = c.db.categoryDao().allKinds(ch.providerId)
            val sourceRows = sources.flatMap { c.db.epgDao().channels(it.id) }
                .filter { useful(ProgrammeEntity.key(it.sourceId, it.xmltvId)) }
            DonorPool(ch.id, list, guideSiblings(ch, list),
                categories.associate { it.id to it.name }, categories.associate { it.id to it.country },
                sourceRows, sourceRows.associate { (it.sourceId to it.xmltvId) to it.displayName },
                sources.associateBy { it.id }, linkRows.associateBy { it.channelId })
        }.also { donorPool = it }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val channelCandidates = guideDonors(ch, pool.list, query, siblings = pool.siblings)
            val sourceCandidates = sourceChannelChoices(ch.name, pool.sourceRows,
                pool.sources.mapValues { org.imdtv.iptvtv.ui.settings.sourceLabel(it.value) }, query)
            val candidateKeys = channelCandidates.mapNotNull { candidate ->
                pool.links[candidate.id]?.let { ProgrammeEntity.key(it.sourceId, it.xmltvId) }
            } + sourceCandidates.map { ProgrammeEntity.key(it.sourceId, it.xmltvId) }
            val now = System.currentTimeMillis()
            val current = if (candidateKeys.isEmpty()) emptyMap() else
                c.db.programmeDao().currentTitles(candidateKeys.distinct(), now)
                    .distinctBy { it.epgChannelKey }.associate { it.epgChannelKey to it.title }
            val preferredCountry = normaliseChannelName(ch.name).country
                ?: ch.categoryId?.let(pool.categoryCountries::get)?.let(::canonicalCountryCode)
            val channelChoices = channelCandidates.mapNotNull { candidate ->
                val link = pool.links[candidate.id] ?: return@mapNotNull null
                val key = ProgrammeEntity.key(link.sourceId, link.xmltvId)
                val guideName = pool.guideNames[link.sourceId to link.xmltvId] ?: candidate.name
                val source = pool.sources[link.sourceId]
                val country = normaliseChannelName(guideName).country
                    ?: candidate.categoryId?.let(pool.categoryCountries::get)?.let(::canonicalCountryCode)
                    ?: source?.let { bosniaSourceHint(it.name, it.url, org.imdtv.iptvtv.ui.settings.sourceLabel(it)) }
                GuideChoice.Channel(candidate, candidate.categoryId?.let(pool.cats::get), country,
                    pool.sources[link.sourceId]?.let { org.imdtv.iptvtv.ui.settings.sourceLabel(it) }.orEmpty(), guideName, current[key],
                    pool.sources[link.sourceId]?.priority ?: Int.MAX_VALUE)
            }
            val sourceChoices = sourceCandidates.map { candidate ->
                val source = pool.sources[candidate.sourceId]
                val country = normaliseChannelName(candidate.name).country
                    ?: source?.let { bosniaSourceHint(candidate.source, it.name, it.url) }
                GuideChoice.Source(candidate, country, candidate.name, current[ProgrammeEntity.key(candidate.sourceId, candidate.xmltvId)],
                    pool.sources[candidate.sourceId]?.priority ?: Int.MAX_VALUE)
            }
            (channelChoices + sourceChoices).sortedWith(compareBy<GuideChoice>(
                { guideCountrySortKey(it.country, preferredCountry).first },
                { guideCountrySortKey(it.country, preferredCountry).second },
                { it.sourcePriority },
                { it.guideName.lowercase() },
            ))
        }
    }

    private class DonorPool(
        val channelId: Long,
        val list: List<ChannelEntity>,
        val siblings: List<ChannelEntity>,
        val cats: Map<Long, String>,
        val categoryCountries: Map<Long, String?>,
        val sourceRows: List<EpgChannelEntity>,
        val guideNames: Map<Pair<Long, String>, String>,
        val sources: Map<Long, org.imdtv.iptvtv.data.db.EpgSourceEntity>,
        val links: Map<Long, EpgLinkEntity>,
    )
    private var donorPool: DonorPool? = null
    /** The picker closed: links may change before it opens again. */
    fun clearDonors() { donorPool = null }
    suspend fun guideLink(ch: ChannelEntity): EpgLinkEntity? = c.db.epgDao().link(ch.id)
    fun removeGuide(ch: ChannelEntity) {
        viewModelScope.launch { c.db.epgDao().upsertLinks(listOf(EpgLinkEntity.noGuide(ch.id))); c.db.epgDao().refreshEpgLogos(ch.providerId); guideBump.value++ }
    }
    fun useGuideFrom(ch: ChannelEntity, donor: ChannelEntity) {
        viewModelScope.launch {
            val l = c.db.epgDao().link(donor.id) ?: return@launch
            c.db.epgDao().upsertLinks(listOf(EpgLinkEntity(ch.id, l.sourceId, l.xmltvId, manual = true)))
            c.db.epgDao().refreshEpgLogos(ch.providerId)
            guideBump.value++
            c.recordings.syncSeries(ch.providerId)
        }
    }
    /** A manual link to a channel of one of Your EPG sources: the matcher never touches it. */
    fun useGuideFrom(ch: ChannelEntity, s: SourceChannel) {
        viewModelScope.launch {
            c.db.epgDao().upsertLinks(listOf(EpgLinkEntity(ch.id, s.sourceId, s.xmltvId, manual = true)))
            c.db.epgDao().refreshEpgLogos(ch.providerId)
            guideBump.value++
            c.recordings.syncSeries(ch.providerId)
        }
    }
    /** null = follow the EPG source's offset. */
    fun setEpgOffset(ch: ChannelEntity, minutes: Int?) {
        viewModelScope.launch {
            c.db.channelDao().setEpgOffset(ch.id, minutes)
            guideBump.value++
            c.recordings.syncSeries(ch.providerId)
        }
    }
    fun useAutomaticGuide(ch: ChannelEntity) {
        viewModelScope.launch {
            c.db.epgDao().deleteLink(ch.id)
            c.epgMatcher.rematch(ch.providerId)  // follows Guide source and Borrow settings
            guideBump.value++
            c.recordings.syncSeries(ch.providerId)
        }
    }

    // --- Recording (channel menu) ---

    val recordingOn: StateFlow<Boolean> = c.settings.settings.map { it.recordingOn }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** (channelId, programme start) of scheduled/recording programmes: the guide's dot and the menu's mark. */
    val marks: StateFlow<Set<Pair<Long, Long>>> = c.recordings.marks().stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    /** Past catch-up downloads must not mark the programme currently on air. */
    val liveRecordingChannels: StateFlow<Set<Long>> = c.recordings.running
        .map { m -> m.values.filter { it.scheduledEnd > System.currentTimeMillis() }.mapNotNull { it.channelId }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    fun recordCatchUp(ch: ChannelEntity, p: org.imdtv.iptvtv.data.repo.GuideProgramme) {
        viewModelScope.launch {
            if (!c.parental.allow(lockedNow(ch, p), "c${ch.id}@${p.start}", p.stop, ask = true)) return@launch
            c.recordings.recordCatchUp(ch, ch.displayName(strip.value), p)
        }
    }

    /** Channel id → the recording running on it. */
    val recordingOnChannel: StateFlow<Map<Long, Long>> = c.recordings.running
        .map { m -> m.values.mapNotNull { r -> r.channelId?.let { it to r.id } }.toMap() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Now and the next programmes (up to 8, next 24 h) for "Record a later programme…". */
    suspend fun upcoming(ch: ChannelEntity): List<GuideProgramme> {
        val t = System.currentTimeMillis()
        val settings = c.settings.settings.first()
        return guide.programmes(ch.providerId, listOf(ch), t, t + 24 * 3_600_000L,
            settings.epgTimeOffsetMinutes, settings.epgTimeOffsetSeconds)[ch.id].orEmpty().take(8)
    }

    fun recordNow(ch: ChannelEntity) {
        viewModelScope.launch {
            val t = System.currentTimeMillis()
            c.recordings.recordNow(ch, ch.displayName(strip.value), upcoming(ch).firstOrNull { it.start <= t && t < it.stop })
        }
    }

    /** Remote recording never uses a stale focus row or bypasses the current programme's PIN gate. */
    fun recordFromRemote(canContinue: () -> Boolean) {
        val playing = previewing ?: return
        viewModelScope.launch {
            fun valid() = canContinue() && c.parental.request.value == null &&
                player.currentUrl != null && activeCatchUpChannel == null && previewing?.id == playing.id
            if (!valid() || !c.settings.settings.first().recordingOn) return@launch
            val ch = c.db.channelDao().get(playing.id) ?: return@launch
            val on = onNow(ch)
            if (!c.parental.allow(lockedNow(ch, on), "c${ch.id}",
                    on?.stop ?: (System.currentTimeMillis() + 3_600_000L), ask = true)) return@launch
            if (valid() && c.settings.settings.first().recordingOn && isActivelyPlayingChannel(ch) && valid())
                c.recordings.recordNow(ch, ch.displayName(strip.value), on)
        }
    }

    // --- Guide search across enabled Live playlists ---

    val guideSearchQuery = MutableStateFlow("")
    private val guideSearchRefresh = MutableStateFlow(0L)
    fun refreshGuideSearch() { guideSearchRefresh.value++ }
    private val guideSearchVersion = combine(
        c.search.version, c.db.epgDao().observeGuideVersion(), c.providerRepository.activeProviderId,
        c.settings.settings.map { Triple(it.epgTimeOffsetMinutes, it.epgTimeOffsetSeconds, it.removeNameSymbols) }.distinctUntilChanged(),
        combine(guideSearchRefresh, guideBump) { refresh, bump -> refresh to bump },
    ) { catalogue, epg, active, settings, refresh -> listOf(catalogue, epg, active, settings, refresh) }

    internal val guideSearchResults = org.imdtv.iptvtv.ui.search.searchFlow(guideSearchQuery, guideSearchVersion) { query ->
        val active = c.providerRepository.activeProviderId.first() ?: return@searchFlow emptyList<GuideSearchHit>()
        val settings = c.settings.settings.first()
        val playlists = c.providerRepository.inUse(active, Kind.LIVE).mapNotNull { id ->
            c.db.providerDao().get(id)?.takeIf { it.enabled && it.loads(Kind.LIVE) }
        }
        val strips = playlists.associate { it.id to org.imdtv.iptvtv.data.catalogue.channelStrip(it.nameStrip, settings.removeNameSymbols) }
        c.search.guide(playlists.map { it.id to strips.getValue(it.id) }, query, System.currentTimeMillis(),
            globalOffsetMinutes = settings.epgTimeOffsetMinutes, globalOffsetSeconds = settings.epgTimeOffsetSeconds).map { hit ->
            GuideSearchHit(hit, hit.ch.displayName(strips.getValue(hit.ch.providerId)))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0, 0), null)

    // --- Reminders: configurable lead time, without changing EPG offsets ---
    private val reminderRows = c.db.reminderDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** (channel id, programme start) of every reminder, as [marks]. */
    val reminders: StateFlow<Set<Pair<Long, Long>>> = reminderRows.map { rs -> rs.mapTo(HashSet()) { it.channelId to it.programmeStart } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    /** The reminder whose popup shows; answering it deletes the row, which brings up the next one. */
    val dueReminder = MutableStateFlow<org.imdtv.iptvtv.data.db.ReminderEntity?>(null)
    private var displayedReminderId: Long? = null
    fun reminderDisplayed(id: Long) { displayedReminderId = id }

    init {
        viewModelScope.launch {
            combine(reminderRows, c.settings.settings.map { it.reminderLeadMinutes }.distinctUntilChanged()) { rows, lead ->
                rows to lead
            }.collectLatest { (rows, leadMinutes) ->
                while (true) {
                    val now = System.currentTimeMillis()
                    rows.filter { it.gone(now) && it.id != displayedReminderId }.takeIf { it.isNotEmpty() }?.let { c.db.reminderDao().delete(it); return@collectLatest }
                    val current = dueReminder.value
                    if (current != null && rows.any { it.id == current.id }) {
                        if (current.id == displayedReminderId) return@collectLatest
                        if (current.dueAt(leadMinutes) <= now) {
                            delay((current.programmeStart + REMIND_LATE - now).coerceAtLeast(1))
                            continue
                        }
                    }
                    dueReminder.value = firstDue(rows, now, leadMinutes)
                    if (dueReminder.value != null) continue
                    delay((nextDue(rows, now, leadMinutes) ?: return@collectLatest) - now)
                }
            }
        }
    }

    fun remind(ch: ChannelEntity, p: GuideProgramme, onSaved: () -> Unit = {}) { viewModelScope.launch { c.db.reminderDao().insert(org.imdtv.iptvtv.data.db.ReminderEntity(channelId = ch.id, programmeStart = p.start, title = p.title)); onSaved() } }
    fun cancelReminder(ch: ChannelEntity, p: GuideProgramme, onRemoved: () -> Unit = {}) { viewModelScope.launch { c.db.reminderDao().delete(ch.id, p.start); onRemoved() } }

    /** Closes the popup and drops its row. */
    fun answerReminder(r: org.imdtv.iptvtv.data.db.ReminderEntity) {
        viewModelScope.launch {
            c.db.reminderDao().deleteById(r.id)
            if (dueReminder.value?.id == r.id) dueReminder.value = null
        }
    }

    /** The reminder's channel, renamed as the guide shows it; null if it has gone from the playlist. */
    suspend fun reminderChannel(r: org.imdtv.iptvtv.data.db.ReminderEntity) = reminderChannel(r.channelId)

    suspend fun reminderChannel(channelId: Long) = channels.value.find { it.id == channelId } ?: c.db.channelDao().get(channelId)

    /** Sports focus changes may resolve another game to the same live session. */
    suspend fun previewSportsChannel(ch: ChannelEntity) {
        if (!appForeground) return
        val existing = previewed.value
        val job = previewJob
        val revision = selectionRevision
        val generation = sleepStopGeneration
        if (existing != null && existing.providerId == ch.providerId &&
            (existing.id == ch.id || existing.streamUrl == ch.streamUrl)) {
            job?.join()
            if (previewJob !== job || previewed.value != existing || selectionRevision != revision ||
                sleepStopGeneration != generation || sleepTimerStopped.value) return
            val on = if (settings.value.parentalOn) onNow(ch) else null
            if (isActivelyPlayingChannel(existing) && c.parental.allow(lockedNow(ch, on), "c${ch.id}",
                    on?.stop ?: (System.currentTimeMillis() + 3_600_000L), ask = false)) {
                previewed.value = ch
                sportsPreviewRequested = true
                player.markSportsPreview()
                return
            }
        }
        preview(ch, ask = false, sportsPreview = true)
    }

    /** Provider restoration clears sports info; restore it after the selected channel starts. */
    private var sportsPlaybackRequest = 0L
    private var channelSwitchRequest = 0L
    private var sportsDiagnostics: androidx.media3.common.Player.Listener? = null

    private fun clearSportsDiagnostics() {
        sportsDiagnostics?.let { player.player.removeListener(it) }
        sportsDiagnostics = null
    }

    private fun watchSportsAudio(request: Long) {
        clearSportsDiagnostics()
        var previous = ""
        fun logState(p: androidx.media3.common.Player) {
                if (request != sportsPlaybackRequest) return
                val audio = p.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
                val systemAudio = getApplication<Application>().getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                val state = "state=${p.playbackState} play=${p.playWhenReady} playing=${p.isPlaying} " +
                    "suppression=${p.playbackSuppressionReason} volume=${p.volume} " +
                    "audioGroups=${audio.size} audioSelected=${audio.any { it.isSelected }} " +
                    "systemMute=${systemAudio.isStreamMute(android.media.AudioManager.STREAM_MUSIC)} " +
                    "systemVolume=${systemAudio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)} " +
                    "error=${p.playerError?.errorCode}"
                if (state != previous) { previous = state; android.util.Log.i("SportsAudio", "request=$request $state") }
        }
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onEvents(p: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) = logState(p)
        }
        sportsDiagnostics = listener
        player.player.addListener(listener)
        logState(player.player)
    }

    suspend fun startSportsChannel(ch: ChannelEntity, game: Game?, waitForReady: Boolean = true,
        canContinue: () -> Boolean = { true }, onReady: (ChannelEntity) -> Unit) {
        clearHomeLiveRow()
        val request = ++sportsPlaybackRequest
        val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        fun current() = request == sportsPlaybackRequest && owner?.isCancelled != true && canContinue()
        if (!current()) return
        // Finish the existing request, including PIN/source resolution, rather than cancelling
        // and starting it again when OK arrives during preview startup.
        val existing = previewed.value
        val existingJob = previewJob
        val revision = selectionRevision
        val stopGeneration = sleepStopGeneration
        fun sameSportsStream(): Boolean = existing != null && existing.providerId == ch.providerId &&
            (existing.id == ch.id || existing.streamUrl == ch.streamUrl ||
                // TVG IDs can be shared by different quality/region variants. Require the
                // resolved preview URL as well before adopting a different channel record.
                (!ch.tvgId.isNullOrBlank() && existing.tvgId == ch.tvgId && previewedUrl.value == ch.streamUrl))
        if (sameSportsStream() && existingJob?.isActive == true) {
            existingJob.join()
            if (!current() || existingJob.isCancelled || previewJob !== existingJob || previewed.value != existing ||
                selectionRevision != revision || sleepStopGeneration != stopGeneration || sleepTimerStopped.value) {
                android.util.Log.i("SportsHub", "Full-screen adoption skipped: preview superseded or stopped")
                return
            }
        }
        // READY and BUFFERING both retain the same live session and its surface.
        if (provider.value?.id == ch.providerId && c.providerRepository.activeProviderId.first() == ch.providerId &&
            sameSportsStream() && existing != null && previewed.value == existing && isActivelyPlayingChannel(existing) &&
            current() && sleepStopGeneration == stopGeneration) {
            resumeAfterUserAction()
            selectionRevision++
            selectCategoryOf(ch)
            leavePast()
            previewed.value = ch
            focused.value = ch
            watched(ch)
            setExplicitSportsGame(ch.id, game)
            player.promoteSportsPreview()
            sportsPreviewRequested = false
            player.setVolume(1f)
            player.player.playWhenReady = true
            watchSportsAudio(request)
            onReady(ch)
            return
        }
        val reason = when {
            provider.value?.id != ch.providerId -> "provider changed"
            existing == null -> "no preview"
            !sameSportsStream() -> "different channel"
            previewed.value != existing -> "preview changed"
            previewJob?.isActive == true -> "preview pending"
            lockedChannel.value != null || c.parental.request.value != null -> "parental check"
            !player.isLiveStreamHealthy() -> "player not ready or buffering"
            else -> "session or permission mismatch"
        }
        android.util.Log.i("SportsHub", "Full-screen adoption fallback: $reason")
        if (!current() || sleepStopGeneration != stopGeneration) return
        switchToReminderChannel(ch.id, leavePlayer = {}, preserveSportsRow = true,
            waitForReady = waitForReady, canContinue = ::current, onReady = { ready ->
            setExplicitSportsGame(ready.id, game)
            player.promoteSportsPreview()
            sportsPreviewRequested = false
            player.setVolume(1f)
            player.player.playWhenReady = true
            watchSportsAudio(request)
            onReady(ready)
        })
    }

    /** Explicit user selection; leaves recording playback before reusing the foreground player. */
    suspend fun switchToReminderChannel(channelId: Long, leavePlayer: () -> Unit, preserveSportsRow: Boolean = false,
        waitForReady: Boolean = true, canContinue: () -> Boolean = { true }, onReady: (ChannelEntity) -> Unit) {
        clearHomeLiveRow()
        val request = ++channelSwitchRequest
        val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        if (!preserveSportsRow) clearSportsRow()
        resumeAfterUserAction()
        val generation = sleepStopGeneration
        fun current() = request == channelSwitchRequest && owner?.isCancelled != true && canContinue() &&
            appForeground && !sleepTimerStopped.value && generation == sleepStopGeneration
        val ch = (if (waitForReady) reminderChannel(channelId) else c.db.channelDao().get(channelId)) ?: return
        val target = c.db.providerDao().get(ch.providerId) ?: return
        if (!target.enabled || !target.loads(Kind.LIVE)) return
        if (!waitForReady) {
            val category = ch.categoryId?.let { c.db.categoryDao().get(it) } ?: return
            if (ch.hidden || ch.mergedInto != null || category.hidden || category.kind != Kind.LIVE ||
                category.providerId != ch.providerId) return
        }
        if (!current()) return
        leavePlayer()
        if (provider.value?.id != ch.providerId || c.providerRepository.activeProviderId.first() != ch.providerId) {
            usePlaylistAt(ch.providerId, ch.categoryId)
            provider.filterNotNull().first { it.id == ch.providerId }
            if (waitForReady) {
                loadedRail.filterNotNull().first { it.providerId == ch.providerId }
                restoreComplete.first { it }
            }
        }
        if (!current()) return
        var committed = false
        if (waitForReady) {
            switchTo(ch, userInitiated = false, canContinue = { committed || current() })
        } else {
            // Home needs the validated stream, not the complete guide. Keep a pending playlist entry
            // until its rail arrives; select() would clear it and restore the wrong category later.
            selectionRevision++
            if (pendingProvider != ch.providerId) selectCategoryOf(ch)
            focused.value = ch
            preview(ch, userInitiated = false, canContinue = { committed || current() }, onStarted = {
                // preview has completed PIN/source checks and handed playback to the player.
                // Navigate now, before its saveLast write, retaining the same stream/session.
                if (!committed && current() && previewed.value?.id == ch.id && lockedChannel.value == null) {
                    committed = true
                    onReady(ch)
                }
            })
            watched(ch)
        }
        val job = previewJob
        val revision = selectionRevision
        try { job?.join() }
        catch (e: kotlinx.coroutines.CancellationException) {
            if (previewJob === job && selectionRevision == revision) job?.cancel()
            throw e
        }
        if (!current() || job?.isCancelled == true || previewJob !== job || selectionRevision != revision ||
            previewed.value?.id != ch.id || lockedChannel.value != null) return
        if (!waitForReady) return
        val ready = kotlinx.coroutines.withTimeoutOrNull(30_000) {
            while (player.player.playbackState != androidx.media3.common.Player.STATE_READY) {
                if (!current() || previewed.value?.id != ch.id || selectionRevision != revision) return@withTimeoutOrNull false
                delay(50)
            }
            previewed.value?.id == ch.id && selectionRevision == revision
        } == true
        if (!ready || !current()) return
        committed = true
        onReady(ch)
    }

    val seriesRules = c.recordings.observeSeriesRules()
    fun recordSeries(ch: ChannelEntity, p: GuideProgramme) {
        viewModelScope.launch { c.recordings.addSeriesRule(ch, p.title, p) }
    }

    fun schedule(ch: ChannelEntity, p: GuideProgramme) { viewModelScope.launch { c.recordings.schedule(ch, ch.displayName(strip.value), p) } }

    /** The scheduled (or running) recording of [p] on [ch]: cancelled, or stopped if it has started. */
    fun cancelRecording(ch: ChannelEntity, p: GuideProgramme) {
        viewModelScope.launch {
            val r = c.db.recordingDao().onChannel(ch.id, listOf(org.imdtv.iptvtv.recording.RecStatus.SCHEDULED, org.imdtv.iptvtv.recording.RecStatus.RECORDING))
                .firstOrNull { it.programmeStart == p.start } ?: return@launch
            if (r.status == org.imdtv.iptvtv.recording.RecStatus.RECORDING) c.recordings.stop(r.id) else c.recordings.cancel(r.id)
        }
    }

    fun stopRecording(id: Long) = c.recordings.stop(id)

    fun hide(ch: ChannelEntity) { viewModelScope.launch { c.db.channelDao().setHidden(ch.id, true) } }

    /** Long OK › Merge channel, then OK on [into]: [src] becomes one of [into]'s sources. */
    fun merge(src: ChannelEntity, into: ChannelEntity) { viewModelScope.launch { org.imdtv.iptvtv.data.repo.ChannelMerge.merge(c.db, src, into) } }
    suspend fun mergedMembers(head: ChannelEntity) = org.imdtv.iptvtv.data.repo.ChannelMerge.members(c.db.channelDao(), head)
    /** View merged channels' switch: [member] out of [head], or back in. */
    suspend fun setMerged(member: ChannelEntity, head: ChannelEntity, on: Boolean) =
        if (on) org.imdtv.iptvtv.data.repo.ChannelMerge.merge(c.db, member, head) else org.imdtv.iptvtv.data.repo.ChannelMerge.unmergeOne(c.db, member)
    fun unmerge(head: ChannelEntity) { viewModelScope.launch { org.imdtv.iptvtv.data.repo.ChannelMerge.unmerge(c.db, head) } }

    fun hideCategory(cat: CategoryEntity) { viewModelScope.launch { c.db.categoryDao().setHidden(cat.id, true) } }

    /** Moves [delta] places among the categories the rail shows, so a step never vanishes behind a hidden one. */
    private val moveLock = kotlinx.coroutines.sync.Mutex()
    /** The channel's own audio sync (Player menu), or null = Settings › Playback › Audio sync. */
    fun channelAudioDelay(ch: ChannelEntity): Int? = org.imdtv.iptvtv.data.settings.parseChannelDelays(settings.value.channelAudioDelays)[
        org.imdtv.iptvtv.data.settings.channelDelayKey(ch.providerId, ch.remoteId)]
    fun setChannelAudioDelay(ch: ChannelEntity, ms: Int?) {
        val key = org.imdtv.iptvtv.data.settings.channelDelayKey(ch.providerId, ch.remoteId)
        viewModelScope.launch { c.settings.update { s -> s.copy(channelAudioDelays = org.imdtv.iptvtv.data.settings.parseChannelDelays(s.channelAudioDelays)
            .let { if (ms == null) it - key else it + (key to ms) }.encodeChannelDelays()) } }
        player.setChannelAudioDelay(ms)
    }
    fun setLiveSubtitles(on: Boolean) { viewModelScope.launch { c.settings.update { it.copy(liveSubtitlesOn = on) } } }
    fun setVideoAspect(a: org.imdtv.iptvtv.data.settings.VideoAspect) { viewModelScope.launch { c.settings.update { it.copy(videoAspect = a) } } }

    /** Sort A–Z once (issue #9): saved as the entry's own order, so Move still works after. */
    fun sortAZ(e: RailEntry) {
        viewModelScope.launch { moveLock.withLock { ChannelSort.sortOnce(c.db, c.settings, providerId.first(), e, strip.value) } }
    }

    /** A channel moved in the guide: [order] is the list as shown after the move, [before] as it was. */
    fun saveGuideOrder(ch: ChannelEntity, before: List<ChannelEntity>, order: List<ChannelEntity>) {
        val at = entry.value ?: return
        viewModelScope.launch { moveLock.withLock {
            when (at) {
                RailEntry.Favourites -> c.db.withTransaction { order.forEachIndexed { n, x -> c.db.favouriteDao().setSortOrder(x.providerId, Kind.LIVE, x.id, n) } }
                is RailEntry.Custom -> c.db.withTransaction { order.forEachIndexed { n, x -> c.db.customGroupDao().setMemberOrder(at.group.id, x.id, n) } }
                // The category also holds hidden channels: land on the place of the channel it was moved to.
                is RailEntry.Provider -> {
                    val target = before.getOrNull(order.indexOfFirst { it.id == ch.id }) ?: return@withLock
                    val all = c.db.channelDao().allByCategory(at.category.id)
                    CategoryRepository(c.db).moveChannel(at.category.id, ch.id, all.indexOfFirst { it.id == target.id } - all.indexOfFirst { it.id == ch.id })
                }
                RailEntry.Recent -> Unit
            }
        } }
    }

    fun moveRail(e: RailEntry, delta: Int) = when (e) {
        is RailEntry.Provider -> moveCategory(e.category, delta)
        is RailEntry.Custom -> moveGroup(e.group, delta)
        else -> Unit
    }

    /** Moves one of your categories [delta] steps among the globally ordered categories shown in the rail. */
    private fun moveGroup(g: CustomGroupEntity, delta: Int) {
        viewModelScope.launch { moveLock.withLock {
            val dao = c.db.customGroupDao()
            val all = dao.observeCustomGroups().first()
            val shown = rail.value.orEmpty().mapNotNullTo(HashSet()) { (it.entry as? RailEntry.Custom)?.group?.id }
            val order = stepAmong(all.map { it.id }, g.id, delta) { it in shown } ?: return@withLock
            c.db.withTransaction { order.forEachIndexed { n, id -> dao.setSortOrder(id, n) } }
        } }
    }

    fun moveCategory(cat: CategoryEntity, delta: Int) {
        viewModelScope.launch { moveLock.withLock {
            val all = c.db.categoryDao().all(cat.providerId, Kind.LIVE)
            val visible = all.filter { !it.hidden || it.id == cat.id }
            val i = visible.indexOfFirst { it.id == cat.id }.takeIf { it >= 0 } ?: return@withLock
            val target = visible[(i + delta).coerceIn(0, visible.lastIndex)]
            CategoryRepository(c.db).move(cat.providerId, Kind.LIVE, cat.id,
                all.indexOfFirst { it.id == target.id } - all.indexOfFirst { it.id == cat.id })
        } }
    }

    companion object {
        const val HALF_HOUR = 30 * 60_000L
        const val WINDOW = 5 * HALF_HOUR // the widest guide (Glass, Liquid: 2½ hours)
        const val MAX_SHIFT = 7 * 48 // 7 days of half-hours
        const val DAY = 86_400_000L
    }
}

/** A "Use guide from…" row: a playlist channel's guide, or a channel of one of Your EPG sources. */
sealed interface GuideChoice {
    val country: String?
    val guideName: String
    val currentProgramme: String?
    val sourcePriority: Int
    data class Channel(
        val channel: ChannelEntity, val category: String?, override val country: String?,
        val source: String, override val guideName: String, override val currentProgramme: String?,
        override val sourcePriority: Int,
    ) : GuideChoice
    data class Source(
        val channel: SourceChannel, override val country: String?, override val guideName: String,
        override val currentProgramme: String?, override val sourcePriority: Int,
    ) : GuideChoice
}

/** [all] with [item] moved [delta] steps among its [peer]s (others are stepped over); null when it can't move. */
internal fun <T> stepAmong(all: List<T>, item: T, delta: Int, peer: (T) -> Boolean): List<T>? {
    val peers = all.filter { it == item || peer(it) }
    val i = peers.indexOf(item)
    val j = (i + delta).coerceIn(peers.indices)
    if (i < 0 || i == j) return null
    val rest = all.filter { it != item }
    return rest.toMutableList().apply { add(rest.indexOf(peers[j]) + if (delta > 0) 1 else 0, item) }
}
