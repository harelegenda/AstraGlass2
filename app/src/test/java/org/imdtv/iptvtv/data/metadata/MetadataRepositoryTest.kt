package org.imdtv.iptvtv.data.metadata

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.imdtv.iptvtv.data.model.Episode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25])
class MetadataRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private fun episode(season: Int = 1, number: Int = 1, thumb: String? = null, plot: String? = null) =
        Episode("provider-id", season, number, "Provider title", plot, thumb, 100, "http://provider/stream")
    private val payload = """[{"season":1,"number":1,"image":{"medium":"https://img/medium","original":"https://img/original"},"summary":"<p>Hello <b>world</b> &amp; friends.</p>"}]"""

    @Test fun selectedEpisodeTranslationUsesOnlyEnglishTmdbAndMemoryWhenDiskDisabled() = runTest {
        val server = MockWebServer(); server.start()
        try {
            val dir = folder.newFolder()
            val translations = folder.newFolder()
            val cache = MetadataCacheController(dir, translations)
            cache.configure(false)
            val repo = MetadataRepository(dir, OkHttpClient(), translationDirectory = translations,
                cache = cache, translationEndpoint = server.url("translate").toString())
            val english = EpisodeDescription(PlotSource.TMDB, "en-US", "Selected episode")
            server.enqueue(MockResponse().setBody("""[[["Odabrana epizoda","Selected episode"]]]"""))
            assertEquals("Odabrana epizoda", repo.translateEpisodeDescription(english, "bs-BA"))
            assertEquals("Odabrana epizoda", repo.translateEpisodeDescription(english, "bs-BA"))
            assertEquals("Selected episode", repo.translateEpisodeDescription(english.copy(source = PlotSource.PROVIDER), "bs-BA"))
            assertEquals("Selected episode", repo.translateEpisodeDescription(english.copy(language = "hr-HR"), "bs-BA"))
            assertEquals(1, server.requestCount)
            assertTrue(translations.listFiles()!!.isEmpty())
        } finally { server.shutdown() }
    }

    @Test fun prefixesAndLanguageFallbacks() {
        assertEquals("The Big Bang Theory" to "de-DE", seriesPrefix("DE| The Big Bang Theory"))
        assertEquals("Show" to "bs-BA", seriesPrefix("BS| Show"))
        listOf("DE - Show", "[DE] Show", "DE|Show").forEach { assertEquals("show", cleanSeriesTitle(it)) }
        assertEquals("show", cleanSeriesTitle("BS| Show (2020) HD"))
        assertEquals("the big bang theory", cleanSeriesTitle("TBBT"))
        assertEquals("how i met your mother", cleanSeriesTitle("HIMYM"))
        assertEquals(cleanSeriesTitle("Two and a Half Men"), cleanSeriesTitle("Two and a ½ Men"))
        assertEquals(cleanSeriesTitle("Two and a Half Men"), cleanSeriesTitle("Two & a Half Men"))
        assertEquals(listOf("tbbt", "the big bang theory"), seriesSearchTitles("TBBT (2007) HD"))
        assertEquals("fr-FR", metadataLanguage("Show", "auto", "fr"))
        assertEquals("de-DE", metadataLanguage("DE| Show", "auto", "bs"))
        assertEquals("de-DE", metadataLanguage("DE| Show", "app", "bs"))
        assertEquals(listOf("hr-HR", "en-US"), languageFallbacks("bs-BA", true))
        assertEquals(listOf("hr-HR", "en-US"), languageFallbacks("bs-BA", false))
        assertEquals(listOf("en-US"), languageFallbacks("en-US", true))
    }

    @Test fun playlistAliasesStripAllSupportedDelimiters() {
        val aliases = mapOf(
            "de-DE" to "GE GER DE DEUTSCH",
            "bs-BA" to "EXYU YU BIH BS BOS HR CRO SRB SR BALKAN",
            "tr-TR" to "TR TUR", "fr-FR" to "FR FRA", "es-ES" to "ES ESP",
            "it-IT" to "IT ITA", "nl-NL" to "NL NLD", "pl-PL" to "PL POL",
            "pt-PT" to "PT POR", "ro-RO" to "RO ROM", "sq-AL" to "AL ALB SQ",
            "sv-SE" to "SE SV SWE", "el-GR" to "GR GRE EL", "en-US" to "EN ENG UK US USA"
        )
        val title = "The Big Bang Theory"
        aliases.forEach { (language, codes) ->
            codes.split(' ').forEach { code ->
                listOf("$code| ", "$code - ", "$code: ", "[$code] ", "($code) ",
                    "[ $code ] | ", "${code.lowercase(java.util.Locale.ROOT)}|").forEach { prefix ->
                    assertEquals(prefix, title to language, seriesPrefix(prefix + title))
                    assertEquals(prefix, language, metadataLanguage(prefix + title, "auto", "en"))
                    assertEquals(prefix, "the big bang theory", cleanSeriesTitle(prefix + title))
                }
            }
        }
        listOf("General Hospital", "GE Show", "[UNKNOWN] Show", "Unknown: Show", "The GE| Show").forEach {
            assertEquals(it to null, seriesPrefix(it))
        }
        assertEquals(title to "de-DE", seriesPrefix(" [GE] EXYU - $title"))
        assertEquals("hr-HR", metadataLanguage("Show", "app", "hr"))
        assertEquals("sr-RS", metadataLanguage("Show", "auto", "sr"))
    }

    @Test fun playlistPrefixesProduceExactTmdbQueryAndLocalizedRequests() = runTest {
        val title = "The Big Bang Theory"
        val cases = listOf(
            "GE| " to listOf("de-DE"),
            "EXYU| " to listOf("hr-HR"),
            "EXYU - " to listOf("hr-HR", "en-US"),
            "(EXYU) " to listOf("hr-HR", "en-US")
        )
        for ((prefix, languages) in cases) {
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse().setBody("""{"results":[{"id":42,"name":"$title"}]}"""))
                languages.forEachIndexed { index, language ->
                    val overview = if (index == languages.lastIndex) language else ""
                    server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"$overview","still_path":"/still.jpg"}]}"""))
                }
                val repo = MetadataRepository(folder.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("3/").toString())
                val options = MetadataOptions(true, "a".repeat(32), metadataLanguage(prefix + title, "auto", "en"), tvmaze = false)
                assertEquals(languages.last(), repo.enrich(prefix + title, null, null, listOf(episode()), options = options).single().plot)
                val search = server.takeRequest().requestUrl!!
                assertEquals("/3/search/tv", search.encodedPath)
                assertEquals(title, search.queryParameter("query"))
                languages.forEach { language ->
                    val request = server.takeRequest().requestUrl!!
                    assertEquals("/3/tv/42/season/1", request.encodedPath)
                    assertEquals(language, request.queryParameter("language"))
                }
                assertEquals(1 + languages.size, server.requestCount)
            } finally { server.shutdown() }
        }
    }

    @Test fun tmdbFallbackAndLanguageCache() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            var time = 1000L
            val dir = folder.newFolder()
            fun repo() = MetadataRepository(dir, OkHttpClient(), { time }, server.url("maze/").toString(), server.url("3/").toString())
            val options = MetadataOptions(true, "a".repeat(32), "bs-BA", true, false)
            server.enqueue(MockResponse().setBody("""{"results":[{"id":42,"name":"Show"}]}"""))
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"","still_path":"/image.jpg"}]}"""))
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"Hrvatski"}]}"""))
            val result = repo().enrich("BS| Show", null, null, listOf(episode()), options = options).single()
            assertEquals("Hrvatski", result.plot)
            assertEquals("https://image.tmdb.org/t/p/w500/image.jpg", result.thumb)
            repo().enrich("BS| Show", null, null, listOf(episode()), options = options)
            assertEquals(3, server.requestCount)
            time += TimeUnit.HOURS.toMillis(25)
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"Bosanski"}]}"""))
            assertEquals("Bosanski", repo().enrich("BS| Show", null, null, listOf(episode()), options = options).single().plot)
            assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun tmdbEnglishFallbackRetriesFailuresAndPreservesProvider() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val dir = folder.newFolder()
            fun repo() = MetadataRepository(dir, OkHttpClient(), endpoint = server.url("maze/").toString(), tmdbEndpoint = server.url("3/").toString())
            val options = MetadataOptions(true, "test.bearer.token", "de-DE", tvmaze = false)
            server.enqueue(MockResponse().setBody("""{"tv_results":[{"id":9}]}"""))
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"English","still_path":"/still.jpg"}]}"""))
            val first = repo().enrich("DE| Show", null, "tt12345", listOf(episode()), options = options).single()
            assertEquals("English", first.plot)
            assertEquals("Bearer test.bearer.token", server.takeRequest().getHeader("Authorization"))
            assertTrue(server.takeRequest().path!!.contains("language=de-DE"))
            assertTrue(server.takeRequest().path!!.contains("language=en-US"))
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"Deutsch"}]}"""))
            assertEquals("Deutsch", repo().enrich("DE| Show", null, "tt12345", listOf(episode()), options = options).single().plot)
            assertEquals(4, server.requestCount)
            val provider = episode(thumb = "individual", plot = "Provider")
            assertEquals(provider.copy(plot = "Deutsch"), repo().enrich("DE| Show", null, "tt12345", listOf(provider), options = options).single())
            assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun localizedTextOverridesCompleteProviderEpisodes() = runTest {
        for ((prefix, texts) in listOf("DE|" to listOf("Deutsch"), "BS|" to listOf("Bosanski"), "BS|" to listOf("", "Hrvatski"))) {
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse().setBody("""{"results":[{"id":42,"name":"Show"}]}"""))
                texts.forEach { server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"$it"}]}""")) }
                val repo = MetadataRepository(folder.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("3/").toString())
                val original = episode(thumb = "individual", plot = "English provider text")
                val result = repo.enrich("$prefix Show", null, null, listOf(original),
                    options = MetadataOptions(true, "a".repeat(32), metadataLanguage("$prefix Show", "auto", "en"), tvmaze = false)).single()
                assertEquals(original.copy(plot = texts.last()), result)
                assertEquals(1 + texts.size, server.requestCount)
            } finally { server.shutdown() }
        }
    }

    @Test fun englishTmdbTextPrecedesProviderFallback() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"results":[{"id":42,"name":"Show"}]}"""))
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":""}]}"""))
            server.enqueue(MockResponse().setBody("""{"episodes":[{"episode_number":1,"overview":"English TMDB"}]}"""))
            val original = episode(thumb = "individual", plot = "Provider")
            val repo = MetadataRepository(folder.newFolder(), OkHttpClient(), tmdbEndpoint = server.url("3/").toString())
            assertEquals(original.copy(plot = "English TMDB"), repo.enrich("DE| Show", null, null, listOf(original),
                options = MetadataOptions(true, "a".repeat(32), "de-DE", tvmaze = false)).single())
            assertEquals(3, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun parsesImagesAndRemovesHtml() {
        val parsed = Json.decodeFromString<List<MazeEpisode>>(payload)
        val merged = mergeMetadata(listOf(episode()), parsed).single()
        assertEquals("https://img/medium", merged.thumb)
        assertEquals("Hello world & friends.", merged.plot)
        assertEquals(episode().copy(thumb = merged.thumb, plot = merged.plot), merged)
    }

    @Test fun matchesBySeasonAndNumberAndPreservesProviderFields() {
        val parsed = Json.decodeFromString<List<MazeEpisode>>(payload)
        val original = listOf(episode(thumb = "provider-image", plot = "provider-plot"), episode(2), episode(number = 2))
        assertEquals(original, mergeMetadata(original, parsed))
        assertEquals("https://original", mergeMetadata(listOf(episode()), listOf(MazeEpisode(1, 1, MazeImage(original = "https://original")))).single().thumb)
        assertEquals(listOf(episode()), mergeMetadata(listOf(episode()), parsed + parsed))
    }

    @Test fun persistentCacheSurvivesRepositoryRecreationAndExpires() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            var time = 1000L
            val dir = folder.newFolder()
            fun repo() = MetadataRepository(dir, OkHttpClient(), { time }, server.url("/").toString())
            fun respond() {
                server.enqueue(MockResponse().setBody("""[{"show":{"id":42,"name":"Show","premiered":"2020-01-01"}}]"""))
                server.enqueue(MockResponse().setBody(payload))
            }
            respond()
            val result = repo().enrich("Show (2020) HD", 2020, null, listOf(episode()))
            assertEquals("https://img/medium", result.single().thumb)
            assertEquals(result, repo().enrich("Show (2020) HD", 2020, null, listOf(episode())))
            assertEquals(2, server.requestCount)
            time += TimeUnit.DAYS.toMillis(8)
            respond()
            repo().enrich("Show (2020) HD", 2020, null, listOf(episode()))
            assertEquals(4, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun replacesAllSeriesCoversButKeepsIndividualProviderImagesAndFields() {
        val covers = listOf("catalogue", "detail", "backdrop")
        val original = (covers + listOf("shared", " shared ", "individual", " ", null)).mapIndexed { index, url ->
            episode(number = index + 1, thumb = url, plot = "Provider plot")
        }
        val metadata = original.map { MazeEpisode(it.season, it.number, MazeImage(medium = "maze-${it.number}")) }
        val merged = mergeMetadata(original, metadata, covers)
        original.indices.forEach { index ->
            assertEquals(original[index].copy(thumb = if (index == 5) "individual" else "maze-${index + 1}"), merged[index])
        }
    }

    @Test fun unavailableOrAmbiguousMetadataKeepsPlaceholderVisible() {
        val original = listOf(episode(thumb = "cover", plot = "Provider plot"))
        val match = MazeEpisode(1, 1, MazeImage(medium = " ", original = ""))
        assertEquals(original, mergeMetadata(original, emptyList(), listOf("cover")))
        assertEquals(original, mergeMetadata(original, listOf(match), listOf("cover")))
        val withImage = match.copy(image = MazeImage(medium = "maze"))
        assertEquals(original, mergeMetadata(original, listOf(withImage, withImage), listOf("cover")))
        assertEquals("maze", mergeMetadata(original, listOf(withImage), listOf(" cover ")).single().thumb)
    }

    @Test fun placeholdersTriggerLookupDespiteCompletePlotsAndCachedImagesAreMergedAgain() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val dir = folder.newFolder()
            fun repo() = MetadataRepository(dir, OkHttpClient(), endpoint = server.url("/").toString())
            server.enqueue(MockResponse().setBody("""{"id":7,"name":"Show"}"""))
            server.enqueue(MockResponse().setBody(payload))
            val covers = listOf(episode(thumb = "cover", plot = "Provider plot"))
            assertEquals("https://img/medium", repo().enrich("Show", null, "tt12345", covers, listOf("cover")).single().thumb)
            val repeated = listOf(episode(thumb = "shared", plot = "Plot"), episode(number = 2, thumb = "shared", plot = "Plot"))
            val cached = repo().enrich("Show", null, "tt12345", repeated)
            assertEquals("https://img/medium", cached[0].thumb)
            assertEquals(repeated[1], cached[1])
            val individual = listOf(episode(thumb = "individual", plot = "Plot"))
            assertEquals(individual, repo().enrich("Other", null, null, individual))
            assertEquals(2, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun cachesNegativeMatchesButNotServerFailures() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val dir = folder.newFolder()
            fun repo() = MetadataRepository(dir, OkHttpClient(), endpoint = server.url("/").toString())
            server.enqueue(MockResponse().setBody("[]"))
            assertEquals(listOf(episode()), repo().enrich("Missing", null, null, listOf(episode())))
            repo().enrich("Missing", null, null, listOf(episode()))
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setResponseCode(500))
            try { repo().enrich("Other", null, null, listOf(episode())); fail("Must report failure") } catch (_: java.io.IOException) { }
            server.enqueue(MockResponse().setBody("[]"))
            repo().enrich("Other", null, null, listOf(episode()))
            assertEquals(3, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun knownIdSkipsSearchAndYearDisambiguatesRemakes() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val repo = MetadataRepository(folder.newFolder(), OkHttpClient(), endpoint = server.url("/").toString())
            server.enqueue(MockResponse().setBody("""{"id":7,"name":"Original"}"""))
            server.enqueue(MockResponse().setBody(payload))
            repo.enrich("Localized name", null, "tt12345", listOf(episode()))
            assertEquals("/lookup/shows?imdb=tt12345", server.takeRequest().path)
            assertEquals("/shows/7/episodes", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""[{"show":{"id":1,"name":"Show","premiered":"1990-01-01"}},{"show":{"id":2,"name":"Show","premiered":"2020-01-01"}}]"""))
            server.enqueue(MockResponse().setBody(payload))
            repo.enrich("Show", 2020, null, listOf(episode()))
            server.takeRequest()
            assertEquals("/shows/2/episodes", server.takeRequest().path)
        } finally { server.shutdown() }
    }
}
