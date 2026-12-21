package org.imdtv.iptvtv.ui

import org.imdtv.iptvtv.data.source.uiText
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.radio.WebRadioStation
import android.app.Application
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asStateFlow
import org.imdtv.iptvtv.data.repo.GuideProgramme
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.IptvApp
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.catalogue.parseStripList
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.source.XtreamAuthException
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.work.EpgRefreshWorker

sealed interface Screen {
    data object Loading : Screen
    /** Add a playlist, or edit [editId]. */
    data class Setup(val editId: Long? = null) : Screen
    data class Settings(val group: org.imdtv.iptvtv.ui.settings.SettingsGroup = org.imdtv.iptvtv.ui.settings.SettingsGroup.PLAYLISTS) : Screen
    data object Apps : Screen
    data class Platform(val platform: org.imdtv.iptvtv.data.repo.VodPlatform) : Screen
    data object Home : Screen
    data object Live : Screen
    data object Vod : Screen
    data object Search : Screen
    data class Detail(val item: VodItem) : Screen
    /** [recordingId]: a recording is playing; its position is saved on Back. */
    data class Player(val title: String, val live: Boolean, val recordingId: Long? = null,
                      val webRadioStation: WebRadioStation? = null,
                      val webRadioQueue: List<WebRadioStation> = emptyList(),
                      val webRadioCurrentList: List<WebRadioStation> = emptyList(),
                      val webRadioQueueSource: RadioQueueSource = RadioQueueSource.CURRENT,
                      val catchUp: Boolean = false) : Screen
    data object Recordings : Screen
    data object Sports : Screen
    data class SportsMatch(val game: org.imdtv.iptvtv.data.sports.Game, val fromHome: Boolean = false) : Screen
    data object MultiWatch : Screen
}

enum class RootBack { FOCUS_MENU, SHOW_HINT, EXIT }

/**
 * Back at a root screen: first press jumps to the top menu, the next shows the exit prompt, the one after exits.
 * With [confirmExit] off, Back at a root exits at once.
 */
fun rootBack(top: Screen, menuFocused: Boolean, hintShowing: Boolean, confirmExit: Boolean) = when {
    !confirmExit || (top != Screen.Home && top != Screen.Live && top != Screen.Vod && top != Screen.Search && top != Screen.Recordings && top != Screen.Sports && top != Screen.Apps) -> RootBack.EXIT
    !menuFocused -> RootBack.FOCUS_MENU
    !hintShowing -> RootBack.SHOW_HINT
    else -> RootBack.EXIT
}

/** The screens at launch; the Player's title is filled in once the channel has loaded. */
fun startStack(hasProvider: Boolean, s: AppSettings, lastChannelExists: Boolean): List<Screen> = when {
    !hasProvider -> listOf(Screen.Setup())
    s.lastChannelOnStart && s.lastLiveChannelId != null && lastChannelExists -> listOf(Screen.Live, Screen.Player("", live = true))
    else -> listOf(Screen.Home)
}

enum class SleepTimerMode { OFF, MINUTES, END_OF_PROGRAM }

data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val deadlineElapsedMs: Long = 0L,
    val remainingMinutes: Int = 0,
    val selectedMinutes: Int? = null,
) {
    val active: Boolean get() = mode != SleepTimerMode.OFF
}

/** Guide timestamps already include all EPG offsets. */
fun GuideProgramme.isRunningForSleepTimer(now: Long): Boolean = start <= now && now < stop && stop > start

data class FormState(val busy: Boolean = false, val error: String? = null, val result: String? = null, val progress: String? = null)

/** Navigation stack, provider setup form and the shared player. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    private fun str(@androidx.annotation.StringRes id: Int, vararg a: Any): String = getApplication<Application>().getString(id, *a)
    val remotePlaylists get() = c.remotePlaylists
    val sync get() = c.sync
    fun fetchRemotePlaylist() { viewModelScope.launch { c.remotePlaylists.refresh() } }
    val player get() = c.playerManager

    val stack = MutableStateFlow<List<Screen>>(listOf(Screen.Loading))
    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()
    private var sleepTimerJob: Job? = null
    private var sleepTimerGeneration = 0L
    /** Activity clears series work and prevents automatic guide preview before playback stops. */
    var beforeSleepTimerStop: () -> Unit = {}
    /** Activity may leave the foreground after playback has stopped and navigation is updated. */
    var onSleepTimerBackground: (() -> Unit)? = null

    fun cancelSleepTimer() {
        sleepTimerGeneration++
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimer.value = SleepTimerState()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes !in listOf(15, 30, 45, 60, 90)) return
        startSleepTimer(SleepTimerMode.MINUTES, minutes * 60_000L, minutes)
    }

    fun setSleepTimerEndOfProgram(programme: GuideProgramme) {
        if ((stack.value.lastOrNull { it is Screen.Player } as? Screen.Player)?.live != true) return
        val now = System.currentTimeMillis()
        if (!programme.isRunningForSleepTimer(now)) return
        startSleepTimer(SleepTimerMode.END_OF_PROGRAM, programme.stop - now)
    }

    private fun startSleepTimer(mode: SleepTimerMode, durationMs: Long, minutes: Int? = null) {
        if (stack.value.none { it is Screen.Player }) return
        cancelSleepTimer()
        val generation = sleepTimerGeneration
        val deadline = SystemClock.elapsedRealtime() + durationMs
        fun remaining(ms: Long) = ((ms + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
        _sleepTimer.value = SleepTimerState(mode, deadline, remaining(durationMs), minutes)
        sleepTimerJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            while (generation == sleepTimerGeneration) {
                val remainingMs = deadline - SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) {
                    if (generation == sleepTimerGeneration) onSleepTimerExpired()
                    return@launch
                }
                _sleepTimer.value = _sleepTimer.value.copy(remainingMinutes = remaining(remainingMs))
                delay(minOf(5_000L, remainingMs))
            }
        }
        sleepTimerJob?.start()
    }

    private fun onSleepTimerExpired() {
        beforeSleepTimerStop()
        cancelSleepTimer()
        val screens = stack.value
        (screens.lastOrNull { it is Screen.Player } as? Screen.Player)?.recordingId?.let { id ->
            saveRecordingProgress(id, player.player.currentPosition, player.player.duration)
        }
        player.forgetResume()
        player.stop()
        setStack(screens.filterNot { it is Screen.Player })
        onSleepTimerBackground?.invoke()
    }

    private fun setStack(screens: List<Screen>) {
        stack.value = screens
    }

    val tab = MutableStateFlow(Tab.HOME)
    val form = MutableStateFlow(FormState())
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    /** Set once at launch when the app opens full screen on the last channel; the activity hands it to LiveViewModel. */
    val startChannel = MutableStateFlow<ChannelEntity?>(null)
    val multiChannels = MutableStateFlow<List<ChannelEntity>>(emptyList())
    var pickingMulti = false
        private set
    private var hasProvider = false

    init {
        viewModelScope.launch { c.providerRepository.cleanupLocalPlaylists() }
        viewModelScope.launch { c.remotePlaylists.fetchOnStart() }
        viewModelScope.launch {
            c.remotePlaylists.state.collect { remote ->
                if (remote.status == org.imdtv.iptvtv.data.remote.RemoteStatus.APPLIED &&
                    remote.providerId?.let { c.db.providerDao().get(it) } != null) {
                    hasProvider = true
                    if (stack.value == listOf(Screen.Setup())) done()
                }
            }
        }
        // EPG schedule follows the interval setting (re-enqueued with UPDATE when it changes).
        viewModelScope.launch {
            c.settings.settings.map { it.epgUpdateIntervalHours }.distinctUntilChanged()
                .collect { EpgRefreshWorker.schedule(getApplication(), it) }
        }
        viewModelScope.launch {
            c.settings.settings.map { it.playlistUpdateHours }.distinctUntilChanged()
                .collect { org.imdtv.iptvtv.work.CatalogueSyncWorker.schedule(getApplication(), it) }
        }
        viewModelScope.launch {
            // Off: still collapse a backlog of queued runs left by 0.5.1 and older.
            EpgRefreshWorker.runNow(getApplication(), automatic = true, backlogOnly = !c.settings.settings.first().epgUpdateOnStart)
        }
        viewModelScope.launch {
            val active = c.providerRepository.activeProviderId.first()
            hasProvider = active != null
            val s = c.settings.settings.first()
            // Must belong to the active playlist: the id may be left over from one since switched or deleted.
            val last = s.lastLiveChannelId?.let { c.db.channelDao().get(it) }?.takeIf { it.providerId == active }
            val start = startStack(hasProvider, s, last != null)
            if (start.last() is Screen.Player && last != null) {
                tab.value = Tab.LIVE
                startChannel.value = last
                setStack(listOf(Screen.Live, Screen.Player(last.displayName(org.imdtv.iptvtv.data.catalogue.channelStrip(c.db.providerDao().get(last.providerId)?.nameStrip, s.removeNameSymbols)), live = true)))
            } else {
                setStack(start)
            }
            // A very fast remote import may have completed while initial local state was loading.
            if (stack.value == listOf(Screen.Setup()) &&
                c.remotePlaylists.state.value.status == org.imdtv.iptvtv.data.remote.RemoteStatus.APPLIED &&
                c.providerRepository.activeProviderId.first() != null) done()
        }
    }

    private fun push(s: Screen) { setStack(stack.value + s) }

    fun selectTab(t: Tab) {
        if (t == Tab.SETTINGS) { push(Screen.Settings()); return }
        if (t == Tab.HOME) beforeHomePlaybackStop()
        if (t != Tab.LIVE) player.stop() // the live preview shouldn't keep playing behind Movies/Series
        tab.value = t
        setStack(listOf(when (t) { Tab.APPS -> Screen.Apps; Tab.HOME -> Screen.Home; Tab.LIVE -> Screen.Live; Tab.SEARCH -> Screen.Search; Tab.RECORDINGS -> Screen.Recordings; Tab.SPORTS -> Screen.Sports; else -> Screen.Vod }))
    }

    fun addPlaylist() { form.value = FormState(); push(Screen.Setup()) }

    fun editPlaylist(id: Long) { form.value = FormState(); push(Screen.Setup(id)) }

    suspend fun provider(id: Long): ProviderEntity? = c.db.providerDao().get(id)

    fun openPlatform(platform: org.imdtv.iptvtv.data.repo.VodPlatform) = push(Screen.Platform(platform))
    fun open(item: VodItem) = push(Screen.Detail(item))

    /** Gamestation: an XMB Settings item opens Settings on that group. */
    fun openSettings(group: org.imdtv.iptvtv.ui.settings.SettingsGroup) = push(Screen.Settings(group))

    fun playFullScreen(title: String, live: Boolean) {
        val current = stack.value
        val homeMatch = (current.lastOrNull() as? Screen.SportsMatch)?.fromHome == true
        setStack((if (live && homeMatch) current.dropLast(1) else current) + Screen.Player(title, live,
            catchUp = !live && player.frameRateSession.value?.kind == org.imdtv.iptvtv.player.PlaybackContentKind.CATCH_UP))
    }
    /** Replace the contiguous player section, retaining the screen beneath it. */
    fun replacePlayerWithLive(title: String) {
        val current = stack.value
        if (current.lastOrNull() !is Screen.Player) return
        setStack(current.dropLastWhile { it is Screen.Player } +
            Screen.Player(title = title, live = true, catchUp = false))
    }

    fun playWebRadio(station: WebRadioStation, queue: List<WebRadioStation>, currentList: List<WebRadioStation>, source: RadioQueueSource) =
        push(Screen.Player(station.name, live = false, webRadioStation = station,
            webRadioQueue = queue, webRadioCurrentList = currentList, webRadioQueueSource = source))

    fun updateWebRadioPlayer(station: WebRadioStation, queue: List<WebRadioStation>, currentList: List<WebRadioStation>, source: RadioQueueSource) {
        val current = stack.value
        val top = current.lastOrNull() as? Screen.Player ?: return
        if (top.webRadioStation == null) return
        setStack(current.dropLast(1) + top.copy(title = station.name, webRadioStation = station,
            webRadioQueue = queue, webRadioCurrentList = currentList, webRadioQueueSource = source))
    }

    fun addToMulti(ch: ChannelEntity) {
        multiChannels.value = withMulti(multiChannels.value, ch)
        if (stack.value.lastOrNull() != Screen.MultiWatch) {
            player.toBackground()
            push(Screen.MultiWatch)
        }
    }

    fun removeFromMulti(ch: ChannelEntity) {
        multiChannels.value = multiChannels.value.filterNot { it.id == ch.id }
        if (multiChannels.value.isEmpty() && stack.value.lastOrNull() == Screen.MultiWatch) back()
    }

    fun makeMultiMain(ch: ChannelEntity) {
        multiChannels.value = listOf(ch) + multiChannels.value.filterNot { it.id == ch.id }
    }

    fun setMultiPip(on: Boolean) {
        viewModelScope.launch { c.settings.update { it.copy(multiPip = on) } }
    }

    fun pickForMulti() {
        if (stack.value.lastOrNull() != Screen.MultiWatch) return
        player.forgetResume()
        pickingMulti = true
        selectTab(Tab.LIVE)
    }

    fun takeMultiPick(ch: ChannelEntity): Boolean {
        if (!pickingMulti) return false
        pickingMulti = false
        addToMulti(ch)
        return true
    }

    fun cancelMultiPick(): Boolean {
        if (!pickingMulti) return false
        pickingMulti = false
        if (multiChannels.value.isEmpty()) return false
        player.toBackground()
        push(Screen.MultiWatch)
        return true
    }

    fun leaveMulti() {
        if (stack.value.lastOrNull() != Screen.MultiWatch) return
        player.forgetResume()
        setStack(leftMulti(stack.value))
    }

    /** Replace the visible VOD title without adding a navigation entry. */
    fun updatePlayerTitle(title: String) {
        val current = stack.value
        val top = current.lastOrNull() as? Screen.Player ?: return
        if (!top.live && top.recordingId == null) setStack(current.dropLast(1) + top.copy(title = title))
    }

    fun openMatch(g: org.imdtv.iptvtv.data.sports.Game) =
        push(Screen.SportsMatch(g, fromHome = stack.value.lastOrNull() == Screen.Home))

    var beforeHomePlaybackStop: () -> Unit = {}

    /** A finished (or stopped) recording, from where it was left. */
    fun playRecording(r: org.imdtv.iptvtv.recording.RecordingEntity) {
        val location = r.location ?: return
        onUserPlayback()
        player.playRecording(location, if (r.watched) 0 else r.positionMs)
        push(Screen.Player(r.title, live = false, recordingId = r.id))
    }

    fun saveRecordingProgress(id: Long, positionMs: Long, durationMs: Long) {
        viewModelScope.launch { c.recordings.saveProgress(id, positionMs, durationMs) }
    }

    /** Returns false at a root screen, so the activity can finish. */
    fun back(): Boolean = leavePlayer(userInitiated = true)

    /** Playback replacement preserves the sleep timer and its fixed deadline. */
    fun leavePlayer(userInitiated: Boolean = false): Boolean {
        val top = stack.value.last()
        if (userInitiated && top is Screen.Player) cancelSleepTimer()
        if (stack.value.size == 1) return false
        // Live full screen returns to the guide with the same stream still in the preview.
        if (top is Screen.Player && top.recordingId != null) {
            val p = player.player
            saveRecordingProgress(top.recordingId, p.currentPosition, p.duration)
        }
        if (top is Screen.Player && !top.live &&
            player.frameRateSession.value?.kind != org.imdtv.iptvtv.player.PlaybackContentKind.CATCH_UP) player.stop()
        val returningCatchUp = top is Screen.Player && top.recordingId == null && top.webRadioStation == null &&
            player.frameRateSession.value?.kind == org.imdtv.iptvtv.player.PlaybackContentKind.CATCH_UP
        // Restart/rewind can stack catch-up over live full screen. Return to the guide
        // directly, retaining the archive player and its current position.
        setStack(if (returningCatchUp) stack.value.dropLastWhile { it is Screen.Player } else stack.value.dropLast(1))
        if (top == Screen.MultiWatch) player.toForeground()
        // Home and search have no live preview to return to.
        if (stack.value.last() == Screen.Home) {
            beforeHomePlaybackStop()
            player.forgetResume()
            player.stop()
        } else if (top is Screen.Player && stack.value.last() == Screen.Search) player.stop()
        // Other non-live players may return to an underlying live player.
        if (!returningCatchUp && top is Screen.Player && !top.live && top.webRadioStation == null && (stack.value.last() as? Screen.Player)?.live == true) resumeLive()
        // Back from Settings on the first-run form: a restore there has added playlists, so go on to the guide (#37).
        if (top is Screen.Settings && stack.value == listOf(Screen.Setup())) viewModelScope.launch {
            if (c.providerRepository.activeProviderId.first() != null && stack.value == listOf(Screen.Setup())) done()
        }

        return true
    }

    /** Set by the activity: plays the live channel again (see [back]). */
    var resumeLive: () -> Unit = {}
    var onUserPlayback: () -> Unit = {}

    /** Copies a document while its temporary read grant is available. */
    suspend fun importPlaylistFile(uri: android.net.Uri): String {
        var imported: String? = null
        try {
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: throw org.imdtv.iptvtv.data.source.LocalPlaylistStore.invalidFile()
                val input = resolver.openInputStream(uri) ?: throw org.imdtv.iptvtv.data.source.LocalPlaylistStore.invalidFile()
                c.localPlaylists.import(input, name).also { imported = it }
            }
        } catch (e: Exception) {
            imported?.let { ref -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { c.providerRepository.discardLocalPlaylist(ref) } }
            throw e
        }
    }

    fun releasePlaylistFile(reference: String) {
        if (!org.imdtv.iptvtv.data.source.LocalPlaylistStore.isReference(reference) || form.value.busy) return
        c.background.launch { c.providerRepository.discardLocalPlaylist(reference) }
    }

    /** A blank [name] keeps the automatic one: the URL's host. */
    fun save(type: ProviderType, url: String, username: String, password: String, epgUrls: String, userAgent: String, editing: ProviderEntity? = null, name: String = "") {
        val entity = try {
            org.imdtv.iptvtv.data.repo.normalizeProvider(type, url, username, password, userAgent,
                name, if (editing == null) listOf(epgUrls) else null, editing)
        } catch (e: org.imdtv.iptvtv.data.repo.ProviderInputException) {
            form.value = FormState(error = str(R.string.set_b_enter_full_url))
            return
        }
        if (type == ProviderType.STALKER && !org.imdtv.iptvtv.data.source.isValidMac(username)) {
            form.value = FormState(error = str(R.string.set_b_enter_mac_pairs))
            return
        }
        form.value = FormState(busy = true)
        viewModelScope.launch {
            if (editing != null) { saveEdit(editing, entity); return@launch }
            var id: Long? = null
            try {
                id = c.providerRepository.add(entity)
                val r = c.providerRepository.syncNow(id) { step -> form.value = form.value.copy(progress = step) }
                c.providerRepository.setActive(id)
                hasProvider = true
                EpgRefreshWorker.runNow(getApplication())
                form.value = FormState(result = r.summary() + " " + str(R.string.set_b_guide_loading).trim())
            } catch (e: Exception) {
                // Don't leave a half-added provider behind; the user will retry with corrected details.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { id?.let { c.providerRepository.remove(it) } }
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("AppViewModel", "Add ${type.name} playlist failed")
                form.value = FormState(error = loadError(e))
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { c.providerRepository.discardLocalPlaylist(entity.url) }
            }
        }
    }

    /** Saves the edit and re-syncs with it; if the playlist no longer loads, the old details are put back. */
    private suspend fun saveEdit(old: ProviderEntity, new: ProviderEntity) {
        try {
            c.providerRepository.update(new, keepPreviousLocalFile = true)
            val r = c.providerRepository.syncNow(new.id) { step -> form.value = form.value.copy(progress = step) }
            c.epgMatcher.rematch(new.id)
            if (settings.value.epgUpdateOnPlaylistChange) EpgRefreshWorker.runNow(getApplication())
            form.value = FormState(result = r.summary())
        } catch (e: Exception) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { c.providerRepository.update(old) }
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("AppViewModel", "Edit ${new.type.name} playlist failed")
            form.value = FormState(error = loadError(e) + str(R.string.set_b_not_saved))
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                c.providerRepository.discardLocalPlaylist(new.url)
                c.providerRepository.discardLocalPlaylist(old.url)
            }
        }
    }

    private fun loadError(e: Exception) = when (e) {
        is XtreamAuthException -> str(R.string.set_b_login_failed, e.uiText(getApplication()) ?: "")
        is org.imdtv.iptvtv.data.source.StalkerException -> str(R.string.set_b_portal_login_failed, e.uiText(getApplication()) ?: "")
        else -> str(R.string.set_b_load_failed, e.uiText(getApplication()) ?: e::class.simpleName ?: "")
    }


    /** Deleting the active playlist restarts at Live on the next one, or at first-run setup if none is left. */
    fun deletePlaylist(id: Long) {
        viewModelScope.launch {
            val wasActive = c.providerRepository.activeProviderId.first() == id
            if (wasActive) player.stop()
            c.providerRepository.remove(id)
            c.logoPack.remove(id) // its unpacked pack folder
            c.logos.pruneCustom() // hand-picked logos of its channels
            hasProvider = c.providerRepository.activeProviderId.first() != null
            if (wasActive) {
                form.value = FormState() // first-run setup must not show the last add/edit result
                tab.value = Tab.LIVE
                setStack(startStack(hasProvider, settings.value, lastChannelExists = false))
            }
        }
    }

    /** Switches the active playlist and restarts at its Live guide (the Live/VOD/search screens follow the active id). */
    fun usePlaylist(id: Long) {
        viewModelScope.launch {
            player.stop()
            c.providerRepository.setActive(id) // stays in Settings: the playlist page's switch shows it took
        }
    }

    fun done() { form.value = FormState(); tab.value = Tab.HOME; setStack(listOf(Screen.Home)) }

}

const val MULTI_MAX = 4

private fun withMulti(list: List<ChannelEntity>, ch: ChannelEntity): List<ChannelEntity> =
    if (list.any { it.id == ch.id }) list
    else (if (list.size >= MULTI_MAX) list.dropLast(1) else list) + ch

private fun leftMulti(stack: List<Screen>): List<Screen> = stack.dropLast(1).let { screens ->
    if ((screens.lastOrNull() as? Screen.Player)?.live == true && screens.size > 1) screens.dropLast(1) else screens
}
