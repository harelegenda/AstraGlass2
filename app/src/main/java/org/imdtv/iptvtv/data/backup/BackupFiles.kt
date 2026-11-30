package org.imdtv.iptvtv.data.backup

import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.files.SharedFile
import org.imdtv.iptvtv.recording.SmbSettings
import org.imdtv.iptvtv.recording.SmbStore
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
