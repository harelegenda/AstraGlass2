package org.imdtv.iptvtv.player

import org.imdtv.iptvtv.player.timeshift.TimeshiftSpool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TimeshiftSpoolTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun stagesEightMibChunksAndRemovesTransferredFilesAndDirectory() {
        val root = File(tmp.root, "timeshift_spool")
        val spool = TimeshiftSpool(root, 16L shl 20, availableBytes = { Long.MAX_VALUE }, reserveBytes = 0)
        val bytes = ByteArray(8 shl 20) { 0x47 }
        val staged = spool.stage(bytes)
        assertEquals(bytes.size.toLong(), staged.file.length())
        assertTrue(staged.file.exists())
        spool.delete(staged)
        assertFalse(staged.file.exists())
        spool.close()
        assertTrue(root.listFiles().isNullOrEmpty())
    }
}
