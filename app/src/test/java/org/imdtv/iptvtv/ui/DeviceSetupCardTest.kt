package org.imdtv.iptvtv.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.imdtv.iptvtv.data.remote.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalTestApi::class)
class DeviceSetupCardTest {
    @get:Rule val rule = createComposeRule()
    private val identity = DeviceIdentity("AA:BB:CC:DD:EE:FF", "001234")

    private fun checkLayout(width: Int, maxHeight: Int, sideBySide: Boolean) {
        rule.setContent {
            Box(Modifier.width(width.dp).testTag("panel")) {
                DeviceSetupPanel(identity, RemoteState(), true, false, false, {}, {})
            }
        }
        val panel = rule.onNodeWithTag("panel").fetchSemanticsNode().boundsInRoot
        for (text in listOf(identity.id, identity.key, "Retrieve configuration", "Retrieve on app start")) {
            val node = rule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$text fits horizontally", node.left >= panel.left && node.right <= panel.right)
            assertTrue("$text fits vertically", node.top >= panel.top && node.bottom <= panel.bottom)
        }
        val id = rule.onNodeWithText(identity.id).fetchSemanticsNode().boundsInRoot
        val key = rule.onNodeWithText(identity.key).fetchSemanticsNode().boundsInRoot
        assertEquals(id.top, key.top, 1f)
        val fetch = rule.onNodeWithText("Retrieve configuration").fetchSemanticsNode().boundsInRoot
        val toggle = rule.onNodeWithText("Retrieve on app start").fetchSemanticsNode().boundsInRoot
        if (sideBySide) assertEquals(fetch.top, toggle.top, 1f) else assertTrue(toggle.top > fetch.top)
        assertTrue("Card height ${panel.height / rule.density.density} dp", panel.height < maxHeight * rule.density.density)
    }

    @Test fun firstSetupWidthIsCompactWithActionsBesideEachOther() = checkLayout(864, 165, true)
    @Test fun narrowSettingsWidthKeepsCredentialsOnOneLineAndStacksActions() = checkLayout(440, 215, false)

    @Test fun dpadMovesBetweenActionsAndLeavesCard() = checkNavigation(864, Key.DirectionRight)
    @Test fun dpadMovesThroughStackedSettingsActions() = checkNavigation(440, Key.DirectionDown)

    private fun checkNavigation(width: Int, nextKey: Key) {
        val first = FocusRequester()
        var fetches = 0
        val automatic = mutableStateOf(true)
        lateinit var input: androidx.compose.ui.input.InputModeManager
        rule.setContent {
            input = LocalInputModeManager.current
            androidx.compose.foundation.layout.Column(Modifier.width(width.dp)) {
                DeviceSetupPanel(identity, RemoteState(), automatic.value, false, false,
                    { fetches++ }, { automatic.value = it }, Modifier.focusRequester(first))
                FocusBox({}, Modifier.testTag("next")) { androidx.tv.material3.Text("Next") }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard); first.requestFocus() }
        rule.onNodeWithText("Retrieve configuration").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(1, fetches)
        rule.onNodeWithText("Retrieve configuration").performKeyInput { pressKey(nextKey) }
        rule.onNodeWithText("Retrieve on app start").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertFalse(automatic.value) }
        rule.onNodeWithText("Retrieve on app start").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag("next").assertIsFocused()
    }

    @Test fun safeHttpDetailsAreVisibleAndBusyControlsDoNotSubmitAgain() {
        val state = mutableStateOf(RemoteState(RemoteStatus.ERROR, httpStatus = 400, errorCode = "invalid_request"))
        var actions = 0
        rule.setContent {
            Box(Modifier.width(440.dp)) {
                DeviceSetupPanel(identity, state.value, true, false, false, { actions++ }, { actions++ })
            }
        }
        rule.onNodeWithText("HTTP 400, invalid_request", substring = true).assertIsDisplayed()
        rule.runOnIdle { state.value = RemoteState(RemoteStatus.FETCHING) }
        rule.onNodeWithText("Retrieve configuration").performClick()
        rule.onNodeWithText("Retrieve on app start").performClick()
        assertEquals(0, actions)
    }
    @Test fun fieldAndReasonAreVisible() {
        rule.setContent {
            Box(Modifier.width(440.dp)) {
                DeviceSetupPanel(identity, RemoteState(RemoteStatus.ERROR, failure = RemoteFailure.INVALID_RESPONSE,
                    validationError = org.imdtv.iptvtv.data.repo.ConfigurationError("playlist.url",
                        org.imdtv.iptvtv.data.repo.ConfigurationErrorReason.MISSING_HOST)), true, false, false, {}, {})
            }
        }
        rule.onNodeWithText("playlist.url: Host is missing", substring = true).assertIsDisplayed()
    }

}
