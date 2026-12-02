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
                queue.send(block)
                true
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
            val error = SharedTsIngestException(if (consumer != TsIngestConsumer.PLAYER) {
                CaptureFailure(CapturePhase.STORAGE, exceptionType = "QueueOverflow",
                    safeMessage = "TS capture queue overflow", retryCategory = RetryCategory.NEVER)
            } else {
                CaptureFailure(CapturePhase.DIRECT_STREAM, exceptionType = "QueueOverflow",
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
        var failure: IOException? = null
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
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            failures = 0
                            broadcast(source, buffer.copyOf(count))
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
            if (subscriber.consumer == TsIngestConsumer.PLAYER) continue
            subscriber.publish(block)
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
        const val MAX_RECONNECTS = 4
        const val RECONNECT_DELAY_MS = 500L
    }
}
