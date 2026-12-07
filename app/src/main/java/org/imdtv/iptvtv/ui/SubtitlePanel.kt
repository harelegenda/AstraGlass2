package org.imdtv.iptvtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.ui.theme.LocalTheme

@Composable
internal fun SubtitlePanel(title: String, onClose: () -> Unit, wide: Boolean = false, translucent: Boolean = false,
    content: @Composable ColumnScope.(FocusRequester) -> Unit) {
    TrackModalPrompt()
    val colors = LocalTheme.current.colors
    val first = remember { FocusRequester() }
    var armed by remember { mutableStateOf(false) }
    val height = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(200).dp
    val shape = RoundedCornerShape(12.dp)
    val panel = (if (translucent) colors.vodCard else colors.panel).copy(alpha = if (translucent) .96f else .98f)
    LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocus() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        if (translucent) {
            val view = androidx.compose.ui.platform.LocalView.current
            SideEffect {
                (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setDimAmount(0.18f)
            }
        }
        Column(Modifier.widthIn(max = if (wide) 820.dp else 420.dp).fillMaxWidth(.92f)
            .heightIn(max = height).onPreviewKeyEvent { e ->
                if (armed || e.key !in setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)) false
                else if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) { armed = true; false } else true
            }.clip(shape).background(panel).border(1.dp, colors.outline, shape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                SubtitleAction(stringResource(R.string.vod_os_close), onClick = onClose)
            }
            content(first)
        }
    }
}

@Composable
internal fun SubtitleAction(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    SubtitleAction(label, modifier, enabled, selected = false, onClick = onClick)

@Composable
internal fun SubtitleAction(label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    selected: Boolean, onClick: () -> Unit) {
    val colors = LocalTheme.current.colors
    var focused by remember { mutableStateOf(false) }
    Text(label, color = if (focused && enabled) colors.onFocus else if (enabled) colors.text else colors.muted,
        fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = modifier.alpha(if (enabled) 1f else .40f).clip(RoundedCornerShape(8.dp))
            .background(if (focused && enabled) colors.focus else if (selected) colors.cellDim else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp))
}

/** Compact TV input: OK opens the keyboard; Up/Down leave the field. */
@Composable
internal fun SubtitleQuery(label: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val colors = LocalTheme.current.colors
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    OpenOnTap(interaction) { editing = true; keyboard?.show() }
    BasicTextField(value, onChange, singleLine = true, readOnly = !editing, interactionSource = interaction,
        textStyle = TextStyle(color = colors.text, fontSize = 15.sp), cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); editing = false; focus.moveFocus(FocusDirection.Down) }),
        modifier = modifier.height(40.dp).onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) false else when (e.key) {
                Key.DirectionDown -> { focus.moveFocus(FocusDirection.Down); true }
                Key.DirectionUp -> { focus.moveFocus(FocusDirection.Up); true }
                Key.DirectionRight -> if (editing) false else focus.moveFocus(FocusDirection.Right)
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (editing) false else { editing = true; keyboard?.show(); true }
                else -> false
            }
        }.onFocusChanged { focused = it.isFocused; if (!it.isFocused) editing = false }
            .clip(RoundedCornerShape(8.dp)).background(colors.cellDim)
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.focusBorder else colors.outline, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp),
        decorationBox = { inner ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(label, color = colors.muted, fontSize = 15.sp)
                inner()
            }
        })
}
