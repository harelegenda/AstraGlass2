package org.imdtv.iptvtv.recording

import android.app.Notification
import android.app.Service
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.R

/** Runs the recordings (one job each) in the foreground, with the box kept awake if the setting says so. */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<Long, Job>() // main thread only
    private val explicitStops = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    @Volatile private var destroying = false
    private var latestStartId = 0 // main thread only
    private var recovery: Job? = null
    private var spoolCleanup: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val container get() = (application as IptvApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        PvrDiagnostics.init(filesDir, getExternalFilesDir(null))
        PvrDiagnostics.event("phase=service_start")
        notify(emptyList()) // Foreground before container initialization, Room or network I/O.
        holdLocks(true)
        latestStartId = startId
        val id = intent?.getLongExtra(EXTRA_ID, -1L) ?: -1L
        Log.i("IptvRecord", "id=$id status=service_started")
        when (intent?.action) {
            null, ACTION_RECOVER -> recover()
            ACTION_SCHEDULED -> if (id >= 0 && id !in jobs) start(id, scheduled = true)
            ACTION_START -> if (id >= 0 && id !in jobs) start(id, scheduled = id !in container.recordings.running.value)
            ACTION_STOP -> { explicitStops += id; jobs[id]?.cancel() }
        }
        if (jobs.isEmpty()) finishIfIdle()
        return START_STICKY
    }

    private fun start(id: Long, scheduled: Boolean = false) {
        val repo = container.recordings
        val cleanup = ensureSpoolCleanup()
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                if (scheduled) {
                    var accepted = false
                    repo.prepareStart(id) { row ->
                        repo.running.update { it + (id to row) }
                        accepted = true
                        true
                    }
                    if (!accepted) {
                        Log.i("IptvRecord", "id=$id status=start_not_eligible")
                        return@launch
                    }
                }
                val initial = container.db.recordingDao().get(id) ?: return@launch
                if (!initial.fromCatchUp && initial.scheduledEnd <= System.currentTimeMillis()) {
                    Log.i("IptvRecord", "id=$id status=expired_before_start")
                    container.db.recordingDao().update(initial.copy(status = RecStatus.MISSED,
                        statusReason = "Missed \u2014 programme already ended"))
                    return@launch
                }
                cleanup.join()
                val s = container.settings.settings.first()
                val store = container.recordingStore(if (initial.fromCatchUp && initial.location != null)
                    s.copy(recordTo = initial.storage ?: s.recordTo) else s)
                if (store == null) {
                    container.db.recordingDao().get(id)?.let {
                        container.db.recordingDao().update(it.copy(status = RecStatus.FAILED, statusReason = "Failed \u2014 no USB drive found"))
                    }
                    Log.e("IptvRecord", "id=$id status=storage_unavailable")
                    repo.prompt.value = Prompt.Notice(getString(R.string.vod_rec_notice_no_usb))
                    return@launch
                }
                container.db.recordingDao().get(id)?.let { r ->
                    repo.running.update { it + (id to r) }
                    if (!r.fromCatchUp && store !is SmbStore && r.status == RecStatus.RECORDING && r.location != null)
                        prepareRecordingPart(id, container.db, System.currentTimeMillis())
                }
                withContext(Dispatchers.Main) { notify(repo.running.value.values.map { it.title }) }
                var retries = 0
                var retryDeadline = SystemClock.elapsedRealtime() + 60_000L
                while (true) {
                    var retryCategory = RetryCategory.NEVER
                    val capture = StreamCapture(container.http, sharedTsIngest = container.sharedTsIngest).apply {
                        pvrSpoolManager = container.pvrSpoolManager
                    }
                    val status = runRecording(id, container.db, store, capture,
                        otherStreams = { repo.running.value.size > 1 || container.isWatching() },
                        resolve = container.stalkerLinks::resolve, onRetryCategory = { retryCategory = it },
                        catchUp = container::catchUpLinks,
                        preparationTimeoutMs = (retryDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                    val row = container.db.recordingDao().get(id) ?: break
                    // A later stream outage gets its own bounded recovery window.
                    if (row.bytes > 0) retryDeadline = SystemClock.elapsedRealtime() + 60_000L
                    val remaining = minOf(retryDeadline - SystemClock.elapsedRealtime(),
                        row.scheduledEnd - System.currentTimeMillis())
                    if (remaining > 0 && retryRecording(retryCategory)) {
                        Log.w("IptvRecord", "id=$id status=network_or_link_retry")
                        // Persist recovery intent before waiting so a killed process can resume it too.
                        container.db.recordingDao().update(row.copy(status = RecStatus.RECORDING))
                        kotlinx.coroutines.delay(minOf(remaining, 1_000L shl retries.coerceAtMost(3)))
                        retries++
                        if (SystemClock.elapsedRealtime() < retryDeadline && System.currentTimeMillis() < row.scheduledEnd) {
                            if (store !is SmbStore) prepareRecordingPart(id, container.db, System.currentTimeMillis())
                            continue
                        }
                        container.db.recordingDao().get(id)?.let {
                            container.db.recordingDao().update(it.copy(status = row.status, statusReason = row.statusReason,
                                actualEnd = row.actualEnd))
                        }
                    }
                    if (retryRecording(retryCategory))
                        Log.e("IptvRecord", "id=$id status=network_retry_window_exhausted")
                    Log.i("IptvRecord", "id=$id status=${status.name} category=${retryCategory.name}")
                    if (row.fromCatchUp && status == RecStatus.STOPPED && row.bytes > 0 &&
                        row.statusReason?.startsWith("Stopped — stream lost") == true)
                        repo.prompt.value = Prompt.ResumeDownload(id, row.title)
                    else if (status == RecStatus.FAILED || row.statusReason != null && status == RecStatus.STOPPED)
                        repo.prompt.value = Prompt.Notice(getString(R.string.vod_rec_notice_title_reason, row.title,
                            row.statusReason?.let { recordingReason(this@RecordingService, it) }.orEmpty()))
                    break
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    container.db.recordingDao().get(id)?.let { row ->
                        if (id in explicitStops) container.db.recordingDao().update(row.copy(status = RecStatus.STOPPED))
                        else if (destroying && row.scheduledEnd > System.currentTimeMillis())
                            container.db.recordingDao().update(row.copy(status = RecStatus.RECORDING))
                    }
                }
                throw e
            }
            catch (e: Exception) {
                Log.e("IptvRecord", "id=$id status=start_or_storage_failed")
                container.db.recordingDao().get(id)?.let {
                    container.db.recordingDao().update(it.copy(status = RecStatus.FAILED, statusReason = "Failed \u2014 recording start or storage error"))
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    repo.running.update { it - id }
                    jobs.remove(id)
                    explicitStops.remove(id)
                    finishIfIdle()
                    if (jobs.isNotEmpty()) notify(repo.running.value.values.map { it.title })
                }
            }
        }
        jobs[id] = job
        job.start()
    }

    private fun recover() {
        if (recovery?.isActive == true) return
        val cleanup = ensureSpoolCleanup()
        recovery = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                cleanup.join()
                container.recordingScheduler.rearm { container.recordings.running.value.keys }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                Log.e("IptvRecord", "status=rearm_failed")
            }
            finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { recovery = null; finishIfIdle() } }
        }.also { it.start() }
    }

    private fun ensureSpoolCleanup(): Job {
        spoolCleanup?.let { return it }
        return scope.launch {
            try {
                container.pvrSpoolManager.cleanupOrphans()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                Log.e("IptvRecord", "status=spool_cleanup_failed")
            }
        }.also { spoolCleanup = it }
    }

    private fun finishIfIdle() {
        if (jobs.isNotEmpty() || recovery != null) return
        // A rearm may already have queued another start that has not reached onStartCommand.
        if (!stopSelfResult(latestStartId)) return
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun holdLocks(keepAwake: Boolean) {
        if (!keepAwake || wake != null) return
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "imdtv:recording").apply { acquire() }
        @Suppress("DEPRECATION")
        val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = runCatching { applicationContext.getSystemService(WifiManager::class.java).createWifiLock(mode, "imdtv:recording").apply { acquire() } }
            .onFailure { Log.w("IptvRecord", "status=wifi_lock_unavailable") }.getOrNull()
        PvrDiagnostics.event("phase=locks wake=${wake?.isHeld} wifi=${wifi?.isHeld}")
    }

    private fun releaseLocks() {
        PvrDiagnostics.event("phase=locks_release wake=${wake?.isHeld} wifi=${wifi?.isHeld}")
        wake?.let { if (it.isHeld) it.release() }; wake = null
        wifi?.let { if (it.isHeld) it.release() }; wifi = null
    }

    private fun notify(titles: List<String>) {
        val text = when (titles.size) {
            0 -> getString(R.string.vod_rec_notification_starting)
            1 -> getString(R.string.vod_rec_notification_one, titles[0])
            else -> resources.getQuantityString(R.plurals.vod_rec_notification_many, titles.size, titles.size)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.vod_rec_notification_starting), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val n = builder.setSmallIcon(R.drawable.ic_tab_recordings).setContentTitle(text).setOngoing(true).build()
        startForeground(1, n)
    }

    override fun onDestroy() {
        destroying = true
        releaseLocks()
        scope.cancel() // Preserve recovery intent unless the user explicitly stopped the recording.
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "recordings"
        private const val ACTION_SCHEDULED = "com.astraglass2.iptv.recording.SCHEDULED"
        private const val ACTION_RECOVER = "com.astraglass2.iptv.recording.RECOVER"
        private const val ACTION_START = "com.astraglass2.iptv.recording.RUN"
        private const val ACTION_STOP = "com.astraglass2.iptv.recording.STOP"
        private const val EXTRA_ID = "id"

        internal fun scheduledIntent(context: Context, id: Long) =
            Intent(context, RecordingService::class.java).setAction(ACTION_SCHEDULED).putExtra(EXTRA_ID, id)

        fun start(context: Context, id: Long) = Intent(context, RecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_ID, id).let {
            ContextCompat.startForegroundService(context, it)
        }

        fun stop(context: Context, id: Long) = context.startService(
            Intent(context, RecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, id))
    }
}
