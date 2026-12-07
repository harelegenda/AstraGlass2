package org.imdtv.iptvtv.ui

import android.os.Build
import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.R
import java.io.File

/** Lists only directories and playlist files; filesystem work stays off the UI thread. */
@Composable
internal fun LocalFilePickerDialog(
    revision: Int,
    onDismiss: () -> Unit,
    onSystemPicker: () -> Unit,
    onAllowStorage: () -> Unit,
    onFileSelected: (File) -> Unit,
) {
    val context = LocalContext.current
    var path by rememberSaveable { mutableStateOf<String?>(null) }
    val directory = path?.let(::File)
    val listing by produceState<PlaylistDirectory?>(null, path, revision) {
        value = null
        value = withContext(Dispatchers.IO) {
            if (directory == null) {
                val roots = mutableListOf(File("/sdcard"), File("/sdcard/Download"))
                // Some TV firmware hides /storage enumeration but exposes mounted volumes here.
                runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrDefault(emptyList()).forEach { appDirectory ->
                    appDirectory.parentFile?.parentFile?.parentFile?.let { roots += it }
                }
                runCatching { File("/storage").listFiles()?.filter {
                    it.name !in setOf("self", "emulated") && it.isDirectory
                } }.getOrNull()?.let { roots.addAll(it) }
                PlaylistDirectory(path, roots.distinctBy {
                    runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
                }.map { it to true }, false)
            } else {
                val children = runCatching { directory.listFiles() }.getOrNull()
                val entries = children?.mapNotNull { file -> runCatching {
                    when {
                        file.isDirectory -> file to true
                        file.isFile && file.extension.lowercase() in setOf("m3u", "m3u8") -> file to false
                        else -> null
                    }
                }.getOrNull() }?.sortedWith(compareByDescending<Pair<File, Boolean>> { it.second }.thenBy { it.first.name.lowercase() }).orEmpty()
                PlaylistDirectory(path, entries, children == null)
            }
        }
    }
    val first = remember { FocusRequester() }
    val scroll = rememberScrollState()
    fun up() {
        path = directory?.parentFile?.takeUnless { it.absolutePath == "/" }?.absolutePath
    }
    val height = (LocalConfiguration.current.screenHeightDp - 40).coerceAtLeast(200).dp
    TrackModalPrompt()
    Dialog(onDismissRequest = { if (path != null) up() else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler { if (path != null) up() else onDismiss() }
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(.92f).heightIn(max = height)
            .background(Color(0xFF18202C), RoundedCornerShape(12.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.set_b_m3u_choose_device_file), color = Color.White,
                style = MaterialTheme.typography.titleLarge)
            Text(path ?: stringResource(R.string.set_b_m3u_storage_roots), color = Color.LightGray,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Eager composition keeps every remote-focus target available while scrolling.
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FormButton(onClick = { path = null }, modifier = Modifier.fillMaxWidth().focusRequester(first)) {
                    Text(stringResource(R.string.set_b_m3u_storage_roots))
                }
                if (directory != null) FormButton(onClick = { up() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.set_b_m3u_parent_folder))
                }
                val current = listing
                if (current != null && current.path == path) {
                    if (current.unreadable || current.files.isEmpty()) Text(
                        stringResource(if (current.unreadable) R.string.set_b_m3u_folder_unreadable else R.string.set_b_m3u_folder_empty),
                        color = Color.LightGray,
                    )
                    current.files.forEach { (file, isDirectory) ->
                        FormButton(onClick = {
                            // A stale row cannot select a file from the previous directory.
                            if (path == current.path) {
                                if (isDirectory) path = file.absolutePath
                                else onFileSelected(file)
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (directory == null) file.absolutePath else file.name + if (isDirectory) "/" else "",
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                FormButton(onClick = onAllowStorage, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.set_b_m3u_allow_storage))
                }
            }
            FormButton(onClick = onSystemPicker, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.set_b_m3u_system_picker))
            }
            FormButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.set_b_m3u_browser_close))
            }
            LaunchedEffect(path, revision) {
                withFrameNanos { }
                first.requestFocus()
                scroll.scrollTo(0)
            }
        }
    }
}

private data class PlaylistDirectory(val path: String?, val files: List<Pair<File, Boolean>>, val unreadable: Boolean)
