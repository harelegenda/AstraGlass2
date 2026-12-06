package org.imdtv.iptvtv.data.update

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.AtomicFile
import androidx.core.content.FileProvider
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import org.imdtv.iptvtv.BuildConfig
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.settings.SettingsRepository

internal const val RELEASES = "https://api.github.com/repos/harelegenda/AstraGlass2/releases"
internal const val MAX_APK = 512L * 1024 * 1024
private val versionPattern = Regex("v?(0|[1-9][0-9]*)[.](0|[1-9][0-9]*)[.](0|[1-9][0-9]*)")
data class Update(val version: String, val apkUrl: String, val notes: String = "")
fun isNewer(tag: String, current: String): Boolean {
    if (!versionPattern.matches(tag) || !versionPattern.matches(current)) return false
    val a = tag.removePrefix("v").split('.').map { it.toBigInteger() }
    val b = current.removePrefix("v").split('.').map { it.toBigInteger() }
    for (i in a.indices) if (a[i] != b[i]) return a[i] > b[i]
    return false
}
internal fun safeDownload(url: HttpUrl): Boolean = url.scheme == "https" && url.port == 443 &&
    url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
    url.host in setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")
internal fun parseRelease(text: String, json: Json): Update {
    val o = json.parseToJsonElement(text).jsonObject
    val tag = o.getValue("tag_name").jsonPrimitive.content
    require(versionPattern.matches(tag))
    require(o["draft"]?.jsonPrimitive?.booleanOrNull != true && o["prerelease"]?.jsonPrimitive?.booleanOrNull != true)
    val expected = "https://github.com/harelegenda/AstraGlass2/releases/download/$tag/app-release.apk"
    val asset = o["assets"]?.jsonArray?.firstOrNull { it.jsonObject["name"]?.jsonPrimitive?.content == "app-release.apk" }
    val url = asset?.jsonObject?.get("browser_download_url")?.jsonPrimitive?.content ?: expected
    require(url == expected) { "Unexpected release asset URL" }
    return Update(tag, url, o["body"]?.jsonPrimitive?.contentOrNull.orEmpty())
}

class Updater(private val context: Context, http: OkHttpClient, private val json: Json,
              private val prefs: DataStore<Preferences>, private val settings: SettingsRepository = SettingsRepository(prefs)) {
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val apiClient = client.newBuilder().callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build()
    private val downloads = Mutex()
    private val apkFiles = Mutex()
    private val checks = Mutex()
    val available = MutableStateFlow<Update?>(null)
    val prompt = MutableStateFlow(false)
    val progress = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    val status = MutableStateFlow<String?>(null)
    val needsPermission = MutableStateFlow(false)
    val whatsNew = MutableStateFlow<String?>(null)
    private val cached = stringPreferencesKey("update_latest_json")
    private val etag = stringPreferencesKey("update_latest_etag")
    private val checked = longPreferencesKey("update_latest_checked")
    private val attempted = longPreferencesKey("update_latest_attempted")

    private suspend fun latest(manual: Boolean): Update = checks.withLock {
        val saved = prefs.data.first()
        val now = System.currentTimeMillis()
        val age = now - (saved[checked] ?: 0)
        if (!manual && age in 0 until 6 * 60 * 60 * 1000L && saved[cached] != null)
            return@withLock parseRelease(saved[cached]!!, json)
        if (saved[attempted] != null && now - saved[attempted]!! in 0 until 60_000L) {
            require(age in 0 until 6 * 60 * 60 * 1000L && saved[cached] != null)
            return@withLock parseRelease(saved[cached]!!, json)
        }
        prefs.edit { it[attempted] = now }
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("$RELEASES/latest").header("Accept", "application/vnd.github+json").header("User-Agent", "AstraGlass2-Updater")
            saved[etag]?.let { request.header("If-None-Match", it) }
            apiClient.newCall(request.build()).execute().use { response ->
                val text = if (response.code == 304) saved[cached] ?: error("Missing release cache") else {
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                    readMetadata(response)
                }
                val release = parseRelease(text, json)
                prefs.edit {
                    it[cached] = text; it[checked] = now
                    if (response.code != 304) { it.remove(etag); response.header("ETag")?.let { value -> it[etag] = value } }
                }
                release
            }
        }
    }
    suspend fun check(manual: Boolean = false): Boolean {
        cleanupInstalledApk()
        if (manual) status.value = context.getString(R.string.updater_checking)
        return try {
            val release = latest(manual)
            available.value = release.takeIf { isNewer(it.version, BuildConfig.VERSION_NAME) }
            if (available.value != null) prompt.value = true
            if (manual) status.value = context.getString(if (available.value == null) R.string.set_b_latest else R.string.set_b_update_available, release.version)
            available.value != null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (manual) status.value = context.getString(R.string.set_b_check_failed); false }
    }
    suspend fun checkWhatsNew(force: Boolean = false) {
        if (!force && settings.lastWhatsNewVersion.first() == BuildConfig.VERSION_NAME) return
        try {
            val notes = if (BuildConfig.VERSION_NAME == "0.9.3") {
                context.getString(R.string.updater_notes_0_9_3)
            } else {
                withContext(Dispatchers.IO) {
                    apiClient.newCall(Request.Builder().url("$RELEASES/tags/v${BuildConfig.VERSION_NAME}").header("User-Agent", "AstraGlass2-Updater").build()).execute().use {
                        check(it.isSuccessful)
                        val release = parseRelease(readMetadata(it), json)
                        require(release.version.removePrefix("v") == BuildConfig.VERSION_NAME)
                        plainNotes(release.notes, Int.MAX_VALUE)
                    }
                }
            }
            whatsNew.value = notes.ifBlank { context.getString(R.string.updater_no_notes) }
            settings.markWhatsNewShown(BuildConfig.VERSION_NAME)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (force) status.value = context.getString(R.string.set_b_check_failed) }
    }
    suspend fun closeWhatsNew() { whatsNew.value = null }
    suspend fun later() { prompt.value = false }
    fun openInstallSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (_: Exception) { error.value = context.getString(R.string.updater_permission) }
        }
    }
    /** Only remove a recognised APK of this app whose version is already installed or superseded. */
    internal suspend fun cleanupInstalledApk() {
        // A check may run while an update is downloading. Do not touch its AtomicFile or wait for it.
        if (!apkFiles.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(context.filesDir, "updates/app-release.apk")
                    if (!file.isFile && !File(file.path + ".bak").isFile) return@runCatching
                    val atomic = AtomicFile(file)
                    atomic.openRead().use { /* Restore a backup left by an interrupted AtomicFile write. */ }
                    @Suppress("DEPRECATION")
                    val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return@runCatching
                    @Suppress("DEPRECATION")
                    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
                    if (info.packageName == context.packageName && code <= BuildConfig.VERSION_CODE.toLong()) atomic.delete()
                }
            }
        } finally {
            apkFiles.unlock()
        }
    }

    internal suspend fun download(u: Update): File = apkFiles.withLock { withContext(Dispatchers.IO) {
        require(versionPattern.matches(u.version))
        require(u.apkUrl == "https://github.com/harelegenda/AstraGlass2/releases/download/${u.version}/app-release.apk")
        var url = u.apkUrl.toHttpUrl()
        val visited = mutableSetOf<String>()
        val directory = File(context.filesDir, "updates")
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, "app-release.apk")
        val atomic = AtomicFile(file)
        for (step in 0..5) {
            ensureActive()
            require(safeDownload(url) && visited.add(url.toString())) { "Unsafe redirect" }
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    url = url.resolve(response.header("Location") ?: error("Missing redirect")) ?: error("Invalid redirect")
                } else {
                    check(response.code == 200) { "HTTP ${response.code}" }
                    val body = response.body ?: error("Empty APK")
                    val length = body.contentLength()
                    require(length == -1L || length in 1..MAX_APK)
                    val output = atomic.startWrite()
                    try {
                        var total = 0L
                        body.byteStream().use { input ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count; require(total <= MAX_APK)
                                output.write(buffer, 0, count)
                                progress.value = if (length > 0) context.getString(R.string.set_b_downloading_pct, (total * 100 / length).toInt()) else context.getString(R.string.set_b_downloading)
                            }
                        }
                        require(total > 0 && (length < 0 || total == length))
                        atomic.finishWrite(output)
                    } catch (e: Throwable) { atomic.failWrite(output); throw e }
                    return@withContext file
                }
            }
        }
        error("Too many redirects")
    } }
    suspend fun install(u: Update) {
        if (!downloads.tryLock()) return
        try {
            error.value = null; needsPermission.value = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                needsPermission.value = true; error.value = context.getString(R.string.updater_permission); return
            }
            progress.value = context.getString(R.string.set_b_downloading)
            val file = download(u)
            withContext(Dispatchers.Main) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: android.content.ActivityNotFoundException) { error.value = context.getString(R.string.updater_no_installer) }
        catch (_: Exception) { error.value = context.getString(R.string.updater_download_failed) }
        finally { progress.value = null; downloads.unlock() }
    }
}
private fun readMetadata(response: Response): String {
    val body = response.body ?: error("Empty release")
    return body.byteStream().use { input ->
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) { val n = input.read(buffer); if (n < 0) break; require(bytes.size() + n <= 2 * 1024 * 1024); bytes.write(buffer, 0, n) }
        bytes.toString("UTF-8")
    }
}
fun reopenMarker(context: Context) = File(context.noBackupFilesDir, "reopen-after-update")

/** Release notes as plain text: no Markdown headings, bold or links' brackets, at most ~[max] characters. */
internal fun plainNotes(md: String, max: Int = 600): String = md.lines()
    .map { it.trimStart('#', ' ').replace("**", "").replace(Regex("""\[([^\]]+)\]\([^)]*\)"""), "$1") }
    .joinToString("\n").trim().let { if (it.length > max) it.take(max).substringBeforeLast('\n') + "\n…" else it }
