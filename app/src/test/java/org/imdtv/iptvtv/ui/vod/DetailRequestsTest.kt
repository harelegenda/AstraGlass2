package org.imdtv.iptvtv.ui.vod

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DetailRequestsTest {
    @Test fun languageSwitchRejectsLateOldResponseAndKeepsNewRequestRegistered() = runTest {
        val requests = DetailRequests(this)
        val oldResponse = CompletableDeferred<Unit>()
        val newResponse = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        requests.load(1) { current ->
            withContext(NonCancellable) {
                oldResponse.await()
                if (current()) published += "Deutsch"
            }
        }
        runCurrent()
        requests.invalidate()
        requests.load(1) { current ->
            newResponse.await()
            if (current()) published += "Bosanski"
        }
        runCurrent()
        oldResponse.complete(Unit)
        runCurrent()
        requests.load(1) { published += "Duplicate" }
        runCurrent()
        assertEquals(emptyList<String>(), published)
        newResponse.complete(Unit)
        runCurrent()
        assertEquals(listOf("Bosanski"), published)
    }

    @Test fun completedDetailsCanReloadAfterLanguageSwitch() = runTest {
        val requests = DetailRequests(this)
        val published = mutableListOf<String>()
        requests.load(1) { current -> if (current()) published += "Deutsch" }
        runCurrent()
        requests.invalidate()
        requests.load(1) { current -> if (current()) published += "Bosanski" }
        runCurrent()
        assertEquals(listOf("Deutsch", "Bosanski"), published)
    }
}
