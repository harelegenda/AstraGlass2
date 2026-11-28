package org.imdtv.iptvtv.data.metadata

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.*
import org.imdtv.iptvtv.data.model.Kind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MetadataAccelerationTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun userAgentIsLimitedToWikimedia() {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor(WikimediaUserAgent("AstraGlass2/test"))
            .addInterceptor { chain -> requests += chain.request(); Response.Builder().request(chain.request())
                .protocol(Protocol.HTTP_1_1).code(200).message("OK").body("".toResponseBody()).build() }.build()
        for (host in listOf("upload.wikimedia.org", "example.org", "upload.wikimedia.org.example.org"))
            client.newCall(Request.Builder().url("https://$host/a.svg").header("User-Agent", "original").build()).execute().close()
        assertEquals(listOf("AstraGlass2/test", "original", "original"), requests.map { it.header("User-Agent") })
    }
    @Test fun capacityAndByteLimit() {
        val dir = temp.newFolder()
        repeat(3001) { File(dir, "$it.json").writeText("{}") }
        TmdbAdapter.trim(dir)
        assertEquals(3000, dir.listFiles()!!.size)
        File(dir, "large.json").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(65L * 1024 * 1024) }; setLastModified(System.currentTimeMillis() + 10000) }
        TmdbAdapter.trim(dir)
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 64L * 1024 * 1024)
    }
    @Test fun prefetchWarmsDescriptionAndSkipsValidResponses() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"results":[{"id":7,"name":"Show"}]}"""))
            server.enqueue(MockResponse().setBody("""{"overview":"Plot"}"""))
            val repo = MetadataRepository(temp.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("/").toString())
            val options = MetadataOptions(true, "token", "en-US")
            repo.prefetch(Kind.SERIES, "Show", null, null, options)
            repo.prefetch(Kind.SERIES, "Show", null, null, options)
            assertEquals(2, server.requestCount)
            var published: String? = null
            repo.enrichDetail(Kind.SERIES, "Show", null, null, null, emptyList(), options = options.copy(tvmaze = false), onPlot = { published = it })
            assertEquals("Plot", published)
            assertEquals(2, server.requestCount)
        }
    }
    @Test fun negativeResponsesAreAlsoSkipped() = runTest {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setBody("""{"results":[]}"""))
            val repo = MetadataRepository(temp.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("/").toString())
            repeat(2) { repo.prefetch(Kind.MOVIE, "Missing", null, null, MetadataOptions(true, "token", "en-US")) }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun plotArrivesBeforeBlockedSeasonCompletes() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"results":[{"id":7,"name":"Show"}]}"""))
            server.enqueue(MockResponse().setBody("""{"overview":"Early plot"}"""))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val repo = MetadataRepository(temp.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("/").toString())
            val plot = CompletableDeferred<String?>()
            val job = launch(Dispatchers.IO) {
                repo.enrichDetail(Kind.SERIES, "Show", null, null, null,
                    listOf(org.imdtv.iptvtv.data.model.Episode("1", 1, 1, "Episode", null, null, null, "url")),
                    options = MetadataOptions(true, "token", "en-US", tvmaze = false), onPlot = { plot.complete(it) })
            }
            withContext(Dispatchers.IO) {
                assertEquals("Early plot", withTimeout(3000) { plot.await() })
                repeat(3) { assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
                assertFalse(job.isCompleted)
                job.cancelAndJoin()
            }
        }
    }
    @Test fun cancellationInterruptsHttp() = runTest {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val job = launch(Dispatchers.IO) {
                OkHttpClient().newCall(Request.Builder().url(server.url("/")).build()).executeCancellable(currentCoroutineContext()).close()
            }
            withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
            job.cancel()
            withContext(Dispatchers.IO) { withTimeout(2000) { job.join() } }
        }
    }
}
