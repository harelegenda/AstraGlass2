package org.imdtv.iptvtv.ui.settings

import org.imdtv.iptvtv.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.backup.Backup
import org.imdtv.iptvtv.data.settings.themeIdOf
import org.imdtv.iptvtv.ui.MenuFrame
import org.imdtv.iptvtv.ui.MenuItem
import org.imdtv.iptvtv.ui.theme.LocalTheme

/**
 * Back up now; Restore → backups found → summary → a login per Xtream playlist (Skip leaves it out) → progress → result.
 * "Back up now" and "Restore" stay put while the list/form below them changes, so focus always has a row to return to.
 */
@Composable
fun BackupRows(vm: SettingsViewModel, first: Modifier, onOpenMediaServers: () -> Unit) {
    val status by vm.backupStatus.collectAsState()
    val files by vm.backupFiles.collectAsState()
    val pending by vm.pendingRestore.collectAsState()
    val running by vm.restoreRunning.collectAsState()
    var listing by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf<BrowseMode?>(null) }
    var driveLoginOpen by remember { mutableStateOf(false) }
    val settings by vm.settings.collectAsState()
    val folderRow = remember { FocusRequester() }
    // Rows below come and go; focus parks on "Backup folder" (always there) first, or it falls to the group list.
    fun park() = runCatching { folderRow.requestFocus() }
    val driveRow = remember { FocusRequester() }
    val restoreRow = remember { FocusRequester() }
    fun backToRestore() = runCatching { restoreRow.requestFocus() }
    var refocusRestore by remember { mutableStateOf(false) }
    LaunchedEffect(refocusRestore) { if (refocusRestore) { withFrameNanos { }; backToRestore(); refocusRestore = false } }

    val busy by vm.backupBusy.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    var target by remember { mutableStateOf(vm.backupTarget) }
    if (!busy && !running) {
        SwitchRow(stringResource(R.string.set_b_backup_media_servers),
            stringResource(R.string.set_b_backup_media_servers_expl), settings.backupMediaServers) { enabled ->
            vm.update { it.copy(backupMediaServers = enabled) }
        }
        ChoiceRow(stringResource(R.string.backup_storage), stringResource(R.string.backup_storage_hint), listOf("internal", "usb", "smb"), target,
            { stringResource(when(it) { "usb" -> R.string.backup_usb; "smb" -> R.string.backup_smb; "drive" -> R.string.backup_drive; else -> R.string.backup_device }) }) { next ->
            val drives = org.imdtv.iptvtv.data.backup.backupUsbDirs(context)
            if (next == "usb" && drives.isEmpty()) vm.notice(context.getString(R.string.backup_no_usb))
            else { target = next; vm.backupTarget = next; listing = false; vm.cancelRestore()
                if (next == "usb" && vm.backupUsbPath == null) vm.backupUsbPath = drives.first().path }
        }
        ChoiceRow(stringResource(R.string.w3_destination), "", org.imdtv.iptvtv.data.settings.BackupDestination.entries, settings.backupDestination,
            { stringResource(when (it) {
                org.imdtv.iptvtv.data.settings.BackupDestination.LOCAL -> R.string.w3_local
                org.imdtv.iptvtv.data.settings.BackupDestination.DRIVE -> R.string.backup_drive
                org.imdtv.iptvtv.data.settings.BackupDestination.BOTH -> R.string.w3_both
            }) }) { destination -> vm.update { it.copy(backupDestination = destination) } }
        run {
            val connected by vm.driveConnected.collectAsState()
            SettingRow(stringResource(R.string.backup_drive_status),
                stringResource(if (connected) R.string.backup_drive_connected else R.string.backup_drive_not_connected), null) {}
            if (!vm.driveClientConfigured) {
                Text(stringResource(R.string.backup_drive_client_id_missing), fontSize = 13.sp,
                    color = LocalTheme.current.colors.muted, modifier = Modifier.padding(bottom = 6.dp))
            }
            SettingRow(stringResource(if (connected) R.string.backup_drive_disconnect else R.string.backup_drive_connect),
                stringResource(R.string.backup_drive_connect_expl), null,
                Modifier.focusRequester(driveRow), enabled = connected || vm.driveClientConfigured) {
                if (connected) vm.disconnectDrive() else driveLoginOpen = true
            }
            if (driveLoginOpen) DriveLoginDialog(vm) { driveLoginOpen = false; runCatching { driveRow.requestFocus() } }
        }
        if (target == "usb") org.imdtv.iptvtv.data.backup.backupUsbDirs(context).forEach { drive ->
            SettingRow(drive.path, if (vm.backupUsbPath == drive.path) "OK" else "", null) { vm.backupUsbPath = drive.path; listing = false }
        }
        if (target == "smb") SmbFolderPicker(org.imdtv.iptvtv.recording.SmbSettings(settings.smbServer, settings.smbShare, settings.smbBackupFolder, settings.smbUser, settings.smbPassword), stringResource(R.string.backup_smb_setup)) { vm.setSmbBackupFolder(it); listing = false }
    }
    if (busy) Text(stringResource(R.string.backup_loading))
    status?.let { Text(it, fontSize = 15.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(bottom = 8.dp)) }
    val needsConnection by vm.mediaServersNeedConnection.collectAsState()
    if (needsConnection > 0 && !running) SettingRow(stringResource(R.string.set_b_media_servers_connect),
        stringResource(R.string.set_b_media_servers_connect_expl, needsConnection), "›", onClick = onOpenMediaServers)
    SettingRow(stringResource(R.string.set_b_backup_now), stringResource(R.string.set_b_backup_now_expl), null, first) { if (!busy && !running) vm.backUpNow() }
    SettingRow(stringResource(R.string.backup_change_folder), stringResource(R.string.backup_storage_hint), null,
        Modifier.focusRequester(folderRow)) { if (!busy && !running) { listing = false; browsing = BrowseMode.RESTORE } }
    browsing?.let { mode ->
        FolderBrowser(mode, park = ::park, onClose = { park(); browsing = null; if (mode == BrowseMode.RESTORE) refocusRestore = true },
            onFolder = { vm.setBackupFolder(it) }, onFile = { vm.openBackup(it); listing = false })
        return
    }
    SettingRow(stringResource(R.string.set_b_restore), stringResource(R.string.set_b_restore_expl), if (listing || pending != null) "▾" else "›",
        Modifier.focusRequester(restoreRow), busy = running) {
        if (running || busy) return@SettingRow
        vm.cancelRestore(); listing = !listing; if (listing) vm.refreshBackups()
    }
    val b = pending
    when {
        busy -> Unit
        running -> Unit
        b != null -> RestoreForm(b, vm, park = { backToRestore() }) { backToRestore(); vm.cancelRestore() }
        listing -> {
            files.forEach { f -> SettingRow(f.name, f.volume, null) { backToRestore(); listing = false; vm.openBackup(f) } }
            SettingRow(stringResource(R.string.backup_retry), "", null) { vm.refreshBackups() }
            SettingRow(stringResource(R.string.set_b_cancel), "", null) { backToRestore(); listing = false }
            if (files.isEmpty() && status == null) Text(stringResource(R.string.set_b_no_backups), fontSize = 14.sp, color = LocalTheme.current.colors.muted)
            SettingRow(stringResource(R.string.set_b_browse_backup), stringResource(R.string.set_b_browse_backup_expl), "›") { park(); browsing = BrowseMode.RESTORE }
        }
    }
}

@Composable
internal fun DriveLoginDialog(vm: SettingsViewModel, onClose: () -> Unit) {
    val colors = LocalTheme.current.colors
    var deviceCode by remember { mutableStateOf<org.imdtv.iptvtv.data.backup.DriveDeviceCode?>(null) }
    var qr by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            val code = vm.requestDriveDeviceCode()
            deviceCode = code
            qr = withContext(Dispatchers.Default) { qrImage(code.verificationUrl) }
            vm.pollDriveDeviceCode(code)
            onClose()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    MenuFrame(stringResource(R.string.backup_drive_login_title), onDismiss = onClose) { first ->
        val image = qr
        if (image != null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                Image(image, contentDescription = stringResource(R.string.backup_drive),
                    filterQuality = FilterQuality.None,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White).padding(12.dp).size(200.dp))
            }
        }
        Text(stringResource(R.string.backup_drive_open_device), fontSize = 16.sp, color = colors.text,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        deviceCode?.let {
            Text(it.verificationUrl, color = colors.text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.backup_drive_user_code, it.userCode), fontSize = 30.sp,
                fontWeight = FontWeight.Bold, color = colors.text, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }
        Text(stringResource(if (failed) R.string.backup_drive_login_error else R.string.backup_drive_waiting),
            fontSize = 14.sp, color = if (failed) colors.accent else colors.muted,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        MenuItem(stringResource(R.string.set_b_cancel), Modifier.focusRequester(first), onClick = onClose)
    }
}

/** Settings › Backup & sync › Backup & restore. */
@Composable
fun BackupPage(vm: SettingsViewModel, modifier: Modifier, first: FocusRequester, onClose: () -> Unit, onOpenMediaServers: () -> Unit) {
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.set_b_backup_restore_title), fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = Color.White, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
        BackupRows(vm, Modifier.focusRequester(first), onOpenMediaServers)
    }
}

@Composable
private fun RestoreForm(b: Backup, vm: SettingsViewModel, park: () -> Unit, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    val asks = remember(b) { b.playlists.indices.filter { needsLogin(b.playlists[it]) && !vm.hasSavedLogin(b.playlists[it]) } }
    var step by remember(b) { mutableStateOf(0) }
    val logins = remember(b) { mutableStateMapOf<Int, Pair<String, String>>() }
    val firstRow = remember { FocusRequester() }
    LaunchedEffect(step) { withFrameNanos { }; runCatching { firstRow.requestFocus() } }

    val names = b.playlists.joinToString { it.name }.ifEmpty { stringResource(R.string.set_b_none) }
    Text(stringResource(R.string.set_b_this_backup, b.playlists.size, names, stringResource(themeIdOf(b.settings.theme).labelRes)),
        fontSize = 14.sp, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(top = 8.dp))
    if (step < asks.size) {
        val i = asks[step]
        val p = b.playlists[i]
        var user by remember(step) { mutableStateOf("") }
        var pass by remember(step) { mutableStateOf("") }
        // Stalker: the MAC in the username slot, the optional serial in the password slot (as the playlist form saves them).
        val portal = p.type == org.imdtv.iptvtv.data.db.ProviderType.STALKER.name
        val ready = if (portal) org.imdtv.iptvtv.data.source.isValidMac(user) else user.isNotBlank() && pass.isNotBlank()
        Text(stringResource(R.string.set_b_login_for, p.name), fontSize = 16.sp, color = Color.White, modifier = Modifier.padding(top = 8.dp))
        // The password keyboard has the number row many providers' logins need (as the playlist form).
        EditRow(if (portal) stringResource(R.string.set_b_mac) else stringResource(R.string.set_b_username), if (portal) stringResource(R.string.set_b_mac_example) else stringResource(R.string.set_b_as_given),
            user.ifEmpty { stringResource(R.string.set_b_not_set) }, user, Modifier.focusRequester(firstRow),
            keyboard = androidx.compose.ui.text.input.KeyboardType.Password, phoneQrPath = "restoreuser") { user = it }
        EditRow(if (portal) stringResource(R.string.set_b_serial_optional) else stringResource(R.string.set_b_password), stringResource(R.string.set_b_as_given), if (pass.isEmpty()) stringResource(R.string.set_b_not_set) else "••••••", pass,
            keyboard = androidx.compose.ui.text.input.KeyboardType.Password, secret = true, phoneQrPath = "restorepassword") { pass = it }
        SettingRow(if (step == asks.size - 1) stringResource(R.string.set_b_next_review) else stringResource(R.string.set_b_next_playlist),
            if (!ready) (if (portal) stringResource(R.string.set_b_enter_mac) else stringResource(R.string.set_b_enter_user_pass)) else stringResource(R.string.set_b_use_login, p.name), null) {
            // The last step swaps these rows out: park focus first, or it falls to the group list (and switches group).
            if (ready) { logins[i] = user.trim() to pass; if (step == asks.size - 1) park(); step++ }
        }
        SettingRow(stringResource(R.string.set_b_skip), stringResource(R.string.set_b_leave_out, p.name), null) { logins.remove(i); if (step == asks.size - 1) park(); step++ }
    } else {
        val left = asks.filter { it !in logins }.map { b.playlists[it].name }
        SettingRow(stringResource(R.string.set_b_restore_now), if (left.isEmpty()) stringResource(R.string.set_b_restore_now_expl)
            else stringResource(R.string.set_b_leaving_out, left.joinToString()), null, Modifier.focusRequester(firstRow)) { park(); vm.restore(b, logins.toMap()) }
        SettingRow(stringResource(R.string.set_b_cancel), stringResource(R.string.set_b_change_nothing), null) { onCancel() }
    }
}

enum class BrowseMode { SAVE, RESTORE }

/**
 * In-app folder browser (Google TV has no system folder picker): drives first, then folders. SAVE picks a folder for
 * backups; RESTORE picks a .json file. Needs all files access; without it, says so and offers the grant screen.
 */
@Composable
private fun FolderBrowser(mode: BrowseMode, park: () -> Unit, onClose: () -> Unit, onFolder: (String?) -> Unit, onFile: (org.imdtv.iptvtv.data.files.SharedFile) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var access by remember { mutableStateOf((org.imdtv.iptvtv.data.files.hasAllFilesAccess() || (android.os.Build.VERSION.SDK_INT < 30 && context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED))) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { access = (org.imdtv.iptvtv.data.files.hasAllFilesAccess() || (android.os.Build.VERSION.SDK_INT < 30 && context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED)); onPauseOrDispose { } }
    val askRead = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { access = it }
    var dir by remember { mutableStateOf<java.io.File?>(null) } // null = the list of drives
    val roots = remember { org.imdtv.iptvtv.data.files.storageRoots(context) }
    val top = remember { FocusRequester() }
    LaunchedEffect(dir, access) { withFrameNanos { }; runCatching { top.requestFocus() } }
    // Every row is replaced on a folder change: park focus first (see BackupRows), then the new top row takes it.
    fun go(to: java.io.File?) { park(); dir = to }
    fun up() { val d = dir ?: return onClose(); go(if (roots.any { it.first == d }) null else d.parentFile) }
    BackHandler { up() }

    Text(if (mode == BrowseMode.SAVE) stringResource(R.string.set_b_choose_folder) else stringResource(R.string.set_b_choose_file), fontSize = 15.sp, color = Color.White,
        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    if (!access) {
        val grant = remember { org.imdtv.iptvtv.data.files.allFilesAccessIntent(context) }
        if (android.os.Build.VERSION.SDK_INT < 30) SettingRow(stringResource(R.string.set_b_allow_files), "", null, Modifier.focusRequester(top)) { askRead.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE) }
        else if (grant != null) SettingRow(stringResource(R.string.set_b_allow_files), stringResource(R.string.set_b_allow_files_expl), "›",
            Modifier.focusRequester(top)) { context.startActivity(grant) }
        else Text(stringResource(R.string.set_b_no_all_files), fontSize = 14.sp,
            color = LocalTheme.current.colors.muted)
        SettingRow(stringResource(R.string.set_b_cancel), "", null, if (grant == null) Modifier.focusRequester(top) else Modifier) { onClose() }
        return
    }
    val d = dir
    if (d == null) {
        roots.forEachIndexed { i, (root, label) ->
            SettingRow(label, root.path, "›", if (i == 0) Modifier.focusRequester(top) else Modifier) { go(root) }
        }
        if (mode == BrowseMode.SAVE) SettingRow(stringResource(R.string.set_b_use_downloads), stringResource(R.string.set_b_use_downloads_expl), null) { onFolder(null); onClose() }
        SettingRow(stringResource(R.string.set_b_cancel), "", null) { onClose() }
        return
    }
    var folders by remember(d) { mutableStateOf<List<java.io.File>>(emptyList()) }
    var files by remember(d) { mutableStateOf<List<org.imdtv.iptvtv.data.files.SharedFile>>(emptyList()) }
    var failure by remember(d) { mutableStateOf<String?>(null) }
    var loading by remember(d) { mutableStateOf(true) }
    var revision by remember { mutableStateOf(0) }
    LaunchedEffect(d, revision) {
        loading = true
        try {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val entries = d.listFiles() ?: throw java.io.IOException(context.getString(R.string.backup_list_error, d.path))
                entries.filter { it.isDirectory && !it.isHidden }.sortedBy { it.name.lowercase() } to org.imdtv.iptvtv.data.backup.backupFilesIn(d)
            }
            folders = result.first; files = result.second; failure = null
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { failure = e.message }
        finally { loading = false }
    }
    if (loading) Text(stringResource(R.string.backup_loading))
    failure?.let { Text(it); SettingRow(stringResource(R.string.backup_retry), "", null) { revision++ } }
    SettingRow(stringResource(R.string.set_b_up), d.path, null, Modifier.focusRequester(top)) { up() }
    if (mode == BrowseMode.SAVE) SettingRow(stringResource(R.string.set_b_use_folder), d.path, null) { onFolder(d.path); onClose() }
    files.forEach { f -> SettingRow(f.name, stringResource(R.string.set_b_restore_from_file), null) { onFile(f); onClose() } }
    folders.forEach { f -> SettingRow("📁 " + f.name, stringResource(R.string.set_b_open_folder), "›") { go(f) } }
    if (folders.isEmpty() && files.isEmpty()) Text(if (mode == BrowseMode.SAVE) stringResource(R.string.set_b_no_folders) else stringResource(R.string.set_b_no_folders_files),
        fontSize = 14.sp, color = LocalTheme.current.colors.muted)
}
