package org.imdtv.iptvtv.data.backup

import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.files.SharedFile
import org.imdtv.iptvtv.recording.SmbSettings
import org.imdtv.iptvtv.recording.SmbStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate

const val MAX_BACKUP_BYTES = 16 * 1024 * 1024
fun backupFileName(date: LocalDate) = "iptv-backup-$date.json"
fun isBackupName(name: String) = name.startsWith("iptv-backup-") && name.endsWith(".json", true)
fun backupUsbDirs(context: Context): List<File> = context.getExternalFilesDirs(null).drop(1).filterNotNull()
    .filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }.map { File(it, "Backups") }
fun readLimitedBackup(input: InputStream): String {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (out.size().toLong() + n > MAX_BACKUP_BYTES) throw IOException("Backup exceeds size limit")
        out.write(buffer, 0, n)
    }
    return out.toString("UTF-8")
}
interface BackupStorage {
    suspend fun save(json: String): SharedFile
    suspend fun list(): List<SharedFile>
    suspend fun read(file: SharedFile): String
}
class LocalBackupStorage(private val dir: File, private val available: () -> Boolean = { true }) : BackupStorage {
    private fun check() { if (!available()) throw IOException("Backup storage unavailable") }
    override suspend fun save(json: String): SharedFile = withContext(Dispatchers.IO) {
        check()
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create backup folder")
        val temp = File.createTempFile("backup-", ".tmp", dir)
        try {
            temp.outputStream().use { it.write(json.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            synchronized(LocalBackupStorage::class.java) {
                val name = backupFileName(LocalDate.now())
                val target = generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else name.removeSuffix(".json") + " ($it).json") }.first { !it.exists() }
                check()
                if (!temp.renameTo(target)) throw IOException("Cannot finish backup")
                SharedFile(target.name, Uri.fromFile(target), dir.path, target.length(), target.lastModified())
            }
        } finally { temp.delete() }
    }
    override suspend fun list(): List<SharedFile> = withContext(Dispatchers.IO) {
        check()
        if (!dir.exists()) emptyList() else backupFilesIn(dir)
    }
    override suspend fun read(file: SharedFile): String = withContext(Dispatchers.IO) {
        check()
        val f = File(file.uri.path ?: throw IOException("Invalid backup path"))
        require(f.canonicalFile.parentFile == dir.canonicalFile)
        f.inputStream().use(::readLimitedBackup)
    }
}
class SmbBackupStorage(private val settings: SmbSettings) : BackupStorage {
    private val store get() = SmbStore(settings)
    override suspend fun save(json: String) = withContext(Dispatchers.IO) { store.writeBackup(backupFileName(LocalDate.now()), json) }
    override suspend fun list() = withContext(Dispatchers.IO) { store.listBackups() }
    override suspend fun read(file: SharedFile) = withContext(Dispatchers.IO) { store.readBackup(file.uri.toString()) }
}

class DriveBackupStorage(private val http: OkHttpClient, private val oauth: DriveOAuth) : BackupStorage, org.imdtv.iptvtv.data.sync.SyncStore {
    private val folderLock = kotlinx.coroutines.sync.Mutex()
    private suspend fun folder(name: String): String {
        folderLock.lock()
        try {
            val url = FILES_URL.toHttpUrl().newBuilder().addQueryParameter("q", "trashed = false and mimeType = 'application/vnd.google-apps.folder' and name = '$name'")
                .addQueryParameter("fields", "files(id)").build()
            oauth.authorized(Request.Builder().url(url).build()).use { r ->
                if (!r.isSuccessful) throw IOException("Google Drive: HTTP ${r.code}")
                val found = parseDriveJson(r.body?.string().orEmpty()).optJSONArray("files")?.optJSONObject(0)?.optString("id")
                if (!found.isNullOrBlank()) return found
            }
            val meta = JSONObject().put("name", name).put("mimeType", "application/vnd.google-apps.folder")
            return oauth.authorized(Request.Builder().url(FILES_URL).post(meta.toString().toRequestBody(JSON_MEDIA_TYPE)).build()).use { r ->
                if (!r.isSuccessful) throw IOException("Google Drive: HTTP ${r.code}")
                parseDriveJson(r.body?.string().orEmpty()).getString("id")
            }
        } finally { folderLock.unlock() }
    }
    override suspend fun syncFiles(): List<org.imdtv.iptvtv.data.sync.SyncFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<org.imdtv.iptvtv.data.sync.SyncFile>()
        var page: String? = null
        do {
            val url = FILES_URL.toHttpUrl().newBuilder().addQueryParameter("q", "trashed = false and name contains 'astra-sync-'")
                .addQueryParameter("fields", "nextPageToken,files(id,name,modifiedTime)").addQueryParameter("pageSize", "100")
                .addQueryParameter("orderBy", "modifiedTime desc").apply { page?.let { addQueryParameter("pageToken", it) } }.build()
            oauth.authorized(Request.Builder().url(url).build()).use { r ->
                if (!r.isSuccessful) throw IOException("Google Drive: HTTP ${r.code}")
                val json = parseDriveJson(r.body?.string().orEmpty())
                val files = json.optJSONArray("files")
                if (files != null) for (i in 0 until files.length()) {
                    val f = files.getJSONObject(i)
                    out += org.imdtv.iptvtv.data.sync.SyncFile(f.getString("name"), f.getString("id"), f.optString("modifiedTime"))
                }
                page = json.optString("nextPageToken").takeIf { it.isNotBlank() }
            }
        } while (page != null)
        out
    }
    override suspend fun readSync(id: String): String = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        oauth.authorized(Request.Builder().url("$FILES_URL/$id?alt=media").build()).use { r ->
            if (!r.isSuccessful) throw IOException("Google Drive: HTTP ${r.code}")
            r.body?.byteStream()?.use { org.imdtv.iptvtv.data.sync.readSyncLimited(it).toString(Charsets.UTF_8) } ?: throw IOException("Empty sync")
        }
    }
    override suspend fun writeSync(name: String, text: String, id: String?) { withContext(Dispatchers.IO) {
        require(text.length <= org.imdtv.iptvtv.data.sync.MAX_SYNC_BYTES)
        val body = if (id == null) MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(JSONObject().put("name", name).put("parents", org.json.JSONArray().put(folder("AstraFlow Sync"))).toString().toRequestBody(JSON_MEDIA_TYPE))
            .addPart(text.toRequestBody(JSON_MEDIA_TYPE)).build() else text.toRequestBody(JSON_MEDIA_TYPE)
        require(id == null || id.matches(Regex("[A-Za-z0-9_-]+")))
        val request = if (id == null) Request.Builder().url(UPLOAD_URL).post(body)
            else Request.Builder().url("https://www.googleapis.com/upload/drive/v3/files/$id?uploadType=media").patch(body)
        oauth.authorized(request.build()).use { if (!it.isSuccessful) throw IOException("Google Drive: HTTP ${it.code}") }
    } }
    override suspend fun deleteSync(id: String) { withContext(Dispatchers.IO) {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        oauth.authorized(Request.Builder().url("$FILES_URL/$id").delete().build()).use { if (!it.isSuccessful && it.code != 404) throw IOException("Google Drive: HTTP ${it.code}") }
    } }

    override suspend fun save(json: String): SharedFile =
        save(backupFileName(LocalDate.now()), json.toByteArray(Charsets.UTF_8))

    suspend fun save(name: String, bytes: ByteArray): SharedFile = withContext(Dispatchers.IO) {
        require(isBackupName(name)) { "Invalid backup filename" }
        if (bytes.size > MAX_BACKUP_BYTES) throw IOException("Backup exceeds size limit")
        val metadata = JSONObject().put("name", name).put("mimeType", "application/json").put("parents", org.json.JSONArray().put(folder("AstraFlow Backups")))
            .toString().toRequestBody(JSON_MEDIA_TYPE)
        val related = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata)
            .addPart(bytes.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val request = authorizedRequest(UPLOAD_URL).post(related).build()
        oauth.authorized(request).use { response ->
            if (!response.isSuccessful) throw IOException("Google Drive upload failed (HTTP ${response.code})")
            val result = parseDriveJson(response.body?.string().orEmpty())
            val id = result.optString("id")
            if (id.isBlank()) throw IOException("Google Drive returned no file ID")
            SharedFile(
                result.optString("name").ifBlank { name },
                driveUri(id),
                "Google Drive",
                result.optString("size").toLongOrNull() ?: bytes.size.toLong(),
                runCatching { java.time.Instant.parse(result.getString("modifiedTime")).toEpochMilli() }.getOrDefault(System.currentTimeMillis())
            )
        }
    }

    override suspend fun list(): List<SharedFile> = withContext(Dispatchers.IO) {
        val results = mutableListOf<SharedFile>()
        var pageToken: String? = null
        do {
            val url = FILES_URL.toHttpUrl().newBuilder()
                .addQueryParameter("q", "trashed = false and name contains 'iptv-backup-'")
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("orderBy", "modifiedTime desc")
                .addQueryParameter("fields", "nextPageToken,files(id,name,size,modifiedTime)")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val request = authorizedRequest(url.toString()).get().build()
            oauth.authorized(request).use { response ->
                if (!response.isSuccessful) throw IOException("Google Drive listing failed (HTTP ${response.code})")
                val payload = parseDriveJson(response.body?.string().orEmpty())
                val files = payload.optJSONArray("files")
                if (files != null) for (index in 0 until files.length()) {
                    val item = files.optJSONObject(index) ?: continue
                    val name = item.optString("name")
                    val id = item.optString("id")
                    if (isBackupName(name) && id.isNotBlank()) {
                        results += SharedFile(
                            name, driveUri(id), "Google Drive",
                            item.optString("size").toLongOrNull() ?: 0L,
                            runCatching { java.time.Instant.parse(item.getString("modifiedTime")).toEpochMilli() }.getOrDefault(0L)
                        )
                    }
                }
                pageToken = payload.optString("nextPageToken").takeIf { it.isNotBlank() }
            }
        } while (pageToken != null)
        results
    }

    override suspend fun read(file: SharedFile): String = withContext(Dispatchers.IO) {
        if (file.size > MAX_BACKUP_BYTES) throw IOException("Backup exceeds size limit")
        val fileId = file.uri.host?.takeIf { it.isNotBlank() }
            ?: throw IOException("Invalid Google Drive backup URI")
        if (!fileId.matches(Regex("[A-Za-z0-9_-]+"))) throw IOException("Invalid Google Drive file ID")
        val url = FILES_URL.toHttpUrl().newBuilder()
            .addPathSegment(fileId)
            .addQueryParameter("alt", "media")
            .build()
        val request = authorizedRequest(url.toString()).get().build()
        oauth.authorized(request).use { response ->
            if (!response.isSuccessful) throw IOException("Google Drive download failed (HTTP ${response.code})")
            val body = response.body ?: throw IOException("Google Drive returned an empty backup")
            if (body.contentLength() > MAX_BACKUP_BYTES) throw IOException("Backup exceeds size limit")
            body.byteStream().use(::readLimitedBackup)
        }
    }

    private suspend fun authorizedRequest(url: String): Request.Builder =
        Request.Builder().url(url)

    private fun driveUri(fileId: String) = android.net.Uri.Builder().scheme("gdrive").authority(fileId).build()

    private fun parseDriveJson(text: String): JSONObject = try {
        JSONObject(text)
    } catch (e: Exception) {
        throw IOException("Google Drive returned an invalid response", e)
    }

    private companion object {
        const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
        const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,size,modifiedTime"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

fun backupFilesIn(dir: File, label: String = dir.path): List<SharedFile> =
    (dir.listFiles() ?: throw IOException("Cannot list backup folder")).filter { it.isFile && isBackupName(it.name) }
        .map { SharedFile(it.name, Uri.fromFile(it), label, it.length(), it.lastModified()) }.sortedByDescending { it.modified }
suspend fun readBackup(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    context.contentResolver.openInputStream(uri)?.use(::readLimitedBackup) ?: throw IOException("Cannot read backup")
}
suspend fun writeBackup(context: Context, json: String, folder: String? = null): String =
    LocalBackupStorage(folder?.let(::File) ?: File(context.filesDir, "backups")).save(json).uri.toString()
suspend fun listBackups(context: Context, folder: String? = null): List<SharedFile> =
    LocalBackupStorage(folder?.let(::File) ?: File(context.filesDir, "backups")).list()
