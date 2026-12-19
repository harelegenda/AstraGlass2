package org.imdtv.iptvtv.player.timeshift

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import kotlinx.coroutines.*
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.imdtv.iptvtv.data.settings.*
import org.imdtv.iptvtv.data.source.StreamRequest
import org.imdtv.iptvtv.recording.*
import java.io.*
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class RemoteSegment(val url: HttpUrl, val durationMs: Long, val sequence: Long, val discontinuity: Boolean)
internal fun mediaSegments(text: String, base: HttpUrl): List<RemoteSegment> {
    require(text.trimStart().startsWith("#EXTM3U"))
    // Keep step one deliberately narrow: muxed, complete MPEG-TS segments only.
    require(!text.contains("#EXT-X-MAP:") && !text.contains("#EXT-X-BYTERANGE:") &&
        !text.contains("#EXT-X-PART:") && !text.contains("#EXT-X-MEDIA:") &&
        !text.contains("#EXT-X-SKIP:") && !text.contains("#EXT-X-I-FRAMES-ONLY"))
    require(text.lineSequence().none { it.startsWith("#EXT-X-KEY:") && !it.contains("METHOD=NONE") })
    var seq = text.lineSequence().firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }?.substringAfter(':')?.trim()?.toLong() ?: 0
    var duration = 0L
    var discontinuity = false
    return buildList {
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF:") -> duration = (l.substringAfter(':').substringBefore(',').toDouble() * 1000).toLong()
                l == "#EXT-X-DISCONTINUITY" -> discontinuity = true
                l.isNotEmpty() && !l.startsWith("#") -> {
                    require(duration > 0)
                    add(RemoteSegment(base.resolve(l) ?: error("URI"), duration, seq++, discontinuity))
                    duration = 0; discontinuity = false
                }
            }
        }
    }
}

internal enum class TimeshiftFailurePhase { PLAYLIST, SEGMENT, TS_STREAM, STORAGE }
internal data class TimeshiftFailure(val phase: TimeshiftFailurePhase, val httpStatus: Int?, val cause: Exception) {
    val connectionRejected get() = httpStatus in setOf(401, 403, 429, 503)
}
private class TimeshiftHttpException(val status: Int, val phase: TimeshiftFailurePhase) : IOException("Timeshift HTTP $status")
private class TimeshiftStorageException(cause: Exception) : IOException(cause)
private inline fun <T> storageOperation(block: () -> T): T = try { block() }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { throw TimeshiftStorageException(e) }
internal const val TIMESHIFT_START_RESERVE_MS = 3600L
internal const val TIMESHIFT_LIVE_OFFSET_MS = 2400L
internal fun timeshiftReady(segments: List<Segment>) =
    segments.size >= 3 && segments.sumOf { it.durationMs } >= TIMESHIFT_START_RESERVE_MS
// GOP boundaries may exceed the TS target. Keep two complete segment durations in reserve.
internal fun timeshiftLiveOffset(segments: List<Segment>) =
    maxOf(TIMESHIFT_LIVE_OFFSET_MS, (segments.maxOfOrNull { it.durationMs } ?: 0L) * 2)

data class TimeshiftUiState(
    val canTimeshift: Boolean = false,
    val isPreparing: Boolean = false,
    val isActive: Boolean = false, val isPaused: Boolean = false, val liveOffsetMs: Long = 0,
    val positionMs: Long = 0, val bufferDurationMs: Long = 0, val isAtLiveEdge: Boolean = true,
    val storageTarget: TimeshiftTarget = TimeshiftTarget.DEVICE, val bufferTrimmedNotice: Boolean = false,
)

@androidx.annotation.OptIn(UnstableApi::class)
internal class HlsTimeshiftEngine(private val storage: TimeshiftStorage, val target: TimeshiftTarget,
    private val preset: TimeshiftPreset, private val req: StreamRequest,
    private val spoolRoot: File = File(System.getProperty("java.io.tmpdir"), "astraglass-timeshift-spool")) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val window = TimeshiftWindow(storage, preset.durationMs, preset.maxBytes)
    private var sharedTsIngest: SharedTsIngest? = null
    private var sharedTsProviderId: Long? = null
    @Volatile private var activeSubscription: SharedTsIngest.Subscription? = null
    private var job: Job? = null
    private var staging: TimeshiftSpool? = null
    @Volatile private var phase = TimeshiftFailurePhase.STORAGE
    val uri: Uri = Uri.parse("timeshift://session/index.m3u8")
    val segments get() = window.snapshot()
    fun shareDirectTs(ingest: SharedTsIngest?, providerId: Long?) {
        sharedTsIngest = ingest
        sharedTsProviderId = providerId
    }
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun <T> fetch(url: HttpUrl, use: suspend (Response) -> T): T {
        val requestPhase = phase
        val call = http.newCall(Request.Builder().url(url).apply { req.headers.forEach { (k, v) -> header(k, v) } }.build())
        val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) { call.cancel() }
        try { return call.execute().use { if (!it.isSuccessful) throw TimeshiftHttpException(it.code, requestPhase); use(it) } } finally { cancellation?.dispose(); call.cancel() }
    }
    fun start(ready: () -> Unit, failed: (TimeshiftFailure) -> Unit) {
        job = scope.launch {
            try {
                if (!req.url.toHttpUrl().encodedPath.endsWith(".m3u8", true)) {
                    captureTs(ready); return@launch
                }
                var media = req.url.toHttpUrl()
                var lastSequence: Long? = null
                var id = 0L
                var startMs = 0L
                var discontinuitySequence = 0L
                var announced = false
                val recovery = StreamRecovery()
                while (isActive) {
                    try {
                        phase = TimeshiftFailurePhase.PLAYLIST
                        val fetched = fetch(media) { it.body!!.string() to it.request.url }
                        val text = fetched.first
                        media = fetched.second
                        val parsed = parseHls(text, media)
                        if (parsed is Hls.Master) {
                            require(!text.contains("#EXT-X-MEDIA:"))
                            media = parsed.variants.minBy { it.bandwidth }.url
                            continue
                        }
                        val list = mediaSegments(text, media)
                        val reset = lastSequence?.let { last -> list.lastOrNull()?.sequence?.let { it < last } } == true
                        if (reset) lastSequence = null
                        for (s in list) {
                            if (lastSequence?.let { s.sequence <= it } == true) continue
                            val name = "$id.ts"
                            // Reserve the entire bounded segment before downloading. Unknown lengths are
                            // capped at 16 MiB; this also bounds temporary and in-flight disk usage.
                            phase = TimeshiftFailurePhase.SEGMENT
                            var published = false
                            try { fetch(s.url) { response ->
                                val length = response.body!!.contentLength()
                                val cap = if (length >= 0) length else minOf(16L shl 20, preset.maxBytes)
                                require(cap in 1..preset.maxBytes)
                                storageOperation {
                                    window.makeRoom(cap, s.durationMs)
                                    check(storage.freeBytes() >= RESERVE_BYTES + cap)
                                }
                                var bytes = 0L
                                // Four 64 KiB blocks maximum queued between provider and SMB writer.
                                coroutineScope {
                                    val queue = Channel<ByteArray>(4)
                                    val writer = async(Dispatchers.IO) {
                                        try {
                                            storageOperation {
                                                storage.output(name).buffered(256 * 1024).use { out ->
                                                    for (block in queue) out.write(block)
                                                }
                                            }
                                        } finally { queue.cancel() }
                                    }
                                    try {
                                        response.body!!.byteStream().use { input ->
                                            while (true) {
                                                ensureActive()
                                                val block = ByteArray(64 * 1024)
                                                val n = input.read(block)
                                                if (n < 0) break
                                                bytes += n
                                                check(bytes <= cap)
                                                if (bytes == n.toLong()) check(n >= 1 && block[0] == 0x47.toByte())
                                                queue.send(if (n == block.size) block else block.copyOf(n))
                                            }
                                        }
                                        queue.close(); writer.await()
                                    } finally { queue.cancel() }
                                }
                                if (bytes == 0L || (length >= 0 && bytes != length)) throw EOFException("Incomplete HLS segment")
                                val discontinuity = s.discontinuity || (reset && lastSequence == null) || lastSequence?.let { s.sequence != it + 1 } == true
                                if (discontinuity) discontinuitySequence++
                                storageOperation { window.publish(Segment(id++, s.durationMs, bytes, startMs, discontinuity, discontinuitySequence)) }
                                startMs += s.durationMs
                                published = true
                            } } finally {
                                if (!published) storageOperation { storage.delete(name) }
                            }
                            recovery.reset()
                            lastSequence = s.sequence
                            if (!announced && timeshiftReady(segments)) { announced = true; withContext(Dispatchers.Main) { ready() } }
                        }
                        check(!text.contains("#EXT-X-ENDLIST"))
                        delay(1500)
                    } catch (e: IOException) {
                        recovery.retry(e)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val failurePhase = when (e) {
                    is TimeshiftHttpException -> e.phase
                    is TimeshiftStorageException -> TimeshiftFailurePhase.STORAGE
                    else -> phase
                }
                withContext(Dispatchers.Main) { failed(TimeshiftFailure(failurePhase, (e as? TimeshiftHttpException)?.status, e)) }
            }
        }
    }
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun captureTs(ready: () -> Unit) = coroutineScope {
        data class Pending(val staged: StagedTsFile, val durationMs: Long, val discontinuity: Boolean)
        val stage = staging ?: TimeshiftSpool(spoolRoot, preset.maxBytes).also { staging = it }
        val queue = Channel<Pending>(Channel.UNLIMITED)
        val writer = launch(Dispatchers.IO) {
            var id = 0L; var time = 0L; var discontinuities = 0L; var announced = false
            try {
                for (pending in queue) {
                    val size = pending.staged.bytes
                    storageOperation {
                        window.makeRoom(size, pending.durationMs)
                        check(storage.freeBytes() >= RESERVE_BYTES + size)
                        storage.output("$id.ts").buffered(256 * 1024).use { out ->
                            pending.staged.file.inputStream().buffered().use { it.copyTo(out, 256 * 1024) }
                        }
                        if (pending.discontinuity) discontinuities++
                        window.publish(Segment(id++, pending.durationMs, size, time, pending.discontinuity, discontinuities))
                        stage.delete(pending.staged)
                    }
                    time += pending.durationMs
                    if (!announced && timeshiftReady(segments)) { announced = true; withContext(Dispatchers.Main) { ready() } }
                }
            } finally { queue.cancel() }
        }
        try {
            val recovery = StreamRecovery()
            while (isActive) {
                var first = true
                try {
                    phase = TimeshiftFailurePhase.TS_STREAM
                    val ingest = sharedTsIngest?.takeIf { directTsUrl(req.url) }
                    if (ingest != null) {
                        val subscription = ingest.subscribe(req, TsIngestConsumer.TIMESHIFT, sharedTsProviderId)
                        activeSubscription = subscription
                        val input = stage.newInput()
                        val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) {
                            subscription.close()
                            // TsSegmenter reads synchronously. Wake its channel-backed input before joining it.
                            input.finish(IOException("Timeshift capture cancelled"))
                        }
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
                                producerFailure = TimeshiftSpoolException("Could not stage timeshift input", e)
                            } finally {
                                withContext(NonCancellable) { input.finish(producerFailure) }
                            }
                        }
                        try {
                            val spoolInput = input.inputStream()
                            try {
                                TsSegmenter().read(spoolInput) { chunk ->
                                    ensureActive()
                                    val staged = stage.stage(chunk.bytes)
                                    queue.send(Pending(staged, chunk.durationMs, first))
                                    first = false; recovery.reset()
                                }
                            } finally {
                                spoolInput.close()
                            }
                            ensureActive()
                            producer.join()
                        } finally {
                            cancellation?.dispose()
                            activeSubscription = null
                            subscription.close()
                            producer.cancel()
                            producer.join()
                        }
                    } else fetch(req.url.toHttpUrl()) { response ->
                        TsSegmenter().read(response.body!!.byteStream()) { chunk ->
                            ensureActive()
                            val staged = stage.stage(chunk.bytes)
                            queue.send(Pending(staged, chunk.durationMs, first))
                            first = false; recovery.reset()
                        }
                    }
                    throw IOException("TS connection ended")
                } catch (e: CancellationException) { throw e }
                catch (e: IOException) {
                    recovery.retry(e)
                }
            }
        } finally { queue.close(); writer.cancelAndJoin() }
    }
    // Release the old provider subscription before starting a replacement session.
    fun cancelNow() { activeSubscription?.close(); scope.cancel(); http.dispatcher.cancelAll() }

    private class StreamRecovery {
        private var since: Long? = null
        private var attempt = 0
        fun reset() { since = null; attempt = 0 }
        suspend fun retry(error: IOException) {
            if (error is TimeshiftStorageException || error is TimeshiftSpoolException) throw error
            if (error is SharedTsIngestException &&
                (error.failure.phase == CapturePhase.STORAGE || error.failure.retryCategory == RetryCategory.NEVER)) throw error
            if (error is TimeshiftHttpException && error.status !in setOf(408, 425, 429) && error.status !in 500..599) throw error
            val now = System.nanoTime() / 1_000_000
            val started = since ?: now.also { since = it }
            val remaining = 20_000L - (now - started)
            if (remaining <= 0) throw error
            delay(minOf(longArrayOf(500, 1_000, 2_000, 3_000)[attempt.coerceAtMost(3)], remaining))
            attempt++
            currentCoroutineContext().ensureActive()
        }
    }
    suspend fun close() {
        cancelNow()
        withContext(NonCancellable + Dispatchers.IO) {
            window.closeReaders()
            job?.join()
            staging?.close()
            staging = null
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
            storage.close()
        }
    }
    fun factory(): DataSource.Factory = DataSource.Factory {
        object : BaseDataSource(true) {
            private var input: InputStream? = null
            private var current: Uri? = null
            private var remaining = C.LENGTH_UNSET.toLong()
            override fun open(dataSpec: DataSpec): Long {
                transferInitializing(dataSpec)
                val name = dataSpec.uri.lastPathSegment ?: error("URI")
                if (name == "index.m3u8") {
                    val bytes = playlist(segments).toByteArray(Charsets.UTF_8)
                    require(dataSpec.position <= bytes.size)
                    input = ByteArrayInputStream(bytes, dataSpec.position.toInt(), bytes.size - dataSpec.position.toInt())
                    remaining = bytes.size - dataSpec.position
                } else {
                    val segment = segments.first { it.name == name }
                    require(dataSpec.position in 0..segment.bytes)
                    input = window.input(name, dataSpec.position)
                    remaining = segment.bytes - dataSpec.position
                }
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
                current = dataSpec.uri; transferStarted(dataSpec)
                return remaining
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (remaining == 0L) return C.RESULT_END_OF_INPUT
                val n = input!!.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
                if (n > 0) { remaining -= n; bytesTransferred(n) }
                return n
            }
            override fun getUri() = current
            override fun close() { try { input?.close() } finally { input = null; if (current != null) { current = null; transferEnded() } } }
        }
    }
    companion object {
        private fun directTsUrl(url: String): Boolean {
            val parsed = url.toHttpUrl()
            return (parsed.scheme == "http" || parsed.scheme == "https") &&
                parsed.encodedPath.substringAfterLast('/').endsWith(".ts", ignoreCase = true)
        }

        fun create(context: Context, settings: AppSettings, req: StreamRequest): HlsTimeshiftEngine {
            val id = UUID.randomUUID().toString()
            val spoolRoot = File(context.cacheDir, "timeshift_spool")
            TimeshiftSpool.cleanupRootOnce(spoolRoot)
            val storage = when (settings.timeshiftTarget) {
                TimeshiftTarget.DEVICE -> LocalTimeshiftStorage(File(context.cacheDir, "timeshift"), id)
                TimeshiftTarget.USB -> {
                    val usb = usbDirs(context).firstOrNull { settings.recordUsbPath == null || it.path == settings.recordUsbPath }
                        ?: throw IOException("USB unavailable")
                    LocalTimeshiftStorage(File(usb.parentFile, "timeshift"), id)
                }
                TimeshiftTarget.SMB -> {
                    val s = SmbSettings(settings.smbServer, settings.smbShare, settings.smbFolder, settings.smbUser, settings.smbPassword)
                    require(s.complete)
                    SmbTimeshiftStorage(s, id)
                }
            }
            try { check(storage.freeBytes() >= RESERVE_BYTES) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { storage.close(); throw e }
            return HlsTimeshiftEngine(storage, settings.timeshiftTarget, settings.timeshiftPreset, req, spoolRoot)
        }
    }
}
