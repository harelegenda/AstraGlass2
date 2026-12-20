package org.imdtv.iptvtv.ui.settings

import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.imdtv.iptvtv.ui.use24Hour

@Composable
fun updatedLabel(lastSync: Long?): String {
    val date = Date(lastSync ?: return stringResource(R.string.set_a_not_updated_yet))
    val then = Calendar.getInstance().apply { time = date }
    val today = Calendar.getInstance()
    val sameDay = then.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
        then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
    val pattern = when {
        sameDay && use24Hour -> "HH:mm"
        sameDay -> "h.mma"
        use24Hour -> "d MMM, HH:mm"
        else -> "d MMM, h.mma"
    }
    val locale = if (sameDay) Locale.UK else org.imdtv.iptvtv.ui.namesLocale
    val formatted = SimpleDateFormat(pattern, locale).format(date).lowercase(Locale.UK)
    return stringResource(R.string.set_a_updated_at, formatted)
}

private fun ProviderEntity.typeLabel() = when (type) { ProviderType.XTREAM -> "Xtream"; ProviderType.M3U -> "M3U"; ProviderType.STALKER -> "Stalker"; ProviderType.PLEX -> "Plex"; ProviderType.JELLYFIN -> "Jellyfin"; ProviderType.STREMIO -> "Stremio"; ProviderType.EMBY -> "Emby"; ProviderType.SMB -> "SMB" }

/** The Playlists group: Add playlist, then one row per playlist opening its page. */
@Composable
fun PlaylistGroupRows(vm: SettingsViewModel, first: Modifier, openers: MutableMap<Long, FocusRequester>, onAdd: () -> Unit, onOpen: (Long) -> Unit) {
    val providers by vm.providers.collectAsState()
    val activeId by vm.providerId.collectAsState()
    org.imdtv.iptvtv.ui.DeviceSetupCard(vm.remotePlaylists, vm.sync, vm::fetchRemotePlaylist, first)
    SettingRow(stringResource(R.string.set_a_add_playlist), stringResource(R.string.set_a_add_playlist_expl), null, onClick = onAdd)
    PlaylistUpdateRow(vm)
    providers.forEach { p ->
        SettingRow(p.name, stringResource(if (p.id == activeId) R.string.set_a_playlist_row_in_use else R.string.set_a_playlist_row, p.typeLabel(), updatedLabel(p.lastSync)), "›",
            Modifier.focusRequester(openers.getOrPut(p.id) { FocusRequester() })) { onOpen(p.id) }
    }
}

/** Settings › Playlists and Media servers: one interval for every playlist (CatalogueSyncWorker). */
@Composable
fun PlaylistUpdateRow(vm: SettingsViewModel) {
    val s by vm.settings.collectAsState()
    ChoiceRow(stringResource(R.string.set_a_update_playlists_every), stringResource(R.string.set_a_update_playlists_every_expl), org.imdtv.iptvtv.data.settings.EPG_INTERVALS,
        s.playlistUpdateHours, { androidx.compose.ui.res.pluralStringResource(R.plurals.set_a_hours, it, it) }, default = org.imdtv.iptvtv.data.settings.AppSettings().playlistUpdateHours) { h ->
        vm.update { it.copy(playlistUpdateHours = h) }
    }
}

/** One playlist: edit, use, update, delete (its EPG sources are under TV guide › EPG sources). Back closes it. */
@Composable
fun PlaylistPage(
    vm: SettingsViewModel, id: Long, modifier: Modifier, first: FocusRequester,
    onEdit: (Long) -> Unit, onDelete: (Long) -> Unit, onUse: (Long) -> Unit, onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val providers by vm.providers.collectAsState()
    // Shown as last seen once deleted, until it closes: the focused row vanishing threw focus to the group list.
    val seen = providers.firstOrNull { it.id == id }
    val last = remember { arrayOfNulls<ProviderEntity>(1) }
    val p = seen?.also { last[0] = it } ?: last[0]
    LaunchedEffect(seen == null) { if (seen == null && last[0] != null) onClose() } // deleted
    val deleting = id in vm.deletingPlaylists.collectAsState().value
    val update by vm.playlistUpdate.collectAsState()
    val xtreamAccounts by vm.xtreamAccounts.collectAsState()
    val activeId by vm.providerId.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(id) { withFrameNanos { }; runCatching { first.requestFocus() } }
    LaunchedEffect(id, p?.type) {
        if (p?.type == ProviderType.XTREAM) vm.refreshXtreamAccount(id)
    }
    if (p == null) return
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(p.name, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = Color.White, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
        val plex = p.type.mediaServer // Plex, Jellyfin: no form to edit (signed in under Media servers), no live
        if (!plex) SettingRow(stringResource(R.string.set_a_edit), stringResource(R.string.set_a_edit_expl), null, Modifier.focusRequester(first)) { onEdit(id) }
        // Media servers: edited here, not deleted and added again (user, 26 Nov). Plex/Jellyfin/Emby/Stremio sign-ins stay as they are.
        if (plex) {
            EditRow(stringResource(R.string.set_a_name_hint), "", p.name, p.name, Modifier.focusRequester(first)) { n -> if (n.isNotBlank()) vm.editServer(id, false) { it.copy(name = n.trim()) } }
            if (p.type != org.imdtv.iptvtv.data.db.ProviderType.STREMIO)
                EditRow(stringResource(R.string.set_b_jf_address_row), "", p.url, p.url, keyboard = androidx.compose.ui.text.input.KeyboardType.Uri) { u ->
                    if (u.isNotBlank()) vm.editServer(id, true) { it.copy(url = u.trim()) }
                }
            if (p.type == org.imdtv.iptvtv.data.db.ProviderType.SMB) {
                EditRow(stringResource(R.string.set_b_username), "", p.username.orEmpty().ifEmpty { null }, p.username.orEmpty()) { u -> vm.editServer(id, true) { it.copy(username = u.trim()) } }
                EditRow(stringResource(R.string.set_b_password), "", if (p.password.isNullOrEmpty()) null else "••••", "", secret = true) { pw -> vm.editServer(id, true) { it.copy(password = pw) } }
            }
        }
        // Off leaves it out of the categories list's other playlists. The one in use hands over to another switched-on
        // playlist first; when it's the only one, it stays on.
        SwitchRow(stringResource(R.string.set_a_use_playlist), stringResource(when { !p.enabled -> R.string.set_a_use_playlist_off; activeId == id -> R.string.set_a_use_playlist_on; else -> R.string.set_a_use_playlist_listed }),
            p.enabled) { on ->
            if (on || activeId != id) vm.setEnabled(id, on)
            else providers.filter { it.id != id && it.enabled }.minByOrNull { it.type.mediaServer }?.let { vm.setEnabled(id, false); onUse(it.id) }
        }
        if (!plex) StepperRow(stringResource(R.string.set_a_catchup_offset), stringResource(R.string.set_a_catchup_offset_expl),
            org.imdtv.iptvtv.data.epg.OFFSET_STEPS, p.catchUpOffsetMinutes, { org.imdtv.iptvtv.data.epg.formatOffset(it) }) { vm.setCatchUpOffset(id, it) }
        SettingRow(stringResource(R.string.set_a_update_playlist), update[id] ?: updatedLabel(p.lastSync), null) { vm.updatePlaylist(id) }
        if (p.type == ProviderType.XTREAM) {
            XtreamAccountInfoSection(xtreamAccounts[id] ?: XtreamAccountState(loading = true))
        }
        listOf(org.imdtv.iptvtv.data.model.Kind.LIVE to R.string.set_a_kind_live, org.imdtv.iptvtv.data.model.Kind.MOVIE to R.string.set_a_kind_movies, org.imdtv.iptvtv.data.model.Kind.SERIES to R.string.set_a_kind_series).filter { !plex || it.first != org.imdtv.iptvtv.data.model.Kind.LIVE }.forEach { (kind, labelRes) ->
            val on = p.loads(kind)
            val label = stringResource(labelRes)
            // Greyed out and shown off while the playlist is switched off; the saved switches come back with it.
            SwitchRow(label, if (on) stringResource(R.string.set_a_load_from_playlist, label) else stringResource(R.string.set_a_not_loaded_from_playlist), on && p.enabled,
                enabled = p.enabled) { vm.setLoads(p, kind, it) }
        }
        SettingRow(
            stringResource(R.string.set_a_delete_playlist),
            when { deleting -> stringResource(R.string.set_a_deleting); confirmDelete -> stringResource(R.string.set_a_delete_playlist_confirm, p.name)
                else -> stringResource(R.string.set_a_delete_playlist_expl) },
            null, busy = deleting,
        ) { if (deleting) Unit else if (confirmDelete) onDelete(id) else confirmDelete = true }

    }
}

@Composable
private fun XtreamAccountInfoSection(state: XtreamAccountState) {
    val colors = LocalTheme.current.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.cell).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SettingsSection(R.string.set_a_xtream_account)
        when {
            state.loading -> Text(stringResource(R.string.set_a_xtream_account_loading), fontSize = 13.sp, color = colors.muted)
            state.unavailable || state.info == null ->
                Text(stringResource(R.string.set_a_xtream_account_unavailable), fontSize = 13.sp, color = colors.muted)
            else -> {
                val info = state.info
                val status = when {
                    info.status.equals("Active", ignoreCase = true) -> R.string.set_a_xtream_status_active
                    info.status.equals("Expired", ignoreCase = true) -> R.string.set_a_xtream_status_expired
                    else -> R.string.set_a_xtream_status_unknown
                }
                XtreamAccountRow(stringResource(R.string.set_a_xtream_status), stringResource(status), colors.text, colors.muted)
                val expiry = info.expDate?.trim()
                val expiryValue = when {
                    expiry.isNullOrEmpty() || expiry == "0" -> stringResource(R.string.set_a_xtream_expiry_unlimited)
                    else -> expiry.toLongOrNull()?.takeIf { it <= Long.MAX_VALUE / 1000 && it >= Long.MIN_VALUE / 1000 }
                        ?.let { seconds -> SimpleDateFormat.getDateInstance(SimpleDateFormat.MEDIUM, Locale.getDefault()).format(Date(seconds * 1000)) }
                        ?: stringResource(R.string.set_a_none)
                }
                XtreamAccountRow(stringResource(R.string.set_a_xtream_expiry), expiryValue, colors.text, colors.muted)
                val connections = stringResource(
                    R.string.set_a_xtream_connections,
                    info.activeCons?.toString() ?: stringResource(R.string.set_a_none),
                    info.maxConnections?.toString() ?: stringResource(R.string.set_a_none),
                )
                XtreamAccountRow(stringResource(R.string.set_a_xtream_connections_label), connections, colors.text, colors.muted)
            }
        }
    }
}

@Composable
private fun XtreamAccountRow(label: String, value: String, text: androidx.compose.ui.graphics.Color, muted: androidx.compose.ui.graphics.Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, fontSize = 13.sp, color = muted, modifier = Modifier.weight(1f))
        Text(value, fontSize = 14.sp, color = text)
    }
}
