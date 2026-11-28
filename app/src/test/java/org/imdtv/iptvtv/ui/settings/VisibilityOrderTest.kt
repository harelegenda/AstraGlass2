package org.imdtv.iptvtv.ui.settings

import org.junit.Assert.*
import org.junit.Test

class VisibilityOrderTest {
    private data class Row(val id: Long, val hidden: Boolean, val name: String = "$id")
    private val base = listOf(Row(1, true), Row(2, false), Row(3, true), Row(4, false))
    private fun VisibilityOrder.read(rows: List<Row>?) = this.rows(rows, Row::id, Row::hidden)

    @Test fun stablePartitionPreservesBothInternalOrdersAndInput() {
        assertEquals(listOf(2L, 4L, 1L, 3L), VisibilityOrder().read(base).map { it.id })
        assertEquals(listOf(1L, 2L, 3L, 4L), base.map { it.id })
    }

    @Test fun delayedLoadDoesNotFreezeTheInitialEmptyState() {
        val visit = VisibilityOrder()
        assertTrue(visit.read(null).isEmpty())
        assertEquals(listOf(2L, 4L, 1L, 3L), visit.read(base).map { it.id })
        val empty = VisibilityOrder()
        assertTrue(empty.read(emptyList()).isEmpty())
        assertEquals(listOf(2L, 4L, 1L, 3L), empty.read(base).map { it.id })
    }

    @Test fun togglesAndBatchChangesKeepPositionsButUseLiveEntities() {
        val visit = VisibilityOrder()
        visit.read(base)
        val live = base.map { it.copy(hidden = !it.hidden, name = "new ${it.id}") }
        val shown = visit.read(live)
        assertEquals(listOf(2L, 4L, 1L, 3L), shown.map { it.id })
        assertEquals(live.associateBy { it.id }, shown.associateBy { it.id })
        visit.reset()
        assertEquals(listOf(1L, 3L, 2L, 4L), visit.read(live).map { it.id })
    }

    @Test fun removalAndAdditionPreserveSurvivorsAndAppendDeterministically() {
        val visit = VisibilityOrder()
        visit.read(base)
        val live = listOf(Row(5, true), base[0], Row(6, false), base[3], Row(7, false))
        assertEquals(listOf(4L, 1L, 6L, 7L, 5L), visit.read(live).map { it.id })
        assertEquals(listOf(4L, 1L, 6L, 7L, 5L), visit.read(live.reversed()).map { it.id })
    }

    @Test fun moveCompletionAllowsConcurrentSyncAdditionsAndRemovals() {
        assertFalse(sameSurvivingOrder(null, listOf(1, 2, 3)))
        assertFalse(sameSurvivingOrder(listOf(2, 1, 3), listOf(1, 2, 3)))
        assertTrue(sameSurvivingOrder(listOf(1, 4, 3), listOf(1, 2, 3)))
        assertTrue(sameSurvivingOrder(emptyList(), listOf(1, 2, 3)))
    }
}
