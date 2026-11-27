package org.imdtv.iptvtv

import org.junit.Assert.assertEquals
import org.junit.Test

class SmokeTest {
    @Test
    fun applicationIdIsCorrect() {
        assertEquals("com.astraglass2.iptv", BuildConfig.APPLICATION_ID)
    }
}
