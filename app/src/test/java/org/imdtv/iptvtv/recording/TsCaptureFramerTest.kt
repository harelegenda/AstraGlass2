package org.imdtv.iptvtv.recording

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class TsCaptureFramerTest {
    private fun packets(count: Int, fill: Int = 0x11): ByteArray =
        ByteArray(count * TsCaptureFramer.TS_PACKET_SIZE) { index ->
            if (index % TsCaptureFramer.TS_PACKET_SIZE == 0) 0x47.toByte() else fill.toByte()
        }

    @Test fun locksAfterLeadingGarbageAndWritesOnlyWholePackets() = runTest {
        val expected = packets(5)
        val input = ByteArrayInputStream(byteArrayOf(1, 2, 3, 0x47) + expected)
        val output = ByteArrayOutputStream()

        assertTrue(TsCaptureFramer().copy(input, declaredTs = false) { output.write(it) })
        assertArrayEquals(expected, output.toByteArray())
        assertEquals(0, output.size() % TsCaptureFramer.TS_PACKET_SIZE)
    }

    @Test fun dropsIncompleteTailAtEof() = runTest {
        val expected = packets(3)
        val input = ByteArrayInputStream(expected + ByteArray(73) { 0x22 })
        val output = ByteArrayOutputStream()

        TsCaptureFramer().copy(input, declaredTs = true) { output.write(it) }

        assertArrayEquals(expected, output.toByteArray())
    }

    @Test fun beginsNewSyncSearchForEachReconnectedBody() = runTest {
        val first = packets(3, 0x31)
        val second = packets(4, 0x42)
        val output = ByteArrayOutputStream()

        for (body in listOf(byteArrayOf(9, 8) + first, byteArrayOf(7, 6, 5) + second)) {
            assertTrue(TsCaptureFramer().copy(ByteArrayInputStream(body), declaredTs = false) {
                output.write(it)
            })
        }

        assertArrayEquals(first + second, output.toByteArray())
    }

    @Test fun resynchronizesAfterMidStreamPacketOffset() = runTest {
        val before = packets(5, 0x31)
        val after = packets(5, 0x42)
        val output = ByteArrayOutputStream()

        assertTrue(TsCaptureFramer().copy(
            ByteArrayInputStream(before + byteArrayOf(1, 2, 3, 4, 5) + after),
            declaredTs = true,
        ) { output.write(it) })

        assertArrayEquals(before + after, output.toByteArray())
    }

    @Test fun nonTsDataPassesThroughUnchanged() = runTest {
        val original = ByteArray(900) { (it * 31).toByte() }
        val output = ByteArrayOutputStream()

        assertFalse(TsCaptureFramer().copy(ByteArrayInputStream(original), declaredTs = false) {
            output.write(it)
        })

        assertArrayEquals(original, output.toByteArray())
    }

    @Test fun explicitlyNonTsBodyIsNeverFramed() = runTest {
        val original = byteArrayOf(1, 2, 3) + packets(4)
        val output = ByteArrayOutputStream()

        assertFalse(TsCaptureFramer().copy(
            ByteArrayInputStream(original),
            declaredTs = false,
            declaredNonTs = true,
        ) { output.write(it) })

        assertArrayEquals(original, output.toByteArray())
    }
}
