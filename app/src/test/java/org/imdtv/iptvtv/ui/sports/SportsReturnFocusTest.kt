package org.imdtv.iptvtv.ui.sports

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SportsReturnFocusTest {
    @get:Rule val rule = createComposeRule()

    @Test fun backRestoresCardBelowAndToTheRightAfterScreenRecreation() {
        var detail by mutableStateOf(false)
        var returning by mutableStateOf(false)
        var restored = false
        rule.setContent {
            if (detail) {
                Box(Modifier.size(100.dp).testTag("detail"))
            } else {
                val column = remember { LazyListState() }
                val rows = remember { List(20) { LazyListState() } }
                val focus = remember { SportsReturnFocus("18:15") }
                val nav = remember { FocusRequester() }
                Box {
                    Box(Modifier.size(20.dp).testTag("SportsHub").focusRequester(nav).focusable())
                    LazyColumn(Modifier.size(240.dp, 120.dp), state = column) {
                        items(20) { league ->
                            LazyRow(state = rows[league]) {
                                items(20) { game ->
                                    val id = "$league:$game"
                                    Box(Modifier.size(80.dp, 56.dp).testTag(id)
                                        .then(focus.modifier(id)).focusable())
                                }
                            }
                        }
                    }
                }
                LaunchedEffect(Unit) { nav.requestFocus() }
                LaunchedEffect(returning) {
                    if (returning) {
                        focus.restore(column, 18, rows[18], 15)
                        returning = false
                        restored = true
                    }
                }
            }
        }
        rule.onNodeWithTag("18:15").assertDoesNotExist()
        rule.runOnIdle { detail = true }
        rule.onNodeWithTag("detail").assertExists()
        rule.runOnIdle { returning = true; detail = false }
        rule.onNodeWithTag("18:15").assertIsDisplayed().assertIsFocused()
        rule.onNodeWithTag("SportsHub").assertIsNotFocused()
        rule.runOnIdle { assertTrue(restored); assertTrue(!returning) }
    }
}
