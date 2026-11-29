package org.imdtv.iptvtv.ui.vod

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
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
    @Test fun categoryRowIdentitySeparatesProvidersAndMediaKinds() {
        val movie = org.imdtv.iptvtv.data.db.CategoryEntity(7, 1, org.imdtv.iptvtv.data.model.Kind.MOVIE, "7", "Name")
        assertEquals(VodViewModel.rowId(movie), VodViewModel.rowId(movie.copy(name = "Renamed")))
        org.junit.Assert.assertNotEquals(VodViewModel.rowId(movie), VodViewModel.rowId(movie.copy(providerId = 2)))
        org.junit.Assert.assertNotEquals(VodViewModel.rowId(movie), VodViewModel.rowId(movie.copy(kind = org.imdtv.iptvtv.data.model.Kind.SERIES)))
    }
    @Test fun episodeFocusDebouncesDeduplicatesAndRejectsLateResults() = runTest {
        val requests = EpisodeRequests(this)
        val started = mutableListOf<String>()
        val published = mutableListOf<String>()
        val late = CompletableDeferred<Unit>()
        requests.select("first") { started += "first" }
        advanceTimeBy(100)
        val selected = requests.select("second") { current ->
            started += "second"
            withContext(NonCancellable) { late.await(); if (current()) published += "second" }
        }
        assertEquals(selected, requests.select("second") { error("duplicate") })
        advanceTimeBy(300)
        runCurrent()
        requests.cancel()
        requests.select("third") { current -> started += "third"; if (current()) published += "third" }
        late.complete(Unit)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("second", "third"), started)
        assertEquals(listOf("third"), published)
    }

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
