package org.imdtv.iptvtv.ui.settings

import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.data.settings.ThemeColour
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.guideRowChoices
import org.imdtv.iptvtv.data.settings.HeaderSize
import org.imdtv.iptvtv.data.settings.PlayerClock
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.settings.TitleSize

private fun supportsColourAndMode(id: ThemeId) =
    id == ThemeId.ASTRA_AUTUMN || id == ThemeId.ASTRA_SAGE || id == ThemeId.ASTRA_OBSIDIAN || id == ThemeId.ASTRA_CINEMA || id == ThemeId.CELESTIAL_GLASS || id == ThemeId.LIQUID_GLASS

private fun AppSettings.glass() = theme == ThemeId.CELESTIAL_GLASS || theme == ThemeId.LIQUID_GLASS

/** Appearance › App: theme, its colour and mode, Date and time ›, Reset appearance. */
@Composable
fun AppearanceAppRows(vm: SettingsViewModel, first: FocusRequester, openers: Map<ChannelPage, FocusRequester>, onOpen: (ChannelPage) -> Unit) {
    val s by vm.settings.collectAsState()
    // Each theme keeps its own colour, mode, rows, header and fade (withTheme).
    ChoiceRow(stringResource(R.string.set_a_theme), stringResource(R.string.set_a_theme_expl), org.imdtv.iptvtv.data.settings.APPEARANCE_THEMES, s.theme, { stringResource(it.labelRes) }, Modifier.focusRequester(first), default = AppSettings().theme, onPick = { t -> vm.update { it.withTheme(t) } })
    // Cinema, Autumn, Sage and the glass themes support background colour and mode.
    if (supportsColourAndMode(s.theme)) {
        ChoiceRow(stringResource(R.string.set_a_theme_colour), stringResource(R.string.set_a_theme_colour_expl, stringResource(s.theme.labelRes)), ThemeColour.entries, s.themeColour, { stringResource(it.labelRes) }, default = AppSettings().themeColour) { c -> vm.update { it.copy(themeColour = c) } }
        // Obsidian has a fixed OLED palette in both modes.
        if (s.theme != ThemeId.ASTRA_OBSIDIAN) ChoiceRow(stringResource(R.string.set_a_theme_mode), stringResource(if (s.theme == ThemeId.ASTRA_AUTUMN) R.string.set_a_autumn_mode_expl else R.string.set_a_theme_mode_expl), listOf(false, true), s.themeDark, { if (it) stringResource(R.string.set_a_mode_dark) else stringResource(R.string.set_a_mode_light) }, default = AppSettings().themeDark, onPick = { d -> vm.update { it.copy(themeDark = d) } })
    }
    // Not an AppSettings value: Android (13+) or AppLanguage keeps it, and the screen restarts in the new language.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val activity = remember(ctx) { generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().first() }
    ChoiceRow(stringResource(R.string.set_b_language), stringResource(R.string.set_b_language_expl), listOf("") + org.imdtv.iptvtv.ui.AppLanguage.TAGS,
        remember(activity) { org.imdtv.iptvtv.ui.AppLanguage.get(activity).substringBefore('-').substringBefore(',') },
        { if (it.isEmpty()) stringResource(R.string.set_b_system_default) else org.imdtv.iptvtv.ui.AppLanguage.nativeName(it) }, default = "") { tag ->
        org.imdtv.iptvtv.ui.AppLanguage.set(activity, tag)
    }
    SwitchRow(stringResource(R.string.set_a_marquee), stringResource(R.string.set_a_marquee_expl), s.marqueeEnabled) { on -> vm.update { it.copy(marqueeEnabled = on) } }
    val dt = ChannelPage.DATE_TIME
    SettingRow(stringResource(dt.titleRes), stringResource(dt.explanationRes), "›", Modifier.focusRequester(openers.getValue(dt))) { onOpen(dt) }
    var confirmReset by remember { mutableStateOf(false) }
    val resetNotice = stringResource(R.string.set_b_appearance_reset)
    SettingRow(stringResource(R.string.set_a_reset_appearance), if (confirmReset) stringResource(R.string.set_a_reset_appearance_confirm) else stringResource(R.string.set_a_reset_appearance_expl), null) {
        if (confirmReset) { vm.update { it.resetAppearance() }; confirmReset = false; vm.notice.value = resetNotice } else confirmReset = true
    }
}

/** Appearance › Live TV: guide rows, header size, preview fade (glass themes), multi-line names, title size. */
@Composable
fun AppearanceLiveRows(vm: SettingsViewModel, first: FocusRequester) {
    val s by vm.settings.collectAsState()
    val f = Modifier.focusRequester(first)
    // More rows than fit on screen since Wide channel names and Overlay buttons: the page scrolls (as the logo page does).
    androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
    if (s.glass() || (s.theme == ThemeId.ASTRA_CINEMA || s.theme == ThemeId.ASTRA_AUTUMN || s.theme == ThemeId.ASTRA_SAGE || s.theme == ThemeId.ASTRA_OBSIDIAN)) {
        val rowChoices = guideRowChoices(s.headerSize, s.theme == ThemeId.LIQUID_GLASS)
        ChoiceRow(stringResource(R.string.set_a_guide_rows), stringResource(R.string.set_a_guide_rows_expl), rowChoices, s.guideRows, { "$it" }, f, default = rowChoices.first()) { n -> vm.update { it.copy(guideRows = n) } }
        ChoiceRow(stringResource(R.string.set_a_header_size), stringResource(R.string.set_a_header_size_expl), HeaderSize.entries, s.headerSize, { stringResource(it.labelRes) }, default = AppSettings().headerSize) { h -> vm.update { it.withHeader(h) } }
        if (s.theme == ThemeId.CELESTIAL_GLASS || (s.theme == ThemeId.ASTRA_CINEMA || s.theme == ThemeId.ASTRA_AUTUMN || s.theme == ThemeId.ASTRA_SAGE || s.theme == ThemeId.ASTRA_OBSIDIAN)) {
            SwitchRow(stringResource(R.string.set_a_preview_fade), stringResource(R.string.set_a_preview_fade_expl), s.previewFade) { on -> vm.update { it.copy(previewFade = on) } }
        }
    }
    SwitchRow(stringResource(R.string.set_a_multi_line), stringResource(R.string.set_a_multi_line_expl), s.multiLineGuide, if (s.glass() || (s.theme == ThemeId.ASTRA_CINEMA || s.theme == ThemeId.ASTRA_AUTUMN || s.theme == ThemeId.ASTRA_SAGE || s.theme == ThemeId.ASTRA_OBSIDIAN)) Modifier else f) { on -> vm.update { it.copy(multiLineGuide = on) } }
    SwitchRow(stringResource(R.string.set_a_wide_names), stringResource(R.string.set_a_wide_names_expl), s.wideGuideNames) { on -> vm.update { it.copy(wideGuideNames = on) } }
    ChoiceRow(stringResource(R.string.set_a_title_size), stringResource(R.string.set_a_title_size_live_expl), TitleSize.entries, s.titleSize, { stringResource(it.labelRes) }, default = AppSettings().titleSize, onPick = { v -> vm.update { it.copy(titleSize = v) } })
    ChoiceRow(stringResource(R.string.set_a_epg_text_size), stringResource(R.string.set_a_epg_text_size_expl), org.imdtv.iptvtv.data.settings.EpgTextSize.entries, s.epgTextSize, { stringResource(it.labelRes) }, default = AppSettings().epgTextSize, onPick = { v -> vm.update { it.copy(epgTextSize = v) } })
    }
}

/** Appearance › Movies & Series: rows and its own title size. */
@Composable
fun AppearanceVodRows(vm: SettingsViewModel, first: FocusRequester) {
    val s by vm.settings.collectAsState()
    ChoiceRow(stringResource(R.string.set_a_vod_preview), stringResource(R.string.set_a_vod_preview_expl),
        org.imdtv.iptvtv.data.settings.VodPreviewMode.entries, s.vodPreviewMode,
        { stringResource(when (it) {
            org.imdtv.iptvtv.data.settings.VodPreviewMode.OFF -> R.string.set_a_vod_preview_off
            org.imdtv.iptvtv.data.settings.VodPreviewMode.MUTED -> R.string.set_a_vod_preview_muted
            org.imdtv.iptvtv.data.settings.VodPreviewMode.SOUND -> R.string.set_a_vod_preview_sound
        }) }, Modifier.focusRequester(first), default = org.imdtv.iptvtv.data.settings.VodPreviewMode.OFF,
        onPick = { mode -> vm.update { it.copy(vodPreviewMode = mode) } })
    ChoiceRow(stringResource(R.string.set_a_vod_rows), stringResource(R.string.set_a_vod_rows_expl), listOf(false, true), s.vodTwoRows, { if (it) stringResource(R.string.set_a_vod_rows_2) else stringResource(R.string.set_a_vod_rows_1) }, default = AppSettings().vodTwoRows, onPick = { v -> vm.update { it.copy(vodTwoRows = v) } })
    ChoiceRow(stringResource(R.string.set_a_title_size), stringResource(R.string.set_a_title_size_vod_expl), TitleSize.entries, s.vodTitleSize, { stringResource(it.labelRes) }, default = AppSettings().vodTitleSize, onPick = { v -> vm.update { it.copy(vodTitleSize = v) } })
}

/** Appearance › Date and time. */
@Composable
fun DateTimeRows(vm: SettingsViewModel, first: FocusRequester) {
    val s by vm.settings.collectAsState()
    SwitchRow(stringResource(R.string.set_a_clock), stringResource(R.string.set_a_clock_expl), s.showDateTime, Modifier.focusRequester(first)) { on -> vm.update { it.copy(showDateTime = on) } }
    SwitchRow(stringResource(R.string.set_a_date), stringResource(R.string.set_a_date_expl), s.showDate) { on -> vm.update { it.copy(showDate = on) } }
    SwitchRow(stringResource(R.string.set_a_clock_24h), stringResource(R.string.set_a_clock_24h_expl), s.clock24h) { on -> vm.update { it.copy(clock24h = on) } }
    ChoiceRow(stringResource(R.string.set_a_player_clock), stringResource(R.string.set_a_player_clock_expl), PlayerClock.entries, s.playerClock, { stringResource(it.labelRes) }, default = AppSettings().playerClock) { c ->
        vm.update { it.copy(playerClock = c) }
    }
}
