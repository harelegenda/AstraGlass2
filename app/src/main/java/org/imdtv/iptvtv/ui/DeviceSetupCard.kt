package org.imdtv.iptvtv.ui

import android.content.Context
import androidx.compose.ui.platform.LocalContext
import org.imdtv.iptvtv.data.repo.ConfigurationErrorReason
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.remote.*
import org.imdtv.iptvtv.data.sync.SyncManager
import org.imdtv.iptvtv.data.sync.SyncRole
import org.imdtv.iptvtv.ui.settings.Toggle
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.glass

@Composable
fun DeviceSetupCard(repository: RemotePlaylistRepository, sync: SyncManager, onFetch: () -> Unit, first: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val state by repository.state.collectAsState()
    val automatic by repository.identity.automatic.collectAsState(initial = true)
    val syncState by sync.state.collectAsState()
    val follower = syncState.role == SyncRole.FOLLOWER
    var identity by remember { mutableStateOf<DeviceIdentity?>(null) }
    var identityFailed by remember { mutableStateOf(false) }
    LaunchedEffect(repository) {
        try { identity = repository.identity.identity() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { identityFailed = true }
    }
    DeviceSetupPanel(identity, state, automatic, follower, identityFailed, onFetch, { on -> scope.launch {
        try { repository.identity.setAutomatic(on) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { identityFailed = true }
    } }, first)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceSetupPanel(
    identity: DeviceIdentity?, state: RemoteState, automatic: Boolean, follower: Boolean,
    identityFailed: Boolean, onFetch: () -> Unit, onToggle: (Boolean) -> Unit, first: Modifier = Modifier,
) {
    val colors = LocalTheme.current.colors
    val status = when {
        follower -> R.string.remote_follower
        identityFailed -> R.string.remote_identity_error
        else -> when (state.status) {
            RemoteStatus.IDLE -> R.string.remote_idle
            RemoteStatus.FETCHING -> R.string.remote_fetching
            RemoteStatus.PREPARING -> R.string.remote_preparing
            RemoteStatus.APPLYING -> R.string.remote_applying
            RemoteStatus.APPLIED -> R.string.remote_applied
            RemoteStatus.UNCHANGED -> R.string.remote_unchanged
            RemoteStatus.NOT_CONFIGURED -> R.string.remote_not_configured
            RemoteStatus.AUTH_ERROR -> R.string.remote_auth_error
            RemoteStatus.OFFLINE -> R.string.remote_offline
            RemoteStatus.ERROR -> R.string.remote_error
            RemoteStatus.FOLLOWER -> R.string.remote_follower
        }
    }
    val detail = if (!follower && !identityFailed) remoteFailureText(LocalContext.current, state) else null
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.panel.copy(alpha = .65f))
        .glass(RoundedCornerShape(10.dp)).border(1.dp, Color.White.copy(alpha = .12f), RoundedCornerShape(10.dp))
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.remote_title), color = colors.text, fontSize = 16.sp, lineHeight = 20.sp)
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                Text(stringResource(R.string.remote_setup_address), color = colors.muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.remote_device_id), color = colors.muted, fontSize = 12.sp, lineHeight = 16.sp)
                Text(identity?.id ?: "…", fontFamily = FontFamily.Monospace, color = colors.text, fontSize = 17.sp, lineHeight = 22.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.remote_device_key), color = colors.muted, fontSize = 12.sp, lineHeight = 16.sp)
                Text(identity?.key ?: "…", fontFamily = FontFamily.Monospace, color = colors.text, fontSize = 17.sp, lineHeight = 22.sp)
            }
        }
        Text(detail ?: stringResource(status), color = colors.text.copy(alpha = .85f), fontSize = 13.sp, lineHeight = 18.sp)
        BoxWithConstraints {
            val fetch: @Composable (Modifier) -> Unit = { modifier ->
                RemoteSetupAction(stringResource(R.string.remote_fetch), modifier.then(first),
                    enabled = !follower && !state.busy && identity != null, busy = state.busy, onClick = onFetch)
            }
            val toggle: @Composable (Modifier) -> Unit = { modifier ->
                RemoteSetupAction(stringResource(R.string.remote_automatic), modifier,
                    enabled = !follower && !state.busy, checked = automatic, onClick = { onToggle(!automatic) })
            }
            if (maxWidth >= 520.dp) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fetch(Modifier.weight(1f)); toggle(Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                fetch(Modifier.fillMaxWidth()); toggle(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun RemoteSetupAction(
    title: String, modifier: Modifier, enabled: Boolean, busy: Boolean = false, checked: Boolean? = null, onClick: () -> Unit,
) {
    val colors = LocalTheme.current.colors
    // Keep disabled controls focusable, matching Settings rows and preserving the entry FocusRequester.
    FocusBox(onClick = { if (enabled) onClick() }, modifier = modifier.alpha(if (enabled) 1f else .45f)) { focused ->
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
            .background(if (focused) colors.focus else colors.cellDim).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, modifier = Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp, color = if (focused) colors.onFocus else colors.text)
            if (checked != null) Toggle(checked, focused)
            if (busy) Spinner(size = 16.dp, color = if (focused) colors.onFocus else colors.text)
        }
    }
}

internal fun remoteFailureText(context: Context, state: RemoteState): String? {
    state.validationError?.let { error ->
        val reason = when (error.reason) {
            ConfigurationErrorReason.UNKNOWN_PLAYLIST_TYPE -> R.string.remote_reason_unknown_playlist_type
            ConfigurationErrorReason.INVALID_CONFIGURATION -> R.string.remote_reason_invalid_configuration
            ConfigurationErrorReason.MISSING_BODY -> R.string.remote_reason_missing_body
            ConfigurationErrorReason.INVALID_JSON -> R.string.remote_reason_invalid_json
            ConfigurationErrorReason.EXPECTED_OBJECT -> R.string.remote_reason_expected_object
            ConfigurationErrorReason.UNSUPPORTED_VERSION -> R.string.remote_reason_unsupported_version
            ConfigurationErrorReason.INVALID_PLAYLIST_OBJECT -> R.string.remote_reason_invalid_playlist_object
            ConfigurationErrorReason.UNKNOWN_STATUS -> R.string.remote_reason_unknown_status
            ConfigurationErrorReason.MISSING_FIELD -> R.string.remote_reason_missing_field
            ConfigurationErrorReason.INVALID_TYPE -> R.string.remote_reason_invalid_type
            ConfigurationErrorReason.PLAYLIST_TYPE_CHANGED -> R.string.remote_reason_playlist_type_changed
            ConfigurationErrorReason.MISSING_HOST -> R.string.remote_reason_missing_host
        }
        return context.getString(R.string.remote_validation_error, context.getString(R.string.remote_error),
            error.field, context.getString(reason))
    }
    if (state.httpStatus != null) {
        val reason = when (state.errorCode) {
            "invalid_request" -> R.string.remote_invalid_request
            "invalid_device_credentials" -> R.string.remote_auth_error
            "rate_limited" -> R.string.remote_rate_limited
            "temporarily_unavailable" -> R.string.remote_unavailable
            "method_not_allowed" -> R.string.remote_method_not_allowed
            "json_required" -> R.string.remote_json_required
            "body_too_large" -> R.string.remote_body_too_large
            else -> R.string.remote_http_error
        }
        val code = state.errorCode?.let { ", $it" }.orEmpty()
        return context.getString(R.string.remote_http_details, context.getString(reason), state.httpStatus, code)
    }
    return state.failure?.let { failure -> context.getString(when (failure) {
        RemoteFailure.TIMEOUT -> R.string.remote_timeout
        RemoteFailure.SERVER_UNREACHABLE -> R.string.remote_server_unreachable
        RemoteFailure.PLAYLIST_UNREACHABLE -> R.string.remote_playlist_unreachable
        RemoteFailure.INVALID_RESPONSE -> R.string.remote_invalid_response
        RemoteFailure.IMPORT_FAILED -> R.string.remote_import_failed
        RemoteFailure.IDENTITY_FAILED -> R.string.remote_identity_error
    }) }
}
