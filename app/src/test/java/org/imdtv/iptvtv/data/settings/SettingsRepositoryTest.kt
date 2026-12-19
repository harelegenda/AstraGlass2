package org.imdtv.iptvtv.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25])
class SettingsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    // Own scope, not runTest's: DataStore keeps a coroutine alive that runTest would wait on.
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefs by lazy { PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("t.preferences_pb") } }
    private val repo by lazy { SettingsRepository(prefs) }

    @After fun tearDown() = scope.cancel()

    @Test fun timeshiftConnectionModeDefaultsRoundTripsAndRejectsUnknownValues() = runTest {
        assertEquals(TimeshiftConnectionMode.AUTO, repo.settings.first().timeshiftConnectionMode)
        for (mode in TimeshiftConnectionMode.entries) {
            repo.update { it.copy(timeshiftConnectionMode = mode) }
            assertEquals(mode, SettingsRepository(prefs).settings.first().timeshiftConnectionMode)
        }
        prefs.edit { it[stringPreferencesKey("timeshift_connection_mode")] = "future" }
        assertEquals(TimeshiftConnectionMode.AUTO, repo.settings.first().timeshiftConnectionMode)
    }

    @Test fun timeshiftSettingsRoundTripAndUnknownPresetIsOff() = runTest {
        assertEquals(TimeshiftPreset.OFF, repo.settings.first().timeshiftPreset)
        for (preset in TimeshiftPreset.entries) for (target in TimeshiftTarget.entries) {
            repo.update { it.copy(timeshiftPreset = preset, timeshiftTarget = target) }
            assertEquals(preset, repo.settings.first().timeshiftPreset)
            assertEquals(target, repo.settings.first().timeshiftTarget)
        }
        prefs.edit { it[stringPreferencesKey("timeshift_preset")] = "future" }
        assertEquals(TimeshiftPreset.OFF, repo.settings.first().timeshiftPreset)
    }
    @Test fun removePersonalKeyRestoresKeylessMode() = runTest {
        prefs.edit { it[stringPreferencesKey("opensubtitles_api_key")] = "secret" }
        assertEquals("secret", repo.settings.first().openSubtitlesApiKey)
        repo.update { it.copy(openSubtitlesApiKey = "") }
        assertEquals("", repo.settings.first().openSubtitlesApiKey)
        assertNull(prefs.data.first()[stringPreferencesKey("opensubtitles_api_key")])
    }
    @Test fun phoneKeyIsTrimmedSavedImmediatelyAndReportsOutcome() = runTest {
        var stored = "existing"
        val form = org.imdtv.iptvtv.data.support.parseForm("key=%20new-key%20")
        val saved = org.imdtv.iptvtv.ui.settings.saveReceivedSubtitleKey(form["key"]!!) { stored = it }
        assertEquals(org.imdtv.iptvtv.ui.settings.SubtitleKeySaveResult.SAVED, saved)
        assertEquals("new-key", stored)
        assertEquals(org.imdtv.iptvtv.ui.settings.SubtitleKeySaveResult.EMPTY,
            org.imdtv.iptvtv.ui.settings.saveReceivedSubtitleKey("  ") { stored = it })
        assertEquals("new-key", stored)
        assertEquals(org.imdtv.iptvtv.ui.settings.SubtitleKeySaveResult.FAILED,
            org.imdtv.iptvtv.ui.settings.saveReceivedSubtitleKey("key") { throw java.io.IOException("storage") })
    }
    @Test fun lastLiveEntrySurvivesReloadAndCanBeCleared() = runTest {
        for (key in listOf("favourites", "custom:42")) {
            repo.update { it.copy(lastLiveChannelId = 42L, lastLiveEntryKey = key) }
            val loaded = SettingsRepository(prefs).settings.first()
            assertEquals(42L, loaded.lastLiveChannelId)
            assertEquals(key, loaded.lastLiveEntryKey)
        }
        repo.update { it.copy(lastLiveEntryKey = null) }
        assertNull(SettingsRepository(prefs).settings.first().lastLiveEntryKey)
    }

    @Test fun croatianFallbackDefaultsOnButRespectsSavedChoice() = runTest {
        assertEquals(true, repo.settings.first().metadataCroatian)
        repo.update { it.copy(metadataCroatian = false) }
        assertFalse(SettingsRepository(prefs).settings.first().metadataCroatian)
    }

    @Test fun metadataSwitchesPersist() = runTest {
        assertTrue(repo.settings.first().autoTranslateDescriptions)
        assertTrue(repo.settings.first().cacheMetadataLocally)
        repo.update { it.copy(autoTranslateDescriptions = false, cacheMetadataLocally = false) }
        val loaded = SettingsRepository(prefs).settings.first()
        assertFalse(loaded.autoTranslateDescriptions)
        assertFalse(loaded.cacheMetadataLocally)
    }
    @Test fun onlineSubtitleSettingsFailClosedWithoutKeystore() = runTest {
        // Robolectric API 25 has no AndroidKeyStore: never fall back to a plaintext key.
        assertTrue(runCatching { repo.update { it.copy(openSubtitlesApiKey = "private-key") } }.isFailure)
        assertFalse(prefs.data.first().asMap().values.any { it == "private-key" })
        assertEquals("", repo.settings.first().openSubtitlesApiKey)
        repo.update { it.copy(onlineSubtitleLanguage = "sr") }
        assertEquals("sr", SettingsRepository(prefs).settings.first().onlineSubtitleLanguage)
        val backup = org.imdtv.iptvtv.data.backup.BSettings.of(AppSettings(openSubtitlesApiKey = "private-key"))
        assertFalse(backup.toString().contains("private-key"))
        repo.update { it.copy(onlineSubtitleLanguage = null) }
        assertNull(repo.settings.first().onlineSubtitleLanguage)
    }
    @Test fun defaultsMatchSpec() = runTest { assertEquals(AppSettings(), repo.settings.first()) }

    @Test fun homeSportsDefaultToAllAndPersistIndependentlyOfSportsHubAndHero() = runTest {
        assertTrue(repo.settings.first().homeSports.isEmpty())
        repo.update { it.copy(homeSports = setOf("tennis", "basketball"), sports = setOf("soccer"),
            homeContentType = HomeContentType.MOVIES_ONLY, homeGenres = setOf("HORROR")) }
        val loaded = SettingsRepository(prefs).settings.first()
        assertEquals(setOf("tennis", "basketball"), loaded.homeSports)
        assertEquals(setOf("soccer"), loaded.sports)
        assertEquals(HomeContentType.MOVIES_ONLY, loaded.homeContentType)
        assertEquals(setOf("HORROR"), loaded.homeGenres)
        prefs.edit { it[androidx.datastore.preferences.core.stringSetPreferencesKey("home_sports")] = setOf("tennis", "removed") }
        assertEquals(setOf("tennis"), repo.settings.first().homeSports)
        repo.update { it.copy(homeSports = emptySet()) }
        assertTrue(SettingsRepository(prefs).settings.first().homeSports.isEmpty())
    }

    @Test fun tvmazeDefaultsOnAndCanBePersistentlyDisabled() = runTest {
        assertEquals(true, repo.settings.first().tvmazeImages)
        repo.update { it.copy(tvmazeImages = false) }
        assertFalse(SettingsRepository(prefs).settings.first().tvmazeImages)
    }

    @Test fun updateRoundTripsEveryField() = runTest {
        val s = AppSettings(ThemeId.CELESTIAL_GLASS, true, AudioDecoder.HARDWARE, false, false, true, 24, true, false, 14, 0, 42L, true)
            .copy(subtitlesOn = true, subtitleLanguage = "fr", zapLeftRight = true, backToFullScreen = true, showChannelNumbers = false, themeDark = true, clock24h = false, playerClock = PlayerClock.LIVE, liveSubtitlesOn = true, headerSize = HeaderSize.SMALL, previewFade = false, vodTwoRows = true,
                showDate = false, themeLooks = mapOf("CELESTIAL_GLASS" to "TEAL;true;7;MEDIUM;false"), guidesOff = setOf("https://g/ie1.xml.gz"), wideGuideNames = true, dpadKeys = "LEFT=GUIDE")
        repo.update { s }
        assertEquals(s, repo.settings.first())
    }

    @Test fun oldPlayerClockOnReadsUniversal() = runTest {
        prefs.edit { it[androidx.datastore.preferences.core.booleanPreferencesKey("player_clock")] = true }
        assertEquals(PlayerClock.ALL, repo.settings.first().playerClock)
    }

    @Test fun aSportAddedSinceIsSwitchedOnButAHiddenOneStaysHidden() = runTest {
        // Saved by 0.7.x (no "sports_known"), with cricket switched off.
        prefs.edit { it[androidx.datastore.preferences.core.stringSetPreferencesKey("sports")] = setOf("soccer", "football", "basketball", "hockey", "rugby") }
        val s = repo.settings.first().sports
        assertEquals(true, "racing" in s)
        assertEquals(true, "tennis" in s)
        assertFalse("cricket" in s)
        repo.update { it.copy(sports = it.sports - "racing") }
        assertFalse("racing" in repo.settings.first().sports)
    }

    @Test fun eachThemeKeepsItsOwnLook() {
        val liquid = AppSettings(theme = ThemeId.CELESTIAL_GLASS).copy(headerSize = HeaderSize.MEDIUM, themeColour = ThemeColour.TEAL).withTheme(ThemeId.LIQUID_GLASS)
        assertEquals(HeaderSize.LARGE, liquid.headerSize) // Celestial's Medium doesn't carry over
        assertEquals(ThemeColour.DEFAULT, liquid.themeColour)
        val back = liquid.copy(guideRows = 8).withTheme(ThemeId.CELESTIAL_GLASS)
        assertEquals(HeaderSize.MEDIUM, back.headerSize)
        assertEquals(ThemeColour.TEAL, back.themeColour)
        assertEquals(5, back.guideRows)
        assertEquals(8, back.withTheme(ThemeId.LIQUID_GLASS).guideRows)
        assertEquals(AppSettings().copy(confirmExit = false), back.copy(confirmExit = false, wideGuideNames = true).resetAppearance())
    }

    @Test fun cinemaAndGlassKeepIndependentColoursAndModesAcrossReloadAndReset() = runTest {
        val cinema = AppSettings(theme = ThemeId.ASTRA_CINEMA, themeColour = ThemeColour.PURPLE, themeDark = true)
        repo.update { cinema.withTheme(ThemeId.CELESTIAL_GLASS).copy(themeColour = ThemeColour.TEAL) }
        val glass = SettingsRepository(prefs).settings.first()
        assertEquals(ThemeColour.TEAL, glass.themeColour)
        assertFalse(glass.themeDark)
        repo.update { glass.withTheme(ThemeId.ASTRA_CINEMA) }
        val restored = SettingsRepository(prefs).settings.first()
        assertEquals(ThemeColour.PURPLE, restored.themeColour)
        assertEquals(true, restored.themeDark)
        assertEquals(ThemeColour.TEAL, restored.withTheme(ThemeId.CELESTIAL_GLASS).themeColour)
        repo.update { it.resetAppearance() }
        assertEquals(AppSettings(), SettingsRepository(prefs).settings.first())
    }

    @Test fun channelsInGuideFollowsHeaderSize() {
        val med = AppSettings().withHeader(HeaderSize.MEDIUM)
        assertEquals(7, med.guideRows)                        // 5 at Large Ã¢â€°Ë† 6.6 at Medium on a 1080p TV
        assertEquals(5, med.withHeader(HeaderSize.LARGE).guideRows)
        assertEquals((8..14).toList(), guideRowChoices(HeaderSize.SMALL, liquid = false))
        assertEquals(14, AppSettings(guideRows = 9).withHeader(HeaderSize.SMALL).guideRows)
    }

    @Test fun subtitleLanguageClearsToNull() = runTest {
        repo.update { it.copy(subtitleLanguage = "fr") }
        repo.update { it.copy(subtitleLanguage = null) }
        assertEquals(null, repo.settings.first().subtitleLanguage)
    }

    @Test fun unknownHeaderSizeFallsBackToLarge() = runTest {
        prefs.edit { it[stringPreferencesKey("header_size")] = "HUGE" }
        assertEquals(HeaderSize.LARGE, repo.settings.first().headerSize)
    }

    @Test fun savedThemesLoadAsGlassAndPreserveTheirLooks() = runTest {
        for (theme in ThemeId.entries.filter { it !in APPEARANCE_THEMES }) {
            val saved = AppSettings(theme = theme, themeColour = ThemeColour.RED, guideRows = 8,
                themeLooks = mapOf(ThemeId.CELESTIAL_GLASS.name to "TEAL;true;7;MEDIUM;false"),
                subtitleLanguage = "de", recordingOn = true)
            repo.update { saved }
            val loaded = repo.settings.first()
            assertEquals(saved.withTheme(ThemeId.CELESTIAL_GLASS).clamped(), loaded)
            repo.update { it.copy(showPing = true) }
            assertEquals(ThemeId.CELESTIAL_GLASS.name, prefs.data.first()[stringPreferencesKey("theme")])
            assertEquals(loaded.copy(showPing = true), SettingsRepository(prefs).settings.first())
        }
    }

    @Test fun cinemaAndGlassSurviveReloadWithTheirSavedAppearance() = runTest {
        for (theme in APPEARANCE_THEMES) {
            val saved = AppSettings(theme = theme, themeColour = ThemeColour.GRAPHITE, themeDark = true,
                guideRows = 8, headerSize = HeaderSize.SMALL, previewFade = false,
                themeLooks = mapOf(ThemeId.LIQUID_GLASS.name to "TEAL;true;7;MEDIUM;false"))
            repo.update { saved }
            assertEquals(saved, SettingsRepository(prefs).settings.first())
            repo.update { it.copy(showPing = true) }
            assertEquals(theme.name, prefs.data.first()[stringPreferencesKey("theme")])
            assertEquals(saved.copy(showPing = true), SettingsRepository(prefs).settings.first())
        }
    }

    @Test fun themeRoundTrips() = runTest {
        repo.update { it.copy(theme = ThemeId.CELESTIAL_GLASS) }
        assertEquals(ThemeId.CELESTIAL_GLASS, repo.settings.first().theme)
        prefs.edit { it[stringPreferencesKey("theme")] = "MIDNIGHT" }
        assertEquals(ThemeId.CELESTIAL_GLASS, repo.settings.first().theme)
    }

    @Test fun themeColourRoundTripsAndUnknownReadsDefault() = runTest {
        repo.update { it.copy(themeColour = ThemeColour.TEAL) }
        assertEquals(ThemeColour.TEAL, repo.settings.first().themeColour)
        prefs.edit { it[stringPreferencesKey("theme_colour")] = "nonsense" }
        assertEquals(ThemeColour.DEFAULT, repo.settings.first().themeColour)
    }

    @Test fun outOfRangeValuesAreClamped() = runTest {
        repo.update { it.copy(epgDaysToKeep = 30, epgPastDays = -1, epgUpdateIntervalHours = 5) }
        val s = repo.settings.first()
        assertEquals(14, s.epgDaysToKeep); assertEquals(0, s.epgPastDays); assertEquals(12, s.epgUpdateIntervalHours)
    }

    @Test fun clearingLastChannel() = runTest {
        repo.update { it.copy(lastLiveChannelId = 7) }; repo.update { it.copy(lastLiveChannelId = null) }
        assertNull(repo.settings.first().lastLiveChannelId)
    }

    @Test fun logoAndGuideOrdersRoundTrip() = runTest {
        repo.update { it.copy(logoOrder = listOf(LogoKind.OPEN_SOURCE, LogoKind.PLAYLIST), guideOrder = listOf(GuideKind.OPEN_SOURCE, GuideKind.PLAYLIST), borrowSiblingGuide = false) }
        val s = repo.settings.first()
        assertEquals(listOf(LogoKind.OPEN_SOURCE, LogoKind.PLAYLIST), s.logoOrder)
        assertEquals(listOf(GuideKind.OPEN_SOURCE, GuideKind.PLAYLIST), s.guideOrder); assertFalse(s.borrowSiblingGuide)
    }

    @Test fun defaultsArePlaylistUserThenOpenSource() = runTest {
        assertEquals(listOf(LogoKind.PLAYLIST, LogoKind.OPEN_SOURCE), repo.settings.first().logoOrder)
        assertEquals(listOf(GuideKind.PLAYLIST, GuideKind.USER, GuideKind.OPEN_SOURCE), repo.settings.first().guideOrder)
    }

    /** Settings saved by the single-choice options before 2026-11-12 keep their meaning. */
    @Test fun oldChoicesMigrate() = runTest {
        prefs.edit { it[stringPreferencesKey("logo_source")] = "MY_PACK_FILLED"; it[stringPreferencesKey("guide_source")] = "EPGSHARE" }
        assertEquals(listOf(LogoKind.PACK, LogoKind.OPEN_SOURCE, LogoKind.PLAYLIST), repo.settings.first().logoOrder)
        assertEquals(listOf(GuideKind.OPEN_SOURCE, GuideKind.USER), repo.settings.first().guideOrder)
        prefs.edit { it[stringPreferencesKey("logo_source")] = "TV_LOGOS"; it[stringPreferencesKey("guide_source")] = "PLAYLIST" }
        assertEquals(listOf(LogoKind.OPEN_SOURCE), repo.settings.first().logoOrder)
        assertEquals(listOf(GuideKind.PLAYLIST, GuideKind.USER), repo.settings.first().guideOrder)
    }

    @Test fun badOrdersFallBack() = runTest {
        prefs.edit { it[stringPreferencesKey("logo_order")] = "BOGUS,,PLAYLIST,PLAYLIST"; it[stringPreferencesKey("guide_order")] = "" }
        assertEquals(listOf(LogoKind.PLAYLIST), repo.settings.first().logoOrder)
        assertEquals(DEFAULT_GUIDE_ORDER, repo.settings.first().guideOrder)
    }

    private suspend fun oldGuideOrder(v: String) = prefs.edit { it[stringPreferencesKey("guide_order")] = v }.let { repo.settings.first().guideOrder }

    @Test fun oldGuideOrdersGainUserSources() = runTest {
        val P = GuideKind.PLAYLIST; val U = GuideKind.USER; val O = GuideKind.OPEN_SOURCE
        assertEquals(listOf(P, U, O), oldGuideOrder("PLAYLIST,OPEN_SOURCE"))
        assertEquals(listOf(O, P, U), oldGuideOrder("OPEN_SOURCE,PLAYLIST"))
        assertEquals(listOf(O, U), oldGuideOrder("OPEN_SOURCE"))
    }

    @Test fun leavingUserSourcesOutIsKept() = runTest {
        val order = listOf(GuideKind.PLAYLIST, GuideKind.OPEN_SOURCE)
        repo.update { it.copy(guideOrder = order) }
        assertEquals(order, repo.settings.first().guideOrder)
    }

    @Test fun guideSettingsRoundTripAndClamp() = runTest {
        assertEquals(5, repo.settings.first().guideRows); assertFalse(repo.settings.first().multiLineGuide)
        repo.update { it.copy(guideRows = 9, multiLineGuide = true) }
        assertEquals(9, repo.settings.first().guideRows); assertEquals(true, repo.settings.first().multiLineGuide)
        assertEquals(10, AppSettings(guideRows = 10).clamped().guideRows) // valid with a smaller header
        assertEquals(15, AppSettings(guideRows = 40).clamped().guideRows)
    }

    @Test fun hideHeaderChannelsRoundTrip() = runTest {
        assertFalse(repo.settings.first().hideHeaderChannels)
        repo.update { it.copy(hideHeaderChannels = true) }
        assertEquals(true, repo.settings.first().hideHeaderChannels)
    }

    @Test fun recordingSettingsRoundTripAndClamp() = runTest {
        val s = AppSettings(recordingOn = true, recordTo = org.imdtv.iptvtv.recording.RecStorage.SMB, recordUsbPath = "/storage/AB/x",
            startEarlyMin = 5, endLateMin = 30, keepAwake = false, smbServer = "nas", smbShare = "tv", smbFolder = "Rec", smbUser = "me", smbPassword = "pw")
        repo.update { s }
        assertEquals(s, repo.settings.first())
        repo.update { it.copy(startEarlyMin = 7, endLateMin = 99) }
        repo.settings.first().let { assertEquals(2, it.startEarlyMin); assertEquals(5, it.endLateMin) }
    }

    @Test fun autumnAppearanceSurvivesPersistenceAndSwitching() = runTest {
        val saved = AppSettings().withTheme(ThemeId.ASTRA_AUTUMN)
            .copy(themeColour = ThemeColour.PURPLE, themeDark = true, previewFade = false)
        repo.update { saved }
        assertEquals(saved, SettingsRepository(prefs).settings.first())
        repo.update { it.withTheme(ThemeId.ASTRA_CINEMA) }
        repo.update { it.withTheme(ThemeId.ASTRA_AUTUMN) }
        val restored = repo.settings.first()
        assertEquals(ThemeColour.PURPLE, restored.themeColour)
        assertTrue(restored.themeDark)
        repo.update { it.resetAppearance() }
        assertEquals(ThemeId.ASTRA_SAGE, repo.settings.first().theme)
        assertTrue(repo.settings.first().themeLooks.isEmpty())
    }

    @Test fun removedSportsDoNotCountAsActiveAndFallbackIsKnown() {
        val old = setOf("rugby", "cricket")
        assertEquals(listOf(org.imdtv.iptvtv.data.sports.Sport.FOOTBALL), org.imdtv.iptvtv.data.sports.activeSports(old))
        assertEquals(listOf(org.imdtv.iptvtv.data.sports.Sport.TENNIS), org.imdtv.iptvtv.data.sports.activeSports(old + "tennis"))
    }
}
