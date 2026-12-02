package org.imdtv.iptvtv.recording

import android.app.Notification
import android.app.Service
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
    private var recovery: Job? = null
    private var spoolCleanup: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val container get() = (application as IptvApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        holdLocks(true) // Before DataStore, Room, link resolution or network I/O.
        notify(container.recordings.running.value.values.map { it.title })
        val id = intent?.getLongExtra(EXTRA_ID, -1L) ?: -1L
        when (intent?.action) {
            null, ACTION_RECOVER -> recover()
            ACTION_START -> if (id >= 0 && id !in jobs) start(id)
            ACTION_STOP -> { explicitStops += id; jobs[id]?.cancel() }
        }
        if (jobs.isEmpty()) finishIfIdle()
        return START_STICKY
    }

    private fun start(id: Long) {
        val repo = container.recordings
        val cleanup = ensureSpoolCleanup()
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                cleanup.join()
                val s = container.settings.settings.first()
                val store = container.recordingStore(s)
                if (store == null) {
                    container.db.recordingDao().get(id)?.let {
                        container.db.recordingDao().update(it.copy(status = RecStatus.FAILED, statusReason = "Failed \u2014 no USB drive found"))
                    }
                    repo.prompt.value = Prompt.Notice(getString(R.string.vod_rec_notice_no_usb))
                    return@launch
                }
                container.db.recordingDao().get(id)?.let { r ->
                    repo.running.update { it + (id to r) }
                    if (r.status == RecStatus.RECORDING && r.location != null) prepareRecordingPart(id, container.db, System.currentTimeMillis())
                }
                withContext(Dispatchers.Main) { notify(repo.running.value.values.map { it.title }) }
                var retries = 0
                while (true) {
                    var retryCategory = RetryCategory.NEVER
                    val capture = StreamCapture(container.http, sharedTsIngest = container.sharedTsIngest).apply {
                        pvrSpoolManager = container.pvrSpoolManager
                    }
                    val status = runRecording(id, container.db, store, capture,
                        otherStreams = { repo.running.value.size > 1 || container.isWatching() },
                        resolve = container.stalkerLinks::resolve, onRetryCategory = { retryCategory = it })
                    val row = container.db.recordingDao().get(id) ?: break
                    if (retries < 3 && row.scheduledEnd > System.currentTimeMillis() && retryRecording(retryCategory)) {
                        // Persist recovery intent before waiting so a killed process can resume it too.
                        container.db.recordingDao().update(row.copy(status = RecStatus.RECORDING))
                        kotlinx.coroutines.delay(1_000L shl retries++)
                        prepareRecordingPart(id, container.db, System.currentTimeMillis())
                        continue
                    }
                    if (status == RecStatus.FAILED || row.statusReason != null && status == RecStatus.STOPPED)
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
                Log.e("IptvRecord", "recording failed", e)
                container.db.recordingDao().get(id)?.let {
                    container.db.recordingDao().update(it.copy(status = RecStatus.FAILED, statusReason = "Failed \u2014 ${e.message}"))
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
            }
            finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { recovery = null; finishIfIdle() } }
        }.also { it.start() }
    }

    private fun ensureSpoolCleanup(): Job {
        spoolCleanup?.let { return it }
        return scope.launch {
            try {
                container.pvrSpoolManager.cleanupOrphans()
            } catch (e: Exception) {
                Log.e("IptvRecord", "could not clean orphaned PVR spool files", e)
            }
        }.also { spoolCleanup = it }
    }

    private fun finishIfIdle() {
        if (jobs.isNotEmpty() || recovery != null) return
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun holdLocks(keepAwake: Boolean) {
        if (!keepAwake || wake != null) return
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "imdtv:recording").apply { acquire() }
        @Suppress("DEPRECATION")
        val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = runCatching { applicationContext.getSystemService(WifiManager::class.java).createWifiLock(mode, "imdtv:recording").apply { acquire() } }
            .onFailure { Log.w("IptvRecord", "no Wi-Fi lock: $it") }.getOrNull()
    }

    private fun releaseLocks() {
        wake?.let { if (it.isHeld) it.release() }; wake = null
        wifi?.let { if (it.isHeld) it.release() }; wifi = null
    }

    private fun notify(titles: List<String>) {
        val text = when (titles.size) {
            0 -> getString(R.string.vod_rec_notification_starting)
            1 -> getString(R.string.vod_rec_notification_one, titles[0])
            else -> resources.getQuantityString(R.plurals.vod_rec_notification_many, titles.size, titles.size)
        }
        @Suppress("DEPRECATION") val n = Notification.Builder(this).setSmallIcon(R.drawable.ic_tab_recordings).setContentTitle(text).setOngoing(true).build()
        startForeground(1, n)
    }

    override fun onDestroy() {
        destroying = true
        releaseLocks()
        scope.cancel() // Preserve recovery intent unless the user explicitly stopped the recording.
        super.onDestroy()
    }

    companion object {
        private const val ACTION_RECOVER = "com.astraglass2.iptv.recording.RECOVER"
        private const val ACTION_START = "com.astraglass2.iptv.recording.RUN"
        private const val ACTION_STOP = "com.astraglass2.iptv.recording.STOP"
        private const val EXTRA_ID = "id"

        fun start(context: Context, id: Long) = Intent(context, RecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_ID, id).let {
            context.startService(it)
        }

        fun stop(context: Context, id: Long) = context.startService(
            Intent(context, RecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, id))
    }
}
