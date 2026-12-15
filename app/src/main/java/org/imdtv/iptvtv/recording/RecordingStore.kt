package org.imdtv.iptvtv.recording

import android.content.Context
import org.imdtv.iptvtv.R
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale

/** Where recordings are written. Locations are file paths or smb:// addresses (see SmbStore). */
interface RecordingStore {
    val kind: RecStorage
    /** A new file named [fileName] (or "… (2).ts" if taken): its location and an open stream. */
    fun create(fileName: String): Pair<String, OutputStream>
    fun delete(location: String)
    /** Open the existing file for an interrupted catch-up download. */
    fun append(location: String): OutputStream = throw java.io.IOException("Cannot append here")
    fun freeBytes(): Long?
    fun listRecordings(): List<RecordingFile>
    fun readSidecar(location: String): RecordingSidecar?
    fun readSidecars(files: List<RecordingFile>): Map<String, RecordingSidecar?> = files.associate { file ->
        file.location to try {
            readSidecar(file.location)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("RecordingStore", "couldn't read recording sidecar: $e")
            null
        }
    }
    fun writeSidecar(location: String, sidecar: RecordingSidecar)
}

/** Internal storage or a USB drive: a folder this app owns, so no storage permission is needed. */
class FileStore(override val kind: RecStorage, private val dir: File) : RecordingStore {
    override fun create(fileName: String): Pair<String, OutputStream> {
        dir.mkdirs()
        val f = File(dir, uniqueName(fileName) {
            File(dir, it).exists() || File(dir, it.removeSuffix(".ts") + ".json").exists()
        })
        return f.path to FileOutputStream(f)
    }
    override fun delete(location: String) {
        val file = File(location)
        file.delete()
        File(file.parentFile, file.nameWithoutExtension + ".json").delete()
    }
    override fun append(location: String): OutputStream {
        val file = recordingFile(location)
        if (!file.isFile) throw java.io.IOException("Recording file is unavailable")
        return FileOutputStream(file, true)
    }
    override fun freeBytes(): Long? = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace?.takeIf { it > 0 }

    override fun listRecordings(): List<RecordingFile> {
        val files = dir.listFiles() ?: if (!dir.exists()) return emptyList() else throw java.io.IOException("Recording directory is unavailable")
        return files.filter { it.isFile && it.extension.equals("ts", ignoreCase = true) }.map {
            RecordingFile(it.absolutePath, it.name, it.length(), it.lastModified())
        }
    }

    override fun readSidecar(location: String): RecordingSidecar? {
        val ts = recordingFile(location)
        val sidecar = File(ts.parentFile, ts.nameWithoutExtension + ".json")
        if (!sidecar.isFile) return null
        if (sidecar.length() > MAX_RECORDING_SIDECAR_BYTES) throw java.io.IOException("Recording sidecar is too large")
        return RecordingSidecar.fromJson(sidecar.readText(Charsets.UTF_8))
    }

    override fun writeSidecar(location: String, sidecar: RecordingSidecar) {
        val ts = recordingFile(location)
        if (!ts.isFile) throw java.io.IOException("Recording TS file is unavailable")
        val target = File(ts.parentFile, ts.nameWithoutExtension + ".json")
        val temp = File(ts.parentFile, ".${target.name}.${java.util.UUID.randomUUID()}.tmp")
        val backup = File(ts.parentFile, ".${target.name}.${java.util.UUID.randomUUID()}.bak")
        var committed = false
        try {
            temp.writeText(sidecar.toJson(), Charsets.UTF_8)
            if (target.exists() && !target.renameTo(backup)) throw java.io.IOException("Could not replace recording sidecar")
            if (!temp.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                throw java.io.IOException("Could not finalize recording sidecar")
            }
            committed = true
        } finally {
            if (temp.exists()) temp.delete()
            if (committed && backup.exists()) backup.delete()
        }
    }

    private fun recordingFile(location: String): File {
        val file = File(location).canonicalFile
        if (!file.name.endsWith(".ts", ignoreCase = true) || file.parentFile != dir.canonicalFile)
            throw java.io.IOException("Recording location is outside the configured directory")
        return file
    }
}

internal const val MAX_RECORDING_SIDECAR_BYTES = 256 * 1024L

fun internalDir(context: Context) = File(context.filesDir, "recordings")

/** Each mounted removable drive's folder for this app (Android/data/<app>/files/Recordings on the drive). */
fun usbDirs(context: Context): List<File> = context.getExternalFilesDirs(null).drop(1).filterNotNull()
    .filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }.map { File(it, "Recordings") }

private const val BYTES_PER_HD_HOUR = 2_000_000_000.0

/** "About 3.8 GB free ≈ 1 h 54 min HD" (about 2 GB per hour of HD). */
fun freeSpaceText(context: Context, bytes: Long?): String {
    if (bytes == null) return context.getString(R.string.vod_rec_free_unknown)
    val minutes = (bytes / BYTES_PER_HD_HOUR * 60).toLong()
    val time = when {
        minutes < 60 -> context.getString(R.string.vod_minutes_short, minutes)
        minutes % 60 == 0L -> context.getString(R.string.vod_hours_short, minutes / 60)
        else -> context.getString(R.string.vod_hours_minutes_short, minutes / 60, minutes % 60)
    }
    return context.getString(R.string.vod_rec_free_space, String.format(Locale.UK, "%.1f", bytes / 1e9), time)
}

/** A recording's file (path or smb://), as opposed to a provider stream the player is showing. */
fun isRecordingLocation(url: String) = url.startsWith("/") || url.startsWith("smb://")
