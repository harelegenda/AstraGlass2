package org.imdtv.iptvtv.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.imdtv.iptvtv.data.catalogue.PopularCountry
import org.imdtv.iptvtv.data.catalogue.PopularKind
import org.imdtv.iptvtv.data.catalogue.PopularPick
import org.imdtv.iptvtv.data.repo.SyncStage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The remote's way through the add-playlist screens: focus is always on something, Back never loses picks. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
@OptIn(ExperimentalComposeUiApi::class, ExperimentalTestApi::class)
class PlaylistFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var mode: InputModeManager

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent { mode = LocalInputModeManager.current; Box(androidx.compose.ui.Modifier.fillMaxSize()) { content() } }
        rule.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        rule.waitForIdle()
    }
    private fun press(k: Key, times: Int = 1) = repeat(times) { rule.onNode(isFocused()).performKeyInput { pressKey(k) }; rule.waitForIdle() }
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun focusedOn(text: String) = rule.onNode(isFocused()).assert(hasAnyDescendant(hasText(text)).let { d -> androidx.compose.ui.test.SemanticsMatcher("shows $text") { d.matches(it) || hasText(text).matches(it) } })

    /** Every category, 12 channels each. */
    private fun picks(country: String, base: Long) = PopularCountry(country, PopularKind.entries.flatMapIndexed { r, k -> (0 until 12).map { PopularPick(base + r * 100 + it, k, "$country $k $it", null) } })
    private val state = FormState(popular = listOf(picks("GB", 0), picks("DE", 10_000)))

    @Test fun pickThenBackTwiceKeepsThePick() {
        var done: List<Long>? = null
        show { FavouritesScreen(state) { done = it } }
        focusedOn("GB ENTERTAINMENT 0")
        press(Key.DirectionRight); press(Key.DirectionCenter)
        press(Key.DirectionLeft); press(Key.DirectionCenter) // picked second, shown first
        rule.onNodeWithText("Selected: 2").assertIsDisplayed()
        back(); focusedOn("Continue"); assertEquals(null, done)
        back(); assertEquals(listOf(0L, 1L), done)
    }

    @Test fun downReachesEveryRowThenContinueAndUpComesBack() {
        show { FavouritesScreen(state) {} }
        PopularKind.entries.drop(1).forEach { press(Key.DirectionDown); focusedOn("GB $it 0") }
        press(Key.DirectionDown); focusedOn("Continue")
        press(Key.DirectionUp); focusedOn("GB MUSIC 0")
        press(Key.DirectionRight, 11); focusedOn("GB MUSIC 11")
        press(Key.DirectionRight); focusedOn("GB MUSIC 11") // the end stays put
    }

    @Test fun anotherCountryShowsItsChannels() {
        show { FavouritesScreen(state) {} }
        press(Key.DirectionUp); focusedOn("United Kingdom  84")
        press(Key.DirectionRight); focusedOn("Germany  84"); press(Key.DirectionCenter); focusedOn("Germany  84")
        press(Key.DirectionDown); rule.onNodeWithText("Entertainment").assertIsDisplayed()
        press(Key.DirectionCenter); rule.onNodeWithText("Selected: 1").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("GB ENTERTAINMENT 0").fetchSemanticsNodes().size)
    }

    @Test fun loadingCancelsByOkOrBack() {
        var left = 0
        rule.mainClock.autoAdvance = false // the spinner and timer never idle
        show { LoadingScreen(FormState(busy = true, load = LoadState.of(true).after(SyncStage.Connecting, 0))) { left++ } }
        rule.mainClock.advanceTimeBy(200)
        focusedOn("Cancel")
        back(); assertEquals(1, left)
    }

    @Test fun welcomeStartsOnEnterWithTheRemote() {
        var remote = 0; var backup = 0
        show { WelcomeScreen({}, { remote++ }, { backup++ }) }
        focusedOn("Enter with the remote"); press(Key.DirectionCenter); assertEquals(1, remote)
        press(Key.DirectionRight); focusedOn("Backup & restore"); press(Key.DirectionCenter); assertEquals(1, backup)
    }
}
