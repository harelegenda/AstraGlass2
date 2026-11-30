package org.imdtv.iptvtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.theme.LocalTheme

@Composable
internal fun SubtitlePanel(title: String, onClose: () -> Unit, wide: Boolean = false, translucent: Boolean = false,
    content: @Composable ColumnScope.(FocusRequester) -> Unit) {
    val colors = LocalTheme.current.colors
    val first = remember { FocusRequester() }
    var armed by remember { mutableStateOf(false) }
    val height = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(200).dp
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
            }.clip(RoundedCornerShape(12.dp)).background(if (translucent) colors.panel.copy(alpha = 0.78f) else colors.panel).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = colors.text, fontSize = 18.sp)
            content(first)
        }
    }
}

@Composable
internal fun SubtitleAction(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalTheme.current.colors
    FocusBox(onClick = { if (enabled) onClick() }, modifier = modifier) { focused ->
        Text(label, color = if (focused) colors.onFocus else colors.text,
            fontSize = 14.sp, maxLines = 2,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(if (focused) colors.focus else colors.cell).padding(horizontal = 12.dp, vertical = 7.dp))
    }
}
