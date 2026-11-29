package org.imdtv.iptvtv.ui.vod

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercises the same foreground generation gate used by loadDetail's plot callbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VodViewModelTest {
    @Test fun languageChangeRejectsLateTranslation() = runTest {
        val requests = DetailRequests(this)
        val translation = CompletableDeferred<Unit>()
        val plots = mutableListOf<String>()
        requests.load(1) { current ->
            plots += "English"
            withContext(NonCancellable) {
                translation.await()
                if (current()) plots += "Old translation"
            }
        }
        runCurrent()
        requests.invalidate()
        requests.load(1) { current -> if (current()) plots += "Bosanski" }
        runCurrent()
        translation.complete(Unit)
        runCurrent()
        assertEquals(listOf("English", "Bosanski"), plots)
    }
}
