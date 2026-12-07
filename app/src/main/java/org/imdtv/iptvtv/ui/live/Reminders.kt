package org.imdtv.iptvtv.ui.live

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ReminderEntity
import org.imdtv.iptvtv.ui.PromptVisibility
import org.imdtv.iptvtv.ui.theme.LocalTheme

/** Default lead time; configurable independently of the post-start expiry window. */
const val REMIND_BEFORE = 0L
const val REMIND_LATE = 15 * 60_000L
fun ReminderEntity.dueAt(leadMinutes: Int = 0) = programmeStart - leadMinutes * 60_000L
fun ReminderEntity.gone(now: Long) = now >= programmeStart + REMIND_LATE
fun firstDue(rows: List<ReminderEntity>, now: Long, leadMinutes: Int = 0) = rows.filter { it.dueAt(leadMinutes) <= now && !it.gone(now) }
    .minWithOrNull(compareBy<ReminderEntity> { it.programmeStart }.thenBy { it.id })
fun nextDue(rows: List<ReminderEntity>, now: Long, leadMinutes: Int = 0) = rows.filter { it.dueAt(leadMinutes) > now }.minOfOrNull { it.dueAt(leadMinutes) }

/** Non-modal root overlay. Each row owns its display budget across pauses and modal prompts. */
@Composable
fun ReminderPrompt(vm: LiveViewModel, modifier: Modifier = Modifier, saveFocus: () -> Unit,
    restoreFocus: () -> Unit, onWatch: (Long) -> Unit) {
    val r by vm.dueReminder.collectAsState()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val looked by produceState<Pair<Long?, org.imdtv.iptvtv.data.db.ChannelEntity?>>(null to null, r?.id) {
        val row = r
        value = row?.id to row?.let { vm.reminderChannel(it) }
    }
    val channel = looked.second
    val row = r
    val modalCount = PromptVisibility.modalCount
    val visible = row != null && looked.first == row.id && resumed && modalCount == 0
    var elapsed by remember(row?.id) { mutableLongStateOf(0L) }
    var returnFocus by remember { mutableStateOf(false) }
    var switching by remember(row?.id) { mutableStateOf(false) }
    val watch = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    val latestRestore by rememberUpdatedState(restoreFocus)
    LaunchedEffect(visible, row?.id, resumed, modalCount) {
        if (!visible) {
            if (returnFocus && resumed && modalCount == 0) {
                withFrameNanos { }
                latestRestore()
                returnFocus = false
            }
            return@LaunchedEffect
        }
        if (!returnFocus) saveFocus()
        returnFocus = true
        withFrameNanos { }
        if (resumed && PromptVisibility.modalCount == 0) {
            vm.reminderDisplayed(row.id)
            runCatching { watch.requestFocus() }
        }
    }
    DisposableEffect(visible) {
        PromptVisibility.reminderVisible = visible
        onDispose { PromptVisibility.reminderVisible = false }
    }
    LaunchedEffect(visible, row?.id) {
        if (!visible) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (elapsed < 25_000_000_000L) {
            val frame = withFrameNanos { it }
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) || PromptVisibility.modalCount != 0) return@LaunchedEffect
            elapsed += frame - previous
            previous = frame
        }
        vm.answerReminder(row)
    }
    if (!visible) return
    var armed by remember(row.id) { mutableStateOf(false) }
    BackHandler { vm.answerReminder(row) }
    val colors = LocalTheme.current.colors
    Column(modifier.width(540.dp).background(colors.vodCard.copy(alpha = .97f), RoundedCornerShape(14.dp))
        .border(1.dp, colors.focusBorder, RoundedCornerShape(14.dp)).padding(18.dp)
        .onPreviewKeyEvent { e ->
            when {
                e.key == Key.Back -> {
                    if (e.type == KeyEventType.KeyUp) vm.answerReminder(row)
                    true
                }
                e.key in setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter) && !armed -> {
                    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) { armed = true; false } else true
                }
                e.key == Key.DirectionUp || e.key == Key.DirectionDown -> true
                else -> false
            }
        }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.live_reminder_title) + " · " + channel?.displayName(vm.strip.value).orEmpty(),
            color = colors.muted, fontSize = 14.sp, maxLines = 1)
        Text(row.title, color = colors.text, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            org.imdtv.iptvtv.ui.MenuItem(stringResource(R.string.live_reminder_switch_now),
                Modifier.weight(1f).focusRequester(watch).focusProperties { left = close; right = close }, enabled = channel != null) {
                if (!switching) {
                    switching = true
                    returnFocus = false
                    vm.answerReminder(row)
                    onWatch(row.channelId)
                }
            }
            org.imdtv.iptvtv.ui.MenuItem(stringResource(R.string.live_reminder_dismiss),
                Modifier.weight(1f).focusRequester(close).focusProperties { left = watch; right = watch }) { vm.answerReminder(row) }
        }
    }
}
