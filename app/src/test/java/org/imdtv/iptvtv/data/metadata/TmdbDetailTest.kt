package org.imdtv.iptvtv.data.metadata

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.model.Kind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TmdbDetailTest {
    @Test fun controlledTitlesAndAttachedYearsForMoviesAndTv() = runTest {
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) {
            val key = if (kind == Kind.MOVIE) "title" else "name"
            val date = if (kind == Kind.MOVIE) "release_date" else "first_air_date"
            for ((query, candidate) in listOf(
                "Name-2026[MULTI-SUB]" to "Name", "Name -2026[MULTI-SUB]" to "Name",
                "Name 2026 [MULTI-SUB]" to "Name", "Mission - Impossible" to "Mission: Impossible",
                "Schindlers List" to "Schindler's List", "A & B" to "A and B",
                "A und B" to "A & B", "Show" to "Show: A Beginning"
            )) withServer { server, repo ->
                server.respond("""{"results":[{"id":7,"$key":"Localized","original_$key":"$candidate","$date":"2026-01-01"}]}""")
                server.respond("""{"overview":"English returned in localized response"}""")
                assertEquals(query, "English returned in localized response", repo.enrichDetail(kind, query, 2026, null,
                    "Provider", emptyList(), options = options()).plot)
                assertEquals(if (query.startsWith("Name")) "Name" else query,
                    server.takeRequest().requestUrl!!.queryParameter("query"))
            }
        }
    }

    @Test fun searchFallbackMergesIdsAndRestartsDesiredDetailLanguage() = runTest {
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) for (language in listOf("de-DE", "bs-BA")) withServer { server, repo ->
            val key = if (kind == Kind.MOVIE) "title" else "name"
            val chain = languageFallbacks(language)
            for (searchLanguage in chain) server.respond(if (searchLanguage == "en-US")
                """{"results":[{"id":7,"$key":"Show"},{"id":7,"$key":"Show"}]}""" else """{"results":[]}""")
            server.respond("""{"overview":"Target language"}""")
            assertEquals("Target language", repo.enrichDetail(kind, "Show", null, null, "Provider", emptyList(), options = options(language)).plot)
            assertEquals(chain, chain.map { server.takeRequest().requestUrl!!.queryParameter("language") })
            assertEquals(language, server.takeRequest().requestUrl!!.queryParameter("language"))
        }
    }

    @Test fun subtitlesNeverDropSequelNumbersOrGuessBetweenRemakes() = runTest {
        for (candidate in listOf("Show 2: Return", "Show II: Return", "Show: Part 2")) withServer { server, repo ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = MockResponse().setBody(
                    """{"results":[{"id":7,"title":"$candidate","release_date":"2026-01-01"},{"id":8,"title":"$candidate","release_date":"2026-01-01"}]}""")
            }
            assertEquals("Provider", repo.enrichDetail(Kind.MOVIE, "Show", 2026, null, "Provider", emptyList(), options = options()).plot)
        }
    }

    @Test fun singleSubtitleNeedsExactYearAndCannotHideSequelMarkers() = runTest {
        for ((candidate, year) in listOf("Show 2: Return" to 2026, "Show II: Return" to 2026,
            "Show: Part 2" to 2026, "Show: Return" to 2025, "Show: Return" to null)) withServer { server, repo ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = MockResponse().setBody(
                    """{"results":[{"id":7,"title":"$candidate","release_date":"2026-01-01"}]}""")
            }
            assertEquals("Provider", repo.enrichDetail(Kind.MOVIE, "Show", year, null, "Provider", emptyList(), options = options()).plot)
        }
    }

    @Test fun exactTitleBeatsVariantAndYearSelectsRemake() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":8,"title":"A and B","release_date":"2026-01-01"},{"id":7,"title":"A & B","release_date":"2026-01-01"},{"id":9,"title":"A & B","release_date":"2025-01-01"}]}""")
            server.respond("""{"overview":"Exact remake"}""")
            assertEquals("Exact remake", repo.enrichDetail(Kind.MOVIE, "A & B", 2026, null, "Provider", emptyList(), options = options()).plot)
            server.takeRequest()
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun weightedVariantsForMoviesAndTv() = runTest {
        val pairs = listOf(
            "\u010cuvar \u0107uti \u0161uma \u017eivot \u0111ak" to "Cuvar cuti suma zivot djak",
            "Am\u00e9lie" to "Amelie", "M\u00e4dchen" to "Maedchen",
            "Sch\u00f6n Gr\u00fc\u00dfe" to "Schoen Gruesse", "Movie II" to "Movie 2",
            "Movie IV" to "Movie 4", "Movie Part 1" to "Movie Vol. I",
            "The Movie" to "Movie", "Spider-Man" to "Spider Man",
            "Name - 2026 [MULTI-SUB]" to "Name",
            "Movie Unrated" to "Movie", "Movie Extended" to "Movie",
            "Movie (DE)" to "Movie", "Movie (Director's Cut)" to "Movie")
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) for ((query, candidate) in pairs) withServer { server, repo ->
            val key = if (kind == Kind.MOVIE) "title" else "name"
            val date = if (kind == Kind.MOVIE) "release_date" else "first_air_date"
            server.respond("""{"results":[{"id":7,"$key":"$candidate","$date":"2026-01-01"}]}""")
            server.respond("""{"overview":"Translated"}""")
            assertEquals(query, "Translated", repo.enrichDetail(kind, query, 2026, null, "Provider",
                emptyList(), options = options()).plot)
        }
    }

    @Test fun popularityThenVotesResolveTiesWithoutOverridingTitleOrYear() = runTest {
        for ((first, second, expected) in listOf(
            Triple("\"popularity\":1,\"vote_count\":900", "\"popularity\":20,\"vote_count\":2", "8"),
            Triple("\"popularity\":20,\"vote_count\":900", "\"popularity\":20,\"vote_count\":2", "7")
        )) withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Movie",$first},{"id":8,"title":"Movie",$second},{"id":9,"title":"Movie 2","popularity":99999}]}""")
            server.respond("""{"overview":"Winner"}""")
            assertEquals("Winner", repo.enrichDetail(Kind.MOVIE, "Movie", null, null, "Provider", emptyList(), options = options()).plot)
            server.takeRequest()
            assertEquals("/3/movie/$expected", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun alternateQueryKeepsDesiredDetailLanguage() = runTest {
        withServer { server, repo ->
            val queries = mutableListOf<String?>()
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.endsWith("/movie/7")) {
                        assertEquals("de-DE", url.queryParameter("language"))
                        return MockResponse().setBody("""{"overview":"Deutsch"}""")
                    }
                    synchronized(queries) { queries += url.queryParameter("query") }
                    return MockResponse().setBody(if (url.queryParameter("query") == "Movie")
                        """{"results":[{"id":7,"title":"Movie"},{"id":7,"title":"Movie"}]}""" else """{"results":[]}""")
                }
            }
            assertEquals("Deutsch", repo.enrichDetail(Kind.MOVIE, "Movie Extended", null, null,
                "English provider", emptyList(), options = options()).plot)
            assertTrue(queries.contains("Movie Extended"))
            assertTrue(queries.contains("Movie"))
        }
    }


    @Test fun sequelAndExactTitleCannotBeOverriddenByPopularity() = runTest {
        for (query in listOf("Movie 1", "Movie Part I", "Movie Vol. 1")) withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Movie 1"},{"id":8,"title":"Movie II","popularity":999999,"vote_count":999999},{"id":9,"title":"Other 1","popularity":999999}]}""")
            server.respond("""{"overview":"Correct part"}""")
            assertEquals("Correct part", repo.enrichDetail(Kind.MOVIE, query, null, null, "Provider", emptyList(), options = options()).plot)
            server.takeRequest()
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
        }
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"The Movie"},{"id":8,"title":"Movie","popularity":999999}]}""")
            server.respond("""{"overview":"Exact"}""")
            assertEquals("Exact", repo.enrichDetail(Kind.MOVIE, "The Movie", null, null, "Provider", emptyList(), options = options()).plot)
            server.takeRequest()
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun editionsAreVariantsAndPreserveNumbersAndRealTitleWords() {
        for (marker in listOf("Unrated", "Director's Cut", "Extended", "Extended Cut", "Theatrical Cut",
            "Ultimate Edition", "(DE)", "(EN)", "(OV)", "(OmU)", "OV", "OmU", "German", "Dubbed")) {
            assertEquals(marker, "Movie 2", tmdbWithoutEditions("Movie 2 $marker"))
            assertTrue(tmdbSearchQueries("Movie 2 $marker").contains("Movie 2"))
            assertEquals("Movie 2 $marker", tmdbSearchQueries("Movie 2 $marker").first())
        }
        assertEquals("Extended Family", tmdbWithoutEditions("Extended Family"))
        assertEquals("German Lessons", tmdbWithoutEditions("German Lessons"))
        assertEquals("Movie 2", tmdbSearchQueries("Movie 2").single())
        assertTrue(tmdbSearchQueries("Movie II").contains("movie 2"))
    }


    @Test fun allFourCacheAreasUseCentralVersionAndReuseResponses() = runTest {
        withServer { server, repo ->
            server.respond("""{"tv_results":[{"id":7}]}""")
            server.respond("""{"overview":"Deutsch"}""")
            server.respond("""{"episodes":[{"episode_number":1,"overview":"Folge"}]}""")
            repeat(2) {
                val result = repo.enrichDetail(Kind.SERIES, "Show", null, "tt123", "Provider",
                    listOf(episode(1)), options = options())
                assertEquals("Deutsch", result.plot)
                assertEquals("Folge", result.episodes.single().plot)
            }
            server.respond("""{"results":[{"id":7,"title":"Show"}]}""")
            server.respond("""{"overview":"Film"}""")
            repeat(2) { assertEquals("Film", repo.enrichDetail(Kind.MOVIE, "Show", null, null,
                "Provider", emptyList(), options = options()).plot) }
            assertEquals("v9", TMDB_CACHE_VERSION)
            val keys = listOf("tv|find|tt123", "tv|7|detail|de-DE", "tv|7|season|1|de-DE",
                "movie|search|Show|null|de-DE", "movie|7|detail|de-DE")
            val files = folder.root.walkTopDown().filter { it.extension == "json" }.map { it.name }.toSet()
            for (key in keys) {
                val hash = MessageDigest.getInstance("SHA-256").digest("$TMDB_CACHE_VERSION|tmdb|$key".toByteArray())
                    .joinToString("") { "%02x".format(it) }
                assertTrue(key, "$hash.json" in files)
            }
            assertEquals(5, server.requestCount)
        }
    }

    @get:Rule val folder = TemporaryFolder()
    private fun options(language: String = "de-DE") = MetadataOptions(true, "a".repeat(32), language, false, false)
    private fun episode(number: Int) = Episode("$number", 1, number, "Provider episode", "English provider", "individual-$number", 100, "stream-$number")
    private fun MockWebServer.respond(body: String) { enqueue(MockResponse().setBody(body)) }
    private suspend fun withServer(block: suspend (MockWebServer, MetadataRepository) -> Unit) {
        val server = MockWebServer()
        server.start()
        try {
            block(server, MetadataRepository(folder.newFolder(), OkHttpClient(),
                endpoint = server.url("maze/").toString(), tmdbEndpoint = server.url("3/").toString()))
        } finally { server.shutdown() }
    }

    @Test fun titleThenOriginalCategoryThenAppRegardlessOfLegacySettings() {
        for (setting in listOf("auto", "app", "en-US")) {
            assertEquals("de-DE", metadataLanguage("GE| Show", setting, "bs", "EXYU| SERIJE"))
            assertEquals("bs-BA", metadataLanguage("Show", setting, "de", "EXYU| SERIJE"))
            assertEquals("de-DE", metadataLanguage("Show", setting, "bs", "GE| SERIEN"))
            assertEquals("bs-BA", metadataLanguage("Show", setting, "bs", "[MULTI] TOP 2026 MOVIES"))
            assertEquals("de-DE", metadataLanguage("Show", setting, "de", "Neutral"))
            assertEquals("bs-BA", metadataLanguage("Show", setting, "bs", null))
        }
        for (code in listOf("EXYU", "BIH", "HR", "SRB")) {
            assertEquals("bs-BA", metadataLanguage("Show", "auto", "de", "$code| Shows"))
        }
        for ((code, language) in mapOf("TR" to "tr-TR", "FR" to "fr-FR", "ES" to "es-ES", "IT" to "it-IT")) {
            assertEquals(language, metadataLanguage("$code| Show", "auto", "bs", "GE| Shows"))
            assertEquals(language, metadataLanguage("Show", "auto", "bs", "$code| Shows"))
        }
        assertEquals("de-DE", metadataLanguage("Show", "auto", "de-DE,bs-BA"))
    }

    @Test fun multiIsRemovedAndDoesNotHideFollowingCountryPrefixes() {
        for (prefix in listOf("[MULTI] ", "MULTI| ", "[multi] MULTI| ")) {
            assertEquals("Show" to null, seriesPrefix(prefix + "Show"))
            assertEquals("Show" to "de-DE", seriesPrefix(prefix + "GE| Show"))
            assertEquals("de-DE", metadataLanguage(prefix + "GE| Show", "auto", "bs", "EXYU| Shows"))
            assertEquals("bs-BA", metadataLanguage(prefix + "Show", "auto", "de", "[MULTI] EXYU| Shows"))
        }
    }

    @Test fun movieWithoutProviderDetailsUsesCleanSearchAndLocalizedDetail() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show","release_date":"2026-01-01"}]}""")
            server.respond("""{"overview":"Deutsch"}""")
            val result = repo.enrichDetail(Kind.MOVIE, "[MULTI] GE| Show", 2026, null, null, emptyList(), options = options())
            assertEquals("Deutsch", result.plot)
            assertTrue(result.episodes.isEmpty())
            val search = server.takeRequest().requestUrl!!
            assertEquals("/3/search/movie", search.encodedPath)
            assertEquals("Show", search.queryParameter("query"))
            assertEquals("2026", search.queryParameter("primary_release_year"))
            assertEquals("de-DE", search.queryParameter("language"))
            val detail = server.takeRequest().requestUrl!!
            assertEquals("/3/movie/7", detail.encodedPath)
            assertEquals("de-DE", detail.queryParameter("language"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun seriesMainTextDoesNotRequireEpisodes() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            server.respond("""{"overview":"Deutsch"}""")
            assertEquals("Deutsch", repo.enrichDetail(Kind.SERIES, "Show", null, null,
                "English provider", emptyList(), options = options()).plot)
            assertEquals("/3/search/tv", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals("/3/tv/7", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun emptyImdbLookupFallsBackToTitleForMoviesAndSeries() = runTest {
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) withServer { server, repo ->
            server.respond("""{"movie_results":[],"tv_results":[]}""")
            val type = if (kind == Kind.MOVIE) "movie" else "tv"
            val titleKey = if (kind == Kind.MOVIE) "title" else "name"
            server.respond("""{"results":[{"id":7,"$titleKey":"Show"}]}""")
            server.respond("""{"overview":"Deutsch"}""")
            assertEquals("Deutsch", repo.enrichDetail(kind, "Show", null, "tt123", "Provider", emptyList(), options = options()).plot)
            assertEquals("/3/find/tt123", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals("/3/search/$type", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals("/3/$type/7", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun balkanFallbackIsPerDescriptionAndNeverBlockedByCompleteProviderData() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            server.respond("""{"overview":" "}""")
            server.respond("""{"overview":""}""")
            server.respond("""{"overview":"Srpski main"}""")
            server.respond("""{"episodes":[{"episode_number":1,"overview":"Bosanski"},{"episode_number":2,"overview":""},{"episode_number":3,"overview":""},{"episode_number":4,"overview":""}]}""")
            server.respond("""{"episodes":[{"episode_number":1,"overview":"Do not replace"},{"episode_number":2,"overview":"Hrvatski"}]}""")
            server.respond("""{"episodes":[{"episode_number":3,"overview":"Srpski"}]}""")
            server.respond("""{"episodes":[{"episode_number":4,"overview":"English TMDB"}]}""")
            val original = (1..4).map(::episode)
            val result = repo.enrichDetail(Kind.SERIES, "Show", null, null, "English provider", original,
                options = options("bs-BA"))
            assertEquals("Srpski main", result.plot)
            assertEquals(listOf("Bosanski", "Hrvatski", "Srpski", "English TMDB"), result.episodes.map { it.plot })
            original.zip(result.episodes).forEach { (before, after) -> assertEquals(before.copy(plot = after.plot), after) }
            val requests = (1..8).map { server.takeRequest().requestUrl!! }
            assertEquals(listOf("bs-BA", "hr-HR", "sr-RS"), requests.subList(1, 4).map { it.queryParameter("language") })
            assertEquals(listOf("bs-BA", "hr-HR", "sr-RS", "en-US"), requests.drop(4).map { it.queryParameter("language") })
        }
    }

    @Test fun englishThenProviderFallbackForBothMainDescriptionTypes() = runTest {
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) for (english in listOf("English TMDB", "")) withServer { server, repo ->
            val titleKey = if (kind == Kind.MOVIE) "title" else "name"
            server.respond("""{"results":[{"id":7,"$titleKey":"Show"}]}""")
            server.respond("""{"overview":""}""")
            server.respond("""{"overview":"$english"}""")
            assertEquals(english.ifEmpty { "Provider" }, repo.enrichDetail(kind, "Show", null, null,
                "Provider", emptyList(), options = options()).plot)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun failedLanguageRequestsPreserveProviderForMainAndEpisodes() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            repeat(4) { server.enqueue(MockResponse().setResponseCode(500)) }
            val original = listOf(episode(1))
            assertEquals(MetadataResult("Provider", original), repo.enrichDetail(Kind.SERIES, "Show", null, null,
                "Provider", original, options = options()))
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun languageSwitchUsesSeparateCacheAndDoesNotKeepPreviousTranslation() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            server.respond("""{"overview":"Deutsch"}""")
            server.respond("""{"episodes":[{"episode_number":1,"overview":"Deutsch episode"}]}""")
            val original = listOf(episode(1))
            suspend fun load(language: String) = repo.enrichDetail(Kind.SERIES, "[MULTI] Show", null, null,
                "Provider", original, options = options(metadataLanguage("[MULTI] Show", "auto", language)))
            assertEquals("Deutsch", load("de").plot)
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            server.respond("""{"overview":"Bosanski"}""")
            server.respond("""{"episodes":[{"episode_number":1,"overview":"Bosanski episode"}]}""")
            val bosnian = load("bs")
            assertEquals("Bosanski", bosnian.plot)
            assertEquals("Bosanski episode", bosnian.episodes.single().plot)
            assertEquals("Deutsch", load("de").plot)
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun oldNegativeLookupCacheDoesNotBlockNewVersion() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val dir = folder.newFolder()
            val cache = File(dir, "tmdb").apply { mkdirs() }
            val key = "v6|tmdb|tv|search|Show|null|de-DE"
            val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
            File(cache, "$hash.json").writeText(Json.encodeToString(TmdbCache.serializer(), TmdbCache(Long.MAX_VALUE, "{}")))
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            server.respond("""{"overview":"Deutsch"}""")
            val repo = MetadataRepository(dir, OkHttpClient(), tmdbEndpoint = server.url("3/").toString())
            assertEquals("Deutsch", repo.enrichDetail(Kind.SERIES, "Show", null, null, "Provider", emptyList(), options = options()).plot)
            assertEquals(2, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun movieAndTvCacheEntriesCannotCollide() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show"}]}""")
            server.respond("""{"overview":"Movie"}""")
            server.respond("""{"results":[{"id":7,"name":"Show"}]}""")
            server.respond("""{"overview":"Series"}""")
            suspend fun load(kind: Kind) = repo.enrichDetail(kind, "Show", null, null, null, emptyList(), options = options()).plot
            assertEquals("Movie", load(Kind.MOVIE))
            assertEquals("Series", load(Kind.SERIES))
            assertEquals("Movie", load(Kind.MOVIE))
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun disabledTmdbSkipsRequestsAndEnabledTmdbResolvesTies() = runTest {
        withServer { server, repo ->
            assertEquals("Provider", repo.enrichDetail(Kind.MOVIE, "Show", null, null, "Provider", emptyList(),
                options = options().copy(enabled = false)).plot)
            assertEquals(0, server.requestCount)
            server.respond("""{"results":[{"id":7,"title":"Show"},{"id":8,"title":"Show"}]}""")
            server.respond("""{"overview":"Selected"}""")
            assertEquals("Selected", repo.enrichDetail(Kind.MOVIE, "Show", null, null, "Provider", emptyList(), options = options()).plot)
            assertEquals(2, server.requestCount)
        }
    }
    @Test fun providerSuffixesProduceCleanMovieQueryAndYearInAppLanguage() = runTest {
        for (marker in listOf("[MULTI]", "[MULTI-LANG]")) for (app in listOf("bs", "de")) withServer { server, repo ->
            val title = "Gabriella 2026 - $marker"
            val language = metadataLanguage(title, "auto", app, "[MULTI-LANG] Top 2026 Movies")
            server.respond("""{"results":[{"id":6,"title":"Gabriella","release_date":"2025-01-01"},{"id":7,"title":"Gabriella","release_date":"2026-01-01"}]}""")
            server.respond("""{"overview":"Translated"}""")
            assertEquals("Translated", repo.enrichDetail(Kind.MOVIE, title, null, null, "Provider", emptyList(), options = options(language)).plot)
            val search = server.takeRequest().requestUrl!!
            assertEquals("Gabriella", search.queryParameter("query"))
            assertEquals("2026", search.queryParameter("primary_release_year"))
            assertEquals(language, search.queryParameter("language"))
            val detail = server.takeRequest().requestUrl!!
            assertEquals("/3/movie/7", detail.encodedPath)
            assertEquals(language, detail.queryParameter("language"))
            assertEquals(2, server.requestCount)
        }
    }
    @Test fun yearHintsAndGenreBreakTiesWithoutExcludingOtherGenres() = runTest {
        for (genre in listOf("Animation", "Animationsfilm", "Animacija", "ANIMIRANI")) withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show","release_date":"2026-01-01","genre_ids":[16]},{"id":8,"title":"Show","release_date":"2026-01-01","genre_ids":[27]}]}""")
            server.respond("""{"overview":"Animation"}""")
            assertEquals("Animation", repo.enrichDetail(Kind.MOVIE, "Show 2025 - [MULTI]", null, null, null,
                emptyList(), options = options(), detailYear = 2026, genre = genre).plot)
            assertEquals("2026", server.takeRequest().requestUrl!!.queryParameter("primary_release_year"))
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
        }
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show","release_date":"2026-01-01","genre_ids":[27]},{"id":8,"title":"Show","release_date":"2025-01-01","genre_ids":[16]}]}""")
            server.respond("""{"overview":"Catalog wins"}""")
            assertEquals("Catalog wins", repo.enrichDetail(Kind.MOVIE, "Show 2025", 2026, null, null,
                emptyList(), options = options(), detailYear = 2025, genre = "Animation").plot)
            assertEquals("2026", server.takeRequest().requestUrl!!.queryParameter("primary_release_year"))
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun fallbackSearchOmitsYearAndAcceptsNearbyRelease() = runTest {
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) withServer { server, repo ->
            val key = if (kind == Kind.MOVIE) "title" else "name"
            val date = if (kind == Kind.MOVIE) "release_date" else "first_air_date"
            val param = if (kind == Kind.MOVIE) "primary_release_year" else "first_air_date_year"
            server.respond("""{"results":[]}""")
            server.respond("""{"results":[{"id":7,"$key":"Show","$date":"2025-01-01"}]}""")
            server.respond("""{"overview":"Nearby"}""")
            assertEquals("Nearby", repo.enrichDetail(kind, "Show 2026 - [MULTI-LANG]", null, null,
                null, emptyList(), options = options()).plot)
            assertEquals("2026", server.takeRequest().requestUrl!!.queryParameter(param))
            assertNull(server.takeRequest().requestUrl!!.queryParameter(param))
            server.takeRequest()
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun missingUnknownAndNonmatchingGenresUseStableTieBreak() = runTest {
        for (genre in listOf(null, "Unknown", "Drama")) withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show","genre_ids":[16]},{"id":8,"title":"Show","genre_ids":[27]}]}""")
            server.respond("""{"overview":"Stable winner"}""")
            assertEquals("Stable winner", repo.enrichDetail(Kind.MOVIE, "Show", null, null, "Provider",
                emptyList(), options = options(), genre = genre).plot)
            server.takeRequest()
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals(2, server.requestCount)
        }
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show","genre_ids":[27]}]}""")
            server.respond("""{"overview":"Valid"}""")
            assertEquals("Valid", repo.enrichDetail(Kind.MOVIE, "Show", null, null, null,
                emptyList(), options = options(), genre = "Animation").plot)
        }
    }

    @Test fun exactTitlesAndYearSignalsAlwaysOutrankGenre() = runTest {
        withServer { server, repo ->
            server.respond("""{"results":[{"id":7,"title":"Show","release_date":"2026-01-01"},{"id":8,"title":"Show","release_date":"2025-01-01","genre_ids":[16]},{"id":9,"title":"Different","release_date":"2026-01-01","genre_ids":[16]}]}""")
            server.respond("""{"overview":"Exact"}""")
            assertEquals("Exact", repo.enrichDetail(Kind.MOVIE, "Show", 2026, null, null,
                emptyList(), options = options(), genre = "Animation").plot)
            server.takeRequest()
            assertEquals("/3/movie/7", server.takeRequest().requestUrl!!.encodedPath)
        }
    }
}
