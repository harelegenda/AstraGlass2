package org.imdtv.iptvtv

import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.distinctUntilChanged

import android.content.Context
import kotlinx.coroutines.launch
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.db.login
import org.imdtv.iptvtv.data.epg.EpgImporter
import org.imdtv.iptvtv.data.epg.EpgMatcher
import org.imdtv.iptvtv.data.epg.EpgShareSources
import org.imdtv.iptvtv.data.epg.XmltvParser
import org.imdtv.iptvtv.data.repo.CatalogueSync
import org.imdtv.iptvtv.data.catalogue.tvLanguage
import org.imdtv.iptvtv.data.catalogue.countriesOfLanguage
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.data.repo.ProviderRepository
import org.imdtv.iptvtv.data.logos.LogoRepository
import org.imdtv.iptvtv.data.logos.LogoPackRepository
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.imdtv.iptvtv.data.source.M3uSource
import org.imdtv.iptvtv.data.source.PlaylistSource
import org.imdtv.iptvtv.data.source.XtreamSource
import org.imdtv.iptvtv.data.source.xtreamJson
import org.imdtv.iptvtv.player.PlayerManager
import org.imdtv.iptvtv.recording.sidecar
import java.util.concurrent.TimeUnit

/** Manual dependency wiring. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    init {
        org.imdtv.iptvtv.recording.SmbNetworkBinder.init(appContext)
    }
    val localPlaylists by lazy { org.imdtv.iptvtv.data.source.LocalPlaylistStore(appContext) }
    val vodPlatforms by lazy {
        org.imdtv.iptvtv.data.repo.VodPlatformRepository(db, metadata.platformIndex, lookupIdentity = identityLookup@{ kind, row, _ ->
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            val s = settings.settings.first()
            val credential = s.tmdbCredential.ifBlank { BuildConfig.TMDB_API_TOKEN }
            if (!s.cacheMetadataLocally || !s.tmdbEnabled || !s.showHomePlatforms || credential.isBlank() ||
                providerRepository.syncing.value.isNotEmpty()) return@identityLookup false
            val categories = db.categoryDao().observePlatformCategories(s.parentalOn).first()
            if (categories.none { it.id == row.categoryId && it.kind == kind }) return@identityLookup true
            suspend fun currentRow() = row.categoryId?.let { category ->
                if (kind == org.imdtv.iptvtv.data.model.Kind.MOVIE)
                    db.movieDao().platformCandidates(category, row.id - 1, 1).firstOrNull()
                else db.seriesDao().platformCandidates(category, row.id - 1, 1).firstOrNull()
            }
            if (currentRow() != row) return@identityLookup true
            val known = metadata.platformIndex.confirmedIdentities(listOf(row), kind)[row.id]
            if (known?.conflicting == true) return@identityLookup true
            val language = org.imdtv.iptvtv.data.metadata.metadataLanguage(row.name, "auto",
                org.imdtv.iptvtv.ui.AppLanguage.effectiveLanguage.value)
            val id = metadata.resolvePlatformContent(kind, row,
                org.imdtv.iptvtv.data.metadata.MetadataOptions(true, credential, language, tvmaze = false),
                known?.ids?.get("TMDB")?.toLongOrNull())
            if (id != null && currentRow() == row && settings.settings.first().cacheMetadataLocally)
                metadata.platformIndex.bindContent(kind, row, id)
            true
        }, catalogStore = org.imdtv.iptvtv.data.repo.PlatformCatalogStore(
            java.io.File(appContext.filesDir, "tvmaze/platform-catalogs"), metadataCache))
    }
    val db: AppDatabase by lazy { AppDatabase.create(appContext) }
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
    val sharedTsIngest by lazy { org.imdtv.iptvtv.recording.SharedTsIngest(http) }
    internal val pvrSpoolManager by lazy { org.imdtv.iptvtv.recording.PvrSpoolManager(appContext.cacheDir) }
    val sports by lazy {
        org.imdtv.iptvtv.data.sports.SportsRepository(
            org.imdtv.iptvtv.data.sports.EspnClient(http, json, java.io.File(appContext.cacheDir, "espn")),
            org.imdtv.iptvtv.data.sports.OpenLigaDbClient(
                java.io.File(appContext.filesDir, "openligadb"),
                java.io.File(appContext.noBackupFilesDir, "openligadb/rate.json")),
            org.imdtv.iptvtv.data.sports.GoalApiClient(BuildConfig.GOAL_API_KEY,
                org.imdtv.iptvtv.data.sports.GoalApiCache(java.io.File(appContext.filesDir, "goal-api")),
                org.imdtv.iptvtv.data.sports.GoalApiRateGate(java.io.File(appContext.noBackupFilesDir, "goal-api/rate.json"))),
            org.imdtv.iptvtv.data.sports.EuroLeagueClient(http, json, java.io.File(appContext.cacheDir, "euroleague")),
            org.imdtv.iptvtv.data.sports.BalkanBasketballClient(http, json, java.io.File(appContext.cacheDir, "balkan-basketball"), BuildConfig.BASKETBALL_FEED_URL),
            org.imdtv.iptvtv.data.sports.SportingEventsClient(http, java.io.File(appContext.filesDir, "sporting-events")))
    }
    val deviceIdentity by lazy {
        org.imdtv.iptvtv.data.remote.DeviceIdentityRepository(
            PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("device_identity") })
    }
    val remotePlaylists by lazy {
        val client = http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
        val api = org.imdtv.iptvtv.data.remote.RemoteConfigApi(client, BuildConfig.SUPABASE_BASE_URL)
        org.imdtv.iptvtv.data.remote.RemotePlaylistRepository(deviceIdentity, api::fetch, db, providerRepository,
            ::sourceFor, java.io.File(appContext.cacheDir, "remote-playlists"), sync::withRemoteImportAllowed,
            afterImport = { id ->
                org.imdtv.iptvtv.work.EpgRefreshWorker.runForPlaylist(appContext, id, settings.settings.first().epgUpdateOnPlaylistChange)
            })
    }
    val json: Json = xtreamJson()
    val webRadio by lazy { org.imdtv.iptvtv.data.radio.WebRadioClient(http, json) }
    val onlineSubtitles by lazy { org.imdtv.iptvtv.data.subtitles.OnlineSubtitleRepository(appContext, http, identityResolver = { search ->
        metadata.resolveSubtitleImdb(search, settings.settings.first())
    }) }
    val metadataCache by lazy { org.imdtv.iptvtv.data.metadata.MetadataCacheController(java.io.File(appContext.filesDir, "tvmaze"), java.io.File(appContext.filesDir, "metadata-translations")) }
    val metadata by lazy { org.imdtv.iptvtv.data.metadata.MetadataRepository(java.io.File(appContext.filesDir, "tvmaze"), http, cache = metadataCache) }
    val prefs: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("settings") }
    }

    /** A fresh source per call: M3U caches its parse per instance, i.e. per sync. */
    fun sourceFor(p: ProviderEntity): PlaylistSource = when (p.type) {
        ProviderType.XTREAM -> XtreamSource(
            p.url, p.username.orEmpty(), p.password.orEmpty(), p.streamFormat, http, json, p.userAgent,
        )
        ProviderType.M3U -> M3uSource(p.url, p.epgOverrideUrls, http, p.userAgent, localPlaylists)
        ProviderType.STALKER -> org.imdtv.iptvtv.data.source.StalkerSource(p.id, stalkerLinks.client(p))
        ProviderType.PLEX -> org.imdtv.iptvtv.data.source.PlexSource(p.url, p.password.orEmpty(), plexClientId,
            p.skipLibraries.split(',').filter { it.isNotEmpty() }.toSet(), http, json)
        ProviderType.JELLYFIN, ProviderType.EMBY -> org.imdtv.iptvtv.data.source.JellyfinSource(p.url, p.password.orEmpty(), p.username.orEmpty(), jellyfinHeader,
            p.skipLibraries.split(',').filter { it.isNotEmpty() }.toSet(), http, json, emby = p.type == ProviderType.EMBY)
        ProviderType.SMB -> org.imdtv.iptvtv.data.source.parseShareAddress(p.url).let { a ->
            org.imdtv.iptvtv.data.source.SmbSource(org.imdtv.iptvtv.recording.SmbSettings(a?.first.orEmpty(), a?.second.orEmpty(), a?.third.orEmpty(), p.username.orEmpty(), p.password.orEmpty()),
                p.name, p.skipLibraries.split(',').filter { it.isNotEmpty() }.toSet())
        }
        ProviderType.STREMIO -> org.imdtv.iptvtv.data.source.StremioSource(p.password.orEmpty(), p.skipLibraries.split(',').filter { it.isNotEmpty() }.toSet(), stremioAuth, http, json,
            languageProvider = {
                org.imdtv.iptvtv.ui.AppLanguage.wrap(appContext).resources.configuration.locales[0]?.language
                    ?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
            })
    }

    /** Plex's X-Plex-Client-Identifier: this install's Android id (stable, needs no storage). */
    val plexClientId: String by lazy {
        android.provider.Settings.Secure.getString(appContext.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: "imd-tv"
    }
    val plexAuth by lazy { org.imdtv.iptvtv.data.source.PlexAuth(http, json, plexClientId, "AstraGlass2 IPTV") }
    /** Jellyfin's Authorization header without the token; the same device id as Plex. */
    val jellyfinHeader by lazy { org.imdtv.iptvtv.data.source.jellyfinAuthHeader(android.os.Build.MODEL ?: "Android TV", plexClientId, org.imdtv.iptvtv.BuildConfig.VERSION_NAME) }
    val stremioAuth by lazy { org.imdtv.iptvtv.data.source.StremioAuth(http, json) }
    val jellyfinAuth by lazy { org.imdtv.iptvtv.data.source.JellyfinAuth(http, json, jellyfinHeader) }
    val embyAuth by lazy { org.imdtv.iptvtv.data.source.JellyfinAuth(http, json, jellyfinHeader, emby = true) }

    /** Portal sessions per playlist, shared by sync, playback and recording. */
    val stalkerLinks by lazy { org.imdtv.iptvtv.data.source.StalkerLinks(http) { db.providerDao().get(it) } }

    val catalogueSync: CatalogueSync by lazy {
        CatalogueSync(db, keepLanguage = { if (settings.settings.first().matchTvLanguage) tvLanguage() else null },
            mergeOptions = { with(settings.settings.first()) { org.imdtv.iptvtv.data.repo.MergeOptions(mergeChannels, mergeAcross, mergeBy == org.imdtv.iptvtv.data.settings.MergeBy.RESOLUTION) } })
    }
    val providerRepository: ProviderRepository by lazy {
        // Logo matching runs after the sync result is shown, and one step failing doesn't skip the others.
        ProviderRepository(db, catalogueSync, ::sourceFor, prefs, localPlaylists = localPlaylists, afterSync = { id ->
            metadataPrefetch.restart()
            background.launch {
                fun failed(what: String, e: Exception) = android.util.Log.w("AppContainer", "$what after sync failed: ${e.javaClass.simpleName}")
                try { logoPack.rematch(id) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; failed("pack rematch", e) }
                try { if (LogoKind.OPEN_SOURCE in settings.settings.first().logoOrder) logos.refreshBuiltin(id) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e; failed("tv-logos match", e)
                }
                try { logos.pruneCustom() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; failed("logo clean-up", e) }
            }
        })
    }
    /** App-lifetime work that must not hold up the caller (logo matching after a sync). */
    val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    data class PrefetchTitle(val kind: org.imdtv.iptvtv.data.model.Kind, val name: String,
        val year: Int?, val remoteId: String, val category: String)
    val metadataPrefetch by lazy {
        org.imdtv.iptvtv.data.metadata.MetadataPrefetch(background, select = {
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            val id = providerRepository.activeProviderId.first()
            val result = mutableListOf<PrefetchTitle>()
            if (id != null && id !in providerRepository.syncing.value) for (kind in listOf(org.imdtv.iptvtv.data.model.Kind.MOVIE, org.imdtv.iptvtv.data.model.Kind.SERIES)) {
                for (cat in db.categoryDao().observeVisible(id, kind).first()) {
                    if (result.size >= 250) break
                    val remaining = 250
                    if (kind == org.imdtv.iptvtv.data.model.Kind.MOVIE)
                        result += db.movieDao().inCategory(cat.id, remaining, "PLAYLIST").map { PrefetchTitle(kind, it.name, it.year, it.remoteId, cat.name) }
                    else result += db.seriesDao().inCategory(cat.id, remaining, "PLAYLIST").map { PrefetchTitle(kind, it.name, it.year, it.remoteId, cat.name) }
                    val unique = result.distinctBy { it.kind to it.remoteId }.take(250)
                    result.clear(); result.addAll(unique)
                }
            }
            result.distinctBy { Triple(it.kind, it.remoteId, it.name) }.take(250)
        }, fetch = { item ->
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            val s = settings.settings.first()
            if (!s.cacheMetadataLocally) return@MetadataPrefetch
            metadata.prefetch(item.kind, item.name, item.year, item.remoteId.takeIf { Regex("tt\\d+").matches(it) },
                org.imdtv.iptvtv.data.metadata.MetadataOptions(s.tmdbEnabled,
                    s.tmdbCredential.ifBlank { org.imdtv.iptvtv.BuildConfig.TMDB_API_TOKEN },
                    org.imdtv.iptvtv.data.metadata.metadataLanguage(item.name, "auto", org.imdtv.iptvtv.ui.AppLanguage.get(appContext), item.category),
                    tvmaze = false))
        })
    }
    fun startMetadataPrefetch() {
        background.launch {
            var previousPrefetch: List<Any?>? = null
            kotlinx.coroutines.flow.combine(providerRepository.activeProviderId,
                settings.settings, org.imdtv.iptvtv.ui.AppLanguage.changes, providerRepository.syncing) { id, s, language, syncing ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { metadataCache.configure(s.cacheMetadataLocally); metadata.platformIndex.configure(s.cacheMetadataLocally) }
                listOf(id, s.tmdbEnabled, s.tmdbCredential, s.cacheMetadataLocally, language, syncing,
                    s.tvmazeImages, s.showHomePlatforms, s.parentalOn)
            }.distinctUntilChanged().collect { inputs ->
                val prefetch = inputs.take(6)
                if (previousPrefetch != prefetch) {
                    previousPrefetch = prefetch
                    metadataPrefetch.restart()
                }
                background.launch(kotlinx.coroutines.Dispatchers.IO) {
                    metadata.platformIndex.scan()
                    metadata.reconcilePlatforms(db) {
                        val current = settings.settings.first()
                        (current.cacheMetadataLocally && current.tvmazeImages && current.showHomePlatforms &&
                            providerRepository.syncing.value.isEmpty()) to current.parentalOn
                    }
                }
            }
        }
    }
    /** tv-logos list, packs in `<providerId>/` and hand-picked logos in `custom/` share this folder. */
    private val logoDir by lazy { java.io.File(appContext.filesDir, "logos") }
    val logos: LogoRepository by lazy { LogoRepository(db, http, logoDir) }
    val logoPack: LogoPackRepository by lazy { LogoPackRepository(db, logoDir) }
    val settings: SettingsRepository by lazy { SettingsRepository(prefs) }
    val driveOAuth: org.imdtv.iptvtv.data.backup.DriveOAuth by lazy {
        org.imdtv.iptvtv.data.backup.DriveOAuth(http, settings, BuildConfig.GOOGLE_DRIVE_CLIENT_ID,
            BuildConfig.GOOGLE_DRIVE_CLIENT_SECRET)
    }
    val parental by lazy { org.imdtv.iptvtv.data.parental.ParentalGate(settings) }
    val epgImporter: EpgImporter by lazy { EpgImporter(db, http, XmltvParser()) }
    val epgMatcher: EpgMatcher by lazy { EpgMatcher(db, settings = { settings.settings.first() }, ownUrls = { providerRepository.playlistGuideUrls(it) }) }
    val epgShare: EpgShareSources by lazy {
        // The TV language's countries (user, 2026-11-11): English → UK, US, CA, AU, IE, NZ (~22 MB), not every shown country (~32 MB).
        EpgShareSources(db, countries = { countriesOfLanguage(tvLanguage()) }) { url ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                http.newCall(org.imdtv.iptvtv.data.epg.epgRequest(url)).execute().use { r ->
                    org.imdtv.iptvtv.data.epg.logEpgForbidden(r)
                    if (!r.isSuccessful) throw java.io.IOException("epgshare01: HTTP ${r.code}")
                    r.body!!.string()
                }
            }
        }
    }

    fun backupStorage(target: String, usbPath: String? = null): org.imdtv.iptvtv.data.backup.BackupStorage {
        val context = appContext
        return when (target) {
            "drive" -> driveBackupStorage()
            "usb" -> {
                val dir = org.imdtv.iptvtv.data.backup.backupUsbDirs(context).firstOrNull { it.path == usbPath }
                    ?: throw java.io.IOException("USB storage unavailable")
                org.imdtv.iptvtv.data.backup.LocalBackupStorage(dir) {
                    org.imdtv.iptvtv.data.backup.backupUsbDirs(context).any { it.path == usbPath }
                }
            }
            else -> org.imdtv.iptvtv.data.backup.LocalBackupStorage(java.io.File(context.filesDir, "backups"))
        }
    }

    private val driveStorage by lazy { org.imdtv.iptvtv.data.backup.DriveBackupStorage(http, driveOAuth) }
    fun driveBackupStorage() = driveStorage

    val backup: org.imdtv.iptvtv.data.backup.BackupRepository by lazy {
        org.imdtv.iptvtv.data.backup.BackupRepository(db, settings, providerRepository, appContext)
    }

    val sync: org.imdtv.iptvtv.data.sync.SyncManager by lazy {
        org.imdtv.iptvtv.data.sync.SyncManager(appContext, prefs, backup, afterMirror = { r ->
            // New playlists get matched by the guide import; the rest only when the matcher's inputs changed.
            if (r.added.isNotEmpty()) org.imdtv.iptvtv.work.EpgRefreshWorker.runNow(appContext)
            else if (r.guideChanged) db.providerDao().ids().forEach { epgMatcher.rematch(it) }
        }, background, drive = { driveBackupStorage() })
    }

    val updater: org.imdtv.iptvtv.data.update.Updater by lazy { org.imdtv.iptvtv.data.update.Updater(appContext, http, json, prefs, settings) }

    val search: org.imdtv.iptvtv.data.search.SearchRepository by lazy { org.imdtv.iptvtv.data.search.SearchRepository(db) }
    val liveSportsMatches by lazy {
        org.imdtv.iptvtv.ui.sports.LiveSportsMatchService(sports, search, providerRepository, settings, db, background)
    }

    private val player = lazy {
        PlayerManager(appContext).also { p ->
            p.onSubtitleFilesChanged = { onlineSubtitles.setActiveFiles(it) }
            p.providerGuard = { providerId, retry -> recordings.blocksWatching(providerId) { main.post(retry) } }
            p.acquirePreview = { providerId, sessionId -> recordings.acquirePreview(providerId, sessionId) }
            p.releasePreview = { sessionId -> recordings.releasePreview(sessionId) }
            p.liveFailure = { providerId, retry -> recordings.livePlaybackFailed(providerId) { main.post(retry) } }
            p.resolveLink = stalkerLinks::resolve
            p.sharedTsIngest = sharedTsIngest
            p.smbSettings = { smbSettings(kotlinx.coroutines.runBlocking { settings.settings.first() }) } // on the player's loader thread
        }
    }
    /** First access must be on the main thread. */
    val playerManager: PlayerManager by player
    fun saveProgressForSync(): kotlinx.coroutines.Job? = if (player.isInitialized()) watchProgress.saveForSync() else null

    /** First access on the main thread, like the player (first played movie or episode). */
    val watchProgress by lazy { org.imdtv.iptvtv.player.WatchProgress(playerManager, db.progressDao(), background) { providerRepository.reportProgress(it) } }

    /** Catch-up links for [start]–[stop] on [ch], best first (empty = none). M3U uses the channel's catchup-source; Xtream (or an M3U
     *  marked xc) asks in the server's time zone (the TV's when it doesn't say), on the panel's own clock. Its archive is indexed by its
     *  own guide, so when that guide needs an offset (-60: an hour ahead, a UK provider 7 Dec), the programme is asked for at its time
     *  on that guide; otherwise catch-up played the hour before. */
    suspend fun catchUpLinks(prov: ProviderEntity, ch: org.imdtv.iptvtv.data.db.ChannelEntity, start: Long, stop: Long): List<String> {
        if (prov.type == org.imdtv.iptvtv.data.db.ProviderType.M3U) {
            org.imdtv.iptvtv.data.source.m3uCatchUpUrl(ch.streamUrl, ch.catchupSource, start + prov.catchUpOffsetMinutes * 60_000L, stop + prov.catchUpOffsetMinutes * 60_000L, System.currentTimeMillis())?.let { return listOf(it) }
            if (ch.catchupSource?.substringBefore('|') != "xc") return emptyList()
        }
        val zone = (sourceFor(prov) as? XtreamSource)?.serverTimeZone() ?: java.util.TimeZone.getDefault()
        val playlistEpgOffsetMinutes = db.epgDao().sources(prov.id).firstOrNull { it.origin == org.imdtv.iptvtv.data.db.ORIGIN_PLAYLIST }?.offsetMinutes ?: 0
        val shift = (prov.catchUpOffsetMinutes - playlistEpgOffsetMinutes) * 60_000L
        if (shift != 0L) android.util.Log.i("CatchUp", "on the panel's clock: ${shift / 60_000} min")
        return org.imdtv.iptvtv.data.source.catchUpUrls(ch.streamUrl, start + shift, stop + shift, zone)
    }

    /** The player is showing a provider stream (read from any thread; false before the player exists). */
    fun isWatching(): Boolean = player.isInitialized() && playerManager.playingUrl.value?.let { !org.imdtv.iptvtv.recording.isRecordingLocation(it) } == true

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** Last known stream limit per playlist (Xtream max_connections), for the player guard. */
    private val limits = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    private val recordingPlanningLock = kotlinx.coroutines.sync.Mutex()

    val recordingScheduler: org.imdtv.iptvtv.recording.RecordingScheduler by lazy {
        org.imdtv.iptvtv.recording.RecordingScheduler(appContext, db.recordingDao(), startNow = { recordings.onStart(it) },
            rearmLock = recordingPlanningLock) // through the gate, as the alarm would
    }

    val recordings: org.imdtv.iptvtv.recording.RecordingRepository by lazy {
        background.launch {
            db.providerDao().all().forEach { p -> p.maxConnections?.let { limits[p.id] = it } }
        }
        org.imdtv.iptvtv.recording.RecordingRepository(
            db, settings = { settings.settings.first() }, arm = recordingScheduler::arm, disarm = recordingScheduler::cancel,
            limitOf = ::refreshLimit, storedLimit = { limits[it] },
            startService = { org.imdtv.iptvtv.recording.RecordingService.start(appContext, it) },
            stopService = { org.imdtv.iptvtv.recording.RecordingService.stop(appContext, it) },
            stopPlayer = { main.post { if (player.isInitialized()) playerManager.stop() } },
            scope = background, planningLock = recordingPlanningLock,
            playbackOwner = { if (player.isInitialized()) playerManager.playbackOwner.value else null },
            stopPreview = { sessionId ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    if (player.isInitialized()) {
                        playerManager.stopVodPreview(sessionId)
                        playerManager.awaitPreviewRelease()
                    }
                }
            },
            sameDirectTsAlreadyActive = { providerId, channelId ->
                val channel = db.channelDao().get(channelId)
                val provider = db.providerDao().get(providerId)
                if (channel?.providerId != providerId || provider == null ||
                    org.imdtv.iptvtv.data.source.isStalkerLink(channel.streamUrl)) false
                else {
                    val request = org.imdtv.iptvtv.data.source.streamRequest(channel.streamUrl, provider.userAgent, provider.login())
                    val isPlayerSource = player.isInitialized() &&
                        playerManager.playbackOwner.value?.let {
                            it.providerId == providerId && it.purpose == org.imdtv.iptvtv.player.PlaybackPurpose.NORMAL
                        } == true && playerManager.activeSharedTsRequest?.let {
                            sharedTsIngest.matchesRequest(it, request)
                        } == true &&
                        sharedTsIngest.hasPlayer(request, providerId)
                    val isTimeshiftSource = player.isInitialized() &&
                        playerManager.activeTimeshiftTsRequest?.let {
                            sharedTsIngest.matchesRequest(it, request)
                        } == true &&
                        (sharedTsIngest.hasActiveSubscriber(request, providerId) ||
                            playerManager.timeshiftPlaybackMode != PlayerManager.TimeshiftPlaybackMode.DIRECT)
                    isPlayerSource || isTimeshiftSource || sharedTsIngest.hasCapture(request, providerId)
                }
            },
            sharedCaptureOwners = { providerId ->
                if (!player.isInitialized()) emptySet()
                else listOfNotNull(playerManager.activeSharedTsRequest, playerManager.activeTimeshiftTsRequest)
                    .distinct().flatMapTo(HashSet()) { sharedTsIngest.captureOwners(it, providerId) }
            },
            sharedCaptureGroups = sharedTsIngest::captureGroups,
            writeSidecar = ::writeRecordingSidecar,
        )
    }

    /** Available recording directories; unavailable USB and SMB locations are handled by the catalog scan. */
    suspend fun recordingCatalogStores(): List<org.imdtv.iptvtv.recording.RecordingStore> {
        val s = settings.settings.first()
        return buildList {
            add(org.imdtv.iptvtv.recording.FileStore(
                org.imdtv.iptvtv.recording.RecStorage.INTERNAL, org.imdtv.iptvtv.recording.internalDir(appContext)))
            org.imdtv.iptvtv.recording.usbDirs(appContext).forEach {
                add(org.imdtv.iptvtv.recording.FileStore(org.imdtv.iptvtv.recording.RecStorage.USB, it))
            }
            if (s.smbServer.isNotBlank() && s.smbShare.isNotBlank())
                add(org.imdtv.iptvtv.recording.SmbStore(smbSettings(s)))
        }
    }

    private suspend fun writeRecordingSidecar(r: org.imdtv.iptvtv.recording.RecordingEntity) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val location = r.location ?: return@withContext
            val store = if (location.startsWith("smb://")) {
                org.imdtv.iptvtv.recording.SmbStore(smbSettings(settings.settings.first()))
            } else {
                val file = java.io.File(location)
                val dirs = if (r.storage == org.imdtv.iptvtv.recording.RecStorage.USB)
                    org.imdtv.iptvtv.recording.usbDirs(appContext)
                else listOf(org.imdtv.iptvtv.recording.internalDir(appContext))
                val dir = dirs.firstOrNull { runCatching { file.canonicalFile.parentFile == it.canonicalFile }.getOrDefault(false) }
                    ?: throw java.io.IOException("Recording storage is unavailable")
                org.imdtv.iptvtv.recording.FileStore(r.storage ?: org.imdtv.iptvtv.recording.RecStorage.INTERNAL, dir)
            }
            store.writeSidecar(location, r.sidecar())
        }

    /** Conservative AUTO decision: reserve one direct stream plus one capture stream beside PVR. */
    fun timeshiftDualAvailable(providerId: Long?): Boolean {
        val recordingsNow = recordings.running.value.values.count { it.providerId == providerId }
        val limit = providerId?.let { limits[it] } ?: return false
        return limit >= 2 && org.imdtv.iptvtv.recording.gate(limit, recordingsNow + 1, 0) == org.imdtv.iptvtv.recording.Gate.GO
    }

    suspend fun refreshTimeshiftConnectionLimit(providerId: Long) { refreshLimit(providerId) }

    /** Xtream: asks the provider for the login's stream limit and keeps it; falls back to the last known one. */
    private suspend fun refreshLimit(providerId: Long): Int? {
        val p = db.providerDao().get(providerId) ?: return null
        val source = sourceFor(p) as? XtreamSource ?: return null
        val fresh = source.maxConnections()
        if (fresh != null && fresh != p.maxConnections) db.providerDao().setMaxConnections(providerId, fresh)
        return (fresh ?: p.maxConnections)?.also { limits[providerId] = it }
    }

    /** Where Save to points now; null = USB chosen but no drive is plugged in. */
    fun recordingStore(s: org.imdtv.iptvtv.data.settings.AppSettings): org.imdtv.iptvtv.recording.RecordingStore? = when (s.recordTo) {
        org.imdtv.iptvtv.recording.RecStorage.INTERNAL -> org.imdtv.iptvtv.recording.FileStore(s.recordTo, org.imdtv.iptvtv.recording.internalDir(appContext))
        org.imdtv.iptvtv.recording.RecStorage.USB -> org.imdtv.iptvtv.recording.usbDirs(appContext)
            .let { dirs -> dirs.firstOrNull { it.path == s.recordUsbPath } ?: dirs.firstOrNull() }
            ?.let { org.imdtv.iptvtv.recording.FileStore(s.recordTo, it) }
        org.imdtv.iptvtv.recording.RecStorage.SMB -> org.imdtv.iptvtv.recording.SmbStore(smbSettings(s))
    }

    /** Removes a recording's file wherever it is (box, USB drive or network share). */
    suspend fun deleteRecordingFile(r: org.imdtv.iptvtv.recording.RecordingEntity) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val loc = r.location ?: return@withContext
        if (loc.startsWith("smb://")) org.imdtv.iptvtv.recording.SmbStore(smbSettings(settings.settings.first())).delete(loc) else {
            val file = java.io.File(loc)
            val roots = if (r.storage == org.imdtv.iptvtv.recording.RecStorage.USB)
                org.imdtv.iptvtv.recording.usbDirs(appContext).mapNotNull { it.parentFile }
            else listOf(appContext.filesDir)
            val root = roots.firstOrNull { file.absolutePath.startsWith(it.absolutePath + java.io.File.separator) }
                ?: throw java.io.IOException("Recording storage is unavailable")
            deleteLocalRecordingFile(file, root)
        }
    }

    fun smbSettings(s: org.imdtv.iptvtv.data.settings.AppSettings): org.imdtv.iptvtv.recording.SmbSettings {
        val (host, share) = org.imdtv.iptvtv.recording.parseSmbHost(s.smbServer, s.smbShare)
        val server = if (':' in host.host) "[${host.host}]" else host.host
        return org.imdtv.iptvtv.recording.SmbSettings(
            server + (host.port?.let { ":$it" } ?: ""), share, s.smbFolder.trim(), s.smbUser.trim(), s.smbPassword)
    }
}

/** API 25: verify the medium and nearest existing parent before accepting an absent file. */
internal fun deleteLocalRecordingFile(file: java.io.File, storageRoot: java.io.File) {
    if (!storageRoot.isDirectory || storageRoot.list() == null)
        throw java.io.IOException("Recording storage is unavailable")
    val sidecar = java.io.File(file.parentFile, file.nameWithoutExtension + ".json")
    if (file.delete()) { sidecar.delete(); return }
    if (file.exists()) throw java.io.IOException("Could not delete recording file")
    val parent = generateSequence(file.parentFile) { it.parentFile }.firstOrNull { it.exists() }
    if (parent == null || !parent.isDirectory || parent.list() == null)
        throw java.io.IOException("Recording folder is unavailable")
    sidecar.delete()
}
