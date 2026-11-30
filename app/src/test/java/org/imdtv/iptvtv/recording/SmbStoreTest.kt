package org.imdtv.iptvtv.recording

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = android.app.Application::class)
class SmbStoreTest {
    @Test fun backupNamesAndIndependentFolders() {
        assertTrue(org.imdtv.iptvtv.data.backup.isBackupName("iptv-backup-2026-11-30 (1).json"))
        assertFalse(org.imdtv.iptvtv.data.backup.isBackupName(".backup-123.tmp"))
        assertFalse(org.imdtv.iptvtv.data.backup.isBackupName("movie.ts"))
        val original = org.imdtv.iptvtv.data.settings.AppSettings(smbFolder = "Recordings")
        val changed = original.copy(smbBackupFolder = "Backups")
        assertEquals("Recordings", changed.smbFolder)
        assertEquals("Backups", changed.smbBackupFolder)
    }
    @Test fun finalFlushAndCloseReportErrorsAndStillClose() {
        var closed = false
        val out = object : java.io.OutputStream() {
            override fun write(b: Int) = Unit
            override fun flush() { throw java.io.IOException("No space left") }
            override fun close() { closed = true; throw com.hierynomus.smbj.common.SMBRuntimeException("offline") }
        }
        assertEquals(CaptureEnd.StorageFull, finishRecordingOutput(out))
        assertTrue(closed)
        val closeOnly = object : java.io.OutputStream() {
            override fun write(b: Int) = Unit
            override fun close() { throw java.io.IOException("close failed") }
        }
        assertEquals(CaptureEnd.WriteError("close failed"), finishRecordingOutput(closeOnly))
    }
    @Test fun normalizesShareRelativePaths() {
        assertEquals("USB\\Astraglass", normalizeSmbFolder("//USB/./Astraglass//"))
    }
    @Test fun rejectsTraversalBeforeListing() {
        var listed = false
        try {
            childFolders("USB/../internal") { listed = true; emptyList() }
            fail("Traversal accepted")
        } catch (_: IllegalArgumentException) { }
        assertFalse(listed)
    }
    @Test fun listsOnlyImmediateDirectoriesWithShareRelativePaths() {
        val result = childFolders("/USB/") { path ->
            assertEquals("USB", path)
            listOf(SmbFolderEntry(".", true), SmbFolderEntry("..", true),
                SmbFolderEntry("video.ts", false), SmbFolderEntry("Recordings", true))
        }
        assertEquals(listOf("USB\\Recordings"), result)
    }
    @Test fun classifiesSmbStatusAndPreservesCancellation() {
        val e = com.hierynomus.mssmb2.SMBApiException(0xC000007FL,
            com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_CREATE, "create failed", null)
        assertEquals(CaptureEnd.StorageFull, storageFailure(e))
        assertEquals(CaptureEnd.StorageFull, storageFailure(java.io.IOException("ENOSPC")))
        assertTrue(storageFailure(com.hierynomus.smbj.common.SMBRuntimeException("offline")) is CaptureEnd.WriteError)
        val cancelled = kotlinx.coroutines.CancellationException("stop")
        try { storageFailure(cancelled); fail("Cancellation swallowed") }
        catch (actual: kotlinx.coroutines.CancellationException) { assertSame(cancelled, actual) }
    }
    @Test fun deletionIgnoresOnlyMissingFileAndPathStatuses() {
        for (status in listOf(0xC000000FL, 0xC0000034L, 0xC000003AL)) {
            deleteSmbRecordingFile { throw smbError(status) }
        }
        for (status in listOf(0xC0000022L, 0xC000006DL, 0xC00000CCL)) {
            val error = smbError(status)
            try { deleteSmbRecordingFile { throw error }; fail("Real SMB error swallowed") }
            catch (actual: com.hierynomus.mssmb2.SMBApiException) { assertSame(error, actual) }
        }
        val cancelled = kotlinx.coroutines.CancellationException("cancel")
        try { deleteSmbRecordingFile { throw cancelled }; fail("Cancellation swallowed") }
        catch (actual: kotlinx.coroutines.CancellationException) { assertSame(cancelled, actual) }
    }

    private fun smbError(status: Long) = com.hierynomus.mssmb2.SMBApiException(status,
        com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_CREATE, "delete failed", null)

}
