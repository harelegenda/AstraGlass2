package org.imdtv.iptvtv.ui.settings

import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.Field
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.SubtitleAction
import org.imdtv.iptvtv.ui.SubtitlePanel
import org.imdtv.iptvtv.data.support.PhoneField

/**
 * A setting edited as text: a plain row until OK, then a text box with Save and Cancel under it.
 * Only Save applies; Cancel or Back drops the draft. No box is on screen while scrolling, so the
 * keyboard only opens when asked for. [onDraft] sees each keystroke (null when editing ends), for live previews.
 */
@Composable
fun EditRow(
    title: String, explanation: String, value: String?, initial: String, modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false, onDraft: ((String?) -> Unit)? = null, saveLabel: String = stringResource(R.string.set_a_save), phoneQrPath: String? = null,
    phoneFieldKey: String = "key", phoneFieldSecret: Boolean = secret, onSave: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(initial) }
    val rowFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val phoneFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    var phoneSession by remember { mutableStateOf<Any?>(null) }
    var returnFocus by remember { mutableStateOf<FocusRequester?>(null) }
    // A new identity for each opening rejects callbacks from a dismissed or previous QR form.
    DisposableEffect(Unit) { onDispose { phoneSession = null } }
    LaunchedEffect(returnFocus, phoneSession, editing) {
        val target = returnFocus ?: return@LaunchedEffect
        if (editing && phoneSession == null) {
            withFrameNanos { }
            runCatching { target.requestFocus() }
            returnFocus = null
        }
    }
    // Focus goes back to the row before the box and buttons leave, or it would jump out of the page.
    fun close() { phoneSession = null; returnFocus = null; runCatching { rowFocus.requestFocus() }; editing = false; onDraft?.invoke(null) }
    fun closePhone() { phoneSession = null; returnFocus = phoneFocus }
    BackHandler(enabled = editing && phoneSession == null) { close() }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingRow(title, explanation, value, modifier.focusRequester(rowFocus).focusProperties {
            if (editing) down = fieldFocus
        }) { text = initial; editing = true }
        if (editing) {
            LaunchedEffect(Unit) { withFrameNanos { }; runCatching { fieldFocus.requestFocus() } }
            // Down from the box goes to Save (the nearest-below search picked Cancel).
            Field("", text, keyboard, secret, modifier = Modifier.focusRequester(fieldFocus).focusProperties { up = rowFocus; down = saveFocus }) { text = it; onDraft?.invoke(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                PillButton(saveLabel, Modifier.focusRequester(saveFocus).focusProperties {
                    up = fieldFocus
                    right = if (phoneQrPath != null) phoneFocus else cancelFocus
                }) { onSave(text.trim()); close() }
                if (phoneQrPath != null) {
                    PillButton(stringResource(R.string.set_b_use_phone), Modifier.focusRequester(phoneFocus).focusProperties {
                        up = fieldFocus; left = saveFocus; right = cancelFocus
                    }) { returnFocus = null; phoneSession = Any() }
                }
                PillButton(stringResource(R.string.set_a_cancel), Modifier.focusRequester(cancelFocus).focusProperties {
                    up = fieldFocus
                    left = if (phoneQrPath != null) phoneFocus else saveFocus
                }) { close() }
            }
        }
    }
    val session = phoneSession
    if (editing && phoneQrPath != null && session != null) {
        SubtitlePanel(title, ::closePhone) { first ->
            PhoneFormQr(
                path = phoneQrPath, title = title, types = emptyList(), type = "",
                fields = listOf(PhoneField(phoneFieldKey, title, "", secret = phoneFieldSecret)),
                onSubmit = { values ->
                    if (editing && phoneSession === session) {
                        val received = values[phoneFieldKey]
                        phoneSession = null
                        returnFocus = saveFocus
                        if (received != null) { text = received; onDraft?.invoke(received) }
                    }
                },
            )
            SubtitleAction(stringResource(R.string.set_a_cancel), Modifier.focusRequester(first), onClick = ::closePhone)
        }
    }
}

@Composable
fun PillButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusBox(onClick = onClick, modifier = modifier) { f ->
        Text(label, fontSize = 15.sp, color = if (f) Color.Black else Color.White,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (f) Color.White else Color(0x14FFFFFF))
                .padding(horizontal = 20.dp, vertical = 8.dp))
    }
}
