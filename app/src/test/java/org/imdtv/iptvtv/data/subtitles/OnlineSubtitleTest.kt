package org.imdtv.iptvtv.data.subtitles

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = android.app.Application::class)
class OnlineSubtitleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun searchContext(episode: Boolean = false) = SubtitleSearchContext(1, episode, "Title HD", "title", 42, "tt0133093", 1999, 2, 3, "bs")
    private val srt = "1\n00:00:01,000 --> 00:00:03,000\n?ovjek ka?e: zdravo!\n"
    @Test fun restFpsMetadataIsOptionalAndValidated() = runTest {
        MockWebServer().use { api ->
            api.start()
            val repo = OnlineSubtitleRepository(context, OkHttpClient(), api.url("/").toString())
            for ((value, expected) in listOf("25" to 25.0, "23.976" to 23.976, "null" to null, "-1" to null)) {
                api.enqueue(MockResponse().setBody("""{"data":[{"attributes":{"language":"hr","fps":$value,"files":[{"file_id":123,"file_name":"release"}]}}]}"""))
                val result = repo.search(searchContext(), "key") as SubtitleSearchResult.Matches
                assertEquals(expected, result.subtitles.single().fps)
                api.takeRequest()
            }
        }
    }
    @Test fun combinedFpsDelayAndOriginalCues() = runTest {
        val input = "1\n00:00:24,000 --> 00:00:25,000\nHello\n"
        val slow = 25.0 / FILM_FPS
        val fast = FILM_FPS / 25.0
        assertTrue(OnlineSubtitleRepository.shiftSubtitle(input, 1000, slow).contains("00:00:26,025"))
        assertTrue(OnlineSubtitleRepository.shiftSubtitle(input, -1000, fast).contains("00:00:22,017"))
        assertEquals(SubtitleCue(24000, 25000, "Hello"), OnlineSubtitleRepository.parseCues(input).single())
        val dir = java.io.File(context.cacheDir, "subtitles").apply { mkdirs() }
        val original = java.io.File(dir, "fps-test.srt").apply { writeText(input) }
        val repo = OnlineSubtitleRepository(context, OkHttpClient())
        val files = listOf(repo.shiftedFile(original, 0, slow), repo.shiftedFile(original, 0, fast), repo.shiftedFile(original, 500, slow), repo.shiftedFile(original, 0, slow, SubtitleFpsMode.AUTO))
        assertEquals(4, files.distinct().size)
        assertEquals(original, repo.shiftedFile(original, 0, 1.0, SubtitleFpsMode.AUTO))
        assertFalse(OnlineSubtitleRepository.shiftSubtitle(input, -30000, slow).contains("Hello"))
        val vtt = "WEBVTT\n\ncue\n00:24.000 --> 00:25.000 align:start\nHello\n"
        assertEquals(24000L, OnlineSubtitleRepository.parseCues(vtt).single().startMs)
        assertTrue(OnlineSubtitleRepository.shiftSubtitle(vtt, 1000, slow).contains("00:00:26.025"))
        assertEquals(input, original.readText())
        files.forEach { it.delete() }; original.delete()
    }
    @Test fun canonicalRequestAndInvisibleKeyAndErrors() = runTest {
        MockWebServer().use { api ->
            api.start()
            val repo = OnlineSubtitleRepository(context, OkHttpClient(), api.url("/api/v1/").toString())
            api.enqueue(MockResponse().setBody("""{"data":[]}"""))
            repo.search(searchContext(true), " \u200Bse\ncret\uFEFF ", query = "The MATRIX")
            val request = api.takeRequest()
            assertEquals("/api/v1/subtitles?episode_number=3&languages=bs%2Cde%2Cen%2Chr%2Csr&query=the+matrix&season_number=2", request.path)
            assertEquals("secret", request.getHeader("Api-Key"))
            assertEquals("application/json", request.getHeader("Accept"))
            assertEquals("AstraGlass2 v" + org.imdtv.iptvtv.BuildConfig.VERSION_NAME, request.getHeader("User-Agent"))
            for ((code, field, hint) in listOf(Triple(401, "message", "Invalid API key"), Triple(403, "error", "User-Agent denied"))) {
                api.enqueue(MockResponse().setResponseCode(code).setBody("{\"$field\":\"$hint\"}"))
                try { repo.search(searchContext(), "secret"); fail("Expected HTTP error") }
                catch (e: SubtitleHttpException) { assertEquals(code, e.code); assertEquals(hint, e.serverHint) }
                api.takeRequest()
            }
        }
    }
    @Test fun missingImdbResolvesMovieAndSeriesAndCachesIdentity() = runTest {
        MockWebServer().use { tmdb -> MockWebServer().use { v3 ->
            tmdb.start(); v3.start()
            val adapter = org.imdtv.iptvtv.data.metadata.TmdbAdapter(java.io.File(context.cacheDir, "identity-${System.nanoTime()}"),
                OkHttpClient(), endpoint = tmdb.url("/").toString())
            val options = org.imdtv.iptvtv.data.metadata.MetadataOptions(true, "token", "en")
            val repo = OnlineSubtitleRepository(context, OkHttpClient(), v3Base = v3.url("/").toString(), identityResolver = { c ->
                adapter.resolveImdb(if (c.isEpisode) org.imdtv.iptvtv.data.model.Kind.SERIES else org.imdtv.iptvtv.data.model.Kind.MOVIE,
                    c.providerTitle, c.year, c.tmdbId, c.imdbId, options)
            })
            for (episode in listOf(false, true)) {
                tmdb.enqueue(MockResponse().setBody("""{"external_ids":{"imdb_id":"tt0133093"}}"""))
                repeat(2) {
                    v3.enqueue(MockResponse().setBody("""{"subtitles":[{"id":"release","lang":"eng","url":"http://example.com/sub"}]}"""))
                    val found = repo.search(searchContext(episode).copy(imdbId = null), query = "title") as SubtitleSearchResult.Matches
                    assertEquals(1, found.subtitles.size)
                    assertTrue(v3.takeRequest().path!!.contains(if (episode) "series/tt0133093:2:3.json" else "movie/tt0133093.json"))
                }
                val request = tmdb.takeRequest()
                assertEquals("external_ids", request.requestUrl!!.queryParameter("append_to_response"))
                assertEquals(if (episode) "/tv/42" else "/movie/42", request.requestUrl!!.encodedPath)
            }
            assertEquals(2, tmdb.requestCount)
        } }
    }
    @Test fun titleAndYearResolveBeforeKeylessSearch() = runTest {
        MockWebServer().use { api ->
            api.start()
            api.enqueue(MockResponse().setBody("""{"results":[{"id":51,"title":"Matrix","release_date":"1999-01-01"}]}"""))
            api.enqueue(MockResponse().setBody("""{"external_ids":{"imdb_id":"tt0133093"}}"""))
            api.enqueue(MockResponse().setBody("""{"subtitles":[]}"""))
            val adapter = org.imdtv.iptvtv.data.metadata.TmdbAdapter(java.io.File(context.cacheDir, "title-${System.nanoTime()}"), OkHttpClient(), endpoint = api.url("/").toString())
            val repo = OnlineSubtitleRepository(context, OkHttpClient(), v3Base = api.url("/").toString(), identityResolver = { c ->
                adapter.resolveImdb(org.imdtv.iptvtv.data.model.Kind.MOVIE, c.providerTitle, c.year, c.tmdbId, c.imdbId,
                    org.imdtv.iptvtv.data.metadata.MetadataOptions(true, "token", "en"))
            })
            assertTrue(repo.search(searchContext().copy(providerTitle = "Matrix", tmdbId = null, imdbId = null)) is SubtitleSearchResult.Matches)
            assertEquals("1999", api.takeRequest().requestUrl!!.queryParameter("primary_release_year"))
            assertEquals("/movie/51", api.takeRequest().requestUrl!!.encodedPath)
            assertTrue(api.takeRequest().path!!.contains("movie/tt0133093.json"))
        }
    }
    @Test fun staleGenerationNeverStartsV3() = runTest {
        var current = true
        val repo = OnlineSubtitleRepository(context, OkHttpClient(), identityResolver = { current = false; "tt123" })
        try { repo.search(searchContext().copy(imdbId = null), isCurrent = { current }); fail("stale") }
        catch (_: kotlinx.coroutines.CancellationException) { }
    }
    @Test fun restMovieAndEpisodeAndDownloadDoNotLeakKey() = runTest {
        MockWebServer().use { api -> MockWebServer().use { cdn ->
            api.start(); cdn.start()
            val repo = OnlineSubtitleRepository(context, OkHttpClient(), api.url("/api/v1/").toString())
            for (episode in listOf(false, true)) {
                api.enqueue(MockResponse().setBody("""{"data":[{"attributes":{"language":"bs","files":[{"file_id":908721}]}}]}"""))
                val result = repo.search(searchContext(episode), "secret") as SubtitleSearchResult.Matches
                assertEquals("bs", result.subtitles.single().language)
                val request = api.takeRequest()
                assertEquals("secret", request.getHeader("Api-Key"))
                assertEquals("133093", request.requestUrl!!.queryParameter(if (episode) "parent_imdb_id" else "imdb_id"))
                if (episode) { assertEquals("2", request.requestUrl!!.queryParameter("season_number")); assertEquals("3", request.requestUrl!!.queryParameter("episode_number")) }
            }
            api.enqueue(MockResponse().setBody("""{"link":"${cdn.url("/file")}"}"""))
            cdn.enqueue(MockResponse().setBody(srt))
            val file = repo.download(OnlineSubtitle("908721", "bs", "Release"), "secret")
            assertEquals(srt, file.readText())
            val post = api.takeRequest(); assertEquals("POST", post.method); assertTrue(post.body.readUtf8().contains("908721"))
            assertNull(cdn.takeRequest().getHeader("Api-Key"))
            repo.download(OnlineSubtitle("908721", "bs", "Release"), "secret")
            assertEquals(3, api.requestCount)
            file.delete()
        } }
    }
    @Test fun tmdbAndTextSearchAndSetupHint() = runTest {
        MockWebServer().use { api ->
            api.start(); val repo = OnlineSubtitleRepository(context, OkHttpClient(), api.url("/").toString())
            for (episode in listOf(false, true)) {
                api.enqueue(MockResponse().setBody("""{"data":[]}"""))
                repo.search(searchContext(episode).copy(imdbId = null), "key")
                assertEquals("42", api.takeRequest().requestUrl!!.queryParameter(if (episode) "parent_tmdb_id" else "tmdb_id"))
            }
            api.enqueue(MockResponse().setBody("""{"data":[]}"""))
            repo.search(searchContext().copy(imdbId = null, tmdbId = null), "key")
            val url = api.takeRequest().requestUrl!!; assertEquals("title", url.queryParameter("query")); assertEquals("1999", url.queryParameter("year"))
            assertTrue(repo.search(searchContext().copy(imdbId = null)) is SubtitleSearchResult.SetupRequired)
            api.enqueue(MockResponse().setBody("""{"subtitles":[]}"""))
            val v3 = OnlineSubtitleRepository(context, OkHttpClient(), v3Base = api.url("/").toString())
            assertTrue(v3.search(searchContext(), query = "other") is SubtitleSearchResult.Matches)
            api.takeRequest()
        }
    }
    @Test fun keylessMovieAndEpisodeSortThreeLetterLanguages() = runTest {
        MockWebServer().use { api ->
            api.start(); val repo = OnlineSubtitleRepository(context, OkHttpClient(), v3Base = api.url("/").toString())
            for (episode in listOf(false, true)) {
                api.enqueue(MockResponse().setBody("""{"subtitles":[{"id":"1","lang":"eng","url":"https://example.com/e.srt"},{"id":"2","lang":"bos","url":"https://example.com/b.srt"}]}"""))
                val rows = (repo.search(searchContext(episode)) as SubtitleSearchResult.Matches).subtitles
                assertEquals(listOf("bs", "en"), rows.map { it.language })
                val request = api.takeRequest(); assertNull(request.getHeader("Api-Key"))
                assertTrue(request.requestUrl!!.encodedPath.contains(if (episode) "series/tt0133093:2:3.json" else "movie/tt0133093.json"))
            }
        }
    }
    @Test fun cacheRetainsActiveFilesAndAcceptsVtt() = runTest {
        MockWebServer().use { server ->
            server.start()
            val repo = OnlineSubtitleRepository(context, OkHttpClient(), maxCacheBytes = 1)
            server.enqueue(MockResponse().setBody(srt))
            val active = repo.download(OnlineSubtitle("cache-active", "bs", "", server.url("/a").toString()))
            repo.setActiveFiles(listOf(active))
            server.enqueue(MockResponse().setBody("WEBVTT\n\n00:01.000 --> 00:03.000\nZdravo\n"))
            val vtt = repo.download(OnlineSubtitle("cache-vtt", "bs", "", server.url("/v").toString()))
            assertEquals("vtt", vtt.extension)
            assertTrue(active.exists())
            repo.setActiveFiles(emptyList())
            server.enqueue(MockResponse().setBody(srt))
            val last = repo.download(OnlineSubtitle("cache-last", "bs", "", server.url("/last").toString()))
            assertFalse(active.exists()); assertFalse(vtt.exists()); assertTrue(last.exists())
            last.delete()
        }
    }
    @Test fun languagesAndEncodingAndErrorPages() {
        assertEquals(listOf("bs", "hr", "sr", "de", "en"), OnlineSubtitleRepository.languages(null))
        assertEquals(listOf("de", "bs", "hr", "sr", "en"), OnlineSubtitleRepository.languages("de"))
        assertEquals(srt, OnlineSubtitleRepository.normalizeSubtitle(srt.toByteArray()))
        assertEquals(srt, OnlineSubtitleRepository.normalizeSubtitle(("\uFEFF" + srt).toByteArray(Charsets.UTF_16LE)))
        val zipped = java.io.ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use { it.write(srt.toByteArray()) } }.toByteArray()
        assertEquals(srt, OnlineSubtitleRepository.normalizeSubtitle(zipped))
        for (bad in listOf("<html>Error</html>", "{\"error\":true}", "Not found")) {
            try { OnlineSubtitleRepository.normalizeSubtitle(bad.toByteArray()); fail("Accepted error page") } catch (_: IOException) { }
        }
    }
}
