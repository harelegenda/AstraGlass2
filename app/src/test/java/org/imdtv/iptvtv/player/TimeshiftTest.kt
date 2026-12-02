package org.imdtv.iptvtv.player

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.io.*
import java.util.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.imdtv.iptvtv.player.timeshift.*
import org.imdtv.iptvtv.R
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class TimeshiftTest {
    @Test fun fiveMinutePresetUses256Mib() {
        val preset = org.imdtv.iptvtv.data.settings.TimeshiftPreset.FIVE_MINUTES
        assertEquals(300_000L, preset.durationMs)
        assertEquals(256L shl 20, preset.maxBytes)
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for timeshift", condition())
    }

    private fun server(rejection: Int? = null, thirdSegment: java.util.concurrent.CountDownLatch? = null) =
        okhttp3.mockwebserver.MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    if (request.path!!.startsWith("/reject.")) return okhttp3.mockwebserver.MockResponse().setResponseCode(rejection!!)
                    if (request.path!!.endsWith(".m3u8")) return okhttp3.mockwebserver.MockResponse().setBody(
                        "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n" +
                            (0..2).joinToString("") { "#EXTINF:1.2,\n$it.ts\n" })
                    if (request.path == "/2.ts") thirdSegment?.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    return okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(tsStream()))
                }
            }
            start()
        }

    private fun dualManager(server: okhttp3.mockwebserver.MockWebServer, firstRejects: Boolean = false): PlayerManager {
        val manager = PlayerManager(ApplicationProvider.getApplicationContext<Context>())
        manager.liveProviderId = 42L
        manager.setTimeshiftSettings(org.imdtv.iptvtv.data.settings.AppSettings(
            timeshiftPreset = org.imdtv.iptvtv.data.settings.TimeshiftPreset.SMALL,
            timeshiftConnectionMode = org.imdtv.iptvtv.data.settings.TimeshiftConnectionMode.DUAL))
        var creations = 0
        manager.createTimeshiftEngine = { _, settings, _ ->
            val path = if (firstRejects && creations++ == 0) "/reject.m3u8" else "/buffer.m3u8"
            HlsTimeshiftEngine(MemoryStorage(), settings.timeshiftTarget, settings.timeshiftPreset,
                org.imdtv.iptvtv.data.source.streamRequest(server.url(path).toString(), null, null))
        }
        return manager
    }

    @Test fun dualReadyKeepsDirectSourceUntilPauseOrRewind() {
        server().use { server ->
            for (pause in listOf(true, false)) {
                val manager = dualManager(server)
                try {
                    manager.play("http://localhost/live.ts", null)
                    val directItem = manager.player.currentMediaItem
                    assertEquals(PlayerManager.TimeshiftPlaybackMode.DIRECT, manager.timeshiftPlaybackMode)
                    awaitCondition { manager.timeshiftUiState.value.canTimeshift }
                    assertSame(directItem, manager.player.currentMediaItem)
                    assertEquals(PlayerManager.TimeshiftPlaybackMode.DIRECT, manager.timeshiftPlaybackMode)
                    if (pause) manager.togglePause() else manager.seekRelativeMs(-10_000)
                    assertEquals(PlayerManager.TimeshiftPlaybackMode.LOCAL, manager.timeshiftPlaybackMode)
                    assertEquals("timeshift", manager.player.currentMediaItem!!.localConfiguration!!.uri.scheme)
                    assertEquals(!pause, manager.player.playWhenReady)
                    manager.jumpToLive()
                    assertTrue(manager.player.playWhenReady)
                    assertEquals(PlayerManager.TimeshiftPlaybackMode.LOCAL, manager.timeshiftPlaybackMode)
                } finally { manager.stop(); drainTransitions(); manager.player.release() }
            }
        }
    }

    @Test fun dualZapStartsBeforeSlowStorageCleanupCompletes() {
        val release = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        server().use { server ->
            val manager = dualManager(server)
            try {
                injectEngine(manager, object : TimeshiftStorage by MemoryStorage() {
                    override fun close() {
                        entered.countDown()
                        release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                })
                manager.play("http://localhost/new.ts", null)
                assertEquals("http://localhost/new.ts", manager.player.currentMediaItem!!.localConfiguration!!.uri.toString())
                awaitCondition { entered.count == 0L }
                assertEquals(1L, release.count)
                assertEquals(PlayerManager.TimeshiftPlaybackMode.DIRECT, manager.timeshiftPlaybackMode)
            } finally { release.countDown(); manager.stop(); drainTransitions(); manager.player.release() }
        }
    }

    @Test fun ordinaryRecorderFailureLeavesDirectPlaybackUntouched() {
        server(500).use { server ->
        val manager = dualManager(server, firstRejects = true)
        try {
            manager.play("http://localhost/direct.ts", null)
            val direct = manager.player.currentMediaItem
            awaitCondition { !manager.timeshiftUiState.value.isPreparing }
            assertSame(direct, manager.player.currentMediaItem)
            assertEquals(PlayerManager.TimeshiftPlaybackMode.DIRECT, manager.timeshiftPlaybackMode)
            assertFalse(manager.dualBlocked(42L))
        } finally { manager.stop(); drainTransitions(); manager.player.release() }
        }
    }

    @Test fun autoUsesDualOnlyWhenProviderGateReportsAFreeSecondConnection() {
        server().use { server ->
            for (free in listOf(false, true)) {
                val manager = dualManager(server)
                try {
                    manager.setTimeshiftSettings(org.imdtv.iptvtv.data.settings.AppSettings(
                        timeshiftPreset = org.imdtv.iptvtv.data.settings.TimeshiftPreset.SMALL))
                    manager.timeshiftDualAvailable = { id -> id == 42L && free }
                    manager.play("http://localhost/auto.ts", null)
                    assertEquals(if (free) PlayerManager.TimeshiftPlaybackMode.DIRECT else
                        PlayerManager.TimeshiftPlaybackMode.SWITCHING_TO_LOCAL, manager.timeshiftPlaybackMode)
                    assertEquals(free, manager.player.currentMediaItem != null)
                } finally { manager.stop(); drainTransitions(); manager.player.release() }
            }
        }
    }

    @Test fun pauseBeforePublicationWaitsWithoutResumingDirectPlayback() {
        val publish = java.util.concurrent.CountDownLatch(1)
        server(thirdSegment = publish).use { server ->
            val manager = dualManager(server)
            try {
                manager.play("http://localhost/live.ts", null)
                awaitCondition { server.requestCount >= 4 }
                manager.togglePause()
                assertEquals(PlayerManager.TimeshiftPlaybackMode.SWITCHING_TO_LOCAL, manager.timeshiftPlaybackMode)
                assertFalse(manager.player.playWhenReady)
                publish.countDown()
                awaitCondition { manager.timeshiftPlaybackMode == PlayerManager.TimeshiftPlaybackMode.LOCAL }
                assertFalse(manager.player.playWhenReady)
            } finally { publish.countDown(); manager.stop(); drainTransitions(); manager.player.release() }
        }
    }

    @Test fun secondStream403And429FallBackOnceAndBlockDualForProviderSession() {
        for (status in listOf(403, 429)) server(status).use { server ->
            val manager = dualManager(server, firstRejects = true)
            try {
                manager.play("http://localhost/live.ts", null)
                awaitCondition { manager.dualBlocked(42L) }
                assertEquals(PlayerManager.TimeshiftPlaybackMode.SWITCHING_TO_LOCAL, manager.timeshiftPlaybackMode)
                assertNull(manager.player.currentMediaItem)
                awaitCondition { manager.timeshiftPlaybackMode == PlayerManager.TimeshiftPlaybackMode.LOCAL }
                manager.play("http://localhost/next.ts", null)
                assertEquals(PlayerManager.TimeshiftPlaybackMode.SWITCHING_TO_LOCAL, manager.timeshiftPlaybackMode)
                assertNull(manager.player.currentMediaItem)
                assertTrue(manager.dualBlocked(42L))
                assertFalse(manager.dualBlocked(43L))
            } finally { manager.stop(); drainTransitions(); manager.player.release() }
        }
    }

    @Test fun readyRequiresThreePublishedSegmentsAnd3600Milliseconds() {
        val publish = java.util.concurrent.CountDownLatch(1)
        server(thirdSegment = publish).use { server ->
            val engine = HlsTimeshiftEngine(MemoryStorage(), org.imdtv.iptvtv.data.settings.TimeshiftTarget.DEVICE,
                org.imdtv.iptvtv.data.settings.TimeshiftPreset.SMALL,
                org.imdtv.iptvtv.data.source.streamRequest(server.url("/buffer.m3u8").toString(), null, null))
            var ready = false
            try {
                engine.start({ ready = true }, { throw AssertionError(it) })
                awaitCondition { engine.segments.size == 2 }
                assertFalse(ready)
                publish.countDown()
                awaitCondition { ready }
                assertTrue(engine.segments.size >= 3)
                assertTrue(engine.segments.sumOf { it.durationMs } >= 3600)
                assertTrue(TIMESHIFT_LIVE_OFFSET_MS < engine.segments.sumOf { it.durationMs })
                assertFalse(timeshiftReady(listOf(Segment(0, 1200, 1, 0), Segment(1, 1200, 1, 1200), Segment(2, 1000, 1, 2400))))
            } finally { publish.countDown(); kotlinx.coroutines.runBlocking { engine.close() } }
        }
    }

    @Test fun structuredHttpFailuresIncludeStatusAndPhaseWithoutRetryLoops() {
        for (extension in listOf("m3u8", "ts")) for (status in listOf(401, 403, 429, 503)) server(status).use { server ->
            val engine = HlsTimeshiftEngine(MemoryStorage(), org.imdtv.iptvtv.data.settings.TimeshiftTarget.DEVICE,
                org.imdtv.iptvtv.data.settings.TimeshiftPreset.SMALL,
                org.imdtv.iptvtv.data.source.streamRequest(server.url("/reject.$extension").toString(), null, null))
            var failure: TimeshiftFailure? = null
            try {
                engine.start({ fail("must not become ready") }, { failure = it })
                awaitCondition { failure != null }
                assertEquals(status, failure!!.httpStatus)
                assertEquals(if (extension == "ts") TimeshiftFailurePhase.TS_STREAM else TimeshiftFailurePhase.PLAYLIST, failure!!.phase)
                assertTrue(failure!!.connectionRejected)
                assertEquals(1, server.requestCount)
            } finally { kotlinx.coroutines.runBlocking { engine.close() } }
        }
    }
    @get:Rule val tmp = TemporaryFolder()
    private class MemoryStorage : TimeshiftStorage {
        val deleted = mutableListOf<String>()
        override fun output(name: String): OutputStream = ByteArrayOutputStream()
        override fun input(name: String, offset: Long): InputStream = ByteArrayInputStream(ByteArray(10))
        override fun delete(name: String) { deleted += name }
        override fun freeBytes() = Long.MAX_VALUE
        override fun close() {}
    }
    @Test fun durationAndBytesEvictOldestBeforeWriting() {
        for ((ms, bytes) in listOf(20L to 100L, 100L to 20L)) {
            val storage = MemoryStorage()
            val window = TimeshiftWindow(storage, ms, bytes)
            window.publish(Segment(0, 10, 10, 0)); window.publish(Segment(1, 10, 10, 10))
            window.makeRoom(10, 10)
            assertEquals(listOf("0.ts"), storage.deleted)
            assertEquals(1L, window.snapshot().first().id)
        }
    }
    @Test fun readerIsProtectedAndStopClosesIt() {
        val storage = MemoryStorage(); val window = TimeshiftWindow(storage, 20, 20)
        window.publish(Segment(0, 10, 10, 0)); window.publish(Segment(1, 10, 10, 10))
        val reader = window.input("0.ts", 0)
        try { window.makeRoom(10, 10); fail("active reader") } catch (_: IOException) {}
        assertTrue(storage.deleted.isEmpty())
        reader.close(); window.makeRoom(10, 10)
        assertEquals(listOf("0.ts"), storage.deleted)
        window.closeReaders()
        try { window.input("1.ts", 0); fail("closed session") } catch (_: IllegalStateException) {}
    }
    @Test fun localAndUsbRootsCleanOrphansRespectReserveAndDeleteSession() {
        for (target in listOf("cache", "usb")) {
            val root = tmp.newFolder(target)
            val old = File(root, UUID.randomUUID().toString()).apply { mkdir() }
            File(old, "0.ts").writeText("old")
            LocalTimeshiftStorage.cleanup(root)
            val storage = LocalTimeshiftStorage(root, UUID.randomUUID().toString()) { RESERVE_BYTES + 100 }
            assertFalse(old.exists())
            storage.output("0.ts").use { it.write(byteArrayOf(1, 2, 3)) }
            storage.input("0.ts", 1).use { assertEquals(2, it.read()) }
            storage.close(); assertTrue(root.listFiles()!!.isEmpty())
            try { LocalTimeshiftStorage(root, UUID.randomUUID().toString()) { RESERVE_BYTES - 1 }; fail("reserve") } catch (_: IOException) {}
        }
    }
    @Test fun playlistUsesWindowSequenceDurationsAndDiscontinuity() {
        val text = playlist(listOf(Segment(7, 2500, 10, 0), Segment(8, 3000, 10, 2500, true)))
        assertTrue(text.contains("#EXT-X-MEDIA-SEQUENCE:7"))
        assertTrue(text.contains("#EXT-X-TARGETDURATION:3"))
        assertTrue(text.contains("#EXTINF:2.5,")); assertTrue(text.contains("#EXT-X-DISCONTINUITY"))
        assertEquals(2250L, liveOffset(5500, 3250)); assertEquals(0L, liveOffset(100, 200))
    }
    @Test fun parserKeepsExactDurationsAndRejectsUnsupportedMedia() {
        val base = "https://example.org/a/index.m3u8".toHttpUrl()
        val plain = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:12\n#EXTINF:2.5,\n0.ts\n"
        val s = mediaSegments(plain, base).single()
        assertEquals(2500L, s.durationMs); assertEquals(12L, s.sequence)
        assertEquals("https://example.org/a/0.ts", s.url.toString())
        for (tag in listOf("#EXT-X-MAP:URI=init.mp4", "#EXT-X-KEY:METHOD=AES-128", "#EXT-X-BYTERANGE:42")) {
            try { mediaSegments(plain + tag, base); fail(tag) } catch (_: IllegalArgumentException) {}
        }
    }
    @Test fun smbStorageUsesOneSessionForReadWriteSpaceAndCleanup() {
        var cleaned = 0; var closed = 0; var writes = 0; var reads = 0; var deleted = 0
        val session = object : org.imdtv.iptvtv.recording.TimeshiftSmbIo {
            override fun cleanupOrphans() { cleaned++ }
            override fun output(name: String): OutputStream { writes++; return ByteArrayOutputStream() }
            override fun input(name: String, offset: Long): InputStream { reads++; return ByteArrayInputStream(byteArrayOf(7)) }
            override fun freeBytes() = RESERVE_BYTES + 100
            override fun delete(name: String) { deleted++ }
            override fun close() { closed++ }
        }
        val storage = SmbTimeshiftStorage(session)
        repeat(3) { storage.output("$it.ts").use { it.write(7) }; storage.input("$it.ts", 0).use { assertEquals(7, it.read()) } }
        assertEquals(RESERVE_BYTES + 100, storage.freeBytes())
        storage.delete("0.ts")
        assertEquals(0, closed); assertEquals(0, cleaned)
        storage.close()
        assertEquals(1, closed); assertEquals(3, reads); assertEquals(3, writes); assertEquals(1, deleted)
    }
    @Test fun zappingDeletesOnlyItsOwnLocalOrUsbSession() {
        for (target in listOf("localZap", "usbZap")) {
            val root = tmp.newFolder(target)
            val oldId = UUID.randomUUID().toString()
            val nextId = UUID.randomUUID().toString()
            val old = LocalTimeshiftStorage(root, oldId) { RESERVE_BYTES + 100 }
            old.output("0.ts").use { it.write(1) }
            val next = LocalTimeshiftStorage(root, nextId) { RESERVE_BYTES + 100 }
            next.output("0.ts").use { it.write(2) }
            old.close()
            assertFalse(File(root, oldId).exists())
            assertTrue(File(root, nextId).exists())
            next.input("0.ts", 0).use { assertEquals(2, it.read()) }
            next.close()
        }
    }

    private fun injectEngine(manager: PlayerManager, storage: TimeshiftStorage) {
        val engine = HlsTimeshiftEngine(storage, org.imdtv.iptvtv.data.settings.TimeshiftTarget.DEVICE,
            org.imdtv.iptvtv.data.settings.TimeshiftPreset.SMALL,
            org.imdtv.iptvtv.data.source.streamRequest("http://localhost/old.ts", null, null))
        PlayerManager::class.java.getDeclaredField("timeshift").apply { isAccessible = true }.set(manager, engine)
    }

    @Test fun closeFailureDoesNotBlockNextChannelOrFreshTimeshift() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = PlayerManager(context)
        val storage = object : TimeshiftStorage by MemoryStorage() {
            override fun close() { throw IOException("NAS unavailable") }
        }
        try {
            injectEngine(manager, storage)
            manager.play("http://localhost/next.ts", null)
            drainTransitions()
            assertEquals("http://localhost/next.ts", manager.player.currentMediaItem?.localConfiguration?.uri.toString())
            // A later timeshift attempt must run, even after the failed old close.
            manager.setTimeshiftSettings(org.imdtv.iptvtv.data.settings.AppSettings(
                timeshiftPreset = org.imdtv.iptvtv.data.settings.TimeshiftPreset.SMALL))
            manager.createTimeshiftEngine = { _, settings, req ->
                HlsTimeshiftEngine(MemoryStorage(), settings.timeshiftTarget, settings.timeshiftPreset, req)
            }
            manager.play("http://localhost/fresh.ts", null)
            drainTransitions()
            val field = PlayerManager::class.java.getDeclaredField("timeshift").apply { isAccessible = true }
            assertNotNull(field.get(manager))
            assertTrue((field.get(manager) as HlsTimeshiftEngine).segments.isEmpty())
        } finally { manager.stop(); drainTransitions(); manager.player.release() }
    }

    @Test fun cancellationDuringZapDoesNotShowFailureToast() {
        val manager = PlayerManager(ApplicationProvider.getApplicationContext<Context>())
        val before = org.robolectric.shadows.ShadowToast.shownToastCount()
        try {
            injectEngine(manager, object : TimeshiftStorage by MemoryStorage() {
                override fun close() { throw kotlinx.coroutines.CancellationException("zap") }
            })
            manager.play("http://localhost/next.ts", null)
            drainTransitions()
            assertEquals(before, org.robolectric.shadows.ShadowToast.shownToastCount())
            assertEquals("http://localhost/next.ts", manager.player.currentMediaItem?.localConfiguration?.uri.toString())
        } finally { manager.stop(); drainTransitions(); manager.player.release() }
    }

    private fun drainTransitions() {
        repeat(30) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun table(pid: Int, section: ByteArray) = ByteArray(188) { 0xff.toByte() }.apply {
        this[0] = 0x47; this[1] = ((pid shr 8) or 0x40).toByte(); this[2] = pid.toByte(); this[3] = 0x10
        this[4] = 0; section.copyInto(this, 5)
    }
    private fun video(ms: Long, random: Boolean): ByteArray = ByteArray(188) { 0xff.toByte() }.apply {
        this[0] = 0x47; this[1] = 0x41; this[2] = 1; this[3] = 0x30
        this[4] = 7; this[5] = (0x10 or if (random) 0x40 else 0).toByte()
        val pcr = ms * 90
        this[6] = (pcr shr 25).toByte(); this[7] = (pcr shr 17).toByte(); this[8] = (pcr shr 9).toByte()
        this[9] = (pcr shr 1).toByte(); this[10] = ((pcr and 1) shl 7).toByte(); this[11] = 0
    }
    private fun tsStream(): ByteArray {
        val pat = table(0, byteArrayOf(0, 0xb0.toByte(), 13, 0, 1, 0xc1.toByte(), 0, 0, 0, 1, 0xe1.toByte(), 0, 0, 0, 0, 0))
        val pmt = table(256, byteArrayOf(2, 0xb0.toByte(), 18, 0, 1, 0xc1.toByte(), 0, 0, 0xe1.toByte(), 1, 0xf0.toByte(), 0,
            0x1b, 0xe1.toByte(), 1, 0xf0.toByte(), 0, 0, 0, 0, 0))
        return ByteArrayOutputStream().apply {
            write(pat); write(pmt)
            for (ms in 0L..6000L step 1000) write(video(ms, ms % 3000 == 0L))
        }.toByteArray()
    }
    @Test fun tsSegmentationPublishesOnlyClosedAlignedSegmentsWithPatPmtAndMeasuredTime() = kotlinx.coroutines.runBlocking {
        val chunks = mutableListOf<TsChunk>()
        val bytes = byteArrayOf(1, 2, 3) + tsStream() + byteArrayOf(0x47, 1, 2)
        TsSegmenter().read(ByteArrayInputStream(bytes)) { chunks += it }
        assertEquals(2, chunks.size)
        chunks.forEach {
            assertEquals(3000L, it.durationMs); assertEquals(0, it.bytes.size % 188)
            for (offset in it.bytes.indices step 188) assertEquals(0x47.toByte(), it.bytes[offset])
            assertEquals(0, it.bytes[2].toInt()); assertEquals(0, it.bytes[188 + 2].toInt())
        }
        val storage = MemoryStorage(); val window = TimeshiftWindow(storage, 3000, 100000)
        chunks.forEachIndexed { i, chunk ->
            window.makeRoom(chunk.bytes.size.toLong(), chunk.durationMs)
            window.publish(Segment(i.toLong(), chunk.durationMs, chunk.bytes.size.toLong(), i * 3000L))
        }
        assertTrue(playlist(window.snapshot()).contains("#EXT-X-MEDIA-SEQUENCE:1"))
        assertEquals(listOf("0.ts"), storage.deleted)
    }
    @Test fun tsSegmenterResynchronizesAfterMidStreamPacketOffset() = kotlinx.coroutines.runBlocking {
        val raw = tsStream()
        val split = 5 * 188
        val bytes = raw.copyOfRange(0, split) + byteArrayOf(1, 2, 3, 4, 5) + raw.copyOfRange(split, raw.size)
        val chunks = mutableListOf<TsChunk>()

        TsSegmenter().read(ByteArrayInputStream(bytes)) { chunks += it }

        assertEquals(2, chunks.size)
        assertEquals(listOf(3000L, 3000L), chunks.map { it.durationMs })
        chunks.forEach { chunk ->
            assertEquals(0, chunk.bytes.size % 188)
            for (offset in chunk.bytes.indices step 188) assertEquals(0x47.toByte(), chunk.bytes[offset])
        }
    }
    @Test fun tsTargetIs1200MillisecondsAtRandomAccessBoundaries() = kotlinx.coroutines.runBlocking {
        val input = ByteArrayOutputStream().apply {
            write(tsStream(), 0, 376)
            for (ms in 0L..4800L step 600) write(video(ms, ms % 1200 == 0L))
        }
        val chunks = mutableListOf<TsChunk>()
        TsSegmenter().read(ByteArrayInputStream(input.toByteArray())) { chunks += it }
        assertEquals(listOf(1200L, 1200L, 1200L, 1200L), chunks.map { it.durationMs })
        assertFalse(timeshiftReady(chunks.take(2).mapIndexed { i, c -> Segment(i.toLong(), c.durationMs, 1, i * 1200L) }))
        assertTrue(timeshiftReady(chunks.take(3).mapIndexed { i, c -> Segment(i.toLong(), c.durationMs, 1, i * 1200L) }))
        assertEquals(2400L, timeshiftLiveOffset(listOf(Segment(0, 1200, 1, 0))))
        assertEquals(6000L, timeshiftLiveOffset(listOf(Segment(0, 3000, 1, 0))))
    }
    @Test fun tsRejectsScramblingAndNeverPublishesPartialOrUntimedInput() = kotlinx.coroutines.runBlocking {
        var emitted = 0
        TsSegmenter().read(ByteArrayInputStream(tsStream().take(188 * 4 + 9).toByteArray())) { emitted++ }
        assertEquals(0, emitted)
        val bad = video(0, true).apply { this[3] = 0xb0.toByte() }
        try { TsSegmenter().packet(bad) { emitted++ }; fail("scrambled") } catch (_: IOException) {}
    }
    @Test fun tsHandlesFragmentedReadsAndPcrWrapAndEnforcesMemoryBound() = kotlinx.coroutines.runBlocking {
        val chunks = mutableListOf<TsChunk>()
        val raw = tsStream()
        val split = object : ByteArrayInputStream(raw) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 7))
        }
        TsSegmenter().read(split) { chunks += it }
        assertEquals(2, chunks.size)
        var count = 0
        try { TsSegmenter(188 * 3).read(ByteArrayInputStream(raw)) { count++ }; fail("bounded segment") } catch (_: IOException) {}
        assertEquals(0, count)
        val wrap = ByteArrayOutputStream().apply {
            write(raw, 0, 376)
            val origin = ((1L shl 33) / 90) - 2000
            for (ms in 0L..6000L step 1000) write(video(origin + ms, ms % 3000 == 0L))
        }
        val wrapped = mutableListOf<TsChunk>()
        TsSegmenter().read(ByteArrayInputStream(wrap.toByteArray())) { wrapped += it }
        assertEquals(listOf(3000L, 3000L), wrapped.map { it.durationMs })
    }
    @Test fun transportPausesClampsSeeksAndReturnsToLive() {
        var play = true; var pos = 15000L; var jumped = false
        val player = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(androidx.media3.common.Player::class.java)) { _, method, args ->
            when (method.name) {
                "getPlayWhenReady" -> play
                "setPlayWhenReady" -> { play = args!![0] as Boolean; null }
                "getDuration" -> 30000L
                "getCurrentPosition" -> pos
                "seekTo" -> { pos = args!![0] as Long; null }
                "seekToDefaultPosition" -> { jumped = true; pos = 30000; null }
                "play" -> { play = true; null }
                else -> null
            }
        } as androidx.media3.common.Player
        val controls = TimeshiftControls(player)
        controls.toggle(); assertFalse(play)
        controls.seek(-10000); assertEquals(5000L, pos)
        controls.seek(-10000); assertEquals(0L, pos)
        controls.seek(10000); assertEquals(10000L, pos)
        controls.seek(100000); assertEquals(30000L, pos)
        controls.live(); assertTrue(jumped); assertTrue(play)
        controls.pause(true); assertFalse(play); controls.pause(false); assertTrue(play)
        assertTrue(expiredPosition(5000, 10000)); assertFalse(expiredPosition(10000, 10000)); assertFalse(expiredPosition(null, 10000))
        assertEquals("-02:15", delayLabel(135000))
    }
    @Test fun timeshiftStringsExistInAllThreeLanguages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (id in listOf(R.string.ts_connection_mode, R.string.ts_connection_help, R.string.ts_connection_auto,
            R.string.ts_connection_dual, R.string.ts_connection_single, R.string.ts_single_fallback, R.string.ts_preparing,
            R.string.ts_size, R.string.ts_off, R.string.ts_five_minutes, R.string.ts_small, R.string.ts_medium, R.string.ts_large,
            R.string.ts_location, R.string.ts_device, R.string.ts_usb, R.string.ts_smb, R.string.ts_help,
            R.string.ts_pause, R.string.ts_resume, R.string.ts_timeline, R.string.ts_live_badge, R.string.ts_badge_cache, R.string.ts_badge_usb, R.string.ts_badge_smb, R.string.ts_back10, R.string.ts_forward10,
            R.string.ts_location_help, R.string.ts_fallback, R.string.ts_failed, R.string.ts_trimmed, R.string.ts_live)) {
            for (tag in listOf("en", "de", "bs")) {
                val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
                assertTrue(localized.getString(id).isNotBlank()); assertFalse(localized.getString(id).contains("?"))
            }
        }
    }
}
