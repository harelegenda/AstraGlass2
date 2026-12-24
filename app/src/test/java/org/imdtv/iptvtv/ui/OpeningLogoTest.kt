package org.imdtv.iptvtv.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class OpeningLogoTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun warmStartShowsContentWithoutPreparingHome() {
        var prepared = false
        rule.activity.setContentAfterLogo(Opening(false), prepare = { prepared = true }) {
            BasicText("home ready")
        }
        rule.onNodeWithText("home ready").assertExists()
        assertFalse(prepared)
    }

    @Test fun skippingAnOpeningCancelsPreparationAndRevealsContent() {
        val opening = Opening(true)
        var preparing = false
        var cancelled = false
        rule.mainClock.autoAdvance = false
        rule.activity.setContentAfterLogo(opening, prepare = {
            preparing = true
            try { awaitCancellation() } finally { cancelled = true }
        }) { BasicText("home ready") }
        rule.waitForIdle()
        rule.onNodeWithText("home ready").assertDoesNotExist()
        assertTrue(preparing)
        rule.runOnUiThread { opening.finish() }
        repeat(30) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle() }
        rule.onNodeWithText("home ready").assertExists()
        assertTrue(cancelled)
        assertFalse(opening.visible)
    }

    @Test fun directPlaybackCanBypassTheOpeningImmediately() {
        val opening = Opening(true)
        rule.mainClock.autoAdvance = false
        rule.activity.setContentAfterLogo(opening, prepare = { awaitCancellation() }) {
            BasicText("last channel")
        }
        rule.waitForIdle()
        rule.onNodeWithText("last channel").assertDoesNotExist()
        rule.runOnUiThread { opening.skip() }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.onNodeWithText("last channel").assertExists()
    }

    @Test fun unavailableProviderCannotHoldTheOpeningIndefinitely() {
        val opening = Opening(true)
        var cancelled = false
        rule.mainClock.autoAdvance = false
        rule.activity.setContentAfterLogo(opening, prepare = {
            try { awaitCancellation() } finally { cancelled = true }
        }) { BasicText("offline home") }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(3_100L)
        repeat(30) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle() }
        rule.onNodeWithText("offline home").assertExists()
        assertTrue(cancelled)
        assertFalse(opening.visible)
    }
}
