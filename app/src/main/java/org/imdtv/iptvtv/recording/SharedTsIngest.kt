package org.imdtv.iptvtv.recording

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.imdtv.iptvtv.data.source.StreamRequest
import java.io.IOException
import java.io.InputStream

enum class TsIngestConsumer { PLAYER, CAPTURE, TIMESHIFT }

class SharedTsIngestException(val failure: CaptureFailure) : IOException(failure.safeMessage)

/**
 * Fans one direct TS HTTP response out to bounded, independent subscribers.
 * The OkHttp client is shared with the rest of the app, so its timeouts and defaults stay consistent.
 */
class SharedTsIngest(
    private val http: OkHttpClient,
    private val queueCapacity: Int = QUEUE_CAPACITY,
) : AutoCloseable {
    internal data class Key(val url: String, val headers: List<Pair<String, String>>)

    internal inner class Source(val key: Key, val request: StreamRequest) {
        val subscribers = LinkedHashSet<Subscription>()
        var call: Call? = null
        var job: Job? = null
    }

    inner class Subscription internal constructor(
        internal val source: Source,
        val consumer: TsIngestConsumer,
        val providerId: Long?,
        val recordingId: Long?,
    ) : AutoCloseable {
        private val queue = Channel<ByteArray>(queueCapacity)
        val failure = CompletableDeferred<IOException>()
        @Volatile private var closed = false

        suspend fun receive(): ByteArray? {
            val result = queue.receiveCatching()
            val cause = result.exceptionOrNull()
            if (cause != null) {
                if (cause is CancellationException && closed) throw IOException("TS subscriber closed", cause)
                throw cause
            }
            return result.getOrNull()
        }

        fun inputStream(): InputStream = object : InputStream() {
            private var block = ByteArray(0)
            private var position = 0

            override fun read(): Int {
                val single = ByteArray(1)
                return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                while (position == block.size) {
                    block = runBlocking { receive() } ?: return -1
                    position = 0
                }
                val count = minOf(length, block.size - position)
                block.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }

            override fun close() = this@Subscription.close()
        }

        override fun close() {
            if (closed) return
            closed = true
            queue.cancel(CancellationException("TS subscriber closed"))
            unsubscribe(this)
        }

        internal suspend fun publish(block: ByteArray): Boolean {
            if (consumer == TsIngestConsumer.PLAYER) return queue.trySend(block).isSuccess
            return try {
                if (consumer == TsIngestConsumer.TIMESHIFT) {
                    withTimeoutOrNull(TIMESHIFT_SEND_TIMEOUT_MS) { queue.send(block); true } ?: false
                } else {
                    // PVR must keep backpressure: never discard a CAPTURE block.
                    queue.send(block)
                    true
                }
            } catch (_: ClosedSendChannelException) {
                false
            } catch (e: CancellationException) {
                if (closed) {
                    currentCoroutineContext().ensureActive()
                    false
                } else throw e
            }
        }

        internal fun fail(error: IOException) {
            if (closed) return
            failure.complete(error)
            queue.close(error)
        }

        internal fun overflow() {
            if (closed) return
            val error = SharedTsIngestException(when (consumer) {
                TsIngestConsumer.TIMESHIFT -> CaptureFailure(CapturePhase.STORAGE, exceptionType = "QueueTimeout",
                    safeMessage = "Timeshift TS queue stalled", retryCategory = RetryCategory.NEVER)
                TsIngestConsumer.CAPTURE -> CaptureFailure(CapturePhase.STORAGE, exceptionType = "QueueOverflow",
                    safeMessage = "TS capture queue overflow", retryCategory = RetryCategory.NEVER)
                TsIngestConsumer.PLAYER -> CaptureFailure(CapturePhase.DIRECT_STREAM, exceptionType = "QueueOverflow",
                    safeMessage = "Live TS queue overflow", retryCategory = RetryCategory.TRANSIENT)
            })
            failure.complete(error)
            queue.close(error)
            unsubscribe(this)
        }
    }

    private val lock = Any()
    private val sources = mutableMapOf<Key, Source>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        require(queueCapacity > 0)
    }

    fun subscribe(
        request: StreamRequest,
        consumer: TsIngestConsumer,
        providerId: Long? = null,
        recordingId: Long? = null,
    ): Subscription {
        val key = key(request)
        return synchronized(lock) {
            val source = sources[key] ?: Source(key, request).also { sources[key] = it }
            Subscription(source, consumer, providerId, recordingId).also { subscriber ->
                source.subscribers += subscriber
                if (source.job == null) source.job = scope.launchSource(source)
            }
        }
    }

    fun dataSource(request: StreamRequest, providerId: Long?): DataSource = SharedTsDataSource(request, providerId)

    fun hasSharedCapture(request: StreamRequest, providerId: Long?): Boolean = synchronized(lock) {
        sources[key(request)]?.subscribers?.any { it.consumer == TsIngestConsumer.PLAYER && it.providerId == providerId } == true &&
            sources[key(request)]?.subscribers?.any { it.consumer == TsIngestConsumer.CAPTURE && it.providerId == providerId } == true
    }

    fun hasActiveSubscriber(request: StreamRequest): Boolean = synchronized(lock) {
        sources[key(request)]?.subscribers?.isNotEmpty() == true
    }

    fun matchesRequest(first: StreamRequest, second: StreamRequest): Boolean = key(first) == key(second)

    fun hasActiveSubscriber(request: StreamRequest, providerId: Long?): Boolean = synchronized(lock) {
        sources[key(request)]?.subscribers?.any { it.providerId == providerId } == true
    }

    fun captureOwners(request: StreamRequest, providerId: Long?): Set<Long> = synchronized(lock) {
        sources[key(request)]?.subscribers.orEmpty()
            .filter { it.consumer == TsIngestConsumer.CAPTURE && it.providerId == providerId }
            .mapNotNullTo(HashSet()) { it.recordingId }
    }

    fun captureGroups(providerId: Long): List<Set<Long>> = synchronized(lock) {
        sources.values.mapNotNull { source ->
            source.subscribers.asSequence()
                .filter { it.consumer == TsIngestConsumer.CAPTURE && it.providerId == providerId }
                .mapNotNull { it.recordingId }
                .toSet()
                .takeIf { it.isNotEmpty() }
        }
    }

    fun hasCapture(request: StreamRequest, providerId: Long?): Boolean = synchronized(lock) {
        sources[key(request)]?.subscribers?.any {
            it.consumer == TsIngestConsumer.CAPTURE && it.providerId == providerId
        } == true
    }

    fun hasPlayer(request: StreamRequest, providerId: Long?): Boolean = synchronized(lock) {
        sources[key(request)]?.subscribers?.any {
            it.consumer == TsIngestConsumer.PLAYER && it.providerId == providerId
        } == true
    }

    private fun key(request: StreamRequest) = Key(request.url, request.headers.entries
        .map { it.key.lowercase() to it.value }.sortedBy { it.first })

    private fun CoroutineScope.launchSource(source: Source) = launch {
        val sourceJob = currentCoroutineContext()[Job]
        var failures = 0
        var reconnects = 0
        var failure: IOException? = null
        val tail = TsTail()
        suspend fun deliver(block: ByteArray) {
            if (block.isEmpty()) return
            broadcast(source, block)
            tail.remember(block)
        }
        try {
            while (true) {
                val active = synchronized(lock) { sources[source.key] === source && source.subscribers.isNotEmpty() }
                if (!active) break
                val call = http.newCall(Request.Builder().url(source.request.url)
                    .apply { source.request.headers.forEach { (name, value) -> header(name, value) } }.build())
                synchronized(lock) {
                    if (sources[source.key] !== source || source.subscribers.isEmpty()) {
                        call.cancel()
                    } else source.call = call
                }
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            val retry = response.code == 408 || response.code == 425 || response.code == 429 || response.code in 500..599
                            throw SharedTsIngestException(CaptureFailure(
                                phase = CapturePhase.DIRECT_STREAM,
                                httpCode = response.code,
                                safeMessage = "HTTP ${response.code}",
                                retryCategory = if (retry) RetryCategory.TRANSIENT else RetryCategory.NEVER,
                            ))
                        }
                        val input = response.body?.byteStream() ?: throw IOException("Empty TS response")
                        val buffer = ByteArray(CHUNK_SIZE)
                        val join = if (reconnects > 0) tail.snapshot()?.let { ReconnectWindow(it) } else null
                        try {
                            while (true) {
                                val count = input.read(buffer, 0, join?.readLimit() ?: buffer.size)
                                if (count < 0) break
                                if (count == 0) continue
                                failures = 0
                                val block = buffer.copyOf(count)
                                if (join == null) deliver(block) else join.offer(block)?.let { deliver(it) }
                            }
                        } finally {
                            // EOF/errors before the search limit must not lose buffered recording bytes.
                            join?.finish()?.let { deliver(it) }
                        }
                    }
                    failure = IOException("TS connection ended")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    failure = e
                    val shared = e as? SharedTsIngestException
                    if (shared?.failure?.retryCategory == RetryCategory.NEVER) throw e
                } finally {
                    synchronized(lock) { if (source.call === call) source.call = null }
                }
                failures++
                reconnects++
                if (failures > MAX_RECONNECTS) throw failure ?: IOException("TS reconnect limit reached")
                delay(RECONNECT_DELAY_MS * failures)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val error = e as? SharedTsIngestException ?: SharedTsIngestException(CaptureFailure(
                phase = CapturePhase.DIRECT_STREAM,
                exceptionType = e.javaClass.simpleName,
                safeMessage = "TS connection failed",
                retryCategory = RetryCategory.TRANSIENT,
            ))
            failSource(source, error)
        } finally {
            synchronized(lock) {
                if (sources[source.key] === source && source.subscribers.isEmpty()) sources.remove(source.key)
                if (source.job === sourceJob) source.job = null
            }
        }
    }

    private suspend fun broadcast(source: Source, block: ByteArray) {
        val targets = synchronized(lock) { source.subscribers.toList() }
        for (subscriber in targets) {
            if (subscriber.consumer != TsIngestConsumer.PLAYER) continue
            if (!subscriber.publish(block)) subscriber.overflow()
        }
        for (subscriber in targets) {
            if (subscriber.consumer != TsIngestConsumer.CAPTURE) continue
            subscriber.publish(block)
        }
        for (subscriber in targets) {
            if (subscriber.consumer != TsIngestConsumer.TIMESHIFT) continue
            if (!subscriber.publish(block)) subscriber.overflow()
        }
    }

    /** Raw tail retains even a partial final packet so a join cannot repeat its leading bytes. */
    private class TsTail {
        private val bytes = ByteArray(TAIL_SIZE)
        private var size = 0

        fun remember(block: ByteArray) {
            val count = minOf(block.size, bytes.size)
            val keep = minOf(size, bytes.size - count)
            bytes.copyInto(bytes, 0, size - keep, size)
            block.copyInto(bytes, keep, block.size - count)
            size = keep + count
        }

        fun snapshot(): ByteArray? {
            val start = syncOffset(bytes, size)
            return if (start >= 0 && size - start >= MIN_OVERLAP) bytes.copyOfRange(start, size) else null
        }
    }

    /** Bounded reconnect lookahead. Only an exact, packet-aligned tail suffix permits skipping. */
    private class ReconnectWindow(private val tail: ByteArray) {
        private val bytes = ByteArray(RECONNECT_WINDOW_SIZE)
        private val failure = IntArray(tail.size)
        private var size = 0
        private var done = false

        init {
            // Reverse KMP also finds overlaps shorter than the saved tail in linear time.
            var matched = 0
            for (i in 1 until tail.size) {
                val value = tail[tail.lastIndex - i]
                while (matched > 0 && value != tail[tail.lastIndex - matched]) matched = failure[matched - 1]
                if (value == tail[tail.lastIndex - matched]) matched++
                failure[i] = matched
            }
        }

        fun readLimit(): Int = if (done) CHUNK_SIZE else minOf(CHUNK_SIZE, bytes.size - size)

        fun offer(block: ByteArray): ByteArray? {
            if (done) return block
            block.copyInto(bytes, size)
            size += block.size
            val firstSync = syncOffset(bytes, size)
            var matched = 0
            for (i in size - 1 downTo 0) {
                while (matched > 0 && bytes[i] != tail[tail.lastIndex - matched]) matched = failure[matched - 1]
                if (bytes[i] == tail[tail.lastIndex - matched]) matched++
                // A full tail may occur after older repeated data. A shorter suffix must
                // start at the new connection's first TS packet, with the same packet phase.
                if (matched == tail.size || (i == firstSync && matched >= MIN_OVERLAP &&
                        (tail.size - matched) % TS_PACKET_SIZE == 0)) {
                    val result = bytes.copyOfRange(i + matched, size)
                    size = 0
                    done = true
                    return result
                }
            }
            return if (size == bytes.size) finish() else null
        }

        fun finish(): ByteArray? {
            if (done) return null
            done = true
            return bytes.copyOf(size).also { size = 0 }
        }
    }

    private fun failSource(source: Source, error: IOException) {
        val failed = synchronized(lock) {
            if (sources[source.key] === source) sources.remove(source.key)
            source.call = null
            source.subscribers.toList().also { source.subscribers.clear() }
        }
        failed.forEach { it.fail(error) }
    }

    private fun unsubscribe(subscriber: Subscription) {
        val source = subscriber.source
        val empty = synchronized(lock) {
            source.subscribers.remove(subscriber)
            if (source.subscribers.isEmpty() && sources[source.key] === source) {
                sources.remove(source.key)
                true
            } else false
        }
        if (empty) {
            source.call?.cancel()
            source.job?.cancel()
        }
    }

    private inner class SharedTsDataSource(
        private val request: StreamRequest,
        private val providerId: Long?,
    ) : BaseDataSource(true) {
        private var subscription: Subscription? = null
        private var currentUri: Uri? = null
        private var block = ByteArray(0)
        private var position = 0

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            closeSubscription()
            subscription = subscribe(request, TsIngestConsumer.PLAYER, providerId)
            currentUri = dataSpec.uri
            transferStarted(dataSpec)
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (position == block.size) {
                block = runBlocking { subscription?.receive() } ?: return C.RESULT_END_OF_INPUT
                position = 0
            }
            val count = minOf(length, block.size - position)
            block.copyInto(buffer, offset, position, position + count)
            position += count
            bytesTransferred(count)
            return count
        }

        override fun getUri(): Uri? = currentUri

        override fun close() {
            closeSubscription()
            if (currentUri != null) {
                currentUri = null
                transferEnded()
            }
        }

        private fun closeSubscription() {
            subscription?.close()
            subscription = null
            block = ByteArray(0)
            position = 0
        }
    }

    override fun close() {
        scope.cancel()
        val active = synchronized(lock) {
            sources.values.toList().also { sources.clear() }
        }
        active.forEach { source ->
            source.call?.cancel()
            source.subscribers.forEach { it.fail(IOException("TS ingest closed")) }
            source.job?.cancel()
        }
    }

    private companion object {
        const val QUEUE_CAPACITY = 32
        const val CHUNK_SIZE = 64 * 1024
        const val TS_PACKET_SIZE = 188
        const val TAIL_SIZE = 64 * 1024
        const val MIN_OVERLAP = TS_PACKET_SIZE * 16
        const val RECONNECT_WINDOW_SIZE = 256 * 1024
        const val TIMESHIFT_SEND_TIMEOUT_MS = 1_500L
        const val MAX_RECONNECTS = 4
        const val RECONNECT_DELAY_MS = 500L

        fun syncOffset(bytes: ByteArray, size: Int): Int {
            for (i in 0 until size - TS_PACKET_SIZE * 2) {
                if (bytes[i] == 0x47.toByte() && bytes[i + TS_PACKET_SIZE] == 0x47.toByte() &&
                    bytes[i + TS_PACKET_SIZE * 2] == 0x47.toByte()) return i
            }
            return -1
        }
    }
}
