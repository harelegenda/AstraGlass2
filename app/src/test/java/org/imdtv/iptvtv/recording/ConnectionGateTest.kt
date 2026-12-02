package org.imdtv.iptvtv.recording

import org.junit.Assert.assertEquals
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [25], application = android.app.Application::class)
class ConnectionGateTest {
    @Test fun liveConflictRequiresRealFailure() {
        assertEquals(false, liveRecordingConflict(true, true, false))
        assertEquals(true, liveRecordingConflict(true, true, true))
        assertEquals(false, liveRecordingConflict(false, true, true))
        assertEquals(false, liveRecordingConflict(true, false, true))
    }
    @Test fun unknownLimitAlwaysGoes() = assertEquals(Gate.GO, gate(null, 5, 0))
    @Test fun freeSlotGoes() = assertEquals(Gate.GO, gate(2, 1, 1))
    @Test fun onlySlotHeldByPlayerAsks() = assertEquals(Gate.ASK, gate(1, 1, 1))
    @Test fun onlySlotHeldByRecordingIsNoFree() = assertEquals(Gate.NO_FREE, gate(1, 1, 0))
    @Test fun twoOfTwoWithPlayerAsks() = assertEquals(Gate.ASK, gate(2, 2, 1))
    @Test fun sameTimeshiftSourceOnSingleConnectionDoesNotStopPlayback() {
        assertEquals(Gate.GO, gateForSharedDirectStream(1, 1, 1, sameSharedStream = true))
        assertEquals(Gate.ASK, gateForSharedDirectStream(1, 1, 1, sameSharedStream = false))
    }
}
