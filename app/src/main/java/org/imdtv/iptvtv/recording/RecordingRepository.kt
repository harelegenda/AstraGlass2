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
        val others = runningOn(ch.providerId)
        val w = watchingOn(ch.providerId)
        suspend fun go() { val id = dao.insert(r); if (started(r.copy(id = id))) prompt.value = Prompt.Notice("Recording ${r.title}", res = R.string.vod_rec_notice_recording, args = listOf(r.title)) }
        val (otherConnections, _) = uniqueCaptureCount(others, ch.providerId)
        val sharingWithPlayer = w > 0 && sharedCaptureOwners(ch.providerId).any { id -> others.any { it.id == id } }
        val sameStream = sameDirectTsAlreadyActive(ch.providerId, ch.id)
        val decision = gateForSharedDirectStream(
            limit = if (sameStream) null else limitFor(ch.providerId),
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

    suspend fun schedule(ch: ChannelEntity, displayName: String, p: GuideProgramme) {
        val s = settings()
        val new = row(ch, displayName, s, p.title, p.desc, maxOf(p.start - s.startEarlyMin * MIN, now()), p.stop + s.endLateMin * MIN, p.start)
        val (r, changed) = trimBackToBack(new, dao.onChannel(ch.id, listOf(RecStatus.SCHEDULED, RecStatus.RECORDING)))
        changed.forEach { dao.update(it) }
        arm(r.copy(id = dao.insert(r)))
        prompt.value = Prompt.Notice("Scheduled ${p.title}, ${dayDate(p.start)} ${clockTime(p.start)}", res = R.string.vod_rec_notice_scheduled, args = listOf(p.title, dayDate(p.start), clockTime(p.start)))
    }

    /** A scheduled recording: forgotten (row and alarms). */
    suspend fun cancel(id: Long) { disarm(id); dao.delete(id) }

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
        retryPendingCleanup(stores)
        val seen = HashSet<String>()
        stores.forEach { store ->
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
                    // Check at adoption, serialized with markDeletedAndRemove, never just a scan snapshot.
                    if (dao.deletedAtLocation(file.location) != null) return@withTransaction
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
        val others = runningOn(r.providerId).filter { it.channelId != r.channelId && it.id != r.id }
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
        recordingPriority(r.providerId) { onStartInternal(id, accept) }
    }

    private suspend fun onStartInternal(id: Long, accept: suspend (RecordingEntity) -> Boolean) {
        if (id in running.value) return // the alarm and the app's start-up re-arm can both start it
        val r = dao.get(id)?.takeIf { it.status == RecStatus.SCHEDULED || it.status == RecStatus.RECORDING } ?: return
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
        running.value.values.filter { it.channelId == r.channelId && it.id != r.id }.forEach { stopService(it.id) }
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
        dao.withStatus(RecStatus.SCHEDULED).forEach { cancel(it.id) }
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
