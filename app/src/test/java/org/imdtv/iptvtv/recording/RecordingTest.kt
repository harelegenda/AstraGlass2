package org.imdtv.iptvtv.recording

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.db.inMemoryDb
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.StreamFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25], application = android.app.Application::class)
class RecordingTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    private val server = MockWebServer()
    private var now = 1_000_000_000L
    private val MiB = 1 shl 20

    @Before fun setUp() { db = inMemoryDb(); server.start() }
    @After fun tearDown() { db.close(); server.shutdown() }

    private suspend fun recording(path: String = "/live/~iptvu~/~iptvp~/1.ts", drmType: String? = null): Long {
        val p = db.providerDao().insert(ProviderEntity(name = "p", type = ProviderType.XTREAM, url = server.url("/").toString(),
            username = "secretuser", password = "secretpass", userAgent = "UA", streamFormat = StreamFormat.TS, epgOverrideUrls = emptyList(), lastSync = null))
        db.categoryDao().upsert(listOf(CategoryEntity(providerId = p, kind = Kind.LIVE, remoteId = "c", name = "c")))
        val cat = db.categoryDao().byRemoteIds(p, Kind.LIVE).single().id
        db.channelDao().upsert(listOf(ChannelEntity(providerId = p, categoryId = cat, remoteId = "1", name = "BBC One", logo = null,
            number = 1, tvgId = null, streamUrl = server.url(path).toString(), drmType = drmType)))
        val ch = db.channelDao().byProvider(p).single()
        return db.recordingDao().insert(RecordingEntity(providerId = p, channelId = ch.id, channelName = "BBC One", channelLogo = null,
            title = "News", description = null, scheduledStart = now, scheduledEnd = now + 3_600_000, programmeStart = null))
    }

    private fun store() = FileStore(RecStorage.INTERNAL, File(tmp.root, "rec"))
    private fun capture() = StreamCapture(OkHttpClient(), clock = { now }, sleep = { now += it })
    private suspend fun run(id: Long, others: Boolean = false) = runRecording(id, db, store(), capture(), otherStreams = { others }, now = { now })

    @Test fun livePlayerAttemptsBeforeConflictAndStopsOnlyFailedPlayback() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = org.imdtv.iptvtv.player.PlayerManager(context)
        var preflight = 0
        var conflicts = 0
        player.guard = { preflight++; true }
        player.liveProviderId = 7
        player.liveFailure = { provider, _ -> assertEquals(7L, provider); conflicts++; true }
        try {
            player.play("http://127.0.0.1:1/live.ts", null)
            assertEquals(0, preflight)
            assertEquals("http://127.0.0.1:1/live.ts", player.playingUrl.value)
            player.streamError(androidx.media3.common.PlaybackException("refused", java.io.IOException("HTTP 403"),
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
            assertEquals(1, conflicts)
            assertNull(player.playingUrl.value)
        } finally { player.stop(); player.player.release() }
    }

    @Test fun recoveredRecordingPreservesOldFileAndWritesNewPart() = runTest {
        val id = recording()
        val old = File(tmp.root, "old.ts").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val row = db.recordingDao().get(id)!!
        db.recordingDao().update(row.copy(status = RecStatus.RECORDING, location = old.path, bytes = 3))
        prepareRecordingPart(id, db, now)
        var served = 0
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (served++ > 0) now += 3_600_000
                return MockResponse().setBody(Buffer().write(ByteArray(MiB)))
            }
        }
        assertEquals(RecStatus.DONE, run(id))
        val current = db.recordingDao().get(id)!!
        assertTrue(current.location != old.path)
        assertTrue(File(current.location!!).exists())
        assertEquals(3L, old.length())
        val previous = db.recordingDao().withStatus(RecStatus.STOPPED).single()
        assertEquals(old.path, previous.location)
        assertEquals(3L, previous.bytes)
    }

    @Test fun liveFailureRequiresConfirmationAndWaitsForRecordingRelease() = runTest {
        val id = recording()
        val row = db.recordingDao().get(id)!!
        val stopped = mutableListOf<Long>()
        var retries = 0
        val repo = RecordingRepository(db, settings = { org.imdtv.iptvtv.data.settings.AppSettings(recordingOn = true) },
            arm = {}, disarm = {}, limitOf = { 1 }, storedLimit = { 1 }, activeProviderId = { row.providerId },
            startService = {}, stopService = { stopped += it }, stopPlayer = {}, watching = { false }, scope = this)
        repo.running.value = mapOf(id to row)
        // The live player skips the advisory preflight even when limit = 1.
        assertFalse(liveRecordingConflict(true, true, false))
        assertTrue(repo.livePlaybackFailed(row.providerId) { retries++ })
        assertTrue(stopped.isEmpty())
        assertTrue(repo.prompt.value is Prompt.LiveConflict)
        repo.keepRecording()
        assertTrue(stopped.isEmpty())
        repo.livePlaybackFailed(row.providerId) { retries++ }
        (repo.prompt.value as Prompt.LiveConflict).onStop()
        testScheduler.runCurrent()
        assertEquals(listOf(id), stopped)
        assertEquals(0, retries)
        repo.running.value = emptyMap()
        testScheduler.advanceUntilIdle()
        assertEquals(1, retries)
    }

    @Test fun conflictTimeoutDoesNotStartAnotherConnection() = runTest {
        val id = recording()
        val row = db.recordingDao().get(id)!!
        var retries = 0
        val repo = RecordingRepository(db, settings = { org.imdtv.iptvtv.data.settings.AppSettings() },
            arm = {}, disarm = {}, limitOf = { 1 }, storedLimit = { 1 }, activeProviderId = { row.providerId },
            startService = {}, stopService = {}, stopPlayer = {}, watching = { false }, scope = this)
        repo.running.value = mapOf(id to row)
        assertFalse(repo.livePlaybackFailed(row.providerId + 1) { retries++ })
        repo.livePlaybackFailed(row.providerId) { retries++ }
        (repo.prompt.value as Prompt.LiveConflict).onStop()
        testScheduler.advanceUntilIdle()
        assertEquals(0, retries)
    }

    @Test fun retriesOnlyTransientFailures() {
        assertTrue(retryRecording("Stopped \u2014 stream lost"))
        assertTrue(retryRecording("Failed \u2014 connection timed out"))
        assertFalse(retryRecording("Stopped \u2014 storage full"))
        assertFalse(retryRecording("STATUS_ACCESS_DENIED"))
    }
    private fun deletionRepo(scope: kotlinx.coroutines.CoroutineScope) = RecordingRepository(
        db, settings = { org.imdtv.iptvtv.data.settings.AppSettings() },
        arm = {}, disarm = {}, limitOf = { null }, storedLimit = { null },
        activeProviderId = { null }, startService = {}, stopService = {}, stopPlayer = {},
        watching = { false }, scope = scope)

    private suspend fun finished(location: String): Long {
        val id = recording()
        db.recordingDao().update(db.recordingDao().get(id)!!.copy(status = RecStatus.DONE, location = location))
        return id
    }

    @Test fun deletionSurvivesMenuScopeCancellation() = runTest {
        val file = tmp.newFile("delete.ts")
        val id = finished(file.path)
        val repo = deletionRepo(this)
        val menuJob = kotlinx.coroutines.Job()
        val menu = kotlinx.coroutines.CoroutineScope(coroutineContext + menuJob)
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var deletion: kotlinx.coroutines.Job? = null
        val launched = menu.launch {
            deletion = repo.requestDelete(id) {
                entered.complete(Unit)
                release.await()
                org.imdtv.iptvtv.deleteLocalRecordingFile(File(it.location!!), tmp.root)
            }
        }
        launched.join()
        entered.await()
        menuJob.cancel()
        release.complete(Unit)
        deletion!!.join()
        assertFalse(file.exists())
        assertNull(db.recordingDao().get(id))
        assertNull(repo.prompt.value)
    }

    @Test fun absentDiskFileAndSubfolderRemoveDeadRows() = runTest {
        val repo = deletionRepo(this)
        for (name in listOf("missing.ts", "missing-folder/missing.ts")) {
            val id = finished(File(tmp.root, name).path)
            repo.requestDelete(id) {
                org.imdtv.iptvtv.deleteLocalRecordingFile(File(it.location!!), tmp.root)
            }.join()
            assertNull(db.recordingDao().get(id))
        }
        assertNull(repo.prompt.value)
    }

    @Test fun storageErrorsRetainRowsAndShowNotice() = runTest {
        val repo = deletionRepo(this)
        val file = tmp.newFile("retained.ts")
        val id = finished(file.path)
        repo.requestDelete(id) {
            org.imdtv.iptvtv.deleteLocalRecordingFile(file, File(tmp.root, "unmounted"))
        }.join()
        assertTrue(file.exists())
        assertTrue(db.recordingDao().get(id) != null)
        assertTrue(repo.prompt.value is Prompt.Notice)
        repo.prompt.value = null
        repo.requestDelete(id) { deleteSmbRecordingFile { throw java.io.IOException("offline") } }.join()
        assertTrue(db.recordingDao().get(id) != null)
        assertTrue(repo.prompt.value is Prompt.Notice)
    }

    @Test fun absentSmbFileRemovesDeadRow() = runTest {
        val repo = deletionRepo(this)
        val id = finished("smb://server/share/missing.ts")
        repo.requestDelete(id) {
            deleteSmbRecordingFile {
                throw com.hierynomus.mssmb2.SMBApiException(0xC0000034L,
                    com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_CREATE, "missing", null)
            }
        }.join()
        assertNull(db.recordingDao().get(id))
        assertNull(repo.prompt.value)
    }

    @Test fun cancellationIsPropagatedAndRetainsRow() = runTest {
        val repo = deletionRepo(this)
        val id = finished("cancel.ts")
        try {
            repo.delete(id) { throw kotlinx.coroutines.CancellationException("cancel") }
            org.junit.Assert.fail("Cancellation swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertTrue(db.recordingDao().get(id) != null)
        assertNull(repo.prompt.value)
    }

}
