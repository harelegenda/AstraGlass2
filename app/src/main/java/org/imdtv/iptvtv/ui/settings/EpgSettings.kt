package org.imdtv.iptvtv.ui.settings

import org.imdtv.iptvtv.ui.onTouchTap
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.DEFAULT_GUIDE_ORDER
import org.imdtv.iptvtv.ui.theme.LocalTheme

import android.net.Uri
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.data.epg.EpgImporter
import org.imdtv.iptvtv.data.db.ORIGIN_EPGSHARE
import org.imdtv.iptvtv.data.settings.GuideKind
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import org.imdtv.iptvtv.data.db.EpgSourceEntity
import org.imdtv.iptvtv.data.epg.OFFSET_STEPS
import org.imdtv.iptvtv.data.epg.formatOffset
import org.imdtv.iptvtv.data.settings.EPG_INTERVALS

/** A row whose value Left/Right step through [values] (OK steps forward and wraps). */
@Composable
fun <T> StepperRow(title: String, explanation: String, values: List<T>, current: T, label: (T) -> String, modifier: Modifier = Modifier,
    onChange: (T) -> Unit) {
    val i = values.indexOf(current).coerceAtLeast(0)
    var width by remember { mutableIntStateOf(0) }
    SettingRow(title, explanation, "‹ ${label(values[i])} ›", modifier.onSizeChanged { width = it.width }
        .onTouchTap { p -> values.getOrNull(i + if (p.x < width / 2) -1 else 1)?.let(onChange) } // touch: left half ‹, right half ›
        .onPreviewKeyEvent { e ->
        val step = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onPreviewKeyEvent false }
        if (e.type == KeyEventType.KeyDown) values.getOrNull(i + step)?.let(onChange)
        true
    }) { } // OK does nothing: a stray press mustn't change a setting (user, 2026-11-12)
}

/** A source's time offset, −12:00 to +12:00 in 15-minute steps; its last status is the explanation. */
@Composable
fun OffsetRow(vm: SettingsViewModel, s: EpgSourceEntity, modifier: Modifier = Modifier) =
    StepperRow(stringResource(R.string.set_a_time_offset, sourceLabel(s)), s.lastStatus ?: stringResource(R.string.set_a_not_updated_yet), OFFSET_STEPS, s.offsetMinutes, ::formatOffset, modifier) {
        vm.setOffset(s.id, it)
    }

fun sourceLabel(s: EpgSourceEntity) = s.name ?: android.net.Uri.parse(s.url).host ?: s.url

/** Errors first, so a failing source isn't hidden behind a good one. */
fun guideStatus(sources: List<EpgSourceEntity>): String? =
    sources.mapNotNull { it.lastStatus }.let { all -> all.firstOrNull { !it.startsWith("OK") } ?: all.firstOrNull() }

private fun formatOffsetSeconds(seconds: Int): String = "${if (seconds > 0) "+" else ""}$seconds s"

/** The TV guide (EPG) group (spec §5.3). */
@Composable
fun EpgGroupRows(vm: SettingsViewModel, first: Modifier, sourcesOpener: Modifier, onOpenSources: () -> Unit) {
    val s by vm.settings.collectAsState()
    val sources by vm.activeSources.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    val updating by vm.guideUpdating.collectAsState()
    SettingsSection(R.string.settings_section_updates)
    SettingRow(stringResource(R.string.set_a_update_now), if (updating) stringResource(R.string.set_a_updating_guide) else guideStatus(sources) ?: stringResource(R.string.set_a_download_guide),
        null, first, busy = updating) { vm.refreshGuide() }
    ChoiceRow(stringResource(R.string.set_a_update_every), stringResource(R.string.set_a_update_every_expl), EPG_INTERVALS, s.epgUpdateIntervalHours, { pluralStringResource(R.plurals.set_a_hours, it, it) }, default = AppSettings().epgUpdateIntervalHours) { h ->
        vm.update { it.copy(epgUpdateIntervalHours = h) }
    }
    SwitchRow(stringResource(R.string.set_a_update_on_start), stringResource(R.string.set_a_update_on_start_expl), s.epgUpdateOnStart) { on ->
        vm.update { it.copy(epgUpdateOnStart = on) }
    }
    SwitchRow(stringResource(R.string.set_a_update_on_playlist), stringResource(R.string.set_a_update_on_playlist_expl), s.epgUpdateOnPlaylistChange) { on ->
        vm.update { it.copy(epgUpdateOnPlaylistChange = on) }
    }
    SettingsSection(R.string.settings_section_retention)
    ChoiceRow(stringResource(R.string.set_a_reminder_lead), stringResource(R.string.set_a_reminder_lead_expl),
        listOf(0, 2, 5, 10), s.reminderLeadMinutes, { minutes ->
            stringResource(when (minutes) {
                2 -> R.string.set_a_reminder_lead_2
                5 -> R.string.set_a_reminder_lead_5
                10 -> R.string.set_a_reminder_lead_10
                else -> R.string.set_a_reminder_lead_0
            })
        }, default = 0) { minutes -> vm.update { it.copy(reminderLeadMinutes = minutes) } }
    StepperRow(stringResource(R.string.set_a_days_keep), stringResource(R.string.set_a_days_keep_expl), (1..14).toList(), s.epgDaysToKeep, { "$it" }) { n ->
        vm.update { it.copy(epgDaysToKeep = n) }
    }
    StepperRow(stringResource(R.string.set_a_past_days_keep), stringResource(R.string.set_a_past_days_keep_expl), (0..7).toList(), s.epgPastDays, { "$it" }) { n ->
        vm.update { it.copy(epgPastDays = n) }
    }
    SettingsSection(R.string.set_a_epg_sources)
    SettingRow(stringResource(R.string.set_a_epg_sources), stringResource(R.string.set_a_epg_sources_expl), "${sources.size} ›", sourcesOpener) { onOpenSources() }
    PriorityRows(R.string.set_a_priority_where_guides, s.guideOrder, GuideKind.entries, 3, { stringResource(it.labelRes) }, defaults = DEFAULT_GUIDE_ORDER) { vm.setGuideOrder(it) }
    SwitchRow(stringResource(R.string.set_a_borrow_guide), stringResource(R.string.set_a_borrow_guide_expl),
        s.borrowSiblingGuide) { on -> vm.setBorrowSiblingGuide(on) }
    SettingsSection(R.string.set_a_global_time_offset)
    StepperRow(
        stringResource(R.string.set_a_global_time_offset),
        stringResource(R.string.set_a_global_time_offset_expl),
        (-720..720 step 30).toList(),
        s.epgTimeOffsetMinutes,
        ::formatOffset,
    ) { minutes -> vm.updateEpgOffset { it.copy(epgTimeOffsetMinutes = minutes) } }
    StepperRow(
        stringResource(R.string.set_g_epg_offset_seconds),
        stringResource(R.string.set_g_epg_offset_seconds_expl),
        listOf(-120, -90, -60, -45, -30, -15, 0, 15, 30, 45, 60, 90, 120),
        s.epgTimeOffsetSeconds,
        ::formatOffsetSeconds,
    ) { seconds -> vm.updateEpgOffset { it.copy(epgTimeOffsetSeconds = seconds) } }
    SettingsSection(R.string.set_a_clear_guide)
    SettingRow(
        stringResource(R.string.set_a_clear_guide),
        if (confirmClear) stringResource(R.string.set_a_clear_guide_confirm) else stringResource(R.string.set_a_clear_guide_expl),
        null,
    ) { if (confirmClear) { vm.clearGuideData(); confirmClear = false } else confirmClear = true }
}

/** EPG sources: one row per playlist, each opening its sources (add, rename, time offset, remove, open-source on/off). */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun EpgSourcesPage(vm: SettingsViewModel, modifier: Modifier, first: FocusRequester, park: () -> Unit, onClose: () -> Unit) {
    val all by vm.providers.collectAsState()
    val providers = all.filterNot { it.type.mediaServer } // Plex, Jellyfin, SMB…: no live TV, so no guide
    val settings by vm.settings.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    val rows = remember { mutableMapOf<Long, FocusRequester>() }
    var refocus by remember { mutableStateOf<Long?>(null) }
    val single = providers.singleOrNull()?.id // one playlist: straight to its sources
    val shown = providers.find { it.id == (open ?: single) }
    // Swapping the rows removes the focused one, which would drop focus to the Settings root: park it first.
    BackHandler { if (open != null && single == null) { park(); refocus = open; open = null } else onClose() }
    LaunchedEffect(open) { withFrameNanos { }; runCatching { (refocus?.let(rows::get) ?: first).requestFocus() }; refocus = null }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (shown != null && single == null) stringResource(R.string.set_a_epg_sources_of, shown.name) else stringResource(R.string.set_a_epg_sources), fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = Color.White,
            modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
        if (shown == null) providers.forEachIndexed { i, p ->
            key(p.id) {
                val sources by remember(p.id) { vm.sources(p.id) }.collectAsState(emptyList())
                val r = rows.getOrPut(p.id) { FocusRequester() }
                SettingRow(p.name, stringResource(R.string.set_a_epg_sources_playlist_expl), "${sources.size} ›",
                    (if (i == 0) Modifier.focusRequester(first) else Modifier).focusRequester(r)) { park(); open = p.id }
            }
        } else key(shown.id) {
            val p = shown
            val sources by remember(p.id) { vm.sources(p.id) }.collectAsState(emptyList())
            EditRow(stringResource(R.string.set_a_add_source), stringResource(R.string.set_a_add_source_expl), null, "", Modifier.focusRequester(first), KeyboardType.Uri) { url ->
                if (Uri.parse(url).host != null) vm.addSource(p.id, url)
            }
            // #40: the same phone form as Add playlist; each address sent (several: spaces or commas between) is added as if typed.
            var phone by remember { mutableStateOf(false) }
            val qrSpot = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            LaunchedEffect(phone) { if (phone) { kotlinx.coroutines.delay(150); qrSpot.bringIntoView() } } // the address under the QR starts off screen
            SettingRow(stringResource(R.string.set_b_use_phone), stringResource(R.string.set_a_add_source_expl), null) { phone = !phone }
            if (phone) PhoneFormQr("addepg", stringResource(R.string.set_a_add_source), emptyList(), "",
                listOf(org.imdtv.iptvtv.data.support.PhoneField("url", stringResource(R.string.set_b_epg_urls))),
                onSubmit = { form ->
                    form["url"].orEmpty().split(Regex("""[\s,]+""")).filter { Uri.parse(it).host != null }.forEach { vm.addSource(p.id, it) }
                }, Modifier.fillMaxWidth().padding(top = 6.dp).bringIntoViewRequester(qrSpot),
                done = stringResource(R.string.set_a_phone_epg_done))
            sources.forEach { s ->
                key(s.id) {
                    var confirmRemove by remember { mutableStateOf(false) }
                    OffsetRow(vm, s, Modifier.padding(top = 12.dp))
                    // Open-source (epgshare01) sources follow the shown countries; the app adds and removes them, the user can turn one off.
                    if (s.origin == ORIGIN_EPGSHARE) {
                        SwitchRow(stringResource(R.string.set_a_use_source, sourceLabel(s)), stringResource(R.string.set_a_use_source_expl), s.url !in settings.guidesOff) { on -> vm.setGuideOn(s.url, on) }
                    } else {
                        EditRow(stringResource(R.string.set_a_rename), stringResource(R.string.set_a_rename_expl, sourceLabel(s)), null, s.name.orEmpty()) { vm.renameSource(s.id, it) }
                        SettingRow(stringResource(R.string.set_a_remove_source), if (confirmRemove) stringResource(R.string.set_a_remove_source_confirm) else EpgImporter.logUrl(s.url), null) {
                            if (confirmRemove) { runCatching { first.requestFocus() }; vm.removeSource(p.id, s.id) } else confirmRemove = true
                        }
                    }
                }
            }
        }
    }
}
