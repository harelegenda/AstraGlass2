package org.imdtv.iptvtv.recording

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class PvrSpoolTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun rollsFilesAndDeletesEachAfterTransfer() = runBlocking {
        val manager = PvrSpoolManager(tmp.root) { Long.MAX_VALUE }
        val spool = manager.create(12)
        val data = ByteArray((2 shl 20) + 37) { (it % 251).toByte() }
        val output = ByteArrayOutputStream(data.size)
        spool.append(data)
        val directory = File(File(tmp.root, "pvr_spool"), "12")
        val rolled = directory.listFiles()!!.sortedBy { it.name }
        assertEquals(listOf(2L shl 20, 37L), rolled.map { it.length() })
        val transfer = async(Dispatchers.IO) { spool.transferTo(output, { Long.MAX_VALUE }) {} }
        spool.finishProducer()
        withTimeout(5_000) { transfer.await() }
        assertArrayEquals(data, output.toByteArray())
        assertEquals(0, directory.listFiles()!!.size)
        manager.cleanupRecording(12)
        assertFalse(directory.exists())
    }

    @Test fun enforcesRecordingLimitAndCacheReserve() {
        val cache = File(tmp.root, "limit")
        val manager = PvrSpoolManager(cache) { Long.MAX_VALUE }
        val spool = manager.create(1)
        val block = ByteArray(1 shl 20)
        repeat(128) { spool.append(block) }
        val limit = try {
            spool.append(byteArrayOf(1))
            false
        } catch (_: PvrSpoolLimitException) {
            true
        }
        assertTrue(limit)
        spool.finishProducer()
        manager.cleanupRecording(1)

        val reserveManager = PvrSpoolManager(File(tmp.root, "reserve")) { 0L }
        val reserveSpool = reserveManager.create(2)
        val reserve = try {
            reserveSpool.append(byteArrayOf(1))
            false
        } catch (_: PvrSpoolReserveException) {
            true
        }
        assertTrue(reserve)
        reserveSpool.finishProducer()
        reserveManager.cleanupRecording(2)
    }

    @Test fun startupCleanupRemovesOrphanDirectories() {
        val root = File(tmp.root, "pvr_spool")
        val orphan = File(root, "77")
        assertTrue(orphan.mkdirs())
        val manager = PvrSpoolManager(tmp.root) { Long.MAX_VALUE }
        manager.cleanupOrphans()
        assertFalse(orphan.exists())
    }
}
