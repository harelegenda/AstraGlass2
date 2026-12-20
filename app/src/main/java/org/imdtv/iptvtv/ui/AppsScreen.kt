package org.imdtv.iptvtv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeBackground

class AppsFocusEntry {
    var restore: (() -> Unit)? = null
    fun requestFocus() { restore?.invoke() }
}

@Composable
fun AppsScreen(nav: @Composable () -> Unit, entry: AppsFocusEntry,
               pinnedAppPackages: List<String>, onTogglePin: (String) -> Unit,
               onOpenWebRadio: () -> Unit) {
    val collapsed = LocalTopNavState.current?.expanded == false
    Column(Modifier.fillMaxSize().themeBackground(LocalTheme.current.colors.vodBg)
        .padding(start = 24.dp, end = 24.dp, bottom = 24.dp,
            top = if (collapsed) 0.dp else 24.dp)) {
        TopNavSlot(collapseSpace = true) { nav() }
        AppsLauncherContent(pinnedAppPackages, onTogglePin, {}, onOpenWebRadio,
            entry = entry, modifier = Modifier.weight(1f).topNavContent()
                .padding(top = if (collapsed) 4.dp else 16.dp))
    }
}
