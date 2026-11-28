package org.imdtv.iptvtv.data.metadata

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MetadataPrefetchTest {
    @Test fun selectionIsDistinctAndBounded() = runTest {
        val fetched = mutableListOf<Int>()
        val coordinator = MetadataPrefetch(backgroundScope, { (0..300).flatMap { listOf(it, it) } }, { fetched += it }, 0, 1, 0)
        coordinator.restart()
        advanceTimeBy(1000)
        assertEquals((0..249).toList(), fetched)
    }
    @Test fun foregroundCancelsAndResumesInterruptedTitle() = runTest {
        var started = 0
        var cancelled = 0
        val coordinator = MetadataPrefetch(backgroundScope, { listOf(1) }, {
            started++
            try { delay(1000) } catch (e: CancellationException) { cancelled++; throw e }
        }, 0, 1, 0)
        coordinator.restart(); runCurrent()
        val lease = coordinator.foreground(); runCurrent()
        assertEquals(1, cancelled)
        advanceTimeBy(1500)
        assertEquals(1, started)
        lease.close(); advanceTimeBy(200)
        assertEquals(2, started)
    }
}
