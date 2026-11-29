package org.imdtv.iptvtv.data.metadata

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.imdtv.iptvtv.data.model.Kind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25])
class TmdbAdapterTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun cachePolicyBlocksStaleWritesAndRemovesSidecars() {
        val metadata = folder.newFolder()
        val translations = folder.newFolder()
        val cache = MetadataCacheController(metadata, translations)
        cache.configure(true)
        val old = cache.token()
        cache.write(old) { File(metadata, "test.json.bak").writeText("abc") }
        assertEquals(3L, cache.bytes.value)
        assertTrue(cache.clear())
        cache.write(old) { File(translations, "stale.json").writeText("bad") }
        assertEquals(0L, cache.bytes.value)
        cache.configure(false)
        cache.write(cache.token()) { File(metadata, "disabled.tmp").writeText("bad") }
        assertTrue(metadata.listFiles()!!.isEmpty())
        assertTrue(translations.listFiles()!!.isEmpty())
    }
    @Test fun bosnianSearchAndDetailsNeverRequestBosnian() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"results":[{"id":1,"title":"Show"}]}"""))
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("""{"overview":"English"}"""))
            val result = TmdbAdapter(folder.newFolder(), OkHttpClient(), endpoint = server.url("/").toString())
                .enrichDetail(Kind.MOVIE, "Show", null, null, null, emptyList(), emptyList(), MetadataOptions(true, "token", "bs-BA"))
            assertEquals("en-US", result.plotLanguage)
            assertEquals(listOf("hr-HR", "hr-HR", "en-US"),
                (1..3).map { server.takeRequest().requestUrl!!.queryParameter("language") })
            assertEquals("bs-BA", metadataLanguage("[MULTI-SUB] Show", "auto", "bs"))
        } finally { server.shutdown() }
    }
    @Test fun initialYearSearchesAndAlternativeQueriesUseTransportChain() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            repeat(12) { server.enqueue(MockResponse().setBody("{}")) }
            TmdbAdapter(folder.newFolder(), OkHttpClient(), endpoint = server.url("/").toString())
                .enrichDetail(Kind.MOVIE, "Show Extended", 2020, null, null, emptyList(), emptyList(), MetadataOptions(true, "token", "bs-BA"))
            val requests = (1..server.requestCount).map { server.takeRequest().requestUrl!! }
            assertEquals(8, requests.size)
            assertEquals(listOf("hr-HR", "hr-HR", "en-US", "en-US"),
                requests.take(4).map { it.queryParameter("language") })
            assertEquals("2020", requests[0].queryParameter("primary_release_year"))
            assertNull(requests[1].queryParameter("primary_release_year"))
            assertTrue(requests.none { it.queryParameter("language") == "bs-BA" })
        } finally { server.shutdown() }
    }
    @Test fun segmentsCacheAndPersistentBackoff() = runBlocking {
        assertEquals("Zdravo svijete!", DescriptionTranslator.parse("""[[["Zdravo ","Hello"],["svijete!","world"]],null,"en"]"""))
        for (bad in listOf("{}", "[[]]", "[[[null]]]", "[[[42]]]")) {
            try { DescriptionTranslator.parse(bad); fail(bad) } catch (_: java.io.IOException) { }
        }
        val server = MockWebServer(); server.start()
        try {
            val dir = folder.newFolder(); var clock = 1000L
            fun translator() = DescriptionTranslator(dir, OkHttpClient(), { clock }, server.url("/").toString())
            val input = MetadataResult("Hello", emptyList(), PlotSource.TMDB, "en-US")
            server.enqueue(MockResponse().setBody("""[[["Zdravo","Hello"]]]"""))
            assertEquals("Zdravo", translator().translate(input, "bs-BA").plot)
            assertEquals("bs", server.takeRequest().requestUrl!!.queryParameter("tl"))
            assertEquals("Zdravo", translator().translate(input, "bs-BA").plot)
            assertEquals(1, server.requestCount)
            clock += java.util.concurrent.TimeUnit.DAYS.toMillis(31)
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
            assertEquals(input, translator().translate(input, "bs-BA"))
            assertEquals(input, translator().translate(input, "de-DE"))
            assertEquals(2, server.requestCount)
            assertTrue(File(dir, "backoff.json").exists())
            assertEquals(input, translator().translate(input, "en-US"))
            assertEquals("hr-HR", translator().translate(input.copy(plotLanguage = "hr-HR"), "bs-BA").plotLanguage)
        } finally { server.shutdown() }
    }
    @Test fun onlyAuthorizedDetailTranslatesNeverPrefetch() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"movie_results":[{"id":1}]}"""))
            server.enqueue(MockResponse().setBody("{}"))
            server.enqueue(MockResponse().setBody("""{"overview":"English"}"""))
            val repo = MetadataRepository(folder.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("/").toString(),
                translationDirectory = folder.newFolder(), translationEndpoint = server.url("translate").toString())
            val options = MetadataOptions(true, "token", "bs-BA", tvmaze = false)
            repo.prefetch(Kind.MOVIE, "Show", null, "tt123", options)
            assertEquals(3, server.requestCount)
            repo.enrichDetail(Kind.MOVIE, "Show", null, "tt123", null, emptyList(), options = options)
            assertEquals(3, server.requestCount)
            server.enqueue(MockResponse().setBody("""[[["Bosanski","English"]]]"""))
            val plots = mutableListOf<String?>()
            val result = repo.enrichDetail(Kind.MOVIE, "Show", null, "tt123", null, emptyList(), options = options,
                allowTranslation = true, onPlot = { plots += it })
            assertEquals(listOf("English", "Bosanski"), plots)
            assertEquals("Bosanski", result.plot)
            assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }
}
