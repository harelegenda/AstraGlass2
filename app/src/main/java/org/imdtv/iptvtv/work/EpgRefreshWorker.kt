package org.imdtv.iptvtv.work

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.imdtv.iptvtv.IptvApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.imdtv.iptvtv.data.epg.EpgImporter
import org.imdtv.iptvtv.data.epg.epgErrorStatus
import org.imdtv.iptvtv.data.epg.selectSources
import org.imdtv.iptvtv.data.db.ORIGIN_EPGSHARE
import org.imdtv.iptvtv.data.settings.GuideKind
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

/** Imports every EPG source of every provider, then rematches channels to guide entries. */
class EpgRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        System.currentTimeMillis().let { queued -> running.withLock {
            val c = (applicationContext as IptvApp).container
            val settings = c.settings.settings.first()
            val target = inputData.getLong(MATCH_PROVIDER, -1L)
            if (target >= 0 && !inputData.getBoolean(REFRESH_GUIDE, true)) {
                if (c.db.providerDao().get(target) != null) c.epgMatcher.rematch(target)
                return@withLock Result.success()
            }
            // Same boundary as the importer, including the full day of offset allowance.
            // Prune before any network operation, even when every source fails or none is due.
            c.db.programmeDao().deleteBefore(EpgImporter.cutoffMillis(System.currentTimeMillis(), settings.epgPastDays))
            c.db.compactDatabase(c.settings)
            refresh(queued, settings)
        } }

    private suspend fun refresh(queued: Long, settings: org.imdtv.iptvtv.data.settings.AppSettings): Result {
        val c = (applicationContext as IptvApp).container
        val days = settings.epgDaysToKeep to settings.epgPastDays
        val sameDays = lastDays == days
        lastDays = days
        val mode = settings.guideOrder
        val active = c.providerRepository.activeProviderId.first()
        val target = inputData.getLong(MATCH_PROVIDER, -1L)
        var targetMatched = false
        var attempted = 0
        var failed = 0
        val started = System.currentTimeMillis()
        val overdueOnly = inputData.getBoolean(OVERDUE, false)
        // Android stops a job after 10 minutes and WorkManager restarts it; big guides on two playlists can take longer.
        // A restart skips what the stopped run already imported, so it carries on instead of starting over (#66).
        Log.i(EpgImporter.TAG, "Guide refresh started (attempt ${runAttemptCount + 1}${if (overdueOnly) ", overdue guides" else ""})")
        // The active playlist first: it's the guide on screen.
        for (p in c.db.providerDao().all().filter { target < 0 || it.id == target }.sortedBy { it.id != active }) {
            if (p.type.mediaServer) {
                // No live channels. 0.7.0 could make Plex active, which gave it open-source guide files to import: drop them.
                c.db.epgDao().sources(p.id).forEach { s ->
                    c.db.programmeDao().deleteForSource(s.id); c.db.epgDao().deleteLinksForSource(s.id); c.db.epgDao().deleteSource(s.id)
                }
                continue
            }
            // epgshare01 files follow the active playlist's shown countries; other playlists keep theirs as they are.
            if (GuideKind.OPEN_SOURCE in mode && p.id == active && !overdueOnly) {
                runCatching { c.epgShare.sync(p.id) }.onFailure { e ->
                    if (e is CancellationException) throw e // a stopped run must not write "Job was cancelled" as a status
                    Log.w(EpgImporter.TAG, "epgshare01 list failed: ${e.javaClass.simpleName}")
                    c.db.epgDao().sources(p.id).filter { it.origin == ORIGIN_EPGSHARE }.forEach { c.db.epgDao().setStatus(it.id, epgErrorStatus(e)) }
                }
            }
            val all = c.db.epgDao().sources(p.id)
            // A guide picked by hand stays fed even when its kind isn't in the order.
            val picked = c.db.epgDao().links(p.id).filter { it.manual }.mapTo(HashSet()) { it.sourceId }
            val sources = (selectSources(all, mode, c.providerRepository.playlistGuideUrls(p.id), settings.guidesOff) + all.filter { it.id in picked }).distinctBy { it.id }
            // Open-source mode keeps epgshare01 files for the active playlist only: another one would lose all its links.
            if (sources.isEmpty() && p.id != active) {
                c.recordings.syncSeries(p.id)
                continue
            }
            val due = if (overdueOnly) sources.filter { overdue(it.lastFetched, started, settings.epgUpdateIntervalHours) } else sources
            val failedBefore = failed
            for (s in due) {
                if (importedThisRun(s.lastFetched, started, runAttemptCount)) continue
                if (sameDays && (s.lastFetched ?: 0) >= queued) continue
                attempted++
                // One bad source must not block the others; keep its previous guide (importer is atomic).
                runCatching { c.epgImporter.import(s, settings.epgDaysToKeep, settings.epgPastDays) }
                    .onSuccess {
                        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                        val count = if (it < 1000) "$it" else "${it / 1000}k"
                        c.db.epgDao().setStatus(s.id, applicationContext.getString(org.imdtv.iptvtv.R.string.set_a_epg_ok_status, time, count))
                    }
                    .onFailure {
                        if (it is CancellationException) throw it
                        failed++
                        Log.w(EpgImporter.TAG, "EPG import failed for source ${s.id}: ${it.javaClass.simpleName}")
                        c.db.epgDao().setStatus(s.id, epgErrorStatus(it))
                    }
            }
            if (overdueOnly && due.isNotEmpty() && failed - failedBefore == due.size) {
                c.recordings.syncSeries(p.id)
                continue
            }
            val t = System.currentTimeMillis()
            val m = c.epgMatcher.rematch(p.id, mode)
            if (p.id == target) targetMatched = true
            c.recordings.syncSeries(p.id)
            Log.i(EpgImporter.TAG, "Provider ${p.id}: ${m.matched} matched (${m.borrowed} borrowed), ${m.unmatched} unmatched in ${System.currentTimeMillis() - t} ms")
        }
        // A requested playlist must be matched even when normal refresh rules skip it.
        if (target >= 0 && !targetMatched && c.db.providerDao().get(target) != null) c.epgMatcher.rematch(target, mode)
        val retry = if (overdueOnly) retryOverdue(failed, runAttemptCount) else shouldRetry(attempted, failed)
        return if (retry) Result.retry() else Result.success()
    }

    companion object {
        private const val PLAYLIST_REFRESH_TAG = "epg-playlist-refresh"
        private const val MATCH_PROVIDER = "match-provider"
        private const val REFRESH_GUIDE = "refresh-guide"

        /** Durable per-playlist requests: append behind a running job so a late catalogue change cannot be lost. */
        fun runForPlaylist(context: Context, providerId: Long, refresh: Boolean) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "epg-playlist-$providerId", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<EpgRefreshWorker>()
                    .apply { if (refresh) { setConstraints(network); addTag(PLAYLIST_REFRESH_TAG) } }
                    .setInputData(workDataOf(MATCH_PROVIDER to providerId, REFRESH_GUIDE to refresh)).build())
        }

        private val running = kotlinx.coroutines.sync.Mutex()
        private var lastDays: Pair<Int, Int>? = null

        /** A dead feed among good ones waits for the next period instead of re-importing every source. */
        fun shouldRetry(attempted: Int, failed: Int) = attempted > 0 && failed == attempted

        /** A restarted run ([attempt] > 0) skips a source imported in the 2 hours before it [started]. */
        fun importedThisRun(lastFetched: Long?, started: Long, attempt: Int) =
            attempt > 0 && lastFetched != null && started - lastFetched < 2 * 3_600_000L

        fun overdue(lastFetched: Long?, now: Long, intervalHours: Int) =
            lastFetched == null || now - lastFetched > TimeUnit.HOURS.toMillis(intervalHours + 1L)

        fun retryOverdue(failed: Int, attempt: Int) = failed > 0 && attempt < 4

        fun overduePolicy(states: List<WorkInfo.State>) =
            if (WorkInfo.State.RUNNING in states) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE

        private const val OVERDUE = "overdue"
        private const val NAME_OVERDUE = "epg-refresh-overdue"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun runOverdue(context: Context) {
            val wm = WorkManager.getInstance(context)
            val infos = wm.getWorkInfosForUniqueWork(NAME_OVERDUE)
            infos.addListener({
                val states = runCatching { infos.get().map { it.state } }.getOrDefault(emptyList())
                wm.enqueueUniqueWork(NAME_OVERDUE, overduePolicy(states), OneTimeWorkRequestBuilder<EpgRefreshWorker>()
                    .setConstraints(network).setInitialDelay(15, TimeUnit.SECONDS).setInputData(workDataOf(OVERDUE to true)).build())
            }, Runnable::run)
        }

        /** UPDATE keeps the period's timing but applies a changed interval. */
        fun schedule(context: Context, intervalHours: Int) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "epg-refresh", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<EpgRefreshWorker>(intervalHours.toLong(), TimeUnit.HOURS).setConstraints(network).build(),
            )
        }

        /** True while a refresh runs (or waits for the network after Update now). */
        fun updating(context: Context): kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.combine(
                WorkManager.getInstance(context).getWorkInfosFlow(androidx.work.WorkQuery.fromUniqueWorkNames(listOf(NOW, "epg-refresh"))),
                WorkManager.getInstance(context).getWorkInfosByTagFlow(PLAYLIST_REFRESH_TAG),
            ) { existing, playlists -> existing + playlists }
                // The periodic job is ENQUEUED between runs, so only a one-off counts while it waits.
                .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING ||
                    (it.state == WorkInfo.State.ENQUEUED && it.periodicityInfo == null) } }

        /**
         * Runs a refresh now. Never cancels one already running: [automatic] triggers (app start, daily playlist sync)
         * leave a running or queued one alone; user changes queue one more run after it, so their change is included.
         * [backlogOnly]: only collapse a backlog (app start with "Update on start" off).
         */
        fun runNow(context: Context, automatic: Boolean = false, backlogOnly: Boolean = false) {
            val wm = WorkManager.getInstance(context)
            val infos = wm.getWorkInfosForUniqueWork(NOW)
            infos.addListener({
                val states = runCatching { infos.get().map { it.state } }.getOrDefault(emptyList())
                policy(states, automatic, backlogOnly)?.let {
                    wm.enqueueUniqueWork(NOW, it, OneTimeWorkRequestBuilder<EpgRefreshWorker>().setConstraints(network).build())
                }
            }, Runnable::run)
        }

        private const val NOW = "epg-refresh-now"

        /**
         * A run still waiting reads the settings when it starts, so it already includes the latest change: appending one
         * per change (0.5.1 and older) queued runs that re-imported every guide back to back (stutter on slower boxes).
         * Such a backlog is replaced by a single run; null = nothing to enqueue.
         */
        fun policy(states: List<WorkInfo.State>, automatic: Boolean, backlogOnly: Boolean = false): ExistingWorkPolicy? {
            val waiting = states.count { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
            return when {
                waiting > 1 -> ExistingWorkPolicy.REPLACE
                backlogOnly -> null
                automatic -> ExistingWorkPolicy.KEEP
                waiting == 1 -> null
                else -> ExistingWorkPolicy.APPEND_OR_REPLACE
            }
        }
    }
}
