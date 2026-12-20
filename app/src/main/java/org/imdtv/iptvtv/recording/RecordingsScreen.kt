package org.imdtv.iptvtv.recording

import org.imdtv.iptvtv.ui.topNavContent
import org.imdtv.iptvtv.ui.topNavBoundary
import org.imdtv.iptvtv.ui.LocalTopNavState
import org.imdtv.iptvtv.ui.TopNavSlot
import androidx.compose.foundation.background
import android.content.Context
import org.imdtv.iptvtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.ui.ContextMenu
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.dayDate
import org.imdtv.iptvtv.ui.duration
import org.imdtv.iptvtv.ui.onLongOk
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeBackground

/** "Sat 15/11 6.00pm · 1h 05m" (length once known). */
fun recordingWhen(r: RecordingEntity): String {
    val start = if (r.fromCatchUp) r.scheduledStart else r.actualStart ?: r.scheduledStart
    val length = if (r.fromCatchUp) r.scheduledEnd - start else r.actualEnd?.let { it - start } ?: (r.scheduledEnd - start).takeIf { r.status == RecStatus.SCHEDULED }
    return "${dayDate(start)} ${clockTime(start)}" + (length?.let { " · ${duration(it)}" } ?: "")
}

fun recordingStatus(context: Context, r: RecordingEntity): String = when (r.status) {
    RecStatus.SCHEDULED -> context.getString(R.string.vod_rec_status_scheduled)
    RecStatus.RECORDING -> if (r.fromCatchUp) context.getString(R.string.vod_rec_status_saving, android.text.format.Formatter.formatShortFileSize(context, r.bytes))
        else context.getString(R.string.vod_rec_status_recording, clockTime(r.scheduledEnd))
    RecStatus.DONE -> ""
    RecStatus.STOPPED -> r.statusReason?.let { recordingReason(context, it) } ?: context.getString(R.string.vod_rec_status_stopped)
    RecStatus.FAILED -> r.statusReason?.let { recordingReason(context, it) } ?: context.getString(R.string.vod_rec_status_failed)
    RecStatus.SKIPPED -> context.getString(R.string.vod_rec_reason_skipped)
    RecStatus.MISSED -> context.getString(R.string.vod_rec_reason_missed)
}

// The reason is stored on the row in English (the tests and the service write it); it's shown translated.
private val FIXED_REASONS = mapOf(
    CANT_RESUME to R.string.vod_rec_reason_cant_resume,
    "Stopped \u2014 recording continued in a new part" to R.string.rec_part_continued,
    "Stopped — app was closed" to R.string.vod_rec_reason_app_closed,
    "Missed — the box was off" to R.string.vod_rec_reason_missed,
    "Skipped — you were watching" to R.string.vod_rec_reason_skipped,
    "Channel no longer in the playlist" to R.string.vod_rec_reason_channel_gone,
    "No free connection" to R.string.vod_rec_reason_no_connection,
    "Failed — the recording couldn't start" to R.string.vod_rec_reason_cant_start,
    "Failed — no USB drive found" to R.string.vod_rec_reason_no_usb,
    "Stopped — stream lost" to R.string.vod_rec_reason_stream_lost,
    "Failed — provider refused a second stream" to R.string.vod_rec_reason_second_stream,
    "Stopped — storage full" to R.string.vod_rec_reason_storage_full,
)
private val DRM_REASON = Regex("This channel uses DRM \\((.*)\\) and can't be recorded")
private val UNSUPPORTED_REASON = Regex("This channel can't be recorded \\((.*)\\)")
private val NO_START_REASON = Regex("Failed — the channel didn't start(?: \\((.*)\\))?")
private val STREAM_LOST_DETAILS = Regex("Stopped — stream lost \\((.*)\\)")
private val OTHER_STREAMS_REASON = Regex("Failed — another app stream was open(?:; (.*))?")
private val SAVE_REASON = Regex("Failed — couldn't save to (internal storage|the USB drive|the network share): (.*)")

/** A stored reason in the current language; one with no translation (an error message from the system) is shown as it is. */
fun recordingReason(context: Context, reason: String): String {
    FIXED_REASONS[reason]?.let { return context.getString(it) }
    DRM_REASON.matchEntire(reason)?.let { return context.getString(R.string.vod_rec_reason_drm, it.groupValues[1]) }
    UNSUPPORTED_REASON.matchEntire(reason)?.let { return context.getString(R.string.vod_rec_reason_unsupported, it.groupValues[1]) }
    STREAM_LOST_DETAILS.matchEntire(reason)?.let {
        return "${context.getString(R.string.vod_rec_reason_stream_lost)} (${it.groupValues[1]})"
    }
    OTHER_STREAMS_REASON.matchEntire(reason)?.let {
        return context.getString(R.string.vod_rec_reason_second_stream) +
            it.groupValues[1].takeIf { detail -> detail.isNotEmpty() }?.let { detail -> " ($detail)" }.orEmpty()
    }
    NO_START_REASON.matchEntire(reason)?.let { m ->
        val cause = m.groupValues[1]
        if (cause.isEmpty()) return context.getString(R.string.vod_rec_reason_no_start)
        val httpCode = Regex("HTTP (\\d+)").matchEntire(cause)?.groupValues?.get(1)
        return if (httpCode != null) context.getString(R.string.vod_rec_reason_no_start_http, httpCode)
        else "${context.getString(R.string.vod_rec_reason_no_start)} ($cause)"
    }
    SAVE_REASON.matchEntire(reason)?.let { m ->
        val store = when (m.groupValues[1]) { "internal storage" -> R.string.vod_rec_store_internal; "the USB drive" -> R.string.vod_rec_store_usb; else -> R.string.vod_rec_store_smb }
        return context.getString(R.string.vod_rec_reason_cant_save, context.getString(store), m.groupValues[2])
    }
    return reason
}

/** The row last focused, kept across the screen being rebuilt (full-screen playback and back). */
private var lastRow: Long? = null

private fun RecordingEntity.playable() = location != null && (status == RecStatus.DONE || status == RecStatus.STOPPED)

private enum class RecordingSort { NEWEST, ALPHABETICAL, CHANNEL }

/** What a recording's menu offers: [all] = every action (Gamestation's OK), else the hold-OK menu. */
@Composable
fun RecordingMenu(
    r: RecordingEntity, all: Boolean, onPlay: (RecordingEntity) -> Unit,
    onDetails: (RecordingEntity) -> Unit = {}, onDismiss: () -> Unit,
) {
    val c = (LocalContext.current.applicationContext as IptvApp).container
    val scope = rememberCoroutineScope()
    var confirm by remember(r.id) { mutableStateOf(false) }
    if (confirm) {
        ContextMenu(stringResource(R.string.vod_rec_delete_q, r.title), listOf(
            stringResource(R.string.vod_rec_delete) to { c.recordings.requestDelete(r.id, c::deleteRecordingFile); onDismiss() },
            stringResource(R.string.vod_cancel) to onDismiss,
        ), onDismiss)
        return
    }
    val items = buildList {
        if (all && r.playable()) add(stringResource(R.string.vod_rec_play) to { onDismiss(); onPlay(r) })
        if (r.playable()) {
            add(stringResource(R.string.vod_rec_details) to { onDismiss(); onDetails(r) })
            add(stringResource(if (r.watched) R.string.vod_rec_mark_unwatched else R.string.vod_rec_mark_watched) to {
                scope.launch { c.recordings.setWatched(r.id, !r.watched) }
                onDismiss()
            })
        }
        when (r.status) {
            RecStatus.SCHEDULED -> add(stringResource(if (r.seriesRuleId == null) R.string.vod_rec_cancel_recording else R.string.vod_series_cancel_episode) to { c.recordings.requestCancel(r.id); onDismiss() })
            RecStatus.RECORDING -> add(stringResource(R.string.vod_rec_stop_recording) to { c.recordings.stop(r.id); onDismiss() })
            else -> {
                if (r.fromCatchUp && r.status == RecStatus.STOPPED && r.location != null && r.bytes > 0)
                    add(stringResource(R.string.vod_rec_resume_download) to { c.recordings.requestResumeDownload(r.id); onDismiss() })
                add(stringResource(R.string.vod_rec_delete) to { confirm = true })
            }
        }
    }
    ContextMenu(r.title, items, onDismiss)
}

/**
 * The Recordings tab: active first, then finished in the selected order. OK plays, hold OK opens actions.
 * [nav] (Celestial Glass, Plus, Liquid Glass) draws the theme's background and menu above the list; without it the list
 * sits inside the theme's own frame (Retro, Xcube). [firstModifier] goes on the first row (Xcube's blade card).
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun RecordingsScreen(nav: (@Composable () -> Unit)?, onPlay: (RecordingEntity) -> Unit, firstModifier: Modifier = Modifier, textColor: Color = Color.White) {
    val c = (LocalContext.current.applicationContext as IptvApp).container
    val rules by remember { c.recordings.observeSeriesRules() }.collectAsState(emptyList())
    val settings by c.settings.settings.collectAsState(org.imdtv.iptvtv.data.settings.AppSettings())
    var showRules by remember { mutableStateOf(false) }
    var selectedRule by remember { mutableStateOf<org.imdtv.iptvtv.data.db.SeriesRuleLabel?>(null) }
    val rows by remember { c.recordings.observe() }.collectAsState(null)
    val colors = LocalTheme.current.colors
    var menu by remember { mutableStateOf<Pair<RecordingEntity, Boolean>?>(null) }
    var details by remember { mutableStateOf<RecordingEntity?>(null) }
    var sort by remember { mutableStateOf(RecordingSort.NEWEST) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { c.recordings.refreshCatalog(c.recordingCatalogStores()) }
    }
    // Back from playing a recording lands on its row again (the screen is rebuilt meanwhile).
    val rowFocus = remember { mutableMapOf<Long, androidx.compose.ui.focus.FocusRequester>() }
    androidx.compose.runtime.LaunchedEffect(rows != null) {
        val id = lastRow ?: return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        rowFocus[id]?.let { runCatching { it.requestFocus() } }
    }
    val collapsedNav = nav != null && LocalTopNavState.current?.expanded == false
    Box(if (nav != null) Modifier.fillMaxSize().themeBackground(colors.vodBg) else Modifier.fillMaxSize()) {
        Column(Modifier.padding(if (nav != null) androidx.compose.foundation.layout.PaddingValues(start = 50.dp, end = 50.dp, top = if (collapsedNav) 0.dp else 22.dp) else androidx.compose.foundation.layout.PaddingValues(0.dp))) {
            TopNavSlot(collapseSpace = true) { nav?.invoke() }
            val list = rows
            Row(
                Modifier.topNavContent().topNavBoundary().fillMaxWidth().padding(top = if (nav != null && !collapsedNav) 16.dp else 8.dp).focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (settings.recordingOn || rules.isNotEmpty()) {
                    FocusBox(onClick = { showRules = true }) { focused ->
                        Text("${stringResource(R.string.vod_series_timers)} (${rules.size})", color = if (focused) colors.onFocus else colors.text,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (focused) colors.focus else colors.vodCard)
                                .padding(horizontal = 12.dp, vertical = 7.dp), fontSize = 13.sp)
                    }
                }
                Text(stringResource(R.string.vod_rec_sort), color = colors.muted, fontSize = 13.sp)
                RecordingSort.values().forEach { mode ->
                    val label = when (mode) {
                        RecordingSort.NEWEST -> stringResource(R.string.vod_rec_sort_newest)
                        RecordingSort.ALPHABETICAL -> stringResource(R.string.vod_rec_sort_az)
                        RecordingSort.CHANNEL -> stringResource(R.string.vod_rec_sort_channel)
                    }
                    FocusBox(onClick = { sort = mode }) { focused ->
                        Text(label, fontSize = 12.sp,
                            color = if (focused || sort == mode) colors.onFocus else colors.text,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                .background(if (focused || sort == mode) colors.focus else colors.vodCard)
                                .border(1.dp, if (focused || sort == mode) colors.focusBorder else colors.outline, RoundedCornerShape(8.dp))
                                .padding(horizontal = 12.dp, vertical = 7.dp))
                    }
                }
            }
            if (list != null && list.isEmpty()) {
                FocusBox(onClick = {}, modifier = firstModifier.padding(top = 32.dp)) { f ->
                    Text(stringResource(R.string.vod_rec_none_guide), fontSize = 16.sp,
                        color = if (f) colors.onFocus else textColor,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (f) colors.focus else Color.Transparent).padding(14.dp))
                }
            }
            // Entering the list (Down from the menu) lands on a row: the last one used, else the first.
            val ordered = list.orEmpty().let { recordings ->
                val active = recordings.filter { it.status == RecStatus.RECORDING || it.status == RecStatus.SCHEDULED }
                    .sortedBy { it.scheduledStart }
                val rest = recordings.filterNot { it.status == RecStatus.RECORDING || it.status == RecStatus.SCHEDULED }
                val playable = rest.filter { it.playable() }
                val other = rest.filterNot { it.playable() }
                val sorted = when (sort) {
                    RecordingSort.NEWEST -> playable.sortedByDescending { it.actualStart ?: it.scheduledStart }
                    RecordingSort.ALPHABETICAL -> playable.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                    RecordingSort.CHANNEL -> playable.sortedWith(compareBy<RecordingEntity, String>(String.CASE_INSENSITIVE_ORDER) { it.channelName }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                }
                active + sorted + other.sortedByDescending { it.actualStart ?: it.scheduledStart }
            }
            val enterRow = (lastRow?.takeIf { id -> ordered.any { it.id == id } } ?: ordered.firstOrNull()?.id)?.let { rowFocus[it] }
            LazyColumn(Modifier.topNavContent().padding(top = if (nav != null && !collapsedNav) 24.dp else 8.dp)
                .focusProperties { enter = { enterRow ?: androidx.compose.ui.focus.FocusRequester.Default } }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(ordered, key = { _, r -> r.id }) { i, r ->
                    FocusBox(
                        onClick = { if (r.playable()) onPlay(r) else menu = r to false },
                        modifier = (if (i == 0) firstModifier else Modifier)
                            .focusRequester(rowFocus.getOrPut(r.id) { androidx.compose.ui.focus.FocusRequester() })
                            .onLongOk { menu = r to false },
                        onFocused = { lastRow = r.id },
                    ) { f -> RecordingRow(r, f, textColor) }
                }
            }
        }
    }
    if (showRules) {
        if (rules.isEmpty()) {
            org.imdtv.iptvtv.ui.MenuFrame(stringResource(R.string.vod_series_timers), { showRules = false }) { first ->
                Text(stringResource(R.string.vod_series_empty_hint), color = colors.text, fontSize = 14.sp,
                    modifier = Modifier.padding(bottom = 10.dp))
                org.imdtv.iptvtv.ui.MenuItem(stringResource(R.string.vod_ok), Modifier.focusRequester(first)) { showRules = false }
            }
        } else {
            ContextMenu(stringResource(R.string.vod_series_timers), rules.map { row ->
                seriesLabel(row) to { selectedRule = row; showRules = false }
            }) { showRules = false }
        }
    }
    selectedRule?.let { SeriesRuleMenu(it) { selectedRule = null } }
    menu?.let { (r, all) -> RecordingMenu(r, all, onPlay, { details = it }) { menu = null } }
    details?.let { r ->
        RecordingDetails(r, onDismiss = { details = null }, onPlay = {
            details = null
            onPlay(r)
        }, onWatched = { watched ->
            c.recordings.requestSetWatched(r.id, watched)
            details = null
        })
    }
}

@Composable
private fun seriesLabel(row: org.imdtv.iptvtv.data.db.SeriesRuleLabel): String {
    val channel = row.channelName ?: row.rule.channelId?.let { "#$it" } ?: stringResource(R.string.live_all_channels)
    return "${row.rule.title} · $channel"
}

@Composable
internal fun SeriesRuleMenu(row: org.imdtv.iptvtv.data.db.SeriesRuleLabel, onDismiss: () -> Unit) {
    val c = (LocalContext.current.applicationContext as IptvApp).container
    ContextMenu(seriesLabel(row), listOf(
        stringResource(R.string.vod_series_delete) to { c.recordings.requestDeleteRule(row.rule.id); onDismiss() },
        stringResource(R.string.vod_cancel) to onDismiss,
    ), onDismiss)
}

@Composable
private fun RecordingRow(r: RecordingEntity, f: Boolean, textColor: Color) {
    val colors = LocalTheme.current.colors
    val fg = if (f) colors.onFocus else textColor
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (f) colors.focus else colors.cell).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(64.dp, 40.dp), contentAlignment = Alignment.Center) {
            if (r.channelLogo != null) coil.compose.AsyncImage(r.channelLogo, null, Modifier.fillMaxSize())
            else Text(r.channelName.take(3), fontSize = 13.sp, color = fg, maxLines = 1)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(r.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${r.channelName} · ${recordingWhen(r)}", fontSize = 12.sp, color = fg.copy(alpha = .75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.positionMs > 0) {
                val total = ((r.actualEnd ?: r.scheduledEnd) - (r.actualStart ?: r.scheduledStart)).coerceAtLeast(1)
                Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp)) {
                    drawRoundRect(colors.outline, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
                    drawRoundRect(colors.accent, size = size.copy(width = size.width * (r.positionMs.toFloat() / total).coerceIn(0f, 1f)),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
                }
            }
        }
        if (r.watched) {
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.vod_rec_watched), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = colors.onFocus, modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(colors.accent)
                    .padding(horizontal = 9.dp, vertical = 5.dp))
        }
        val status = recordingStatus(LocalContext.current, r)
        if (status.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(status, fontSize = 13.sp, color = if (r.status == RecStatus.RECORDING) Color(0xFFE53935) else fg.copy(alpha = .85f), maxLines = 1)
        }
    }
}

@Composable
fun RecordingDetails(r: RecordingEntity, onDismiss: () -> Unit, onPlay: () -> Unit, onWatched: (Boolean) -> Unit) {
    org.imdtv.iptvtv.ui.TrackModalPrompt()
    val colors = LocalTheme.current.colors
    val start = r.actualStart ?: r.scheduledStart
    val end = r.actualEnd ?: r.scheduledEnd
    val size = if (r.bytes >= 1_000_000_000) "%.2f GB".format(r.bytes / 1e9) else "%.1f MB".format(r.bytes / 1e6)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 700.dp).clip(RoundedCornerShape(14.dp))
                .background(colors.vodCard).border(1.dp, colors.outline, RoundedCornerShape(14.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(r.title, color = colors.text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            DetailLine(stringResource(R.string.vod_rec_detail_channel), r.channelName, colors.text, colors.muted)
            DetailLine(stringResource(R.string.vod_rec_detail_date), "${dayDate(start)} ${clockTime(start)}", colors.text, colors.muted)
            DetailLine(stringResource(R.string.vod_rec_detail_duration), duration((end - start).coerceAtLeast(0)), colors.text, colors.muted)
            DetailLine(stringResource(R.string.vod_rec_detail_storage), r.location ?: r.storage?.label().orEmpty(), colors.text, colors.muted)
            DetailLine(stringResource(R.string.vod_rec_detail_size), size, colors.text, colors.muted)
            Text(stringResource(R.string.vod_rec_detail_description), color = colors.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(r.description?.takeIf { it.isNotBlank() } ?: stringResource(R.string.vod_rec_no_description),
                color = colors.text, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState()))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailButton(
                    stringResource(if (r.positionMs > 0 && !r.watched) R.string.vod_rec_resume else R.string.vod_rec_play),
                    modifier = Modifier.weight(1f), onClick = onPlay,
                )
                DetailButton(
                    stringResource(if (r.watched) R.string.vod_rec_mark_unwatched else R.string.vod_rec_mark_watched),
                    modifier = Modifier.weight(1f), onClick = { onWatched(!r.watched) },
                )
            }
            DetailButton(stringResource(R.string.vod_cancel), Modifier.fillMaxWidth(), onDismiss)
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String, text: Color, muted: Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = muted, fontSize = 13.sp, modifier = Modifier.width(110.dp))
        Text(value, color = text, fontSize = 13.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun DetailButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalTheme.current.colors
    FocusBox(onClick = onClick, modifier = modifier) { focused ->
        Text(label, color = if (focused) colors.onFocus else colors.text, fontSize = 14.sp,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(if (focused) colors.focus else colors.cell)
                .border(1.dp, if (focused) colors.focusBorder else colors.outline, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp))
    }
}
