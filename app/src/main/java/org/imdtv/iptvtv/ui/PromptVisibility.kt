package org.imdtv.iptvtv.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent

/** Focus ownership shared by modal windows, local menus and the root reminder banner. */
internal object PromptVisibility {
    var modalCount by mutableStateOf(0)
        private set
    var reminderVisible by mutableStateOf(false)
    private val textInputs = mutableSetOf<Any>()
    val textInputFocused: Boolean get() = textInputs.isNotEmpty()
    fun textFocus(owner: Any, focused: Boolean) { if (focused) textInputs.add(owner) else textInputs.remove(owner) }
    fun opened() { modalCount++ }
    fun closed() { modalCount-- }
}

/** Observe focus only; do not change layout, editing, focus traversal or key delivery. */
internal fun Modifier.remoteTextInput(): Modifier = composed {
    val owner = remember { Any() }
    DisposableEffect(owner) { onDispose { PromptVisibility.textFocus(owner, false) } }
    this.onFocusChanged { PromptVisibility.textFocus(owner, it.isFocused) }
        .onPreviewKeyEvent { org.imdtv.iptvtv.data.settings.RemoteKeyPresses.consume(it.nativeKeyEvent) }
}

@Composable
internal fun TrackModalPrompt() {
    DisposableEffect(Unit) {
        PromptVisibility.opened()
        onDispose { PromptVisibility.closed() }
    }
}
