package org.imdtv.iptvtv.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.repo.GuideProgramme

@Composable
fun sleepTimerLabel(state: SleepTimerState): String =
    if (state.active) stringResource(R.string.sleep_timer_active_fmt, state.remainingMinutes)
    else stringResource(R.string.sleep_timer_title)

@Composable
fun SleepTimerDialog(
    state: SleepTimerState,
    onCancel: () -> Unit,
    onMinutes: (Int) -> Unit,
    onDismiss: () -> Unit,
    programme: GuideProgramme? = null,
    onEndOfProgram: (GuideProgramme) -> Unit = {},
    bgAlpha: Float = 0.96f,
) {
    val options = mutableListOf<Pair<String, () -> Unit>>()
    options += stringResource(R.string.sleep_timer_off) to { onCancel(); onDismiss() }
    val minutes = listOf(15, 30, 45, 60, 90)
    minutes.forEach { m ->
        options += stringResource(R.string.sleep_timer_minutes_fmt, m) to { onMinutes(m); onDismiss() }
    }
    val running = programme?.takeIf { it.isRunningForSleepTimer(System.currentTimeMillis()) }
    if (running != null) options += stringResource(R.string.sleep_timer_end_of_program) to {
        onEndOfProgram(running); onDismiss()
    }
    val selected = when (state.mode) {
        SleepTimerMode.OFF -> 0
        SleepTimerMode.MINUTES -> (minutes.indexOf(state.selectedMinutes) + 1).coerceAtLeast(0)
        SleepTimerMode.END_OF_PROGRAM -> if (running != null) options.lastIndex else 0
    }
    ContextMenu(stringResource(R.string.sleep_timer_title), options, selected, bgAlpha = bgAlpha, onDismiss = onDismiss)
}
