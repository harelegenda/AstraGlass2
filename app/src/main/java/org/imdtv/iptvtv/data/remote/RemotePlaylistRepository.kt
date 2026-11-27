package org.imdtv.iptvtv.data.remote

import org.imdtv.iptvtv.data.repo.ConfigurationError
import org.imdtv.iptvtv.data.repo.ConfigurationErrorReason
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.RemotePlaylistBinding
import org.imdtv.iptvtv.data.repo.ProviderInputException
import org.imdtv.iptvtv.data.repo.ProviderRepository
import org.imdtv.iptvtv.data.source.PlaylistSource

enum class RemoteStatus { IDLE, FETCHING, PREPARING, APPLYING, APPLIED, UNCHANGED, NOT_CONFIGURED, AUTH_ERROR, OFFLINE, ERROR, FOLLOWER }
enum class RemoteFailure { TIMEOUT, SERVER_UNREACHABLE, PLAYLIST_UNREACHABLE, INVALID_RESPONSE, IMPORT_FAILED, IDENTITY_FAILED }
data class RemoteState(
    val status: RemoteStatus = RemoteStatus.IDLE, val providerId: Long? = null,
    val httpStatus: Int? = null, val errorCode: String? = null, val failure: RemoteFailure? = null,
    val validationError: ConfigurationError? = null,
) {
    val busy get() = status in setOf(RemoteStatus.FETCHING, RemoteStatus.PREPARING, RemoteStatus.APPLYING)
}

class RemotePlaylistRepository(
    val identity: DeviceIdentityRepository,
    private val fetch: suspend (DeviceIdentity) -> RemoteResponse,
    private val db: AppDatabase,
    private val providers: ProviderRepository,
    private val sourceFor: (ProviderEntity) -> PlaylistSource,
    private val cache: File,
    /** Serializes with LAN role changes and pulls, checking the persisted role, not an initial StateFlow value. */
    private val whenAllowed: suspend (suspend () -> Unit) -> Boolean,
    private val afterImport: suspend (Long) -> Unit = {},
) {
    /** Original exception retained for diagnostics; never render its raw message or cause in the UI. */
    var lastFailure: Exception? = null
        private set
    private val lock = Mutex()
    private val mutableState = MutableStateFlow(RemoteState())
    val state = mutableState.asStateFlow()

    suspend fun fetchOnStart() {
        try {
            identity.identity() // Create once even when automatic retrieval is off or this TV is a follower.
            if (identity.fetchOnStart()) refresh()
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { lastFailure = e; mutableState.value = RemoteState(RemoteStatus.ERROR, failure = RemoteFailure.IDENTITY_FAILED) }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        if (!lock.tryLock()) return@withContext
        try {
            val allowed = whenAllowed {
                lastFailure = null
                mutableState.value = RemoteState(RemoteStatus.FETCHING)
                val device = try { identity.identity() } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        lastFailure = e
                        mutableState.value = RemoteState(RemoteStatus.ERROR, failure = RemoteFailure.IDENTITY_FAILED)
                        return@whenAllowed
                    }
                val response = fetch(device)
                if (response.schemaVersion != 1) throw RemoteResponseException("schema_version", ConfigurationErrorReason.UNSUPPORTED_VERSION)
                when (response.status) {
                    "not_configured" -> mutableState.value = RemoteState(RemoteStatus.NOT_CONFIGURED)
                    "unchanged" -> mutableState.value = RemoteState(RemoteStatus.UNCHANGED)
                    "configured" -> import(response.playlist ?: throw RemoteResponseException("playlist", ConfigurationErrorReason.MISSING_FIELD))
                    else -> throw RemoteResponseException("status", ConfigurationErrorReason.UNKNOWN_STATUS)
                }
            }
            if (!allowed) mutableState.value = RemoteState(RemoteStatus.FOLLOWER)
        } catch (e: CancellationException) {
            mutableState.value = RemoteState()
            throw e
        } catch (e: RemoteHttpException) {
            lastFailure = e
            mutableState.value = RemoteState(
                if (e.status == 401 || e.status == 403) RemoteStatus.AUTH_ERROR else RemoteStatus.ERROR,
                httpStatus = e.status, errorCode = e.errorCode,
            )
        } catch (e: RemoteResponseException) {
            lastFailure = e
            mutableState.value = RemoteState(RemoteStatus.ERROR, failure = RemoteFailure.INVALID_RESPONSE, validationError = ConfigurationError(e.field, e.reason))
        } catch (e: ProviderInputException) {
            lastFailure = e
            mutableState.value = RemoteState(RemoteStatus.ERROR, failure = RemoteFailure.INVALID_RESPONSE,
                validationError = ConfigurationError("playlist.${e.field}", e.reason))
        } catch (e: IOException) {
            lastFailure = e
            val failure = when {
                e is InterruptedIOException -> RemoteFailure.TIMEOUT
                mutableState.value.status == RemoteStatus.FETCHING -> RemoteFailure.SERVER_UNREACHABLE
                else -> RemoteFailure.PLAYLIST_UNREACHABLE
            }
            mutableState.value = RemoteState(RemoteStatus.OFFLINE, failure = failure)
        } catch (e: Exception) {
            lastFailure = e
            // Keep technical exception details in lastFailure; only a localized failure reaches the UI.
            mutableState.value = RemoteState(RemoteStatus.ERROR, failure =
                if (mutableState.value.status == RemoteStatus.FETCHING) RemoteFailure.INVALID_RESPONSE else RemoteFailure.IMPORT_FAILED)
        } finally { lock.unlock() }
    }

    private suspend fun import(input: RemotePlaylist) {
        val p = input
        p.validate()
        val binding = db.remotePlaylistBindingDao().get(p.id)
        if (!needsRemoteUpdate(p, binding)) {
            mutableState.value = RemoteState(RemoteStatus.UNCHANGED)
            return
        }
        val old = binding?.providerId?.let { db.providerDao().get(it) }
        if (old != null && !old.type.name.equals(p.type, ignoreCase = true))
            throw RemoteResponseException("playlist.type", ConfigurationErrorReason.PLAYLIST_TYPE_CHANGED)
        val candidate = p.provider(old)
        mutableState.value = RemoteState(RemoteStatus.PREPARING)
        PreparedPlaylistSource.prepare(sourceFor(candidate), cache, candidate::loads) {}.use { prepared ->
            mutableState.value = RemoteState(RemoteStatus.APPLYING)
            val id = providers.applyRemote(candidate, prepared,
                RemotePlaylistBinding(p.id, old?.id, p.revision, p.updatedAt), binding, old)
            // Commit succeeded. EPG/logo failures must not mark an applied revision as failed.
            mutableState.value = RemoteState(RemoteStatus.APPLIED, id)
            try { afterImport(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { lastFailure = e }
        }
    }
}
