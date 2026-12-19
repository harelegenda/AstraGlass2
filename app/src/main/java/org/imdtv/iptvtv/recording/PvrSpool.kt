package org.imdtv.iptvtv.recording

import android.os.StatFs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private val localSpoolLocks = mutableMapOf<String, Any>()

internal fun localSpoolLock(path: String): Any = synchronized(localSpoolLocks) {
    localSpoolLocks.getOrPut(path) { Any() }
}

internal class QueuedFilesInputStream(
    private val files: Channel<File>,
    private val onConsumed: (File, Long) -> Unit,
) : InputStream() {
    private var currentFile: File? = null
    private var currentInput: FileInputStream? = null
    private var currentBytes = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (currentInput == null && !openNext()) return -1
            val count = currentInput!!.read(buffer, offset, length)
            if (count >= 0) return count
            finishCurrent()
        }
    }

    private fun openNext(): Boolean {
        val result = runBlocking { files.receiveCatching() }
        val cause = result.exceptionOrNull()
        if (cause != null) throw cause.asIOException()
        val file = result.getOrNull() ?: return false
        currentFile = file
        currentBytes = file.length()
        currentInput = FileInputStream(file)
        return true
    }

    private fun finishCurrent() {
        val input = currentInput ?: return
        val file = currentFile!!
        currentInput = null
        currentFile = null
        try {
            input.close()
        } finally {
            onConsumed(file, currentBytes)
            currentBytes = 0
        }
    }

    override fun close() = finishCurrent()

    private fun Throwable.asIOException() =
        this as? IOException ?: IOException("Spool input failed", this)
}

internal class PvrSpoolManager(
    private val cacheDir: File,
    private val availableBytes: (File) -> Long = { StatFs(it.path).availableBytes },
) {
    private val root = File(cacheDir, "pvr_spool")
    private val lock = localSpoolLock(cacheDir.canonicalPath)
    private val activeRecordings = mutableSetOf<Long>()

    fun create(recordingId: Long, durable: Boolean = false, confirmedOffset: Long = 0): PvrSpool = synchronized(lock) {
        require(recordingId >= 0)
        check(recordingId !in activeRecordings) { "PVR spool already active for recording $recordingId" }
        check(root.mkdirs() || root.isDirectory) { "Could not create PVR spool root" }
        val directory = File(root, recordingId.toString())
        check(directory.mkdir() || durable && directory.isDirectory) { "Could not create PVR spool for recording $recordingId" }
        activeRecordings += recordingId
        PvrSpool(cacheDir, directory, lock, availableBytes, durable, confirmedOffset)
    }

    fun cleanupRecording(recordingId: Long, preservePending: Boolean = false) = synchronized(lock) {
        val directory = File(root, recordingId.toString())
        if (!preservePending || directory.listFiles().orEmpty().none { it.extension == "spool" }) deleteOwnedDirectory(directory, root)
        activeRecordings -= recordingId
    }

    fun quarantine(recordingId: Long) = synchronized(lock) {
        val dir = File(root, recordingId.toString())
        if (dir.exists()) check(dir.renameTo(File(root, "$recordingId-held-${System.currentTimeMillis()}")))
        activeRecordings -= recordingId
        PvrDiagnostics.event("id=$recordingId phase=spool_quarantined")
    }

    fun cleanupOrphans() = synchronized(lock) {
        if (!root.exists()) return@synchronized
        check(root.isDirectory) { "PVR spool root is not a directory" }
        val children = root.listFiles() ?: throw IOException("Could not list PVR spool root")
        children.forEach { child ->
            val id = child.name.toLongOrNull()
            if (!File(child, "durable").exists() && (id == null || id !in activeRecordings)) deleteOwnedDirectory(child, root)
        }
    }

    private fun deleteOwnedDirectory(directory: File, parent: File) {
        if (!directory.exists()) return
        check(directory.canonicalFile.parentFile == parent.canonicalFile) { "PVR spool path escaped its root" }
        check(directory.isDirectory && directory.deleteRecursively()) { "Could not remove PVR spool ${directory.name}" }
    }
}

internal class PvrSpool internal constructor(
    private val cacheDir: File,
    private val directory: File,
    private val lock: Any,
    private val availableBytes: (File) -> Long,
    private val durable: Boolean = false,
    private val confirmedOffset: Long = 0,
) {
    private val readyFiles = Channel<File>(Channel.UNLIMITED)
    private var currentFile: File? = null
    private var currentOutput: OutputStream? = null
    private var currentBytes = 0L
    private var pendingBytes = 0L
    private var fileSequence = 0L
    private var producerFinished = false
    init {
        if (durable) {
            File(directory, "durable").writeText("1")
            val pending = directory.listFiles().orEmpty().filter { it.extension == "spool" }.sortedBy { it.name }
            pending.forEach { file -> pendingBytes += file.length(); readyFiles.trySend(file) }
            fileSequence = (pending.mapNotNull { it.nameWithoutExtension.toLongOrNull() }.maxOrNull() ?: -1) + 1
            PvrDiagnostics.event("phase=spool_recover pending=$pendingBytes offset=$confirmedOffset")
        }
    }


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
                    check(!finished) { "PVR spool input is closed" }
                    if (pendingBytes >= MAX_BYTES) throw PvrSpoolLimitException()
                    val count = minOf(
                        bytes.size - offset,
                        (FILE_BYTES - currentBytes).toInt(),
                        (MAX_BYTES - pendingBytes).toInt(),
                    )
                    if (availableBytes(cacheDir) < RESERVE_BYTES + count) throw PvrSpoolReserveException()
                    try {
                        if (currentOutput == null) {
                            currentFile = File(directory, fileSequence++.toString().padStart(6, '0') + ".raw")
                            currentOutput = FileOutputStream(currentFile!!)
                        }
                        currentOutput!!.write(bytes, offset, count)
                    } catch (e: IOException) {
                        throw PvrSpoolStorageException("Could not write PVR spool input", e)
                    }
                    offset += count
                    currentBytes += count
                    pendingBytes += count
                    if (currentBytes == FILE_BYTES || pendingBytes == MAX_BYTES) finishCurrentFile()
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
                if (failure == null) failure = e as? IOException ?: IOException("Could not finish PVR spool input", e)
            }
            if (failure == null) files.close() else files.close(failure)
        }

        fun inputStream(): InputStream = QueuedFilesInputStream(files) { file, bytes ->
            synchronized(lock) {
                check(file.canonicalFile.parentFile == directory.canonicalFile) { "PVR spool input escaped its directory" }
                check(file.delete()) { "Could not remove consumed PVR spool input file" }
                pendingBytes -= bytes
            }
        }

        private fun finishCurrentFile() {
            val output = currentOutput ?: return
            try {
                output.close()
                check(files.trySend(currentFile!!).isSuccess) { "PVR spool input reader is not available" }
            } catch (e: IOException) {
                throw PvrSpoolStorageException("Could not finalize PVR spool input file", e)
            } finally {
                currentOutput = null
                currentFile = null
                currentBytes = 0
            }
        }
    }

    fun newInput() = Input()

    fun append(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            synchronized(lock) {
                check(!producerFinished) { "PVR spool producer is closed" }
                if (pendingBytes >= MAX_BYTES) throw PvrSpoolLimitException()
                val count = minOf(bytes.size - offset, (FILE_BYTES - currentBytes).toInt(), (MAX_BYTES - pendingBytes).toInt())
                if (availableBytes(cacheDir) < RESERVE_BYTES + count) throw PvrSpoolReserveException()
                try {
                    if (currentOutput == null) {
                        currentFile = File(directory, fileSequence++.toString().padStart(6, '0') + ".spool")
                        currentOutput = FileOutputStream(currentFile!!)
                    }
                    currentOutput!!.write(bytes, offset, count)
                    if (durable) currentOutput!!.flush()
                } catch (e: IOException) {
                    throw PvrSpoolStorageException("Could not write PVR spool", e)
                }
                offset += count
                currentBytes += count
                pendingBytes += count
                if (currentBytes == FILE_BYTES || pendingBytes == MAX_BYTES) finishCurrentFile()
            }
        }
    }

    fun finishProducer() = synchronized(lock) {
        if (producerFinished) return@synchronized
        producerFinished = true
        try {
            finishCurrentFile()
            readyFiles.close()
        } catch (e: Exception) {
            readyFiles.close(e)
            throw e
        }
    }

    suspend fun transferTo(
        destination: OutputStream,
        freeBytes: () -> Long?,
        onBytes: (Long) -> Unit,
    ) {
        var total = 0L
        var checkedBlock = -1L
        var destinationOffset = confirmedOffset
        val output = BufferedOutputStream(destination, OUTPUT_BUFFER_BYTES)
        try {
            for (file in readyFiles) {
                var fileBytes = 0L
                val marker = File(directory, file.name + ".offset")
                val segmentStart = if (marker.exists()) marker.readText().toLong() else destinationOffset.also { marker.writeText(it.toString()) }
                val skip = (confirmedOffset - segmentStart).coerceIn(0, file.length())
                FileInputStream(file).use { input ->
                    input.channel.position(skip)
                    fileBytes = skip
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        val spaceBlock = total / SPACE_CHECK_BYTES
                        if (spaceBlock != checkedBlock) {
                            checkedBlock = spaceBlock
                            freeBytes()?.let { if (it < MIN_FREE_BYTES) throw StorageFailure(CaptureEnd.StorageFull) }
                        }
                        storageIo { output.write(buffer, 0, count) }
                        fileBytes += count
                        val previous = total
                        total += count
                        if (total / MIB != previous / MIB) {
                            storageIo { output.flush() }
                            onBytes(total)
                        }
                    }
                }
                storageIo { output.flush() }
                synchronized(lock) {
                    check(file.delete()) { "Could not remove transferred PVR spool file" }
                    pendingBytes -= fileBytes
                    marker.delete()
                    destinationOffset += fileBytes - skip
                    PvrDiagnostics.event("phase=spool_commit pending=$pendingBytes")
                }
            }
            onBytes(total)
        } finally {
            try {
                storageIo { output.flush() }
            } finally {
                storageIo { output.close() }
            }
        }
    }

    private fun finishCurrentFile() {
        val output = currentOutput ?: return
        try {
            if (durable) (output as? FileOutputStream)?.fd?.sync()
            output.close()
            val file = currentFile!!
            check(readyFiles.trySend(file).isSuccess) { "PVR spool writer is not available" }
        } catch (e: IOException) {
            throw PvrSpoolStorageException("Could not finalize PVR spool file", e)
        } finally {
            currentOutput = null
            currentFile = null
            currentBytes = 0
        }
    }

    private companion object {
        const val MIB = 1L shl 20
        const val FILE_BYTES = 2L shl 20
        const val MAX_BYTES = 128L shl 20
        const val RESERVE_BYTES = 256L shl 20
        const val SPACE_CHECK_BYTES = 32L shl 20
        const val MIN_FREE_BYTES = 64L shl 20
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val OUTPUT_BUFFER_BYTES = 256 * 1024
    }
}

internal class PvrSpoolLimitException : IOException("PVR spool limit reached (128 MiB)")
internal class PvrSpoolReserveException : IOException("PVR spool stopped at the 256 MiB cache reserve")
internal class PvrSpoolStorageException(message: String, cause: Throwable) : IOException(message, cause)
