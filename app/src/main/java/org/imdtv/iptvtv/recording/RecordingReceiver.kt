package org.imdtv.iptvtv.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.IptvApp

/** Alarm handoff: no database or network work before the foreground service owns the wake locks. */
class RecordingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1L)
        if (id < 0 || intent.action !in setOf(ACTION_START, ACTION_WARN)) return
        val handoff = try {
            context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "imdtv:recording-handoff")
                .apply { setReferenceCounted(false); acquire(30_000L) }
        } catch (_: Exception) {
            Log.w("IptvRecord", "id=$id status=handoff_lock_failed")
            null
        }
        if (intent.action == ACTION_START) {
            Log.i("IptvRecord", "id=$id status=alarm_received")
            try {
                ContextCompat.startForegroundService(context, RecordingService.scheduledIntent(context, id))
                // The bounded lock bridges asynchronous service creation; it expires after 30 seconds.
            } catch (_: Exception) {
                handoff?.let { if (it.isHeld) it.release() }
                Log.e("IptvRecord", "id=$id status=foreground_service_start_failed")
            }
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                (context.applicationContext as IptvApp).container.recordings.onWarn(id)
            } catch (_: Exception) {
                Log.w("IptvRecord", "id=$id status=warning_failed")
            } finally {
                handoff?.let { if (it.isHeld) it.release() }
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_WARN = "org.imdtv.iptvtv.recording.WARN"
        const val ACTION_START = "org.imdtv.iptvtv.recording.START"
        const val EXTRA_ID = "id"
    }
}
