package org.imdtv.iptvtv.recording

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.imdtv.iptvtv.data.source.StreamRequest
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference

enum class CapturePhase { PLAYLIST, SEGMENT, DIRECT_STREAM, STORAGE }

enum class RetryCategory { NEVER, TRANSIENT }

data class CaptureFailure(
    val phase: CapturePhase,
    val httpCode: Int? = null,
    val exceptionType: String? = null,
    val safeMessage: String,
    val retryCategory: RetryCategory,
)

/** How a capture ended. Stopping is coroutine cancellation; the writer is drained before it propagates. */
sealed interface CaptureEnd {
    val retryCategory: RetryCategory
        get() = when (this) {
            is StreamLost -> failure.retryCategory
            is Refused -> failure?.retryCategory ?: RetryCategory.NEVER
            is StorageError -> failure.retryCategory
            else -> RetryCategory.NEVER
        }

    data object Finished : CaptureEnd
    data class StreamLost(val failure: CaptureFailure) : CaptureEnd
    data class Refused(val code: Int?, val failure: CaptureFailure? = null) : CaptureEnd
    data object StorageFull : CaptureEnd
    data class WriteError(val message: String) : CaptureEnd
    data class StorageError(val failure: CaptureFailure, val full: Boolean = false) : CaptureEnd
    data class Unsupported(val why: String) : CaptureEnd
    /** A byte range was requested, but the provider did not return partial content. */
    data object CantResume : CaptureEnd
}

/**
 * Saves a live stream as received: MPEG-TS bodies are copied, HLS media playlists are polled and their segments appended
 * in order. No remux. Never logs the URL or headers (they can hold the login).
 */
class StreamCapture(
    private val http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val retryForMs: Long = 60_000,
    private val sharedTsIngest: SharedTsIngest? = null,
) {
    internal var pvrSpoolManager: PvrSpoolManager? = null
    internal var durableSmbSpool = false
    internal var confirmedOffset = 0L

    private class WriteFailed(val end: CaptureEnd) : Exception()
    private class Ended(val end: CaptureEnd) : Exception()
    private class CaptureIOException(val failure: CaptureFailure) : IOException(failure.safeMessage)

    internal fun quarantineSpool(recordingId: Long) { pvrSpoolManager?.quarantine(recordingId) }

    internal suspend fun cleanupSpool(recordingId: Long) {
        val manager = pvrSpoolManager
        withContext(Dispatchers.IO) { manager?.cleanupRecording(recordingId, preservePending = durableSmbSpool) }
    }

    suspend fun capture(
        req: StreamRequest,
        out: OutputStream,
        deadline: Long,
        freeBytes: () -> Long?,
        shareDirectTs: Boolean = true,
        providerId: Long? = null,
        recordingId: Long? = null,
        onWriterFinalized: (CaptureEnd?) -> Unit = {},
        wholeFile: Boolean = false,
        from: Long = 0,
        refreshRequest: (suspend () -> StreamRequest)? = null,
        onBytes: (Long) -> Unit,
    ): CaptureEnd = captureInternal(req, out, deadline, freeBytes, shareDirectTs, providerId, recordingId,
        onWriterFinalized, wholeFile, from, refreshRequest, onBytes)

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun captureInternal(
        initialRequest: StreamRequest,
        out: OutputStream,
        deadline: Long,
        freeBytes: () -> Long?,
        shareDirectTs: Boolean,
        providerId: Long?,
        recordingId: Long?,
        onWriterFinalized: (CaptureEnd?) -> Unit,
        wholeFile: Boolean,
        from: Long,
        refreshRequest: (suspend () -> StreamRequest)?,
        onBytes: (Long) -> Unit,
    ): CaptureEnd =
        withContext(Dispatchers.IO) {
            var req = initialRequest
            var forbiddenRetries = 0
            val spoolManager = pvrSpoolManager
            val spool = try {
                if (!wholeFile && recordingId != null && spoolManager != null && (durableSmbSpool ||
                    shareDirectTs && isDirectTsUrl(req.url) && sharedTsIngest != null)) {
                    spoolManager.create(recordingId, durableSmbSpool, confirmedOffset)
                } else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val closeFailure = withContext(kotlinx.coroutines.NonCancellable) { finishRecordingOutput(out) }
                onWriterFinalized(closeFailure)
                return@withContext closeFailure?.let(::storageEnd) ?: storageExceptionEnd(e)
            }
            val activeCall = AtomicReference<Call?>()
            val activeSubscription = AtomicReference<SharedTsIngest.Subscription?>()
            val w = Writer(out, freeBytes, onBytes, if (durableSmbSpool) spool else null,
                cancelCall = {
                    activeCall.get()?.cancel()
                    activeSubscription.get()?.close()
                },
                sourceFailure = { if (spool == null) activeSubscription.get()?.failure else null })
            var phase = if (req.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true))
                CapturePhase.PLAYLIST else CapturePhase.DIRECT_STREAM
            var hls: HttpUrl? = null
            val seq = Seq()
            var failingSince: Long? = null
            var backoff = 1_000L
            var finalFailure: CaptureEnd? = null
            val result = try {
                if (req.url.substringBefore('?').endsWith(".mpd", ignoreCase = true))
                    throw Ended(CaptureEnd.Unsupported("DASH"))
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (clock() >= deadline) throw Ended(CaptureEnd.Finished)
                    try {
                        val before = w.total
                        val playlist = hls
                        if (playlist == null) {
                            phase = if (req.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true))
                                CapturePhase.PLAYLIST else CapturePhase.DIRECT_STREAM
                            val ingest = sharedTsIngest?.takeIf { !wholeFile && shareDirectTs && isDirectTsUrl(req.url) }
                            val parsed = if (ingest != null) {
                                val subscription = ingest.subscribe(req, TsIngestConsumer.CAPTURE, providerId, recordingId)
                                activeSubscription.set(subscription)
                                val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) {
                                    subscription.close()
                                }
                                try {
                                    val input = if (durableSmbSpool) null else spool?.newInput()
                                    if (input == null) {
                                        copy(subscription.inputStream(), w, deadline, CapturePhase.DIRECT_STREAM, null)
                                    } else {
                                        val producer = launch(Dispatchers.IO) {
                                            var producerFailure: IOException? = null
                                            try {
                                                while (true) {
                                                    val block = subscription.receive() ?: break
                                                    input.append(block)
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: IOException) {
                                                producerFailure = e
                                            } catch (e: Exception) {
                                                producerFailure = PvrSpoolStorageException("Could not stage PVR input", e)
                                            } finally {
                                                withContext(kotlinx.coroutines.NonCancellable) {
                                                    input.finish(producerFailure)
                                                }
                                            }
                                        }
                                        try {
                                            try {
                                                val spoolInput = input.inputStream()
                                                try {
                                                    copy(spoolInput, w, deadline, CapturePhase.DIRECT_STREAM, null)
                                                } finally {
                                                    spoolInput.close()
                                                }
                                            } catch (e: IOException) {
                                                if (e is PvrSpoolLimitException || e is PvrSpoolReserveException ||
                                                    e is PvrSpoolStorageException) {
                                                    throw CaptureIOException(CaptureFailure(
                                                        phase = CapturePhase.STORAGE,
                                                        exceptionType = e.javaClass.simpleName,
                                                        safeMessage = e.message ?: "PVR spool failed",
                                                        retryCategory = RetryCategory.NEVER,
                                                    ))
                                                }
                                                throw e
                                            }
                                        } finally {
                                            producer.cancel()
                                            producer.join()
                                        }
                                    }
                                    if (clock() < deadline) throw CaptureIOException(CaptureFailure(
                                        CapturePhase.DIRECT_STREAM, exceptionType = EOFException::class.java.simpleName,
                                        safeMessage = "Unexpected EOF", retryCategory = RetryCategory.TRANSIENT,
                                    ))
                                    null
                                } finally {
                                    cancellation?.dispose()
                                    activeSubscription.compareAndSet(subscription, null)
                                    subscription.close()
                                }
                            } else fetch(req, req.url.toHttpUrl(), phase, activeCall,
                                identity = wholeFile,
                                range = (from + w.accepted).takeIf { wholeFile && it > 0 && seq.last < 0 }) { r ->
                                if (!r.isSuccessful) throw responseFailure(phase, r.code,
                                    if (wholeFile) from + w.accepted > 0 else w.accepted > 0L)
                                // accepted includes queued writes: total may lag behind the HTTP reader.
                                if (wholeFile && from + w.accepted > 0 && seq.last < 0 && r.code != 206)
                                    throw Ended(CaptureEnd.CantResume)
                                val body = r.body!!.source()
                                body.request(16)
                                if (body.buffer.snapshot().utf8().removePrefix("\uFEFF").startsWith("#EXTM3U")) {
                                    phase = CapturePhase.PLAYLIST
                                    parseHls(body.readUtf8(), r.request.url)?.let { it to r.request.url }
                                } else {
                                    phase = CapturePhase.DIRECT_STREAM
                                    if (wholeFile) {
                                        // Preserve every byte so the file offset also is the HTTP Range offset.
                                        val buffer = ByteArray(16 * 1024)
                                        val input = body.inputStream()
                                        while (clock() < deadline) {
                                            val n = input.read(buffer)
                                            if (n < 0) break
                                            if (n > 0) w.write(buffer, n)
                                        }
                                        throw Ended(if (from + w.accepted == 0L) CaptureEnd.Refused(null) else CaptureEnd.Finished)
                                    }
                                    copy(body.inputStream(), w, deadline, phase, r.body?.contentType()?.toString())
                                    if (clock() < deadline) {
                                        val failure = CaptureFailure(
                                            CapturePhase.DIRECT_STREAM, exceptionType = EOFException::class.java.simpleName,
                                            safeMessage = "Unexpected EOF", retryCategory = RetryCategory.TRANSIENT,
                                        )
                                        if (w.accepted == 0L) throw Ended(CaptureEnd.Refused(null, failure))
                                        throw CaptureIOException(failure)
                                    }
                                    null
                                }
                            }
                            when (val p = parsed?.first) {
                                is Hls.Master -> { phase = CapturePhase.PLAYLIST; hls = p.variants.maxBy { it.bandwidth }.url }
                                is Hls.Media -> { phase = CapturePhase.PLAYLIST; hls = parsed.second; appendMedia(p, req, w, seq, deadline, activeCall, wholeFile, refreshRequest != null) { phase = it } }
                                null -> Unit
                            }
                        } else {
                            phase = CapturePhase.PLAYLIST
                            val media = fetch(req, playlist, phase, activeCall) { r ->
                                if (!r.isSuccessful) throw responseFailure(phase, r.code, w.accepted > 0L)
                                parseHls(r.body!!.string(), r.request.url) as? Hls.Media
                                    ?: throw IOException("Invalid HLS media playlist")
                            }
                            appendMedia(media, req, w, seq, deadline, activeCall, wholeFile, refreshRequest != null) { phase = it }
                            if (clock() < deadline) sleep((media.targetSec * 500L).coerceIn(1_000, 6_000))
                        }
                        if (w.total > before) { failingSince = null; backoff = 1_000 }
                    } catch (e: IOException) {
                        w.throwIfFailed()
                        val failure = (e as? SharedTsIngestException)?.failure
                            ?: (e as? CaptureIOException)?.failure ?: ioFailure(phase, e)
                        if (failure.httpCode == 403) {
                            if (refreshRequest != null && forbiddenRetries < 2 && clock() < deadline) {
                                forbiddenRetries++
                                PvrDiagnostics.event("phase=http_403_refresh attempt=$forbiddenRetries")
                                sleep(1_000L * forbiddenRetries)
                                if (clock() >= deadline) throw Ended(CaptureEnd.Finished)
                                val fresh = try {
                                    withTimeoutOrNull(15_000L) { refreshRequest() }
                                } catch (cancel: CancellationException) { throw cancel }
                                catch (_: Exception) { null }
                                if (fresh == null) throw Ended(if (w.accepted == 0L && from == 0L)
                                    CaptureEnd.Refused(403, failure) else CaptureEnd.StreamLost(failure))
                                req = fresh
                                hls = null
                                continue
                            }
                            throw Ended(if (w.accepted == 0L && from == 0L)
                                CaptureEnd.Refused(403, failure) else CaptureEnd.StreamLost(failure))
                        }
                        if (failure.phase == CapturePhase.STORAGE) {
                            throw Ended(CaptureEnd.StorageError(failure))
                        }
                        if (w.accepted == 0L && from == 0L) throw Ended(CaptureEnd.Refused(failure.httpCode, failure))
                        hls = null
                        val since = failingSince ?: clock().also { failingSince = it }
                        if (clock() - since >= retryForMs) throw Ended(CaptureEnd.StreamLost(failure))
                        Log.i(TAG, "stream dropped: ${failure.summary()}")
                        PvrDiagnostics.event("phase=stream_reconnect ${failure.summary()}")
                        sleep(backoff)
                        backoff = (backoff * 2).coerceAtMost(10_000)
                    }
                }
                @Suppress("UNREACHABLE_CODE") CaptureEnd.Finished
            } catch (e: Ended) {
                e.end
            } catch (e: WriteFailed) {
                e.end
            } catch (e: StorageFailure) {
                storageEnd(e.end)
            } finally {
                finalFailure = withContext(kotlinx.coroutines.NonCancellable) { w.finish() }
                onWriterFinalized(finalFailure)
            }
            when {
                result is CaptureEnd.StorageError || result == CaptureEnd.StorageFull -> result
                finalFailure != null -> finalFailure!!
                else -> result
            }
        }

    private class Seq(var last: Long = -1L)

    /** Appends the segments after [seq]; updates it after each segment written. */
    private suspend fun appendMedia(
        m: Hls.Media,
        req: StreamRequest,
        w: Writer,
        seq: Seq,
        deadline: Long,
        activeCall: AtomicReference<Call?>,
        wholeFile: Boolean = false,
        refreshForbidden: Boolean = false,
        setPhase: (CapturePhase) -> Unit,
    ) {
        m.unsupported?.let { throw Ended(CaptureEnd.Unsupported(it)) }
        val newest = m.firstSeq + m.segments.size - 1
        if (seq.last > newest) seq.last = m.firstSeq - 1
        m.segments.forEachIndexed { i, url ->
            val n = m.firstSeq + i
            if (n <= seq.last) return@forEachIndexed
            if (clock() >= deadline) return
            setPhase(CapturePhase.SEGMENT)
            fetch(req, url, CapturePhase.SEGMENT, activeCall) { r ->
                if (r.isSuccessful) copy(r.body!!.byteStream(), w, Long.MAX_VALUE, CapturePhase.SEGMENT,
                    r.body?.contentType()?.toString())
                else if (r.code == 403 && refreshForbidden)
                    throw responseFailure(CapturePhase.SEGMENT, r.code, w.accepted > 0L)
                else Log.i(TAG, "segment skipped: HTTP ${r.code}")
            }
            seq.last = n
            setPhase(CapturePhase.PLAYLIST)
        }
        if (m.ended) {
            val failure = CaptureFailure(
                phase = CapturePhase.PLAYLIST,
                safeMessage = "HLS playlist ended",
                retryCategory = if (w.accepted == 0L) RetryCategory.NEVER else RetryCategory.TRANSIENT,
            )
            throw Ended(if (w.accepted == 0L) CaptureEnd.Refused(null, failure)
                else if (wholeFile) CaptureEnd.Finished else CaptureEnd.StreamLost(failure))
        }
    }

    private suspend fun copy(
        input: InputStream,
        w: Writer,
        deadline: Long,
        phase: CapturePhase,
        contentType: String?,
    ) {
        val declaredTs = contentType?.substringBefore(';')?.trim()?.let {
            it.equals("video/mp2t", ignoreCase = true) ||
                it.equals("application/mp2t", ignoreCase = true)
        } == true
        val declaredNonTs = contentType?.substringBefore(';')?.trim()?.let {
            listOf("video/mp4", "audio/mp4", "application/mp4", "audio/aac", "audio/aacp", "audio/mpeg")
                .any { type -> it.equals(type, ignoreCase = true) }
        } == true
        val framed = try {
            TsCaptureFramer().copy(input, declaredTs, declaredNonTs, { clock() < deadline }) { block ->
                w.write(block, block.size)
            }
        } catch (_: TsSyncLostException) {
            throw Ended(CaptureEnd.Refused(null, CaptureFailure(
                phase = phase,
                exceptionType = "TsSyncLost",
                safeMessage = "MPEG-TS sync lost",
                retryCategory = if (w.accepted > 0L) RetryCategory.TRANSIENT else RetryCategory.NEVER,
            )))
        }
        if (!framed && declaredTs) {
            throw Ended(CaptureEnd.Refused(null, CaptureFailure(
                phase = phase,
                exceptionType = "TsSyncNotFound",
                safeMessage = "MPEG-TS sync not found",
                retryCategory = RetryCategory.NEVER,
            )))
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    /** Runs [use] on the response; a stop cancels the call so a blocked read returns at once. */
    private suspend fun <T> fetch(
        req: StreamRequest,
        url: HttpUrl,
        phase: CapturePhase,
        activeCall: AtomicReference<Call?>,
        range: Long? = null,
        identity: Boolean = false,
        use: suspend (Response) -> T,
    ): T {
        val call = http.newCall(Request.Builder().url(url).apply {
            req.headers.forEach { (k, v) -> header(k, v) }
            if (identity) header("Accept-Encoding", "identity")
            range?.let { header("Range", "bytes=$it-") }
        }.build())
        activeCall.set(call)
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) { call.cancel() }
        try {
            return call.execute().use { response -> use(response) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (e is CaptureIOException) throw e
            throw CaptureIOException(ioFailure(phase, e))
        } finally {
            activeCall.compareAndSet(call, null)
            handle?.dispose()
        }
    }

    private inner class Writer(
        private val out: OutputStream,
        private val freeBytes: () -> Long?,
        private val onBytes: (Long) -> Unit,
        private val spool: PvrSpool?,
        private val cancelCall: () -> Unit,
        private val sourceFailure: () -> kotlinx.coroutines.Deferred<IOException>?,
    ) {
        private val queue = Channel<ByteArray>(QUEUE_CAPACITY)
        private val failure = CompletableDeferred<CaptureEnd>()
        private val completed = CompletableDeferred<CaptureEnd?>()
        private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile var total = 0L
            private set
        @Volatile var accepted = 0L
            private set
        private var checkedBlock = -1L
        @Volatile private var spoolTransferFailure: CaptureEnd.StorageError? = null
        private val spoolTransfer = spool?.let { pvrSpool ->
            workerScope.launch {
                try {
                    pvrSpool.transferTo(out, freeBytes) { bytes ->
                        total = bytes
                        onBytes(bytes)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val end = if (e is StorageFailure) storageEnd(e.end) else storageExceptionEnd(e)
                    spoolTransferFailure = end
                    signalFailure(end)
                }
            }
        }
        private val worker = workerScope.launch {
            var end: CaptureEnd? = null
            try {
                for (block in queue) writeBlock(block)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StorageFailure) {
                end = storageEnd(e.end)
                signalFailure(end)
            } catch (e: WriteFailedException) {
                end = storageEnd(e.end)
                signalFailure(end)
            } catch (e: Exception) {
                end = storageExceptionEnd(e)
                signalFailure(end)
            } finally {
                if (spool != null) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        try {
                            spool.finishProducer()
                        } catch (e: Exception) {
                            end = chooseStorageFailure(end, storageExceptionEnd(e))
                        }
                        try {
                            spoolTransfer?.join()
                        } catch (e: Exception) {
                            end = chooseStorageFailure(end, storageExceptionEnd(e))
                        }
                        end = chooseStorageFailure(end, spoolTransferFailure)
                    }
                } else {
                    try {
                        storageIo { out.flush() }
                    } catch (e: StorageFailure) {
                        end = chooseStorageFailure(end, storageEnd(e.end))
                    }
                    try {
                        storageIo { out.close() }
                    } catch (e: StorageFailure) {
                        end = chooseStorageFailure(end, storageEnd(e.end))
                    }
                }
                if (end != null) signalFailure(end)
                completed.complete(end)
                workerScope.cancel()
            }
        }

        suspend fun write(buffer: ByteArray, length: Int) {
            if (failure.isCompleted) throw WriteFailed(failure.await())
            val block = buffer.copyOf(length)
            try {
                select<Unit> {
                    queue.onSend(block) {}
                    failure.onAwait { throw WriteFailed(it) }
                    sourceFailure()?.onAwait { throw it }
                }
                accepted += length
            } catch (e: ClosedSendChannelException) {
                throw WriteFailed(failure.await())
            }
        }

        suspend fun throwIfFailed() {
            if (failure.isCompleted) throw WriteFailed(failure.await())
        }

        suspend fun finish(): CaptureEnd? {
            queue.close()
            val drained = withTimeoutOrNull(if (durableSmbSpool) 240_000L else WRITER_FINISH_TIMEOUT_MS) {
                worker.join()
                true
            } ?: false
            if (!drained) {
                val timedOut = CaptureEnd.StorageError(CaptureFailure(
                    phase = CapturePhase.STORAGE,
                    exceptionType = "WriterTimeout",
                    safeMessage = "Writer drain timed out",
                    retryCategory = RetryCategory.NEVER,
                ))
                signalFailure(timedOut)
                worker.cancel()
                workerScope.cancel()
                return timedOut
            }
            return completed.await()
        }

        private fun writeBlock(block: ByteArray) {
            if (spool != null) {
                spool.append(block)
                return
            }
            val spaceBlock = total / SPACE_CHECK
            if (spaceBlock != checkedBlock) {
                checkedBlock = spaceBlock
                freeBytes()?.let {
                    if (it < MIN_FREE) throw WriteFailedException(CaptureEnd.StorageFull)
                }
            }
            try {
                storageIo { out.write(block, 0, block.size) }
            } catch (e: StorageFailure) {
                throw e
            }
            val before = total
            total += block.size
            if (total / MIB != before / MIB) {
                storageIo { out.flush() }
                onBytes(total)
            }
        }

        private fun signalFailure(end: CaptureEnd?) {
            if (end != null && failure.complete(end)) {
                queue.cancel()
                cancelCall()
            }
        }
    }

    private class WriteFailedException(val end: CaptureEnd) : Exception()

    private fun responseFailure(phase: CapturePhase, code: Int, hasData: Boolean): Exception {
        val failure = CaptureFailure(
            phase = phase,
            httpCode = code,
            safeMessage = "HTTP $code",
            retryCategory = if (retryableHttp(code)) RetryCategory.TRANSIENT else RetryCategory.NEVER,
        )
        return if (code == 403) CaptureIOException(failure) else if (!hasData) Ended(CaptureEnd.Refused(code, failure)) else CaptureIOException(failure)
    }

    private fun ioFailure(phase: CapturePhase, error: IOException): CaptureFailure {
        val message = when (error) {
            is SocketTimeoutException -> "Socket timeout"
            is EOFException -> "Unexpected EOF"
            is ConnectException -> "Connection failed"
            is ProtocolException -> "HTTP protocol failure"
            is SocketException -> "Network connection failed"
            else -> "I/O failure"
        }
        return CaptureFailure(phase, exceptionType = error.javaClass.simpleName, safeMessage = message,
            retryCategory = RetryCategory.TRANSIENT)
    }

    private fun storageEnd(end: CaptureEnd): CaptureEnd.StorageError = when (end) {
        CaptureEnd.StorageFull -> CaptureEnd.StorageError(CaptureFailure(
            CapturePhase.STORAGE, exceptionType = "StorageFailure", safeMessage = "Storage full",
            retryCategory = RetryCategory.NEVER,
        ), full = true)
        is CaptureEnd.WriteError -> CaptureEnd.StorageError(CaptureFailure(
            CapturePhase.STORAGE, exceptionType = "StorageFailure", safeMessage = end.message,
            retryCategory = if (end.message.startsWith("SmbRecoveryRequired")) RetryCategory.TRANSIENT else RetryCategory.NEVER,
        ))
        is CaptureEnd.StorageError -> end
        else -> CaptureEnd.StorageError(CaptureFailure(
            CapturePhase.STORAGE, exceptionType = "StorageFailure", safeMessage = "Storage write failed",
            retryCategory = RetryCategory.NEVER,
        ))
    }

    private fun storageExceptionEnd(error: Exception): CaptureEnd.StorageError {
        PvrDiagnostics.failure(error)
        return CaptureEnd.StorageError(CaptureFailure(
        phase = CapturePhase.STORAGE,
        exceptionType = error.javaClass.simpleName,
        safeMessage = PvrDiagnostics.describe(error),
        retryCategory = RetryCategory.NEVER,
    ))

    }

    private fun chooseStorageFailure(old: CaptureEnd?, next: CaptureEnd.StorageError?): CaptureEnd? =
        if (next == null || old is CaptureEnd.StorageError && old.full) old else next

    private fun retryableHttp(code: Int) = code == 408 || code == 425 || code == 429 || code in 500..599

    private fun isDirectTsUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return (parsed.scheme == "http" || parsed.scheme == "https") &&
            parsed.encodedPath.substringAfterLast('/').endsWith(".ts", ignoreCase = true)
    }

    private fun CaptureFailure.summary(): String = httpCode?.let { "HTTP $it" }
        ?: listOfNotNull(exceptionType, safeMessage).joinToString(": ")

    private companion object {
        const val TAG = "IptvRecord"
        const val MIB = 1L shl 20
        const val SPACE_CHECK = 32 * MIB
        const val MIN_FREE = 64 * MIB
        const val QUEUE_CAPACITY = 16
        const val WRITER_FINISH_TIMEOUT_MS = 65_000L
    }
}
