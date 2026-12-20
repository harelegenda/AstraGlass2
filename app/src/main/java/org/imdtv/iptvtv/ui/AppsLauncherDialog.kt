package org.imdtv.iptvtv.ui

import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import androidx.tv.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radio
import androidx.tv.material3.Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.ui.theme.LocalGlassBackdrop
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.glass
import java.text.Collator

private data class LauncherApp(val packageName: String, val label: String, val info: ResolveInfo)

@Suppress("DEPRECATION")
private fun installedApps(context: Context): List<LauncherApp> {
    val pm = context.packageManager
    val activities = listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
        .flatMap { category -> pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0) }
    val collator = Collator.getInstance()
    return activities.filter { it.activityInfo.packageName != context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { LauncherApp(it.activityInfo.packageName, it.loadLabel(pm).toString(), it) }
        .sortedWith { a, b -> collator.compare(a.label, b.label) }
}

private fun launchApp(context: Context, packageName: String, onDismiss: () -> Unit) {
    val started = runCatching {
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: return@runCatching false
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
    onDismiss()
    if (!started) Toast.makeText(context, context.getString(R.string.apps_launch_error), Toast.LENGTH_SHORT).show()
}

/** A separate focus window leaves the underlying screen and its player mounted. */
@Composable
fun AppsLauncherDialog(pinnedAppPackages: List<String>, onTogglePin: (String) -> Unit, onDismiss: () -> Unit,
                       onOpenWebRadio: () -> Unit) {
    AppsLauncherContent(pinnedAppPackages, onTogglePin, onDismiss, onOpenWebRadio, dialog = true)
}

@Composable
private fun AppsLauncherWindow(dialog: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (dialog) Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false), content = content)
    else content()
}

/** Shared app discovery, pinning, launch actions and Webradio entry for both hosts. */
@Composable
internal fun AppsLauncherContent(pinnedAppPackages: List<String>, onTogglePin: (String) -> Unit,
    onDismiss: () -> Unit, onOpenWebRadio: () -> Unit, dialog: Boolean = false,
    entry: AppsFocusEntry? = null, modifier: Modifier = Modifier) {
    if (dialog) TrackModalPrompt()
    val context = LocalContext.current
    val colors = LocalTheme.current.colors
    val apps by produceState<List<LauncherApp>?>(null, context) {
        value = withContext(Dispatchers.IO) { installedApps(context) }
    }
    val all = apps.orEmpty()
    val byPackage = remember(all) { all.associateBy { it.packageName } }
    val pinned = pinnedAppPackages.mapNotNull { byPackage[it] }
    val close = remember { FocusRequester() }
    val press = remember { LongOkPress() }
    val first = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    DisposableEffect(entry) {
        entry?.restore = { scope.launch {
            gridState.scrollToItem(0)
            withFrameNanos { }
            first.requestFocus()
        }; Unit }
        onDispose { entry?.restore = null }
    }
    AppsLauncherWindow(dialog, onDismiss) {
        LaunchedEffect(dialog) {
            if (!dialog) return@LaunchedEffect
            withFrameNanos { }
            close.requestFocus()
        }
        val shape = RoundedCornerShape(22.dp)
        Column(modifier.then(if (dialog) Modifier.fillMaxWidth(.9f).fillMaxHeight(.88f).clip(shape)
            .then(if (LocalGlassBackdrop.current == null) Modifier.background(colors.vodBg) else Modifier)
            .glass(shape).padding(20.dp) else Modifier.fillMaxSize()).consumeLongOk(press), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.apps_title), color = colors.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (dialog) FocusBox(onClick = onDismiss, modifier = Modifier.focusRequester(close)) { focused ->
                    Text(stringResource(R.string.apps_close), color = if (focused) colors.onFocus else colors.text,
                        modifier = Modifier.background(if (focused) colors.focus else colors.cell, RoundedCornerShape(10.dp)).padding(10.dp))
                }
            }
            Text(stringResource(R.string.apps_hint), color = colors.muted, fontSize = 13.sp)
            LazyVerticalGrid(columns = GridCells.Adaptive(130.dp), state = gridState, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(key = "webradio", span = { GridItemSpan(maxLineSpan) }) {
                    FocusBox(onClick = onOpenWebRadio, modifier = Modifier.focusRequester(first)
                        .then(if (!dialog) Modifier.topNavBoundary() else Modifier)) { focused ->
                        Row(Modifier.fillMaxWidth().background(if (focused) colors.focus else colors.cell, RoundedCornerShape(14.dp))
                            .border(1.dp, colors.accent, RoundedCornerShape(14.dp)).padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(Icons.Rounded.Radio, contentDescription = null,
                                tint = if (focused) colors.onFocus else colors.accent, modifier = Modifier.size(42.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.webradio_title), color = if (focused) colors.onFocus else colors.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.webradio_subtitle), color = if (focused) colors.onFocus else colors.muted, fontSize = 14.sp)
                            }
                        }
                    }
                }
                if (pinnedAppPackages.isNotEmpty()) {
                    item(key = "pinned-heading", span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.apps_pinned_section), color = colors.text, fontSize = 18.sp)
                    }
                    if (pinned.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.apps_pinned_empty), color = colors.muted, fontSize = 13.sp)
                    }
                    items(pinned, key = { "pinned:${it.packageName}" }) { app ->
                        LauncherAppTile(app, true, press, { onTogglePin(app.packageName) }) { launchApp(context, app.packageName, onDismiss) }
                    }
                }
                item(key = "all-heading", span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(R.string.apps_all_section), color = colors.text, fontSize = 18.sp)
                }
                if (all.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (apps == null) stringResource(R.string.apps_loading) else stringResource(R.string.apps_empty), color = colors.muted, fontSize = 14.sp)
                }
                items(all, key = { "all:${it.packageName}" }) { app ->
                    LauncherAppTile(app, app.packageName in pinnedAppPackages, press,
                        { onTogglePin(app.packageName) }) { launchApp(context, app.packageName, onDismiss) }
                }
            }
        }
    }
}

@Composable
private fun LauncherAppTile(app: LauncherApp, pinned: Boolean, press: LongOkPress, onTogglePin: () -> Unit, onLaunch: () -> Unit) {
    val pm = LocalContext.current.packageManager
    val colors = LocalTheme.current.colors
    val artwork by produceState<ImageBitmap?>(null, app.packageName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = app.info.activityInfo.loadBanner(pm) ?: app.info.loadIcon(pm)
                val width = drawable.intrinsicWidth.coerceAtLeast(1)
                val height = drawable.intrinsicHeight.coerceAtLeast(1)
                drawable.toBitmap(240, (240L * height / width).toInt().coerceIn(1, 240)).asImageBitmap()
            }.getOrNull()
        }
    }
    val shape = RoundedCornerShape(12.dp)
    FocusBox(onClick = onLaunch, showFocusBorder = false,
        modifier = Modifier.onLongOk(press, onTogglePin).onPreviewKeyEvent {
            if (it.key == Key.Menu) {
                if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) onTogglePin()
                true
            } else false
        }) { focused ->
        Column(Modifier.fillMaxWidth().clip(shape)
            .background(if (focused) colors.focus else colors.cell)
            .then(if (focused) Modifier.border(2.dp, colors.focusBorder, shape) else Modifier)
            .padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(72.dp), contentAlignment = Alignment.Center) {
                artwork?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
            Text((if (pinned) "★ " else "") + app.label, color = if (focused) colors.onFocus else colors.text,
                fontSize = 13.sp, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}
