package org.imdtv.iptvtv.recording

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import org.imdtv.iptvtv.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.logos.shownLogo
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.dayDate
import org.imdtv.iptvtv.player.PlaybackOwner
import org.imdtv.iptvtv.player.PlaybackPurpose
import org.imdtv.iptvtv.player.PreviewSessionId
import org.imdtv.iptvtv.player.PreviewPermit
import java.text.SimpleDateFormat
import java.util.Locale
import java.text.Normalizer
import org.imdtv.iptvtv.data.db.EpisodeStatus
import org.imdtv.iptvtv.data.db.SeriesEpisodeHistoryEntity
import org.imdtv.iptvtv.data.db.SeriesRuleEntity
import org.imdtv.iptvtv.data.repo.GuideRepository

private val titleSpaces = Regex("[\\p{Z}\\s]+")
private val genericEpisodeSubtitles = setOf("episode", "folge", "staffel", "season", "part", "teil")

internal fun normalizeSeriesTitle(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFC).replace(titleSpaces, " ").trim().lowercase(Locale.ROOT)

private fun GuideProgramme.episodeKey(channelId: Long): String {
    val system = normalizeSeriesTitle(episodeSystem.orEmpty())
    val number = episodeNum.orEmpty().trim()
    val identifiable = when (system) {
        "xmltv_ns" -> number.split('.').getOrNull(1)?.substringBefore('/')?.trim()?.toIntOrNull() != null
        else -> number.any { it.isLetterOrDigit() }
    }
    if (system.isNotEmpty() && identifiable) return "num:${system.length}:$system:$number"
    val subtitle = normalizeSeriesTitle(subTitle.orEmpty())
    // A series title or an unnumbered placeholder cannot identify a repeated episode.
    return if (subtitle.isNotEmpty() && subtitle != normalizeSeriesTitle(title) && subtitle !in genericEpisodeSubtitles)
        "sub:$subtitle" else "air:$channelId|$start"
}

/**
 * Recording actions for the UI, the alarms and the player. The service does the recording; this decides whether a
 * recording may start (connection limit, decisions 8–10) and keeps the rows.
 */
class RecordingRepository(
    private val db: AppDatabase,
    private val settings: suspend () -> AppSettings,
    private val arm: (RecordingEntity) -> Unit,
    private val disarm: (Long) -> Unit,
    /** The login's stream limit, refreshed from the provider when it can be; null = unknown. */
    private val limitOf: suspend (providerId: Long) -> Int?,
    /** The last known limit, without a network call (the player guard runs on every play). */
    private val storedLimit: (providerId: Long) -> Int?,
    private val startService: (Long) -> Unit,
    private val stopService: (Long) -> Unit,
    private val stopPlayer: () -> Unit,
    /** The actual player owner, independent of the selected playlist. */
    private val playbackOwner: () -> PlaybackOwner?,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    /** Returns only once that session's provider connection has been released. */
    private val stopPreview: suspend (PreviewSessionId) -> Unit = {},
    private val sameDirectTsAlreadyActive: suspend (providerId: Long, channelId: Long) -> Boolean = { _, _ -> false },
    private val sharedCaptureOwners: (providerId: Long) -> Set<Long> = { emptySet() },
    private val sharedCaptureGroups: (providerId: Long) -> List<Set<Long>> = { emptyList() },
    private val writeSidecar: suspend (RecordingEntity) -> Unit = {},
    private val planningLock: Mutex = Mutex(),
) {
    // Only in-memory decisions under this lock. Provider/Room/player work always runs outside it.
    private val connectionLock = Any()
    private val previews = mutableMapOf<PreviewSessionId, PreviewPermit>()
    private val recordingIntents = mutableMapOf<Long, Int>()
    private val metadataLock = Mutex()

    suspend fun acquirePreview(providerId: Long, sessionId: PreviewSessionId): PreviewPermit? {
        val permit = synchronized(connectionLock) {
            if (recordingIntents.containsKey(providerId) || previews.isNotEmpty()) return null
            PreviewPermit(providerId, sessionId).also { previews[sessionId] = it }
        }
        var granted = false
        try {
            val limit = limitFor(providerId) ?: return null
            return synchronized(connectionLock) {
                if (!permit.isValid || previews[sessionId] !== permit || recordingIntents.containsKey(providerId) ||
                    gate(limit, runningOn(providerId).size + watchingOn(providerId), 0) != Gate.GO) null
                else permit.also { granted = true }
            }
        } finally {
            if (!granted) synchronized(connectionLock) {
                permit.isValid = false
                if (previews[sessionId] === permit) previews.remove(sessionId)
            }
        }
    }

    fun releasePreview(sessionId: PreviewSessionId) {
        synchronized(connectionLock) { previews.remove(sessionId)?.isValid = false }
    }

    private suspend fun <T> recordingPriority(providerId: Long, action: suspend () -> T): T {
        val revoked = synchronized(connectionLock) {
            recordingIntents[providerId] = (recordingIntents[providerId] ?: 0) + 1
            previews.values.filter { it.providerId == providerId }.onEach { it.isValid = false }
        }
        try {
            // Never open the recording connection before the main-thread stop has completed.
            revoked.forEach { stopPreview(it.sessionId); releasePreview(it.sessionId) }
            return action()
        } finally {
            synchronized(connectionLock) {
                val count = recordingIntents.getValue(providerId) - 1
                if (count == 0) recordingIntents.remove(providerId) else recordingIntents[providerId] = count
            }
        }
    }
    private val dao = db.recordingDao()
    private val series = db.seriesRuleDao()
    private val syncLock = Mutex()
    fun observeSeriesRules() = series.observe()

    val prompt = MutableStateFlow<Prompt?>(null)
    private var declined = false
    /** Recordings the service is running now, by id (set by the service). */
    val running = MutableStateFlow<Map<Long, RecordingEntity>>(emptyMap())
    /** "Keep recording" was picked: further plays are refused with a notice, not asked again, until recordings end. */

    fun observe(): Flow<List<RecordingEntity>> = dao.observeAll()

    /** (channelId, programmeStart) of programmes scheduled or recording: the guide's red dot and the menus' mark. */
    fun marks(): Flow<Set<Pair<Long, Long>>> = dao.observeAll().map { l ->
        l.filter { it.status == RecStatus.SCHEDULED || it.status == RecStatus.RECORDING }
            .mapNotNullTo(HashSet()) { r -> r.channelId?.let { c -> r.programmeStart?.let { c to it } } }
    }

    private fun row(ch: ChannelEntity, name: String, s: AppSettings, title: String, desc: String?, start: Long, end: Long, programmeStart: Long?) =
        RecordingEntity(providerId = ch.providerId, channelId = ch.id, channelName = name, channelLogo = shownLogo(ch, s.logoOrder),
            title = title, description = desc, scheduledStart = start, scheduledEnd = end, programmeStart = programmeStart)

    /** From now to the end of [current] (plus End late), or 4 hours without a guide. */
    suspend fun recordNow(ch: ChannelEntity, displayName: String, current: GuideProgramme?) {
        recordingPriority(ch.providerId) { recordNowInternal(ch, displayName, current) }
    }

    private suspend fun recordNowInternal(ch: ChannelEntity, displayName: String, current: GuideProgramme?) {
        val s = settings()
        val t = now()
        val r = row(ch, displayName, s, current?.title ?: "Live recording", current?.desc, t,
            current?.let { it.stop + s.endLateMin * MIN } ?: (t + NO_GUIDE_CAP), null)
        startNow(r, displayName)
    }

    suspend fun recordCatchUp(ch: ChannelEntity, displayName: String, p: GuideProgramme) {
        if (p.stop > now() || !settings().recordingOn) return
        recordingPriority(ch.providerId) {
            val r = row(ch, displayName, settings(), p.title, p.desc, p.start, p.stop, null).copy(actualStart = now())
            startNow(r, displayName)
        }
    }

    /** Survives dismissal of the recording menu or interruption prompt. */
    fun requestResumeDownload(id: Long) = scope.launch { resumeDownload(id) }

    suspend fun resumeDownload(id: Long) {
        val r = dao.get(id)?.takeIf { it.fromCatchUp && it.status == RecStatus.STOPPED && it.location != null && it.bytes > 0 } ?: return
        if (!settings().recordingOn || id in running.value) return
        recordingPriority(r.providerId) { startNow(r, r.channelName) }
    }

    private suspend fun startNow(r: RecordingEntity, displayName: String) {
        val others = runningOn(r.providerId)
        val w = watchingOn(r.providerId)
        suspend fun go() { val id = if (r.id == 0L) dao.insert(r) else r.id.also { dao.update(r.copy(statusReason = null)) }; if (started(r.copy(id = id))) prompt.value = Prompt.Notice("Recording ${r.title}", res = R.string.vod_rec_notice_recording, args = listOf(r.title)) }
        val (otherConnections, _) = uniqueCaptureCount(others, r.providerId)
        val sharingWithPlayer = w > 0 && sharedCaptureOwners(r.providerId).any { id -> others.any { it.id == id } }
        val sameStream = !r.fromCatchUp && r.channelId?.let { sameDirectTsAlreadyActive(r.providerId, it) } == true
        val decision = gateForSharedDirectStream(
            limit = if (sameStream) null else limitFor(r.providerId),
            inUse = otherConnections + w - (if (sharingWithPlayer) 1 else 0),
            canFree = if (sharingWithPlayer) 0 else w,
            sameSharedStream = sameStream,
        )
        when (decision) {
            Gate.GO -> go()
            Gate.ASK -> prompt.value = Prompt.RecordNowStopsWatching(displayName) { stopPlayer(); scope.launch { go() } }
            Gate.NO_FREE -> prompt.value = Prompt.Notice("No free connection: ${others.first().title} is recording", res = R.string.vod_rec_notice_no_free, args = listOf(others.first().title))
        }
    }

    suspend fun schedule(ch: ChannelEntity, displayName: String, p: GuideProgramme) = planningLock.withLock {
        val s = settings()
        if (s.recordingOn && plan(ch, displayName, p, s, null)) {
            prompt.value = Prompt.Notice("Scheduled ${p.title}", res = R.string.vod_rec_notice_scheduled,
                args = listOf(p.title, dayDate(p.start), clockTime(p.start)))
        }
    }

    private suspend fun plan(ch: ChannelEntity, name: String, p: GuideProgramme, s: AppSettings, rule: SeriesRuleEntity?): Boolean {
        val timer = db.withTransaction {
            if (rule != null && !series.isActive(rule.id)) return@withTransaction null
            val title = normalizeSeriesTitle(p.title)
            val key = p.episodeKey(ch.id)
            var history = series.episode(ch.providerId, title, key)
            if (history != null && history.status != EpisodeStatus.PLANNED) return@withTransaction null
            var old = history?.recordingId?.let { dao.get(it) }
            if (history != null && old == null) return@withTransaction null
            // Keep failed files, but allow a later airing of this episode to get a new timer.
            if (old != null && old.status in listOf(RecStatus.FAILED, RecStatus.STOPPED, RecStatus.MISSED) &&
                old.id !in running.value && old.programmeStart != p.start) {
                series.release(old.id)
                history = null
                old = null
            }
            val existing = series.airing(ch.providerId, ch.id, p.start)
            if (existing != null && existing != old?.id) {
                // Adopt the identity of an existing v31 timer, preserving its ownership.
                if (history == null) {
                    val row = dao.get(existing) ?: return@withTransaction null
                    val status = if (row.status == RecStatus.DONE && row.bytes > 0) EpisodeStatus.RECORDED else EpisodeStatus.PLANNED
                    series.remember(SeriesEpisodeHistoryEntity(ch.providerId, title, key, status, now(), existing))
                }
                return@withTransaction null
            }
            if (old != null && (rule == null || old.seriesRuleId == null || old.status != RecStatus.SCHEDULED ||
                    old.id in running.value || (old.programmeStart ?: 0) <= now())) return@withTransaction null
            val paddedStart = p.start - s.startEarlyMin * MIN
            val start = if (old?.programmeStart == p.start && old.scheduledStart <= now()) old.scheduledStart
                else maxOf(paddedStart, now())
            val new = row(ch, name, s, p.title, p.desc, start, p.stop + s.endLateMin * MIN, p.start)
                .copy(id = old?.id ?: 0, seriesRuleId = rule?.id, skipAsked = old?.skipAsked ?: false)
            val neighbours = dao.onChannel(ch.id, listOf(RecStatus.SCHEDULED, RecStatus.RECORDING)).filter { it.id != new.id }
            val (trimmed, changed) = trimBackToBack(new, neighbours)
            changed.forEach { dao.update(it) }
            val saved = if (old == null) trimmed.copy(id = dao.insert(trimmed))
                else trimmed.also { if (it != old) dao.update(it) }
            if (history == null) {
                series.remember(SeriesEpisodeHistoryEntity(ch.providerId, title, key, EpisodeStatus.PLANNED, now(), saved.id))
            }
            saved
        } ?: return false
        arm(timer)
        return true
    }

    suspend fun addSeriesRule(ch: ChannelEntity, title: String, programme: GuideProgramme? = null) {
        val normalized = normalizeSeriesTitle(title)
        if (normalized.isEmpty() || !settings().recordingOn) return
        series.add(SeriesRuleEntity(providerId = ch.providerId, scope = "CHANNEL", channelId = ch.id,
            scopeKey = "CHANNEL:${ch.id}", title = title, normalizedTitle = normalized, createdAt = now()))
        if (programme != null && now() in programme.start until programme.stop) {
            runCatching {
                planningLock.withLock {
                    val s = settings()
                    val rule = series.active(ch.providerId).firstOrNull {
                        it.channelId == ch.id && it.normalizedTitle == normalized
                    }
                    val active = dao.onChannel(ch.id, listOf(RecStatus.SCHEDULED, RecStatus.RECORDING))
                    if (s.recordingOn && rule != null && now() in programme.start until programme.stop &&
                        active.none { it.programmeStart == programme.start || it.status == RecStatus.RECORDING })
                        plan(ch, ch.customName ?: ch.name, programme, s, rule)
                }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w("IptvRecord", "status=series_current_plan_failed")
            }
        }
        syncSeries(ch.providerId)
    }

    private data class Candidate(val ch: ChannelEntity, val programme: GuideProgramme, val rule: SeriesRuleEntity)

    suspend fun syncSeries(provider: Long) = withContext(Dispatchers.IO) {
        syncLock.withLock {
            val s = settings()
            if (!s.recordingOn) return@withLock
            val rules = series.active(provider)
            if (rules.isEmpty()) return@withLock
            val byChannel = rules.groupBy { it.channelId }
            val guide = GuideRepository(db)
            val from = now()
            val earliest = mutableMapOf<Pair<String, String>, Candidate>()
            for (ids in byChannel.keys.filterNotNull().chunked(16)) {
                val channels = db.channelDao().byIds(ids)
                val programmes = guide.programmes(provider, channels, from, Long.MAX_VALUE / 2, s.epgTimeOffsetMinutes, s.epgTimeOffsetSeconds)
                for (ch in channels) {
                    val titles = byChannel[ch.id].orEmpty().associateBy { it.normalizedTitle }
                    for (p in programmes[ch.id].orEmpty()) {
                        if (p.start <= from || p.stop <= p.start) continue
                        val rule = titles[normalizeSeriesTitle(p.title)] ?: continue
                        val key = rule.normalizedTitle to p.episodeKey(ch.id)
                        val other = earliest[key]
                        if (other == null || p.start < other.programme.start ||
                            (p.start == other.programme.start && ch.id < other.ch.id)) earliest[key] = Candidate(ch, p, rule)
                    }
                }
            }
            for ((ch, p, rule) in earliest.values.sortedWith(compareBy({ it.programme.start }, { it.ch.id }))) {
                runCatching {
                    planningLock.withLock {
                        if (p.start > now() && settings().recordingOn) plan(ch, ch.customName ?: ch.name, p, s, rule)
                    }
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    android.util.Log.w("IptvRecord", "channel=${ch.id} status=series_plan_failed")
                }
            }
        }
    }

    fun requestDeleteRule(id: Long) = scope.launch {
        planningLock.withLock {
            val ids = db.withTransaction {
                val pending = series.pending(id).filterNot { it.id in running.value }
                for (r in pending) {
                    series.release(r.id)
                    dao.delete(r.id)
                }
                series.delete(id)
                pending.map { it.id }
            }
            ids.forEach(disarm)
        }
    }

    suspend fun cancel(id: Long) = planningLock.withLock { removePending(id, userCancelled = true) }

    private suspend fun removePending(id: Long, userCancelled: Boolean) {
        val removed = db.withTransaction {
            val r = dao.get(id) ?: return@withTransaction false
            if (r.status != RecStatus.SCHEDULED || id in running.value) return@withTransaction false
            if (userCancelled && r.seriesRuleId != null) series.mark(id, EpisodeStatus.CANCELLED, now())
            else series.release(id)
            dao.delete(id)
            true
        }
        if (removed) disarm(id)
    }

    /** Survives dismissal of the recording menu, just like requestDelete. */
    fun requestCancel(id: Long) = scope.launch { cancel(id) }

    /** A running recording: the service stops it and keeps what was saved. */
    fun stop(id: Long) = stopService(id)

    /** Launch in the application scope so dismissing the menu cannot cancel deletion. */
    fun requestDelete(id: Long, deleteFile: suspend (RecordingEntity) -> Unit) =
        scope.launch { delete(id, deleteFile) }

    /** Commit the visible deletion before touching potentially unavailable recording storage. */
    suspend fun delete(id: Long, deleteFile: suspend (RecordingEntity) -> Unit) {
        var title = "recording"
        try {
            val r = dao.get(id) ?: return
            title = r.title
            if (r.status == RecStatus.SCHEDULED) return cancel(id)
            val location = r.location.orEmpty()
            dao.markDeletedAndRemove(id, location, now())
            if (location.isNotBlank()) withContext(Dispatchers.IO) {
                cleanupDeleted(location) { deleteFile(r) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            prompt.value = Prompt.Notice("Could not delete $title: ${e.message ?: "database error"}")
        }
    }

    /** Storage failure leaves the durable cleanup request intact, without restoring the row. */
    private suspend fun cleanupDeleted(location: String, remove: suspend () -> Unit) {
        runCatching {
            remove()
            if (!location.startsWith("smb://")) {
                val file = java.io.File(location)
                val sidecar = java.io.File(file.parentFile, file.nameWithoutExtension + ".json")
                // Local deletion helpers can ignore a failed sidecar delete; keep that cleanup pending.
                if (file.exists() || sidecar.exists()) throw java.io.IOException("Recording cleanup is incomplete")
            }
            dao.markCleaned(location)
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            android.util.Log.w(TAG, "recording cleanup deferred: $it")
        }
    }

    private fun retryPendingCleanup(stores: List<RecordingStore>) = scope.launch(Dispatchers.IO) {
        try {
            for (deleted in dao.pendingCleanup()) {
                val location = deleted.location
                if (location.startsWith("smb://")) {
                    val store = stores.firstOrNull { it.kind == RecStorage.SMB } ?: continue
                    cleanupDeleted(location) { store.delete(location) }
                } else {
                    val file = java.io.File(location)
                    val parent = file.parentFile ?: continue
                    // An absent/unmounted drive must remain pending, even if the TS is already gone.
                    cleanupDeleted(location) { org.imdtv.iptvtv.deleteLocalRecordingFile(file, parent) }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "couldn't load pending recording cleanup: $e")
        }
    }

    suspend fun saveProgress(id: Long, positionMs: Long, durationMs: Long) = metadataLock.withLock {
        val row = dao.get(id) ?: return
        val watched = row.watched || durationMs > 0 && durationMs - positionMs.coerceAtLeast(0) < WATCHED_REMAINING_MS
        val position = if (watched) 0 else positionMs.coerceAtLeast(0)
        dao.setProgress(id, position, watched)
        persistSidecar(row.copy(positionMs = position, watched = watched))
    }

    suspend fun setWatched(id: Long, watched: Boolean) = metadataLock.withLock {
        val row = dao.get(id) ?: return
        dao.setWatched(id, watched)
        persistSidecar(row.copy(watched = watched, positionMs = if (watched) 0 else row.positionMs))
    }

    fun requestSetWatched(id: Long, watched: Boolean) = scope.launch { setWatched(id, watched) }

    suspend fun refreshCatalog(stores: List<RecordingStore>) {
        // Finish cleanup before scanning so it cannot delete a newly restored recording.
        retryPendingCleanup(stores).join()
        val seen = HashSet<String>()
        stores.forEach { store ->
            val scanStarted = now()
            val files = try { store.listRecordings() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w(TAG, "couldn't scan ${store.kind.label()} recordings: $e")
                return@forEach
            }
            val sidecars = try { store.readSidecars(files) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w(TAG, "couldn't read ${store.kind.label()} sidecars: $e")
                emptyMap()
            }
            for (file in files) {
                if (!seen.add(file.location)) continue
                db.withTransaction {
                    // Only restore an SMB file after failed cleanup, never a stale scan racing a new deletion.
                    val deleted = dao.deletedAtLocation(file.location)
                    if (deleted != null) {
                        if (store.kind != RecStorage.SMB || deleted.cleaned || deleted.deletedAt >= scanStarted)
                            return@withTransaction
                        db.openHelper.writableDatabase.execSQL(
                            "DELETE FROM deleted_recording WHERE location = ?", arrayOf<Any>(file.location))
                    }
                    val old = dao.atLocation(file.location)
                    val sidecar = sidecars[file.location]
                    val base = old ?: file.toBaseRecording(store.kind)
                    val merged = if (sidecar == null) base.copy(
                        location = file.location, storage = old?.storage ?: store.kind,
                        bytes = file.bytes.takeIf { it > 0 } ?: base.bytes,
                    ) else base.copy(
                        channelName = sidecar.channelName, title = sidecar.title, description = sidecar.description,
                        scheduledStart = sidecar.scheduledStart, scheduledEnd = sidecar.scheduledEnd,
                        actualStart = sidecar.actualStart ?: old?.actualStart,
                        actualEnd = sidecar.actualEnd ?: old?.actualEnd, status = sidecar.status,
                        location = file.location, storage = old?.storage ?: store.kind,
                        bytes = sidecar.bytes.takeIf { it > 0 } ?: old?.bytes ?: 0,
                        positionMs = sidecar.positionMs, watched = sidecar.watched,
                    )
                    if (old == null) dao.insert(merged)
                    else if (merged != old) dao.update(merged)
                }
            }
        }
    }

    private suspend fun persistSidecar(row: RecordingEntity) {
        if (row.location == null) return
        try { writeSidecar(row) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w(TAG, "couldn't update recording sidecar: $e")
        }
    }

    private fun RecordingFile.toBaseRecording(storage: RecStorage): RecordingEntity {
        val stem = name.substringBeforeLast('.', name)
        val stamped = Regex("^(.*) - (\\d{4}-\\d{2}-\\d{2} \\d{4})(?: \\(\\d+\\))?$").matchEntire(stem)
        val start = stamped?.groupValues?.get(2)?.let { stamp ->
            runCatching {
                SimpleDateFormat("yyyy-MM-dd HHmm", Locale.ROOT).apply { isLenient = false }.parse(stamp)?.time
            }.getOrNull()
        }
        val named = stamped?.groupValues?.get(1) ?: stem
        val split = named.indexOf(" - ")
        val channel = if (split > 0) named.substring(0, split) else "Unknown channel"
        val title = if (split > 0) named.substring(split + 3) else named
        return RecordingEntity(
            providerId = 0, channelId = null, channelName = channel, channelLogo = null,
            title = title.ifBlank { stem }, description = null,
            scheduledStart = start ?: modified, scheduledEnd = modified, programmeStart = null,
            actualStart = start, actualEnd = modified, status = RecStatus.DONE,
            storage = storage, location = location, bytes = bytes,
        )
    }

    // Connection limits are per login, so only recordings and the player on the same playlist count.
    private fun runningOn(providerId: Long) = running.value.values.filter { it.providerId == providerId }
    private fun watchingOn(providerId: Long): Int {
        val owner = playbackOwner() ?: return 0
        return if (owner.providerId == providerId && owner.purpose == PlaybackPurpose.NORMAL) 1 else 0
    }

    /** The provider's limit, or the last known one when it doesn't answer in time (an alarm must start promptly). */
    private suspend fun limitFor(providerId: Long) = withTimeoutOrNull(LIMIT_WAIT) { limitOf(providerId) } ?: storedLimit(providerId)

    private suspend fun inUseFor(r: RecordingEntity): Pair<Int, Int> {
        // A back-to-back recording on the same channel hands its connection over at this start.
        val others = runningOn(r.providerId).filter { (it.channelId != r.channelId || it.fromCatchUp) && it.id != r.id }
        val (otherConnections, _) = uniqueCaptureCount(others, r.providerId)
        val w = watchingOn(r.providerId)
        val sharingWithPlayer = w > 0 && sharedCaptureOwners(r.providerId).any { id -> others.any { it.id == id } }
        return (otherConnections + w - (if (sharingWithPlayer) 1 else 0)) to (if (sharingWithPlayer) 0 else w)
    }

    private fun uniqueCaptureCount(records: List<RecordingEntity>, providerId: Long): Pair<Int, List<Set<Long>>> {
        val recordIds = records.mapTo(HashSet()) { it.id }
        val groups = sharedCaptureGroups(providerId).map { it intersect recordIds }.filter { it.isNotEmpty() }
        val duplicates = groups.sumOf { (it.size - 1).coerceAtLeast(0) }
        return records.size - duplicates to groups
    }

    /** One minute before a scheduled start (decision 8). */
    suspend fun onWarn(id: Long) {
        val r = dao.get(id)?.takeIf { it.status == RecStatus.SCHEDULED } ?: return
        if (!settings().recordingOn) return
        if (r.channelId?.let { sameDirectTsAlreadyActive(r.providerId, it) } == true) return
        val (inUse, canFree) = inUseFor(r)
        if (gate(limitFor(r.providerId), inUse, canFree) == Gate.ASK) prompt.value = Prompt.StartsSoon(id, r.title, r.channelName, r.scheduledStart)
    }

    fun keepWatching(id: Long) {
        scope.launch { dao.get(id)?.let { dao.update(it.copy(skipAsked = true)) } }
        if ((prompt.value as? Prompt.StartsSoon)?.id == id) prompt.value = null
    }

    /** A scheduled start: record, skip or fail, by the answer at the warning and the connection limit. */
    suspend fun onStart(id: Long) {
        // Rearm also hands off before provider/Room work, just like an alarm broadcast.
        try { startService(id) } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            android.util.Log.e(TAG, "id=$id status=foreground_service_start_failed")
            dao.get(id)?.let { dao.update(it.copy(status = RecStatus.FAILED,
                statusReason = "Failed \u2014 the recording couldn't start")) }
        }
    }

    /** The foreground service supplies its own reservation callback, avoiding a second service start. */
    internal suspend fun prepareStart(id: Long, accept: suspend (RecordingEntity) -> Boolean) {
        val r = dao.get(id) ?: return
        recordingPriority(r.providerId) { planningLock.withLock { onStartInternal(id, accept) } }
    }

    private suspend fun onStartInternal(id: Long, accept: suspend (RecordingEntity) -> Boolean) {
        if (id in running.value || !settings().recordingOn) return // the alarm and the app's start-up re-arm can both start it
        val r = dao.get(id)?.takeIf { it.status == RecStatus.SCHEDULED || it.status == RecStatus.RECORDING } ?: return
        if (r.status == RecStatus.SCHEDULED && r.scheduledStart > now()) { arm(r); return }
        if (r.scheduledEnd <= now()) {
            android.util.Log.i(TAG, "id=$id status=expired_before_start")
            dao.update(r.copy(status = RecStatus.MISSED, statusReason = "Missed \u2014 programme already ended"))
            return
        }
        if (r.status == RecStatus.RECORDING) { accept(r); return }
        if ((prompt.value as? Prompt.StartsSoon)?.id == id) prompt.value = null
        fun end(status: RecStatus, reason: String) = scope.launch { dao.update(r.copy(status = status, statusReason = reason)) }
        if (r.skipAsked) { dao.update(r.copy(status = RecStatus.SKIPPED, statusReason = "Skipped — you were watching")); return }
        if (r.channelId == null || db.channelDao().get(r.channelId) == null) {
            dao.update(r.copy(status = RecStatus.FAILED, statusReason = "Channel no longer in the playlist")); return
        }
        val sameStream = r.channelId?.let { sameDirectTsAlreadyActive(r.providerId, it) } == true
        val (inUse, canFree) = inUseFor(r)
        when (gateForSharedDirectStream(
            limit = if (sameStream) null else limitFor(r.providerId),
            inUse = inUse,
            canFree = canFree,
            sameSharedStream = sameStream,
        )) {
            Gate.NO_FREE -> { dao.update(r.copy(status = RecStatus.FAILED, statusReason = "No free connection")); return }
            Gate.ASK -> { stopPlayer(); prompt.value = Prompt.Notice("Recording ${r.title} — watching stopped", leavePlayer = true, res = R.string.vod_rec_notice_watching_stopped, args = listOf(r.title)) }
            Gate.GO -> Unit
        }
        running.value.values.filter { !it.fromCatchUp && it.channelId == r.channelId && it.id != r.id }.forEach { stopService(it.id) }
        accept(r)
    }

    /** Counted as running at once, so a second start in the same moment sees the connection taken. False = it couldn't start. */
    private suspend fun started(r: RecordingEntity): Boolean {
        return recordingPriority(r.providerId) { startReserved(r) }
    }

    private suspend fun startReserved(r: RecordingEntity): Boolean {
        running.update { it + (r.id to r.copy(status = RecStatus.RECORDING, actualStart = now())) }
        return try { startService(r.id); true } catch (e: Exception) { // e.g. Android refusing a foreground service start
            running.update { it - r.id }
            dao.update(r.copy(status = RecStatus.FAILED, statusReason = "Failed — the recording couldn't start"))
            false
        }
    }

    /** The player's guard (decision 9): true = don't start this stream now. */
    fun blocksWatching(providerId: Long?, retry: () -> Unit): Boolean {
        if (running.value.isEmpty()) declined = false
        val provider = providerId ?: return false
        val rec = runningOn(provider)
        if (rec.isEmpty()) return false
        val (inUse, groups) = uniqueCaptureCount(rec, provider)
        if (gate(storedLimit(provider), inUse, rec.size) == Gate.GO) return false
        val newest = rec.maxBy { it.actualStart ?: it.scheduledStart }
        val releaseIds = groups.firstOrNull { newest.id in it } ?: setOf(newest.id)
        prompt.value = if (declined) Prompt.Notice("Recording ${newest.title} is using your only connection", res = R.string.vod_rec_notice_only_connection, args = listOf(newest.title))
            else Prompt.StopRecordingToWatch(newest.title) {
                releaseIds.forEach(::stop)
                // Retry once the recording has let go of the connection (or after a while, if it hangs).
                scope.launch { withTimeoutOrNull(RELEASE_WAIT) { running.first { rows -> releaseIds.none { it in rows } } }; retry() }
            }
        return true
    }

    fun livePlaybackFailed(providerId: Long?, retry: () -> Unit): Boolean {
        val rec = providerId?.let(::runningOn).orEmpty()
        if (!liveRecordingConflict(rec.isNotEmpty(), true, true)) return false
        val ids = rec.map { it.id }.toSet()
        prompt.value = Prompt.LiveConflict(rec.first().title) {
            ids.forEach(::stop)
            scope.launch {
                val released = withTimeoutOrNull(RELEASE_WAIT) { running.first { rows -> ids.none { it in rows } }; true } == true
                if (released) retry()
                else prompt.value = Prompt.Notice("", res = R.string.rec_live_release_failed)
            }
        }
        return true
    }

    fun keepRecording() { declined = true; prompt.value = null }

    /** Recording switched off: scheduled ones are forgotten, running ones stop and keep what they saved. */
    suspend fun turnOff() {
        planningLock.withLock {
            dao.withStatus(RecStatus.SCHEDULED).forEach { removePending(it.id, userCancelled = false) }
        }
        running.value.keys.forEach(stopService)
    }

    private companion object {
        const val WATCHED_REMAINING_MS = 30_000L
        const val TAG = "RecordingRepo"
        const val MIN = 60_000L
        const val NO_GUIDE_CAP = 4 * 60 * MIN
        const val LIMIT_WAIT = 3_000L
        const val RELEASE_WAIT = 5_000L
    }
}
