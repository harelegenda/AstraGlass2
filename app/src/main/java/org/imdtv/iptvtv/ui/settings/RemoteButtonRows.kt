package org.imdtv.iptvtv.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.settings.*

@Composable
internal fun RemoteButtonRows(vm: SettingsViewModel) {
    val s by vm.settings.collectAsState()
    val context = LocalContext.current
    val buttons = parseRemoteButtons(s.remoteButtons)
    var waiting by remember { mutableStateOf(false) }
    val addRow = remember { FocusRequester() }
    var refocus by remember { mutableStateOf(0) }
    androidx.activity.compose.BackHandler(enabled = waiting) {
        RemoteCapture.listener = null
        waiting = false
        refocus++
    }
    LaunchedEffect(refocus) {
        if (refocus > 0) { withFrameNanos { }; runCatching { addRow.requestFocus() } }
    }
    fun save(code: Int, action: RemoteAction?) = vm.update { current ->
        val all = parseRemoteButtons(current.remoteButtons)
        current.copy(remoteButtons = encodeRemoteButtons(if (action == null) all - code else all + (code to action)))
    }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(waiting, owner) {
        val listener: (Int) -> Unit = { code ->
            waiting = false
            if (code >= 0) vm.update { current ->
                val all = parseRemoteButtons(current.remoteButtons)
                if (code in all || !assignableKey(code, current.numberButtonsForChannels)) current
                else current.copy(remoteButtons = encodeRemoteButtons(all + (code to suggestedAction(code))))
            }
            refocus++
        }
        if (waiting) RemoteCapture.listener = listener
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                if (RemoteCapture.listener === listener) RemoteCapture.listener = null
                waiting = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            if (RemoteCapture.listener === listener) RemoteCapture.listener = null
        }
    }

    SettingsSection(R.string.set_h_remote_buttons)
    SwitchRow(stringResource(R.string.set_b_number_buttons), stringResource(R.string.set_b_number_buttons_expl), s.numberButtonsForChannels) { on ->
        vm.update { it.copy(numberButtonsForChannels = on) }
    }
    buttons.forEach { (code, action) ->
        val actions = if (remoteRecordKey(code)) listOf(RemoteAction.RECORD) else RemoteAction.entries.toList()
        ChoiceRow(keyName(context, code), stringResource(R.string.set_b_btn_expl), actions + listOf<RemoteAction?>(null), action,
            { it?.let { a -> stringResource(a.labelRes) } ?: stringResource(R.string.set_b_btn_remove) }) { picked ->
            if (picked == null) { runCatching { addRow.requestFocus() }; refocus++ }
            save(code, picked)
        }
    }
    SettingRow(stringResource(R.string.set_b_btn_add), stringResource(if (waiting) R.string.set_b_btn_press else R.string.set_b_btn_add_expl), null,
        Modifier.focusRequester(addRow)) { waiting = true }
}
