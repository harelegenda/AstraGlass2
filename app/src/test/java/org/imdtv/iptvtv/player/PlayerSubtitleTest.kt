package org.imdtv.iptvtv.player

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.subtitles.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class PlayerSubtitleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val srt = "1\n00:00:02,000 --> 00:00:04,000\nOne\n\n2\n00:00:05,000 --> 00:00:06,000\nTwo\n"
    @Test fun fpsFactorsSyncAndIds() {
        val slow = subtitleFactor(SubtitleFpsMode.AUTO, 25.01, FILM_FPS - .01)
        val fast = subtitleFactor(SubtitleFpsMode.AUTO, FILM_FPS, 25.0)
        assertEquals(25.0 / FILM_FPS, slow, 0.000001)
        assertEquals(FILM_FPS / 25.0, fast, 0.000001)
        assertEquals(1.0, subtitleFactor(SubtitleFpsMode.AUTO, 25.03, FILM_FPS), 0.0)
        assertEquals(1.0, subtitleFactor(SubtitleFpsMode.AUTO, null, FILM_FPS), 0.0)
        assertEquals(1.0, subtitleFactor(SubtitleFpsMode.NORMAL, 25.0, FILM_FPS), 0.0)
        assertEquals(1000L, subtitleSyncDelay(26025, 24000, slow))
        assertNull(subtitleSyncDelay(700000, 0, slow))
        assertEquals(600000L, subtitleSyncDelay(600000, 0, 1.0))
        assertEquals(-600000L, subtitleSyncDelay(0, 600000, 1.0))
        val manager = PlayerManager(context)
        try {
            assertNotEquals(manager.onlineSubtitleId(0), manager.onlineSubtitleId(0, slow, SubtitleFpsMode.AUTO))
            assertNotEquals(manager.onlineSubtitleId(0, slow), manager.onlineSubtitleId(500, slow))
        } finally { manager.player.release() }
    }
    @Test fun reloadWhileTimelineIsNotSeekableRetainsPositionAndPause() {
        val manager = PlayerManager(context)
        val file = File(context.cacheDir, "reload-position.srt").apply { writeText(srt) }
        try {
            manager.play("http://127.0.0.1:1/reload.mp4", null, vod = true,
                subtitleContext = SubtitleSearchContext(0, false, "Title", "title", null, null, null, null, null, "en"))
            assertFalse(manager.player.isCurrentMediaItemSeekable)
            val generation = manager.subtitleSearchContext.value!!.generation
            for (playing in listOf(false, true)) {
                manager.player.seekTo(12345)
                manager.player.playWhenReady = playing
                assertTrue(manager.loadOnlineSubtitle(generation, file, file, "bs", 3500))
                assertEquals(12345L, manager.player.currentPosition)
                assertEquals(playing, manager.player.playWhenReady)
                assertEquals(manager.onlineSubtitleId(3500), manager.player.currentMediaItem!!.localConfiguration!!.subtitleConfigurations.single().id)
            }
        } finally { manager.player.release(); file.delete() }
    }
    @Test fun delayedTrackSelectionIgnoresOldVariantAndConfirmsNewVariant() {
        val manager = PlayerManager(context)
        try {
            manager.play("http://127.0.0.1:1/d.mp4", null, vod = true,
                subtitleContext = SubtitleSearchContext(0, false, "Title", "title", null, null, null, null, null, "en"))
            val generation = manager.subtitleSearchContext.value!!.generation
            val listener = PlayerManager::class.java.getDeclaredField("listener").apply { isAccessible = true }.get(manager) as androidx.media3.common.Player.Listener
            assertNotEquals(manager.onlineSubtitleId(3500), manager.onlineSubtitleId(-1500))
            for (delay in listOf(3500L, -1500L)) {
                manager.onlineSubtitle.value = PlayerManager.ActiveOnlineSubtitle(generation, File("original.srt"), File("derived.srt"), "bs", delay)
                PlayerManager::class.java.getDeclaredField("selectPendingOnline").apply { isAccessible = true }.set(manager, true)
                PlayerManager::class.java.getDeclaredField("pendingOnlineSubtitleId").apply { isAccessible = true }.set(manager, manager.onlineSubtitleId(delay))
                fun tracks(id: String, selected: Boolean): androidx.media3.common.Tracks {
                    val format = androidx.media3.common.Format.Builder().setId("1:$id").setSampleMimeType("application/x-subrip").build()
                    return androidx.media3.common.Tracks(listOf(androidx.media3.common.Tracks.Group(androidx.media3.common.TrackGroup(format), false,
                        intArrayOf(androidx.media3.common.C.FORMAT_HANDLED), booleanArrayOf(selected))))
                }
                manager.subtitleDelayStatus.value = null
                listener.onTracksChanged(tracks(manager.onlineSubtitleId(0), true))
                assertNull(manager.subtitleDelayStatus.value)
                listener.onTracksChanged(tracks(manager.onlineSubtitleId(delay), false))
                assertFalse(manager.player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT))
                assertNull(manager.subtitleDelayStatus.value)
                listener.onTracksChanged(tracks(manager.onlineSubtitleId(delay), true))
                assertEquals(R.string.vod_os_delay_applied, manager.subtitleDelayStatus.value)
            }
        } finally { manager.player.release() }
    }
    @Test fun srtPositiveAndNegativeDelay() {
        val positive = OnlineSubtitleRepository.shiftSubtitle(srt, 1500)
        assertTrue(positive.contains("00:00:03,500 --> 00:00:05,500"))
        assertTrue(positive.contains("00:00:06,500 --> 00:00:07,500"))
        val negative = OnlineSubtitleRepository.shiftSubtitle(srt, -1500)
        assertTrue(negative.contains("00:00:00,500 --> 00:00:02,500"))
    }
    @Test fun vttPositiveAndNegativeDelayPreserveIdentifiersAndSettings() {
        val vtt = "WEBVTT\n\ncue-a\n00:02.000 --> 00:04.000 align:start\nOne\n"
        val positive = OnlineSubtitleRepository.shiftSubtitle(vtt, 1500)
        assertTrue(positive.startsWith("WEBVTT\n\ncue-a"))
        assertTrue(positive.contains("00:00:03.500 --> 00:00:05.500 align:start"))
        assertTrue(OnlineSubtitleRepository.shiftSubtitle(vtt, -1500).contains("00:00:00.500 --> 00:00:02.500"))
    }
    @Test fun clipsAtZeroAndDropsEntireNegativeCuesInBothFormats() {
        for (vtt in listOf(false, true)) {
            val text = "1\n00:00:00,100 --> 00:00:01,000\nDrop me\n\n2\n00:00:01,000 --> 00:00:02,000\nKeep me\n"
                .let { if (vtt) "WEBVTT\n\n" + it.replace(',', '.') else it }
            val shifted = OnlineSubtitleRepository.shiftSubtitle(text, -1500)
            assertFalse(shifted.contains("Drop me")); assertTrue(shifted.contains("Keep me"))
            val separator = if (vtt) '.' else ','
            assertTrue(shifted.contains("00:00:00${separator}000 --> 00:00:00${separator}500"))
        }
    }
    @Test fun atomicDerivedFileNeverModifiesOriginalAndResetReturnsOriginal() = runTest {
        val directory = File(context.cacheDir, "subtitles").apply { mkdirs() }
        val original = File(directory, "player-subtitle-test.srt").apply { writeText(srt) }
        try {
            val repo = OnlineSubtitleRepository(context, OkHttpClient())
            val shifted = repo.shiftedFile(original, 1500)
            assertNotEquals(original, shifted)
            assertEquals(srt, original.readText())
            assertEquals(OnlineSubtitleRepository.shiftSubtitle(srt, 1500), shifted.readText())
            assertEquals(original, repo.shiftedFile(original, 0))
            shifted.delete()
        } finally { original.delete() }
    }
    @Test fun generationGateRejectsOldDownloadsAndStoppedPlayback() {
        assertTrue(subtitleGenerationMatches(7, 7, 7))
        assertFalse(subtitleGenerationMatches(8, 8, 7))
        assertFalse(subtitleGenerationMatches(8, null, 7))
        assertFalse(subtitleGenerationMatches(8, 7, 7))
    }
    @Test fun managerUsesItsOwnGenerationAndInvalidatesOnNextPlayAndStop() {
        val manager = PlayerManager(context)
        val info = SubtitleSearchContext(999, false, "Title", "title", null, "tt0133093", 1999, null, null, "en")
        try {
            manager.play("http://127.0.0.1:1/a.mp4", null, vod = true, subtitleContext = info)
            val first = manager.subtitleSearchContext.value!!.generation
            assertNotEquals(999L, first); assertTrue(manager.acceptsSubtitleGeneration(first))
            manager.play("http://127.0.0.1:1/b.mp4", null, vod = true, subtitleContext = info)
            assertFalse(manager.acceptsSubtitleGeneration(first))
            assertFalse(manager.loadOnlineSubtitle(first, File("stale.srt"), File("stale.srt"), "bs"))
            val second = manager.subtitleSearchContext.value!!.generation
            manager.stop()
            assertFalse(manager.acceptsSubtitleGeneration(second)); assertNull(manager.subtitleSearchContext.value)
        } finally { manager.player.release() }
    }
    @Test fun newOnlineTrackIsExplicitlySelectedEvenWithGlobalSubtitlesOff() {
        val manager = PlayerManager(context)
        try {
            manager.setSubtitles(false, "en")
            manager.play("http://127.0.0.1:1/c.mp4", null, vod = true,
                subtitleContext = SubtitleSearchContext(0, false, "Title", "title", null, null, null, null, null, "en"))
            val generation = manager.subtitleSearchContext.value!!.generation
            manager.onlineSubtitle.value = PlayerManager.ActiveOnlineSubtitle(generation, File("original.srt"), File("derived.srt"), "bs", 0)
            PlayerManager::class.java.getDeclaredField("selectPendingOnline").apply { isAccessible = true }.set(manager, true)
            PlayerManager::class.java.getDeclaredField("pendingOnlineSubtitleId").apply { isAccessible = true }.set(manager, manager.onlineSubtitleId(0))
            val format = androidx.media3.common.Format.Builder().setId("1:" + manager.onlineSubtitleId(0))
                .setSampleMimeType("application/x-subrip").setLanguage("bs").build()
            val group = androidx.media3.common.TrackGroup(format)
            val tracks = androidx.media3.common.Tracks(listOf(androidx.media3.common.Tracks.Group(group, false,
                intArrayOf(androidx.media3.common.C.FORMAT_HANDLED), booleanArrayOf(false))))
            val listener = PlayerManager::class.java.getDeclaredField("listener").apply { isAccessible = true }.get(manager) as androidx.media3.common.Player.Listener
            listener.onTracksChanged(tracks)
            assertTrue(manager.player.trackSelectionParameters.overrides.containsKey(group))
            assertFalse(manager.player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT))
        } finally { manager.player.release() }
    }
    @Test fun dialogStringsAreLocalizedAndDelayFormatsInEveryLanguage() {
        val expected = mapOf("en" to "Online subtitles", "de" to "Online-Untertitel", "bs" to "Online titlovi")
        for ((tag, title) in expected) {
            val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
            assertEquals(title, localized.getString(R.string.vod_os_title))
            assertTrue(localized.getString(R.string.vod_os_delay, 1.5).contains("+1"))
            for (id in listOf(R.string.vod_os_query, R.string.vod_os_search, R.string.vod_os_close, R.string.vod_os_error,
                R.string.vod_os_empty, R.string.vod_os_reset, R.string.vod_os_loading, R.string.vod_os_match_id)) {
                assertTrue(localized.getString(id).isNotBlank())
            }
        }
    }
}
