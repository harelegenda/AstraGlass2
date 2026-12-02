package org.imdtv.iptvtv.player.timeshift

import android.os.StatFs
import kotlinx.coroutines.channels.Channel
import org.imdtv.iptvtv.recording.localSpoolLock
import org.imdtv.iptvtv.recording.QueuedFilesInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.util.UUID

internal data class StagedTsFile(val file: File, val bytes: Long)

internal class TimeshiftSpool(
    root: File,
    maxBytes: Long,
    private val availableBytes: (File) -> Long = { StatFs(it.path).availableBytes },
    private val reserveBytes: Long = RESERVE_BYTES,
) : AutoCloseable {
    private val lock = localSpoolLock(root.absoluteFile.parentFile?.canonicalPath ?: root.canonicalPath)
    private val directory: File
    private val maxPendingBytes = maxBytes
    private var pendingBytes = 0L
    private var sequence = 0L

    internal inner class Input {
        private val files = Channel<File>(Channel.UNLIMITED)
        private var currentFile: File? = null
        private var currentOutput: OutputStream? = null
        private var currentBytes = 0L
        private var finished = false

        fun append(bytes: ByteArray) {
            var offset = 0
            while (offset < bytes.size) {
                synchronized(lock) {
                    check(!finished) { "Timeshift spool input is closed" }
                    if (pendingBytes >= maxPendingBytes)
                        throw TimeshiftSpoolException("Timeshift staging capacity reached")
                    val count = minOf(
                        bytes.size - offset,
                        (RAW_FILE_BYTES - currentBytes).toInt(),
                        (maxPendingBytes - pendingBytes).toInt(),
                    )
                    val available = try { availableBytes(directory) } catch (e: Exception) {
                        throw TimeshiftSpoolException("Could not check timeshift cache space", e)
                    }
                    if (available < reserveBytes + count)
                        throw TimeshiftSpoolException("Timeshift staging reached the cache reserve")
                    try {
                        if (currentOutput == null) {
                            currentFile = File(directory, sequence++.toString().padStart(6, '0') + ".raw")
                            currentOutput = FileOutputStream(currentFile!!)
                        }
                        currentOutput!!.write(bytes, offset, count)
                    } catch (e: IOException) {
                        throw TimeshiftSpoolException("Could not write timeshift input spool", e)
                    }
                    offset += count
                    currentBytes += count
                    pendingBytes += count
                    if (currentBytes == RAW_FILE_BYTES.toLong() || pendingBytes == maxPendingBytes) finishCurrentFile()
                }
            }
        }

        fun finish(error: IOException? = null) = synchronized(lock) {
            if (finished) return@synchronized
            finished = true
            var failure = error
            try {
                finishCurrentFile()
            } catch (e: Exception) {
                if (failure == null) failure = e as? IOException ?: IOException("Could not finish timeshift input spool", e)
            }
            if (failure == null) files.close() else files.close(failure)
        }

        fun inputStream(): InputStream = QueuedFilesInputStream(files) { file, bytes ->
            synchronized(lock) {
                check(file.canonicalFile.parentFile == directory.canonicalFile) { "Timeshift spool input escaped its directory" }
                check(file.delete()) { "Could not remove consumed timeshift input file" }
                pendingBytes -= bytes
            }
        }

        private fun finishCurrentFile() {
            val output = currentOutput ?: return
            try {
                output.close()
                check(files.trySend(currentFile!!).isSuccess) { "Timeshift spool input reader is not available" }
            } catch (e: IOException) {
                throw TimeshiftSpoolException("Could not finalize timeshift input spool file", e)
            } finally {
                currentOutput = null
                currentFile = null
                currentBytes = 0
            }
        }
    }

    fun newInput() = Input()

    init {
        cleanupRootOnce(root)
        check(root.mkdirs() || root.isDirectory) { "Could not create timeshift spool root" }
        directory = File(root, UUID.randomUUID().toString())
        check(directory.mkdir()) { "Could not create timeshift staging directory" }
    }

    fun stage(bytes: ByteArray): StagedTsFile = synchronized(lock) {
        if (bytes.isEmpty() || bytes.size > MAX_SEGMENT_BYTES)
            throw TimeshiftSpoolException("Invalid staged TS segment size")
        if (pendingBytes + bytes.size > maxPendingBytes)
            throw TimeshiftSpoolException("Timeshift staging capacity reached")
        val available = try { availableBytes(directory) } catch (e: Exception) {
            throw TimeshiftSpoolException("Could not check timeshift cache space", e)
        }
        if (available < reserveBytes + bytes.size)
            throw TimeshiftSpoolException("Timeshift staging reached the cache reserve")
        val file = File(directory, sequence++.toString().padStart(6, '0') + ".ts")
        try {
            FileOutputStream(file).use { it.write(bytes) }
        } catch (e: IOException) {
            throw TimeshiftSpoolException("Could not write timeshift staging file", e)
        }
        pendingBytes += bytes.size
        StagedTsFile(file, bytes.size.toLong())
    }

    fun delete(staged: StagedTsFile) = synchronized(lock) {
        check(staged.file.canonicalFile.parentFile == directory.canonicalFile) { "Timeshift staging file escaped its directory" }
        check(staged.file.delete()) { "Could not remove transferred timeshift staging file" }
        pendingBytes -= staged.bytes
        Unit
    }

    override fun close() = synchronized(lock) {
        val parent = directory.parentFile ?: error("Timeshift staging directory has no parent")
        check(directory.canonicalFile.parentFile == parent.canonicalFile)
        check(directory.deleteRecursively()) { "Could not remove timeshift staging directory" }
    }

    companion object {
        private const val RAW_FILE_BYTES = 256 * 1024
        private const val MAX_SEGMENT_BYTES = 8 * 1024 * 1024
        private val cleanedRoots = mutableSetOf<String>()

        @Synchronized
        fun cleanupRootOnce(root: File) {
            val key = root.canonicalPath
            if (key in cleanedRoots) return
            if (root.exists()) {
                check(root.isDirectory) { "Timeshift spool root is not a directory" }
                val directories = root.listFiles() ?: throw IOException("Could not list timeshift spool root")
                directories.filter { it.isDirectory }.forEach { directory ->
                    check(directory.canonicalFile.parentFile == root.canonicalFile)
                    check(directory.deleteRecursively()) { "Could not clean stale timeshift staging directory" }
                }
            }

            cleanedRoots += key
        }
    }
}

internal class TimeshiftSpoolException(message: String, cause: Throwable? = null) : IOException(message, cause)
