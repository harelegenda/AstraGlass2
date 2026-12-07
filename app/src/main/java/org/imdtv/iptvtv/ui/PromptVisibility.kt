package org.imdtv.iptvtv.ui

import androidx.compose.runtime.*

/** Focus ownership shared by modal windows, local menus and the root reminder banner. */
internal object PromptVisibility {
    var modalCount by mutableStateOf(0)
        private set
    var reminderVisible by mutableStateOf(false)
    fun opened() { modalCount++ }
    fun closed() { modalCount-- }
}

@Composable
internal fun TrackModalPrompt() {
    DisposableEffect(Unit) {
        PromptVisibility.opened()
        onDispose { PromptVisibility.closed() }
    }
}
