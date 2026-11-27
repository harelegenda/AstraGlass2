package org.imdtv.iptvtv.data.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

data class Update(val version: String, val apkUrl: String)

/** True when release tag [tag] ("v0.2.0") is a newer version than [current] ("0.1.0"). */
fun isNewer(tag: String, current: String): Boolean {
    fun parts(v: String) = v.trim().trimStart('v', 'V').substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val a = parts(tag); val b = parts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

/**
 * Upstream updates are permanently disabled for this standalone app.
 * Keep the existing API inert so no caller can fetch releases, show upstream notes or install an APK.
 * AstraGlass2 IPTV releases are distributed manually via https://astraflow.stream.
 */
@Suppress("UNUSED_PARAMETER")
class Updater(context: Context, http: OkHttpClient, json: Json, prefs: DataStore<Preferences>) {
    val available = MutableStateFlow<Update?>(null)
    val prompt = MutableStateFlow(false)
    val progress = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    val whatsNew = MutableStateFlow<String?>(null)

    suspend fun check(manual: Boolean = false): Boolean {
        available.value = null
        prompt.value = false
        return false // Disabled, not an assertion that this is the latest version.
    }

    suspend fun checkWhatsNew() { whatsNew.value = null }
    suspend fun closeWhatsNew() { whatsNew.value = null }
    suspend fun later() { prompt.value = false }
    suspend fun install(u: Update) { /* No downloads or installer sessions in this app. */ }
}

/** Legacy marker retained for BootReceiver; this app never creates it. */
fun reopenMarker(context: Context) = File(context.noBackupFilesDir, "reopen-after-update")

/** Release notes as plain text: no Markdown headings, bold or links' brackets, at most ~[max] characters. */
internal fun plainNotes(md: String, max: Int = 600): String = md.lines()
    .map { it.trimStart('#', ' ').replace("**", "").replace(Regex("""\[([^\]]+)\]\([^)]*\)"""), "$1") }
    .joinToString("\n").trim().let { if (it.length > max) it.take(max).substringBeforeLast('\n') + "\n…" else it }
