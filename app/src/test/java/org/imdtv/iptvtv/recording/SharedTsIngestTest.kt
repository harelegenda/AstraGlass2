package org.imdtv.iptvtv.recording

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.imdtv.iptvtv.data.source.StreamRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import org.junit.rules.TemporaryFolder

@RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25], application = android.app.Application::class)
class SharedTsIngestTest {
    private val server = MockWebServer()
    @get:Rule val tmp = TemporaryFolder()

    @Before fun setUp() { server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun request() = StreamRequest(server.url("/live.ts").toString(), mapOf("User-Agent" to "test"))
    private suspend fun readExactly(subscription: SharedTsIngest.Subscription, size: Int): ByteArray {
        val result = ByteArrayOutputStream(size)
        while (result.size() < size) {
            val block = subscription.receive() ?: error("TS stream ended before $size bytes")
            result.write(block, 0, minOf(block.size, size - result.size()))
        }
        return result.toByteArray()
    }

    @Test fun timeshiftSubscriberMatchesNormalizedRequestKey() {
        val ingest = SharedTsIngest(OkHttpClient())
        val timeshiftRequest = StreamRequest(request().url, mapOf("user-agent" to "test"))
        val recordingRequest = request()
        val timeshift = ingest.subscribe(timeshiftRequest, TsIngestConsumer.TIMESHIFT, providerId = 1)
        try {
            assertTrue(ingest.matchesRequest(timeshiftRequest, recordingRequest))
            assertTrue(ingest.hasActiveSubscriber(recordingRequest))
            assertTrue(ingest.hasActiveSubscriber(recordingRequest, providerId = 1))
            assertFalse(ingest.hasPlayer(recordingRequest, providerId = 1))
        } finally {
            timeshift.close()
            ingest.close()
        }
    }

    @Test fun twoSubscribersShareOneUpstreamRequest() = runBlocking {
        val data = ByteArray(64 * 1024) { (it % 251).toByte() }
        server.enqueue(MockResponse().setBody(Buffer().write(data + ByteArray(data.size))))
        val ingest = SharedTsIngest(OkHttpClient())
        val player = ingest.subscribe(request(), TsIngestConsumer.PLAYER, providerId = 1)
        val capture = ingest.subscribe(request(), TsIngestConsumer.CAPTURE, providerId = 1, recordingId = 7)
        try {
            val playerBlock = async(Dispatchers.IO) { readExactly(player, data.size) }
            val captureBlock = async(Dispatchers.IO) { readExactly(capture, data.size) }
            assertArrayEquals(data, withTimeout(3_000) { playerBlock.await() })
            assertArrayEquals(data, withTimeout(3_000) { captureBlock.await() })
            assertEquals(1, server.requestCount)
        } finally {
            player.close()
            capture.close()
            ingest.close()
        }
    }

    @Test fun closingOneSubscriberLeavesTheOtherOnTheSameRequest() = runBlocking {
        val first = ByteArray(64 * 1024) { 1 }
        val second = ByteArray(64 * 1024) { 2 }
        server.enqueue(MockResponse().setBody(Buffer().write(first + second + ByteArray(first.size * 2)))
            .throttleBody(64 * 1024, 20, TimeUnit.MILLISECONDS))
        val ingest = SharedTsIngest(OkHttpClient())
        val stopped = ingest.subscribe(request(), TsIngestConsumer.PLAYER, providerId = 1)
        val remaining = ingest.subscribe(request(), TsIngestConsumer.CAPTURE, providerId = 1, recordingId = 9)
        try {
            assertArrayEquals(first + second, withTimeout(3_000) { readExactly(remaining, first.size + second.size) })
            stopped.close()
            assertEquals(1, server.requestCount)
        } finally {
            stopped.close()
            remaining.close()
            ingest.close()
        }
    }

    @Test fun slowCaptureSubscriberIsBackpressuredWithoutQueueOverflow() = runBlocking {
        val data = ByteArray(8 * 64 * 1024) { 3 }
        server.enqueue(MockResponse().setBody(Buffer().write(data)).throttleBody(64 * 1024, 10, TimeUnit.MILLISECONDS))
        val ingest = SharedTsIngest(OkHttpClient(), queueCapacity = 1)
        val slow = ingest.subscribe(request(), TsIngestConsumer.CAPTURE, providerId = 1, recordingId = 2)
        val fast = ingest.subscribe(request(), TsIngestConsumer.PLAYER, providerId = 1)
        try {
            val capture = async(Dispatchers.IO) {
                delay(100)
                readExactly(slow, data.size)
            }
            val player = async(Dispatchers.IO) { readExactly(fast, data.size) }
            assertArrayEquals(data, withTimeout(5_000) { capture.await() })
            assertArrayEquals(data, withTimeout(5_000) { player.await() })
            assertFalse(slow.failure.isCompleted)
            assertEquals(1, server.requestCount)
        } finally {
            slow.close()
            fast.close()
            ingest.close()
        }
    }

    @Test fun slowCaptureDestinationDoesNotBlockIngestSpoolDrain() = runBlocking {
        val data = ByteArray(4 * 1024 * 1024) { (it % 251).toByte() }
        server.enqueue(MockResponse().setBody(Buffer().write(data)).throttleBody(64 * 1024, 5, TimeUnit.MILLISECONDS))
        val ingest = SharedTsIngest(OkHttpClient(), queueCapacity = 1)
        val subscription = ingest.subscribe(request(), TsIngestConsumer.CAPTURE, providerId = 1, recordingId = 3)
        val spool = PvrSpoolManager(tmp.root) { Long.MAX_VALUE }.create(3)
        val input = spool.newInput()
        val output = object : OutputStream() {
            private val bytes = ByteArrayOutputStream(data.size)
            override fun write(value: Int) = bytes.write(value)
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                Thread.sleep(5)
                bytes.write(buffer, offset, length)
            }
            fun toByteArray() = bytes.toByteArray()
        }
        try {
            val producer = async(Dispatchers.IO) {
                var received = 0
                try {
                    while (received < data.size) {
                        val block = subscription.receive() ?: error("TS stream ended before $received bytes")
                        val count = minOf(block.size, data.size - received)
                        input.append(if (count == block.size) block else block.copyOf(count))
                        received += count
                    }
                } finally {
                    input.finish()
                }
            }
            val drain = async(Dispatchers.IO) {
                TsCaptureFramer().copy(input.inputStream(), declaredTs = false) { block ->
                    output.write(block)
                }
            }
            withTimeout(10_000) { producer.await(); drain.await() }
            assertArrayEquals(data, output.toByteArray())
            assertFalse(subscription.failure.isCompleted)
            assertEquals(1, server.requestCount)
        } finally {
            subscription.close()
            ingest.close()
            spool.finishProducer()
        }
    }
}
