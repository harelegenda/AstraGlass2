package org.imdtv.iptvtv.recording

import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.login
import org.imdtv.iptvtv.data.source.streamRequest
import org.imdtv.iptvtv.data.source.isStalkerLink
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * One recording from start to its final row. [otherStreams] records whether another app stream was open at the start.
 * Stopping = cancelling the caller; what was saved is kept.
 */
suspend fun runRecording(id: Long, db: AppDatabase, store: RecordingStore, capture: StreamCapture, otherStreams: () -> Boolean,
                         now: () -> Long = System::currentTimeMillis, resolve: suspend (String) -> String = { it },
                         onRetryCategory: (RetryCategory) -> Unit = {}): RecStatus {
    val dao = db.recordingDao()
    val row = dao.get(id) ?: return RecStatus.FAILED
    suspend fun finish(status: RecStatus, reason: String?, location: String?, bytes: Long): RecStatus {
        // The row may have been deleted meanwhile; then there's nothing to write.
        dao.get(id)?.let {
            val finished = it.copy(status = status, statusReason = reason, actualEnd = now(), location = location, bytes = bytes)
            dao.update(finished)
            if (location != null) {
                try {
                    store.writeSidecar(location, finished.sidecar())
                } catch (e: Exception) {
                    Log.w(TAG, "couldn't write recording sidecar: $e")
                }
            }
        }
        return status
    }
    val ch = row.channelId?.let { db.channelDao().get(it) } ?: return finish(RecStatus.FAILED, "Channel no longer in the playlist", null, 0)
    val p = db.providerDao().get(ch.providerId) ?: return finish(RecStatus.FAILED, "Channel no longer in the playlist", null, 0)
    // The capture copies bytes as they come: an encrypted stream would make an unplayable file.
    ch.drmType?.let { return finish(RecStatus.FAILED, "This channel uses DRM ($it) and can't be recorded", null, 0) }
    // shortcut: a portal link is fetched once; if the capture has to reconnect after it expired, the recording ends as stream lost.
    val link = try { resolve(ch.streamUrl) } catch (e: CancellationException) { throw e } catch (e: Exception) {
        return finish(RecStatus.FAILED, "Failed — ${e.message ?: "no stream link"}", null, 0)
    }
    val request = streamRequest(link, p.userAgent, p.login())
    val others = otherStreams()
    val (location, raw) = try {
        store.create(recordingFileName(row.channelName, row.title, now()))
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        if (storageFailure(e) == CaptureEnd.StorageFull) return finish(RecStatus.FAILED, "Stopped — storage full", null, 0)
        Log.w(TAG, "can't create the recording file: $e")
        return finish(RecStatus.FAILED, "Failed — couldn't save to ${store.kind.label()}: ${e.message}", null, 0)
    }
    val out = Counting(raw)
    try {
        dao.update(row.copy(status = RecStatus.RECORDING, actualStart = now(), storage = store.kind, location = location))
    } catch (e: Exception) {
        val closeFailure = withContext(NonCancellable) { finishRecordingOutput(out) }
        if (closeFailure != null) Log.w(TAG, "couldn't close recording output after database failure: ${closeFailure::class.simpleName}")
        throw e
    }
    var writerFinalized = false
    var writerFailure: CaptureEnd? = null
    suspend fun done(status: RecStatus, reason: String?): RecStatus {
        if (out.count == 0L) { runCatching { store.delete(location) }; return finish(status, reason, null, 0) }
        return finish(status, reason, location, out.count)
    }
    return try {
        val end = try {
            capture.capture(request, out, row.scheduledEnd, store::freeBytes,
                shareDirectTs = !isStalkerLink(ch.streamUrl),
                providerId = p.id,
                recordingId = id,
                onBytes = { b -> runBlocking { dao.setBytes(id, b) } },
                onWriterFinalized = { failure -> writerFinalized = true; writerFailure = failure })
        } finally {
            withContext(NonCancellable) { capture.cleanupSpool(id) }
        }
        onRetryCategory(end.retryCategory)
        when (end) {
            CaptureEnd.Finished -> done(RecStatus.DONE, null)
            is CaptureEnd.StreamLost -> done(RecStatus.STOPPED, "Stopped — stream lost (${end.failure.displayCause()})")
            is CaptureEnd.Refused -> {
                val cause = end.failure?.displayCause() ?: end.code?.let { "HTTP $it" }
                done(RecStatus.FAILED, if (others) {
                    "Failed — another app stream was open" + (cause?.let { "; $it" } ?: "")
                } else {
                    "Failed — the channel didn't start" + (cause?.let { " ($it)" } ?: "")
                })
            }
            CaptureEnd.StorageFull -> done(RecStatus.STOPPED, "Stopped — storage full")
            is CaptureEnd.WriteError -> done(RecStatus.STOPPED, "Stopped — storage write failed")
            is CaptureEnd.StorageError -> done(RecStatus.STOPPED,
                if (end.full) "Stopped — storage full" else end.failure.storageReason())
            is CaptureEnd.Unsupported -> done(RecStatus.FAILED, "This channel can't be recorded (${end.why})")
        }
    } catch (e: CancellationException) {
        withContext(NonCancellable) {
            // Stopped at (or after) its end, e.g. handed over to the next programme on the channel: that's a finished one.
            val endedNormally = (dao.get(id)?.scheduledEnd ?: Long.MAX_VALUE) <= now() + 1_000
            val closeFailure = if (writerFinalized) writerFailure else finishRecordingOutput(out)
            if (closeFailure != null) done(RecStatus.STOPPED, closeFailure.storageReason())
            else done(if (endedNormally) RecStatus.DONE else RecStatus.STOPPED, null)
        }
        throw e
    } catch (e: Exception) {
        if (!writerFinalized) {
            val closeFailure = withContext(NonCancellable) { finishRecordingOutput(out) }
            if (closeFailure != null) Log.w(TAG, "couldn't close recording output after capture failure: ${closeFailure::class.simpleName}")
        }
        throw e
    }
}

fun RecStorage.label() = when (this) { RecStorage.INTERNAL -> "internal storage"; RecStorage.USB -> "the USB drive"; RecStorage.SMB -> "the network share" }

private class Counting(out: OutputStream) : FilterOutputStream(out) {
    var count = 0L
        private set
    override fun write(b: Int) { out.write(b); count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
}

private const val TAG = "IptvRecord"

/** Always attempt close after a failed final flush, retaining storage-full priority. */
internal fun finishRecordingOutput(out: OutputStream): CaptureEnd? {
    var failure: CaptureEnd? = null
    try { storageIo { out.flush() } } catch (e: StorageFailure) { failure = e.end }
    try { storageIo { out.close() } } catch (e: StorageFailure) {
        if (failure != CaptureEnd.StorageFull) failure = e.end
    }
    return failure
}

internal suspend fun prepareRecordingPart(id: Long, db: AppDatabase, now: Long) = db.withTransaction {
    val dao = db.recordingDao()
    val row = dao.get(id) ?: return@withTransaction
    if (row.location != null) {
        dao.insert(row.copy(id = 0, status = RecStatus.STOPPED, actualEnd = now,
            statusReason = "Stopped \u2014 recording continued in a new part"))
    }
    dao.update(row.copy(status = RecStatus.RECORDING, location = null, bytes = 0,
        actualStart = null, actualEnd = null, positionMs = 0, statusReason = null))
}

internal fun retryRecording(category: RetryCategory): Boolean = category == RetryCategory.TRANSIENT

private fun CaptureFailure.displayCause(): String = httpCode?.let { "HTTP $it" }
    ?: exceptionType?.let { "$it: $safeMessage" }
    ?: safeMessage

private fun CaptureEnd.storageReason(): String = when (this) {
    CaptureEnd.StorageFull -> "Stopped — storage full"
    is CaptureEnd.WriteError -> "Stopped — storage write failed"
    is CaptureEnd.StorageError -> if (full) "Stopped — storage full" else failure.storageReason()
    else -> "Stopped — storage write failed"
}

private fun CaptureFailure.storageReason(): String =
    "Stopped — ${exceptionType ?: "Storage error"}: $safeMessage"
