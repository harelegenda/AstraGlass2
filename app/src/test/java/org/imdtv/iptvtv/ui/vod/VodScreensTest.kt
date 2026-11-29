package org.imdtv.iptvtv.ui.vod

import android.app.Application
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.imdtv.iptvtv.data.model.Kind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class, qualifiers = "en")
@OptIn(ExperimentalFoundationApi::class, ExperimentalTestApi::class)
class VodScreensTest {
    @get:Rule val rule = createComposeRule()

    @Test fun movieHeaderNavigationAndCategoryReturnKeepPosterAndScroll() = checkCategoryReturn(Kind.MOVIE)

    @Test fun seriesHeaderNavigationAndCategoryReturnKeepPosterAndScroll() = checkCategoryReturn(Kind.SERIES)

    private fun checkCategoryReturn(kind: Kind) {
        val first = FocusRequester()
        var grid by mutableStateOf(false)
        var origin: VodViewModel.CategoryReturn? = null
        var restored = false
        val items = (0..15).map { VodItem(it.toLong(), kind, "$it", "Poster $it", null, null, null, 1, null, 1) }
        rule.setContent {
            if (!grid) PosterRow("Category", items, first, null, {}, {}, {},
                sideways = LocalBringIntoViewSpec.current,
                category = { index, sideIndex, sideOffset ->
                    origin = VodViewModel.CategoryReturn(kind, 1L, index, 0, 0, sideIndex, sideOffset)
                    grid = true
                }, restore = origin?.copy(ready = true), onRestored = { restored = true })
        }
        rule.runOnIdle { first.requestFocus() }
        repeat(8) { index -> rule.onNodeWithText("Poster $index").performKeyInput { pressKey(Key.DirectionRight) } }
        val posterBounds = rule.onNodeWithText("Poster 8").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Poster 8").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        val button = rule.onNodeWithText("Show all ›")
        rule.onNodeWithText("Category").assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.Focused))
        button.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Poster 8").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        val before = button.fetchSemanticsNode().boundsInRoot
        button.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(8, origin!!.index); assertTrue(origin!!.sideIndex > 0); grid = false }
        button.assertIsFocused()
        rule.runOnIdle { assertTrue(restored) }
        assertEquals(before, button.fetchSemanticsNode().boundsInRoot)
        button.performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Poster 8").assertIsFocused()
        assertEquals(posterBounds, rule.onNodeWithText("Poster 8").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun syntheticRowsHaveNoShowAllButton() {
        rule.setContent { PosterRow("Favourites", emptyList(), null, null, {}, {}, {}, sideways = LocalBringIntoViewSpec.current) }
        rule.onNodeWithText("Show all ›").assertDoesNotExist()
    }

    @Test fun lowerCategorySurvivesDisposalHidingAndGridReturn() {
        val coordinator = VodFocusCoordinator()
        val state = androidx.compose.foundation.lazy.LazyListState()
        var rows by mutableStateOf((0..9).toList())
        var grid by mutableStateOf(false)
        var origin: VodViewModel.CategoryReturn? = null
        var restored = false
        lateinit var scope: kotlinx.coroutines.CoroutineScope
        lateinit var focusManager: androidx.compose.ui.focus.FocusManager
        fun id(row: Int) = "MOVIE:1:$row"
        rule.setContent {
            scope = rememberCoroutineScope()
            focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            val sideways = LocalBringIntoViewSpec.current
            if (!grid) LazyColumn(Modifier.height(240.dp), state = state) {
                items(rows, key = { id(it) }) { row ->
                    val item = VodItem(row.toLong(), Kind.MOVIE, "$row", "Recycled $row", null, null, null, row.toLong(), null, 1)
                    PosterRow("Category $row", listOf(item), null, null, {}, {}, {}, poster = 90.dp,
                        sideways = sideways, rowKey = id(row), coordinator = coordinator,
                        rowActive = state.layoutInfo.visibleItemsInfo.any { it.key == id(row) },
                        restore = origin?.takeIf { it.row == id(row) }, onRestored = { restored = true },
                        category = { index, sideIndex, offset ->
                            origin = VodViewModel.CategoryReturn(Kind.MOVIE, id(row), index,
                                state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, sideIndex, offset)
                            grid = true
                        })
                }
            }
        }
        fun scroll(index: Int) { rule.runOnIdle { scope.launch { state.scrollToItem(index) } }; rule.waitForIdle() }
        fun button() = rule.onNode(hasText("Show all ›") and hasAnyAncestor(hasTestTag("vod-row-${id(6)}")))
        scroll(6)
        rule.runOnIdle { coordinator.targets[id(6) to 0]!!.requestFocus() }
        rule.runOnIdle { focusManager.clearFocus(force = true) }
        scroll(0)
        rule.runOnIdle { assertFalse(coordinator.targets.keys.any { it.first == id(6) }) }
        rule.runOnIdle { rows = rows.filter { it != 6 } }
        rule.runOnIdle { rows = (0..9).toList() }
        scroll(6)
        rule.runOnIdle { coordinator.targets[id(6) to 0]!!.requestFocus() }
        rule.onNodeWithText("Recycled 6").performKeyInput { pressKey(Key.DirectionUp) }
        button().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(id(6), origin!!.row); grid = false }
        button().assertIsFocused()
        rule.runOnIdle { assertTrue(restored) }
        button().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Recycled 6").assertIsFocused()
    }

    @Test fun movieRowsKeepTheirOwnButtonAndCategoryAfterRecomposition() = checkLocalCategoryButton(Kind.MOVIE)

    @Test fun seriesRowsKeepTheirOwnButtonAndCategoryAfterRecomposition() = checkLocalCategoryButton(Kind.SERIES)

    private fun checkLocalCategoryButton(kind: Kind) {
        val first = FocusRequester()
        var categories by mutableStateOf(listOf("A", "B"))
        val opened = mutableListOf<VodViewModel.CategoryReturn>()
        rule.setContent {
            Column {
                categories.forEach { cat ->
                    key(cat) {
                        val items = (0..1).map { index -> VodItem(index.toLong(), kind, "$cat$index",
                            "$cat poster $index", null, null, null, if (cat == "A") 1 else 2, null, 1) }
                        PosterRow("Category $cat", items, first.takeIf { cat == "A" }, null, {}, {}, {},
                            poster = 90.dp, sideways = LocalBringIntoViewSpec.current, rowKey = cat,
                            category = { index, sideIndex, sideOffset ->
                                opened += VodViewModel.CategoryReturn(kind, cat, index, 0, 0, sideIndex, sideOffset)
                            })
                    }
                }
            }
        }
        fun button(cat: String) = rule.onNode(hasText("Show all ›") and hasAnyAncestor(hasTestTag("vod-row-$cat")))
        rule.runOnIdle { first.requestFocus() }
        rule.onNodeWithText("A poster 0").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("B poster 0").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNodeWithText("B poster 1").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        button("B").assertIsFocused()
        button("A").assertIsNotFocused()
        button("B").performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(listOf("B"), opened.map { it.row }); assertEquals(1, opened.single().index) }
        button("B").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("B poster 1").assertIsFocused()
        // Reorder the keyed rows: B's requester and current category callback must stay with B.
        rule.runOnIdle { categories = listOf("B", "A") }
        rule.onNodeWithText("B poster 1").performKeyInput { pressKey(Key.DirectionUp) }
        button("B").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(listOf("B", "B"), opened.map { it.row }) }
        button("A").performClick()
        rule.runOnIdle { assertEquals(listOf("B", "B", "A"), opened.map { it.row }) }
        button("B").assertIsFocused() // A semantic click must not steal D-pad focus.
    }

    @Test fun posterDownLeavesItsRowWhileOnlyUpTargetsItsHeader() {
        val first = FocusRequester()
        var railOpened = false
        rule.setContent {
            val state = rememberLazyListState()
            val scope = rememberCoroutineScope()
            val sideways = LocalBringIntoViewSpec.current
            LazyColumn(state = state, contentPadding = PaddingValues(bottom = 400.dp)) {
                items(4) { row ->
                    val item = VodItem(row.toLong(), Kind.MOVIE, "$row", "Row $row poster", null, null, null, 1, null, 1)
                    PosterRow("Category $row", listOf(item), first.takeIf { row == 0 }, null, {},
                        { railOpened = true }, {}, sideways = sideways, category = { _, _, _ -> },
                        onRowFocus = { scope.launch { withFrameNanos { }; state.scrollToItem(row) } })
                }
            }
        }
        rule.runOnIdle { first.requestFocus() }
        repeat(3) { row ->
            rule.onNodeWithText("Category $row").assert(
                SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.Focused))
            rule.onNodeWithText("Row $row poster").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionUp) }
            rule.onAllNodesWithText("Show all ›").filter(isFocused()).assertCountEquals(1)
            rule.onAllNodesWithText("Show all ›").filter(isFocused())[0]
                .performKeyInput { pressKey(Key.DirectionDown) }
            rule.onNodeWithText("Row $row poster").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionDown) }
            rule.onNodeWithText("Row ${row + 1} poster").assertIsFocused()
        }
        rule.onNodeWithText("Row 3 poster").performKeyInput { pressKey(Key.DirectionLeft) }
        rule.runOnIdle { assertTrue(railOpened) }
    }
}
