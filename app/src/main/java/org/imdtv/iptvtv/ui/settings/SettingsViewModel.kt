package org.imdtv.iptvtv.ui.settings

import org.imdtv.iptvtv.R
import android.util.Log
import androidx.room.withTransaction
import android.app.Application
import android.net.Uri
import org.imdtv.iptvtv.data.files.SharedFile
import org.imdtv.iptvtv.data.files.listSharedFiles
import org.imdtv.iptvtv.data.logos.PackException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.backup.BPlaylist
import org.imdtv.iptvtv.data.backup.Backup
import org.imdtv.iptvtv.data.backup.BackupException
import org.imdtv.iptvtv.data.backup.decodeBackup
import org.imdtv.iptvtv.data.backup.encodeBackup
import org.imdtv.iptvtv.data.backup.listBackups
import org.imdtv.iptvtv.data.backup.readBackup
import org.imdtv.iptvtv.data.backup.writeBackup
import org.imdtv.iptvtv.data.catalogue.countryLabel
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.catalogue.languageOf
import org.imdtv.iptvtv.data.catalogue.parseStripList
import org.imdtv.iptvtv.data.catalogue.cleaned
import org.imdtv.iptvtv.data.catalogue.tvLanguage
import org.imdtv.iptvtv.data.db.CategoryCount
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.CustomGroupEntity
import org.imdtv.iptvtv.data.db.EpgSourceEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.epg.clearGuide
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.CategoryRepository
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.settings.GuideKind
import org.imdtv.iptvtv.work.EpgRefreshWorker

data class CategoryRow(val category: CategoryEntity, val count: Int)
data class CountryRow(val country: String?, val label: String, val shown: Boolean)
data class LanguageRow(val language: String, val countries: List<CountryRow>)
data class XtreamAccountState(val loading: Boolean = false, val info: org.imdtv.iptvtv.data.source.XUserInfo? = null, val unavailable: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    val plex = PlexAddFlow(c, viewModelScope)
    val jellyfin = JellyfinAddFlow(c, viewModelScope)
    val emby = JellyfinAddFlow(c, viewModelScope, emby = true)
    val smb = SmbAddFlow(c, viewModelScope)
    val stremio = StremioAddFlow(c, viewModelScope)
    val deletingPlaylists = c.providerRepository.removing
    val remotePlaylists get() = c.remotePlaylists
    fun fetchRemotePlaylist() { viewModelScope.launch { c.remotePlaylists.refresh() } }
    val sync get() = c.sync
    private val categoryRepo = CategoryRepository(c.db)

    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val driveConnected: StateFlow<Boolean> = c.driveOAuth.connected.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val driveClientConfigured get() = org.imdtv.iptvtv.BuildConfig.GOOGLE_DRIVE_CLIENT_ID.isNotBlank()

    suspend fun requestDriveDeviceCode() = c.driveOAuth.requestDeviceCode()
    suspend fun pollDriveDeviceCode(code: org.imdtv.iptvtv.data.backup.DriveDeviceCode) = c.driveOAuth.pollForToken(code)
    fun disconnectDrive() { viewModelScope.launch {
        try { c.driveOAuth.disconnect() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { notice(str(R.string.w3_sync_error)) }
    } }

    val metadataCacheBytes get() = c.metadataCache.bytes
    val metadataCacheStatus = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    fun refreshMetadataCache() { viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { c.metadataCache.refresh() } }
    fun clearMetadataCache() { viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        metadataCacheStatus.value = R.string.metadata_cache_clearing
        c.metadata.platformIndex.configure(false)
        metadataCacheStatus.value = if (c.metadataCache.clear()) R.string.metadata_cache_cleared else R.string.metadata_cache_error
        c.metadata.platformIndex.configure(c.settings.settings.first().cacheMetadataLocally)
    } }

    internal suspend fun saveSubtitleKey(value: String): SubtitleKeySaveResult = saveReceivedSubtitleKey(value) { key ->
        c.settings.update { it.copy(openSubtitlesApiKey = key) }
    }

    fun setHomeContentType(value: org.imdtv.iptvtv.data.settings.HomeContentType) = update { it.copy(homeContentType = value) }
    fun toggleHomeGenre(id: String) = update { it.copy(homeGenres = if (id in it.homeGenres) it.homeGenres - id else it.homeGenres + id) }
    fun resetHomeGenres() = update { it.copy(homeGenres = emptySet()) }
    fun toggleHomeSport(key: String) = update { it.copy(homeSports = if (key in it.homeSports) it.homeSports - key else it.homeSports + key) }
    fun resetHomeSports() = update { it.copy(homeSports = emptySet()) }

    fun update(change: (AppSettings) -> AppSettings) { viewModelScope.launch {
        c.settings.update(change)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            c.metadataCache.configure(c.settings.settings.first().cacheMetadataLocally)
            if (!c.settings.settings.first().cacheMetadataLocally && c.metadataCache.bytes.value > 0)
                metadataCacheStatus.value = R.string.metadata_cache_error
        }
    } }

    fun updateEpgOffset(change: (AppSettings) -> AppSettings) = viewModelScope.launch {
        c.settings.update(change)
        c.db.providerDao().ids().forEach { provider ->
            runCatching { c.recordings.syncSeries(provider) }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w("IptvRecord", "provider=$provider status=series_offset_sync_failed")
            }
        }
    }

    // --- Recording (Settings › Playback › Recording) ---
    fun recordingOff() { viewModelScope.launch { c.settings.update { it.copy(recordingOn = false) }; c.recordings.turnOff() } }
    suspend fun recordingFreeBytes(s: AppSettings): Long? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.recordingStore(s)?.freeBytes() }
    suspend fun testShare(s: AppSettings): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.imdtv.iptvtv.recording.testShare(c.smbSettings(s)) }
    private fun str(@androidx.annotation.StringRes id: Int, vararg a: Any): String = getApplication<Application>().getString(id, *a)
    fun notice(text: String) { c.recordings.prompt.value = org.imdtv.iptvtv.recording.Prompt.Notice(text) }

    val guideUpdating: StateFlow<Boolean> = EpgRefreshWorker.updating(app).stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** A second press while one runs used to REPLACE (cancel and restart) it. */
    fun refreshGuide() { if (!guideUpdating.value) EpgRefreshWorker.runNow(getApplication()) }
    /** Re-links only; nothing is downloaded. */
    fun setBorrowSiblingGuide(on: Boolean) = launchFor { p ->
        c.settings.update { it.copy(borrowSiblingGuide = on) }
        val m = c.epgMatcher.rematch(p, borrow = on)
        android.util.Log.i("IptvEpg", "Provider $p: ${m.matched} matched (${m.borrowed} borrowed), ${m.unmatched} unmatched")
    }
    /** A short message at the foot of Settings, e.g. after Reset appearance. */
    val notice = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val parental get() = c.parental

    /** EPG sources › an open-source file On/Off; the refresh re-matches without (or with) it. */
    fun setGuideOn(url: String, on: Boolean) {
        viewModelScope.launch { c.settings.update { it.copy(guidesOff = if (on) it.guidesOff - url else it.guidesOff + url) }; EpgRefreshWorker.runNow(getApplication()) }
    }
    fun setGuideOrder(order: List<GuideKind>) {
        viewModelScope.launch { c.settings.update { it.copy(guideOrder = order) }; EpgRefreshWorker.runNow(getApplication()) }
    }

    // --- Playlists and TV guide ---

    val providers: StateFlow<List<ProviderEntity>> = c.db.providerDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun sources(providerId: Long): Flow<List<EpgSourceEntity>> = c.db.epgDao().observeSources(providerId)

    /** The active playlist's EPG sources (TV guide page). */
    val activeSources: StateFlow<List<EpgSourceEntity>> by lazy { perProvider(emptyList()) { sources(it) } } // providerId is declared below

    fun renameSource(id: Long, name: String) { viewModelScope.launch { c.db.epgDao().renameSource(id, name.trim().ifEmpty { null }) } }
    fun setCatchUpOffset(id: Long, minutes: Int) { viewModelScope.launch { c.db.providerDao().setCatchUpOffset(id, minutes) } }
    fun setOffset(id: Long, minutes: Int) { viewModelScope.launch { c.db.epgDao().setOffset(id, minutes) } }
    fun addSource(providerId: Long, url: String) {
        viewModelScope.launch { c.providerRepository.addEpgSource(providerId, url.trim(), null); EpgRefreshWorker.runNow(getApplication()) }
    }
    fun removeSource(providerId: Long, id: Long) {
        viewModelScope.launch { c.providerRepository.removeEpgSource(id); c.epgMatcher.rematch(providerId) }
    }

    fun clearGuideData() { viewModelScope.launch { clearGuide(c.db) } }

    /** The playlist page Edit was opened from; Settings reopens it when it comes back. */
    var playlistToReopen: Long? = null

    /** Progress, then the result line, of "Update playlist now", per playlist. */
    val playlistUpdate = MutableStateFlow<Map<Long, String>>(emptyMap())
    val xtreamAccounts = MutableStateFlow<Map<Long, XtreamAccountState>>(emptyMap())
    private val xtreamAccountRequests = mutableMapOf<Long, Long>()
    private var nextXtreamAccountRequest = 0L
    private val updating = mutableSetOf<Long>()
    /** Asked for again while updating (e.g. Movies then Series switched on): the running update read the old switches. */
    private val again = mutableSetOf<Long>()

    /** Turns loading [kind] from [p] on (then updates the playlist so it's fetched now) or off (removed at once). */
    fun setLoads(p: org.imdtv.iptvtv.data.db.ProviderEntity, kind: Kind, on: Boolean) {
        viewModelScope.launch {
            // The row passed in can be stale after a quick second toggle: start from what's saved.
            val saved = c.db.providerDao().get(p.id)?.contentOff ?: p.contentOff
            val off = saved.split(',').filter { it.isNotEmpty() && it != kind.name } + listOfNotNull(kind.name.takeIf { !on })
            if (on) { c.db.providerDao().setContentOff(p.id, off.joinToString(",")); updatePlaylist(p.id) }
            else try { c.providerRepository.stopLoading(p.id, kind, off.joinToString(",")) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w("SettingsViewModel", "Removing $kind failed", e) // the next update removes it; never crash the app
            }
        }
    }

    /** A media server's name, address or (SMB) login edited in place; a new address or login loads it again. */
    fun editServer(id: Long, resync: Boolean, change: (org.imdtv.iptvtv.data.db.ProviderEntity) -> org.imdtv.iptvtv.data.db.ProviderEntity) {
        viewModelScope.launch {
            val p = c.db.providerDao().get(id) ?: return@launch
            c.providerRepository.update(change(p))
            if (resync) updatePlaylist(id)
        }
    }

    fun setEnabled(id: Long, on: Boolean) { viewModelScope.launch { c.db.providerDao().setEnabled(id, on) } }

    fun updatePlaylist(id: Long) {
        if (!updating.add(id)) { again += id; return } // runs once more when this one ends, not two full syncs at once
        fun show(text: String) { playlistUpdate.value = playlistUpdate.value + (id to text) }
        show(str(R.string.set_b_updating))
        viewModelScope.launch {
            try {
                val r = c.providerRepository.syncNow(id) { show(it) }
                val refresh = settings.value.epgUpdateOnPlaylistChange
                if (r.channelsChanged || refresh) EpgRefreshWorker.runForPlaylist(getApplication(), id, refresh)
                show(r.summary())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                show(str(R.string.set_b_update_failed, e.message ?: e::class.simpleName ?: ""))
            } finally {
                updating.remove(id)
                if (again.remove(id)) updatePlaylist(id)
            }
            refreshXtreamAccount(id, force = true)
        }
    }

    /** Fetches only this playlist's Xtream account information; errors never expose response text or credentials. */
    fun refreshXtreamAccount(id: Long, force: Boolean = false) {
        if (!force && id in xtreamAccountRequests) return
        val requestId = ++nextXtreamAccountRequest
        xtreamAccountRequests[id] = requestId
        xtreamAccounts.value = xtreamAccounts.value + (id to XtreamAccountState(loading = true))
        viewModelScope.launch {
            try {
                val p = c.db.providerDao().get(id)?.takeIf { it.type == org.imdtv.iptvtv.data.db.ProviderType.XTREAM }
                    ?: throw IllegalStateException("Xtream playlist unavailable")
                val source = c.sourceFor(p) as org.imdtv.iptvtv.data.source.XtreamSource
                val info = source.accountInfo()
                if (xtreamAccountRequests[id] == requestId)
                    xtreamAccounts.value = xtreamAccounts.value + (id to XtreamAccountState(info = info))
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (xtreamAccountRequests[id] == requestId)
                    xtreamAccounts.value = xtreamAccounts.value + (id to XtreamAccountState(unavailable = true))
                throw e
            } catch (_: Exception) {
                if (xtreamAccountRequests[id] == requestId)
                    xtreamAccounts.value = xtreamAccounts.value + (id to XtreamAccountState(unavailable = true))
            } finally {
                if (xtreamAccountRequests[id] == requestId) xtreamAccountRequests.remove(id)
            }
        }
    }

    // --- Channels & categories ---

    val providerId: StateFlow<Long?> = c.providerRepository.activeProviderId
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private fun <T> perProvider(empty: T, f: (Long) -> Flow<T>): StateFlow<T> =
        providerId.flatMapLatest { it?.let(f) ?: flowOf(empty) }.stateIn(viewModelScope, SharingStarted.Eagerly, empty)
    private fun launchFor(block: suspend (Long) -> Unit) {
        viewModelScope.launch { block(providerId.filterNotNull().first()) }
    }

    /** Cold, scoped query: collectors distinguish loading (null) from an emitted empty catalogue.
     * A new provider/kind's visit must never inherit another query's cached StateFlow value. */
    fun categoriesFor(p: Long, k: Kind): Flow<List<CategoryRow>> {
        val counts: Flow<List<CategoryCount>> = when (k) {
            Kind.LIVE -> c.db.channelDao().observeCounts(p)
            Kind.MOVIE -> c.db.movieDao().observeCounts(p)
            Kind.SERIES -> c.db.seriesDao().observeCounts(p)
        }
        val strip = c.db.providerDao().observe(p).map { parseStripList(it?.categoryStrip.orEmpty()) }
        return combine(c.db.categoryDao().observeAll(p, k), counts, strip) { cats, n, s ->
            val byId = n.associate { it.categoryId to it.n }
            cats.map { CategoryRow(it.cleaned(s), byId[it.id] ?: 0) }
        }
    }

    fun setHidden(cat: CategoryEntity, hidden: Boolean) { viewModelScope.launch { c.db.categoryDao().setHidden(cat.id, hidden) } }
    fun channelsIn(categoryId: Long) = c.db.channelDao().observeAllByCategory(categoryId)
    fun mergeCounts(categoryId: Long) = c.db.channelDao().observeMergeCounts(categoryId).map { l -> l.associate { it.id to it.n } }
    suspend fun mergedMembers(head: org.imdtv.iptvtv.data.db.ChannelEntity) = org.imdtv.iptvtv.data.repo.ChannelMerge.members(c.db.channelDao(), head)
    suspend fun setMerged(member: org.imdtv.iptvtv.data.db.ChannelEntity, head: org.imdtv.iptvtv.data.db.ChannelEntity, on: Boolean) =
        if (on) org.imdtv.iptvtv.data.repo.ChannelMerge.merge(c.db, member, head) else org.imdtv.iptvtv.data.repo.ChannelMerge.unmergeOne(c.db, member)
    fun setChannelsHidden(ids: List<Long>, hidden: Boolean) { viewModelScope.launch { c.db.channelDao().setHiddenForIds(ids, hidden) } }
    fun setAllHidden(p: Long, kind: Kind, hidden: Boolean) {
        viewModelScope.launch { c.db.categoryDao().setHiddenForKind(p, kind, hidden) }
    }
    // One move at a time: quick presses each read the order the last one wrote.
    private val moveLock = kotlinx.coroutines.sync.Mutex()
    fun move(cat: CategoryEntity, delta: Int) = launchFor { p -> moveLock.withLock { categoryRepo.move(p, cat.kind, cat.id, delta) } }
    // --- Sort by (issue #9), as the guide's long-press menu ---
    private fun strip() = org.imdtv.iptvtv.data.catalogue.channelStrip(nameStrip.value, settings.value.removeNameSymbols)
    fun sortOf(e: org.imdtv.iptvtv.data.repo.RailEntry): Flow<org.imdtv.iptvtv.data.db.SortBy> =
        providerId.filterNotNull().flatMapLatest { org.imdtv.iptvtv.data.repo.ChannelSort.observe(c.db, c.settings, it, e) }
    /** [list] in [e]'s Sort by order, as the guide shows it. */
    fun sorted(list: List<org.imdtv.iptvtv.data.db.ChannelEntity>, by: org.imdtv.iptvtv.data.db.SortBy) = org.imdtv.iptvtv.data.repo.ChannelSort.sorted(list, by, strip())
    fun setSort(e: org.imdtv.iptvtv.data.repo.RailEntry, by: org.imdtv.iptvtv.data.db.SortBy) =
        launchFor { p -> moveLock.withLock { org.imdtv.iptvtv.data.repo.ChannelSort.set(c.db, c.settings, p, e, by, strip()) } }
    fun sortOnce(e: org.imdtv.iptvtv.data.repo.RailEntry) = viewModelScope.launch {
        val p = providerId.filterNotNull().first()
        moveLock.withLock { org.imdtv.iptvtv.data.repo.ChannelSort.sortOnce(c.db, c.settings, p, e, strip()) }
    }

    fun moveChannel(ch: org.imdtv.iptvtv.data.db.ChannelEntity, delta: Int) {
        val cat = ch.categoryId ?: return
        viewModelScope.launch { moveLock.withLock { categoryRepo.moveChannel(cat, ch.id, delta) } }
    }

    /** Wait behind queued moves; Back restores an absolute position using the current DB order,
     * never a grouped display index (or an index from before the last queued key press). */
    suspend fun finishCategoryMove(cat: CategoryEntity, restore: Int?): List<Long> = moveLock.withLock {
        val dao = c.db.categoryDao()
        if (restore != null) {
            val index = dao.all(cat.providerId, cat.kind).indexOfFirst { it.id == cat.id }
            if (index >= 0) categoryRepo.move(cat.providerId, cat.kind, cat.id, restore - index)
        }
        dao.all(cat.providerId, cat.kind).map { it.id }
    }

    suspend fun prepareChannelMove(p: Long, entry: org.imdtv.iptvtv.data.repo.RailEntry, categoryId: Long): List<Long> = moveLock.withLock {
        org.imdtv.iptvtv.data.repo.ChannelSort.set(c.db, c.settings, p, entry, org.imdtv.iptvtv.data.db.SortBy.MANUAL, strip())
        c.db.channelDao().allByCategory(categoryId).map { it.id }
    }

    suspend fun finishChannelMove(ch: org.imdtv.iptvtv.data.db.ChannelEntity, restore: Int?): List<Long> = moveLock.withLock {
        val cat = ch.categoryId ?: return@withLock emptyList()
        val dao = c.db.channelDao()
        if (restore != null) {
            val index = dao.allByCategory(cat).indexOfFirst { it.id == ch.id }
            if (index >= 0) categoryRepo.moveChannel(cat, ch.id, restore - index)
        }
        dao.allByCategory(cat).map { it.id }
    }

    /** Languages A–Z ("Other" last), each with its countries; a country is shown when any of its categories is. */
    val languages: StateFlow<List<LanguageRow>> = perProvider(emptyList()) { p ->
        c.db.categoryDao().observeAllKinds(p).map { cats ->
            cats.groupBy { it.country }
                .map { (code, list) -> CountryRow(code, countryLabel(code), list.any { !it.hidden }) }
                .groupBy { languageOf(it.country) }
                .map { (lang, list) -> LanguageRow(lang, list.sortedBy { it.label }) }
                .sortedWith(compareBy({ it.language == "Other" }, { it.language }))
        }
    }

    val tvLanguage: String = tvLanguage()

    /** On: show only the TV's language (and categories with none detected); new categories at sync follow it. Off: show all. */
    fun setMatchTvLanguage(on: Boolean) = launchFor { p ->
        c.settings.update { it.copy(matchTvLanguage = on) }
        categoryRepo.matchLanguage(p, if (on) tvLanguage else null)
    }

    fun setCountriesShown(countries: List<String?>, shown: Boolean) = launchFor { p ->
        val dao = c.db.categoryDao()
        countries.filterNotNull().takeIf { it.isNotEmpty() }?.let { dao.setHiddenForCountries(p, it, !shown) }
        if (null in countries) dao.setHiddenForNoCountry(p, !shown)
    }

    val nameStrip: StateFlow<String> = perProvider("") { p -> c.db.providerDao().observe(p).map { it?.nameStrip.orEmpty() } }

    private var logoMatch: kotlinx.coroutines.Job? = null
    /** True while open-source logos are being matched (spinner on the Channel logos rows). */
    val logoMatching = MutableStateFlow(false)
    fun setLogoOrder(order: List<LogoKind>) {
        val had = LogoKind.OPEN_SOURCE in settings.value.logoOrder
        update { it.copy(logoOrder = order) }
        // builtinLogo doesn't depend on the order: match only when open-source logos are newly in use.
        if (LogoKind.OPEN_SOURCE in order && !had && logoMatch?.isActive != true) logoMatch = viewModelScope.launch {
            logoMatching.value = true
            try { providerId.filterNotNull().first().let { c.logos.refreshBuiltin(it) } } finally { logoMatching.value = false }
        }
    }

    // Logo pack (Task 21)
    val packCount: StateFlow<Int> by lazy { perProvider(0) { c.logoPack.observeCount(it) } }
    val packStatus = MutableStateFlow<String?>(null)
    val zipFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    fun refreshZips() { viewModelScope.launch { zipFiles.value = listSharedFiles(getApplication(), setOf("zip")) } }
    fun importPack(uri: Uri, name: String?) = launchFor { p ->
        if (packStatus.value == str(R.string.set_b_importing)) return@launchFor  // a second OK while one runs
        if (name?.endsWith(".zip", ignoreCase = true) != true) { packStatus.value = str(R.string.set_b_not_zip); return@launchFor }
        packStatus.value = str(R.string.set_b_importing)
        packStatus.value = try {
            val r = c.logoPack.import(p) { getApplication<Application>().contentResolver.openInputStream(uri) ?: throw PackException(str(R.string.set_b_zip_unreadable)) }
            str(R.string.set_b_logo_matched, r.matched, r.images)
        } catch (e: PackException) {
            if (e.res != 0) str(e.res) else e.message
        } catch (e: java.io.IOException) {
            str(R.string.set_b_zip_unreadable)
        }
    }
    fun removePack() = launchFor { c.logoPack.remove(it); packStatus.value = null }

    fun setNameStrip(s: String) = launchFor { c.db.providerDao().setNameStrip(it, s); remerge(listOf(it)) } // clean-up rules decide merges too

    /** Settings › Channels › Merge channels and its Merge options. Changing what decides a merge re-runs every playlist's. */
    val merging: StateFlow<Boolean> = org.imdtv.iptvtv.data.repo.ChannelMerge.running.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setMergeChannels(on: Boolean) = remergeAfter { it.copy(mergeChannels = on) }
    fun setMergeAcross(on: Boolean) = remergeAfter { it.copy(mergeAcross = on) }
    fun setMergeBy(by: org.imdtv.iptvtv.data.settings.MergeBy) = remergeAfter { it.copy(mergeBy = by) } // decides which row is kept
    /** Merge options › Playlists: one playlist's own switch. */
    fun setPlaylistMerge(id: Long, on: Boolean) = viewModelScope.launch {
        c.db.providerDao().setMergeOn(id, on)
        remerge(listOf(id))
    }
    private fun remergeAfter(f: (AppSettings) -> AppSettings) = viewModelScope.launch {
        c.settings.update(f)
        remerge(c.db.providerDao().ids())
    }
    private suspend fun remerge(ids: List<Long>) {
        val s = c.settings.settings.first()
        ids.forEach { org.imdtv.iptvtv.data.repo.ChannelMerge.applyAuto(c.db, it, org.imdtv.iptvtv.data.repo.MergeOptions(s.mergeChannels, s.mergeAcross, s.mergeBy == org.imdtv.iptvtv.data.settings.MergeBy.RESOLUTION)) }
    }

    /** The clean-up text being typed (null when not editing), so the preview follows it before Save. */
    val stripDraft = MutableStateFlow<String?>(null)

    /** First 8 channels whose shown name the clean-up list changes, as before → after. */
    val stripPreview: StateFlow<List<Pair<String, String>>> = perProvider(emptyList()) { p ->
        val names = flow { emit(c.db.channelDao().byProvider(p).filter { it.customName == null }.map { it.name }) }
        combine(names, nameStrip, stripDraft) { all, saved, draft ->
            val s = draft ?: saved
            val strip = parseStripList(s)
            if (strip.isEmpty()) emptyList()
            else all.asSequence().map { it to displayName(it, null, strip) }.filter { it.first != it.second }.take(8).toList()
        }.flowOn(Dispatchers.Default)
    }

    // --- Category name clean-up (same rules and page as the channel one) ---

    val categoryStrip: StateFlow<String> = perProvider("") { p -> c.db.providerDao().observe(p).map { it?.categoryStrip.orEmpty() } }
    fun setCategoryStrip(s: String) = launchFor { c.db.providerDao().setCategoryStrip(it, s) }
    val categoryStripDraft = MutableStateFlow<String?>(null)

    /** First 8 category names (every kind) the clean-up list changes, as before → after. */
    val categoryStripPreview: StateFlow<List<Pair<String, String>>> = perProvider(emptyList()) { p ->
        val names = flow { emit(c.db.categoryDao().allKinds(p).map { it.name }.distinct()) }
        combine(names, categoryStrip, categoryStripDraft) { all, saved, draft ->
            val strip = parseStripList(draft ?: saved)
            if (strip.isEmpty()) emptyList()
            else all.asSequence().map { it to displayName(it, null, strip) }.filter { it.first != it.second }.take(8).toList()
        }.flowOn(Dispatchers.Default)
    }

    val groups: StateFlow<List<CustomGroupEntity>> = perProvider(emptyList()) { c.db.customGroupDao().observe(it) }

    fun createGroup(name: String) = launchFor { c.db.customGroupDao().create(it, name.trim()) }
    fun renameGroup(g: CustomGroupEntity, name: String) { viewModelScope.launch { c.db.customGroupDao().rename(g.id, name.trim()) } }
    fun deleteGroup(g: CustomGroupEntity) { viewModelScope.launch { c.db.customGroupDao().delete(g.id) } }
    /** Saves your categories' order as shown (their sortOrder becomes the position). */
    fun saveGroupOrder(order: List<CustomGroupEntity>) {
        viewModelScope.launch { c.db.withTransaction { order.forEachIndexed { n, it -> c.db.customGroupDao().setSortOrder(it.id, n) } } }
    }

    /** Favourites (null) or one of your categories: its channels as shown, hidden ones left out. */
    private val favouriteChannels = perProvider(emptyList()) { c.db.channelDao().observeFavourites(it) }
    fun orderedChannels(groupId: Long?): kotlinx.coroutines.flow.Flow<List<org.imdtv.iptvtv.data.db.ChannelEntity>> =
        if (groupId == null) favouriteChannels else c.db.customGroupDao().observeChannels(groupId)

    /** Saves the channel order as shown (sortOrder becomes the position). */
    fun saveChannelOrder(groupId: Long?, order: List<org.imdtv.iptvtv.data.db.ChannelEntity>) {
        viewModelScope.launch { c.db.withTransaction { order.forEachIndexed { n, ch ->
            if (groupId == null) c.db.favouriteDao().setSortOrder(ch.providerId, Kind.LIVE, ch.id, n) else c.db.customGroupDao().setMemberOrder(groupId, ch.id, n)
        } } }
    }

    fun setGroupPlacement(g: CustomGroupEntity, p: org.imdtv.iptvtv.data.db.GroupPlacement) {
        viewModelScope.launch { c.db.customGroupDao().setPlacement(g.id, p) }
    }

    // --- Backup & restore (spec §7–8) ---

    var backupTarget: String
        get() = settings.value.backupLocalStorage
        set(value) { update { it.copy(backupLocalStorage = value) } }
    var backupUsbPath: String?
        get() = settings.value.backupUsbPath
        set(value) { update { it.copy(backupUsbPath = value) } }
    val backupBusy = MutableStateFlow(false)
    private fun backupStorage(): org.imdtv.iptvtv.data.backup.BackupStorage = if (backupTarget == "smb") {
        val s = settings.value
        require(s.smbServer.isNotBlank() && s.smbShare.isNotBlank()) { str(R.string.backup_smb_setup) }
        org.imdtv.iptvtv.data.backup.SmbBackupStorage(org.imdtv.iptvtv.recording.SmbSettings(s.smbServer, s.smbShare, s.smbBackupFolder, s.smbUser, s.smbPassword))
    } else if (backupTarget == "internal") org.imdtv.iptvtv.data.backup.LocalBackupStorage(
        settings.value.backupFolder?.let { java.io.File(it) } ?: java.io.File(getApplication<android.app.Application>().filesDir, "backups"))
    else c.backupStorage(backupTarget, backupUsbPath)
    fun setSmbBackupFolder(folder: String) = update { it.copy(smbBackupFolder = folder) }

    val backupStatus = MutableStateFlow<String?>(null)
    val backupFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    /** The chosen backup, decoded, while logins are asked for; null otherwise. */
    val pendingRestore = MutableStateFlow<Backup?>(null)
    val restoreRunning = MutableStateFlow(false)
    val mediaServersNeedConnection = MutableStateFlow(0)

    fun backUpNow() {
        if (restoreRunning.value || backupBusy.value) return
        backupBusy.value = true
        mediaServersNeedConnection.value = 0
        backupStatus.value = str(R.string.set_b_saving)
        viewModelScope.launch {
            backupStatus.value = try {
                val json = kotlinx.coroutines.withContext(Dispatchers.IO) { encodeBackup(c.backup.create()) }
                val destination = settings.value.backupDestination
                val results = mutableListOf<String>()
                suspend fun save(storage: () -> org.imdtv.iptvtv.data.backup.BackupStorage, label: String) {
                    try { val file = storage().save(json); results += str(R.string.set_b_saved_to, file.name, file.volume) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { results += label + ": " + str(R.string.w3_backup_error) }
                }
                if (destination != org.imdtv.iptvtv.data.settings.BackupDestination.DRIVE) save(::backupStorage, str(R.string.w3_local))
                if (destination != org.imdtv.iptvtv.data.settings.BackupDestination.LOCAL) save({ c.driveBackupStorage() }, str(R.string.backup_drive))
                results.joinToString("\n")
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { str(R.string.w3_backup_error) }
            finally { backupBusy.value = false }
        }
    }

    fun refreshBackups() {
        if (backupBusy.value || restoreRunning.value) return
        backupBusy.value = true
        backupFiles.value = emptyList()
        backupStatus.value = null
        viewModelScope.launch {
            try {
                val files = mutableListOf<SharedFile>()
                suspend fun add(storage: () -> org.imdtv.iptvtv.data.backup.BackupStorage) {
                    try { files += storage().list() }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { backupStatus.value = str(R.string.w3_backup_error) }
                }
                add(::backupStorage)
                add({ c.backupStorage("internal") })
                settings.value.backupFolder?.let { folder -> add({ org.imdtv.iptvtv.data.backup.LocalBackupStorage(java.io.File(folder)) }) }
                for (usb in org.imdtv.iptvtv.data.backup.backupUsbDirs(getApplication())) add({ c.backupStorage("usb", usb.path) })
                val preferences = settings.value
                if (backupTarget != "smb" && preferences.smbServer.isNotBlank() && preferences.smbShare.isNotBlank()) add({
                    org.imdtv.iptvtv.data.backup.SmbBackupStorage(org.imdtv.iptvtv.recording.SmbSettings(preferences.smbServer, preferences.smbShare, preferences.smbBackupFolder, preferences.smbUser, preferences.smbPassword))
                })
                if (c.driveOAuth.connected.first()) add({ c.driveBackupStorage() })
                backupFiles.value = files.distinctBy { it.uri }.sortedByDescending { it.modified }
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { backupStatus.value = str(R.string.backup_list_error, e.message.orEmpty()) }
            finally { backupBusy.value = false }
        }
    }
    fun setBackupFolder(path: String?) = update { it.copy(backupFolder = path) }

    /** An unreadable or newer file only shows its message; nothing changes. */
    fun openBackup(f: SharedFile) {
        if (backupBusy.value || restoreRunning.value) return
        backupBusy.value = true
        mediaServersNeedConnection.value = 0
        pendingRestore.value = null
        viewModelScope.launch {
            try {
                val text = when (f.uri.scheme) {
                    "smb" -> backupStorage().read(f)
                    "gdrive" -> c.driveBackupStorage().read(f)
                    else -> readBackup(getApplication(), f.uri)
                }
                pendingRestore.value = kotlinx.coroutines.withContext(Dispatchers.Default) { decodeBackup(text) }
                backupStatus.value = null
            } catch (e: BackupException) {
                backupStatus.value = e.localized(getApplication())
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                backupStatus.value = str(R.string.set_b_backup_unreadable)
            } finally { backupBusy.value = false }
        }
    }

    /** Already on this box with a login: restore keeps that login instead of asking again. */
    fun hasSavedLogin(p: BPlaylist) = providers.value.any {
        it.type.name == p.type && when (it.type) {
            org.imdtv.iptvtv.data.db.ProviderType.XTREAM, org.imdtv.iptvtv.data.db.ProviderType.STALKER -> it.url == p.url && !it.username.isNullOrBlank()
            org.imdtv.iptvtv.data.db.ProviderType.M3U -> org.imdtv.iptvtv.data.security.m3uBackupUrl(it.url) == p.url // same playlist, login in its address
            org.imdtv.iptvtv.data.db.ProviderType.PLEX, org.imdtv.iptvtv.data.db.ProviderType.JELLYFIN, org.imdtv.iptvtv.data.db.ProviderType.STREMIO, org.imdtv.iptvtv.data.db.ProviderType.EMBY, org.imdtv.iptvtv.data.db.ProviderType.SMB -> it.url == p.url && !it.password.isNullOrBlank()
        }
    }

    fun cancelRestore() { if (!restoreRunning.value) pendingRestore.value = null }

    /** [logins] by playlist index; a playlist that needs a login and has none here was skipped by the user. */
    fun restore(b: Backup, logins: Map<Int, Pair<String, String>>) {
        if (restoreRunning.value || backupBusy.value) return
        restoreRunning.value = true
        mediaServersNeedConnection.value = 0
        viewModelScope.launch {
          try {
            var applied = 0
            var skipped = 0
            val failed = mutableListOf<String>()
            b.playlists.forEachIndexed { i, pl ->
                val login = logins[i]
                if (needsLogin(pl) && login == null && !hasSavedLogin(pl)) return@forEachIndexed
                backupStatus.value = str(R.string.set_b_restoring, pl.name)
                try {
                    val r = c.backup.restorePlaylist(pl, login?.first, login?.second, after = { c.epgMatcher.rematch(it) }) { backupStatus.value = str(R.string.set_b_playlist_progress, pl.name, it) }
                    applied += r.applied; skipped += r.skipped
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    failed += "${pl.name} (${(e as? BackupException)?.localized(getApplication()) ?: e.message ?: e::class.simpleName})"
                }
            }
            val mediaServers = c.backup.restoreMediaServers(b.mediaServers)
            c.backup.restoreSettings(b.settings)
            EpgRefreshWorker.runNow(getApplication())
            mediaServersNeedConnection.value = mediaServers.needsConnection
            backupStatus.value = if (failed.isEmpty()) str(R.string.set_b_restored_media_servers, applied, skipped,
                mediaServers.restored, mediaServers.needsConnection)
                else str(R.string.set_b_restored_failed_media_servers, applied, skipped,
                    mediaServers.restored, mediaServers.needsConnection, failed.joinToString())
            pendingRestore.value = null
            if (failed.isEmpty()) c.backup.finishLanguage(b.settings)
          } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            backupStatus.value = str(R.string.set_b_restore_failed, e.message ?: e::class.simpleName ?: "")
          } finally {
            restoreRunning.value = false // else Restore stays blocked until the app restarts
          }
        }
    }
}

/** Xtream and Stalker (MAC) always; M3U when its backed-up address had its login taken out. */
fun needsLogin(p: BPlaylist) = p.type == org.imdtv.iptvtv.data.db.ProviderType.XTREAM.name || p.type == org.imdtv.iptvtv.data.db.ProviderType.STALKER.name ||
    (p.type == org.imdtv.iptvtv.data.db.ProviderType.M3U.name && org.imdtv.iptvtv.data.security.hasLoginPlaceholders(p.url))

internal enum class SubtitleKeySaveResult { SAVED, EMPTY, FAILED }

internal suspend fun saveReceivedSubtitleKey(value: String, persist: suspend (String) -> Unit): SubtitleKeySaveResult {
    val key = org.imdtv.iptvtv.data.subtitles.OnlineSubtitleRepository.cleanApiKey(value)
    if (key.isEmpty()) return SubtitleKeySaveResult.EMPTY
    return try { persist(key); SubtitleKeySaveResult.SAVED }
    catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) { SubtitleKeySaveResult.FAILED }
}
