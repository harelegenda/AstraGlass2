package org.imdtv.iptvtv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Start on boot (spec §4.5): Android allows the start only with "Display over other apps" granted. Boot and app updates
 * clear alarms: these broadcasts start the process, and IptvApp.onCreate sets the recording alarms again.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        Thread {
            try {
                val app = context.applicationContext as IptvApp
                runBlocking {
                    // Rearm directly under the receiver lifetime, independently of the activity.
                    kotlinx.coroutines.withTimeout(8_000) {
                        rearmRecordingBroadcast(intent.action, app.container.recordingScheduler) { app.container.recordings.running.value.keys }
                    }
                }
                val open = if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    org.imdtv.iptvtv.data.update.reopenMarker(context).delete() && android.provider.Settings.canDrawOverlays(context)
                } else runBlocking { app.container.settings.settings.first().startOnBoot }
                if (open) context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                android.util.Log.w("BootReceiver", "boot/update recovery failed", e)
            } finally { pending.finish() }
        }.start()
    }
}

internal suspend fun rearmRecordingBroadcast(action: String?, scheduler: org.imdtv.iptvtv.recording.RecordingScheduler,
    running: () -> Set<Long>): Boolean {
    if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return false
    scheduler.rearm(running)
    return true
}
