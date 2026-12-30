package org.imdtv.iptvtv.data.backup

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.imdtv.iptvtv.data.settings.DriveStoredTokens
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val GOOGLE_DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"

data class DriveDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSeconds: Long,
    val intervalSeconds: Long
)

/** Google OAuth device authorization and locally encrypted token lifecycle. */
class DriveOAuth(
    private val http: OkHttpClient,
    private val settings: SettingsRepository,
    private val clientId: String,
    private val clientSecret: String
) {
    val connected: Flow<Boolean> = settings.driveConnected
    private val refreshLock = Mutex()
    @Volatile private var generation = 0L

    suspend fun requestDeviceCode(): DriveDeviceCode {
        require(clientId.isNotBlank()) { "Google Drive client ID is not configured" }
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", GOOGLE_DRIVE_SCOPE)
            .build()
        val json = executeJson(Request.Builder().url(DEVICE_CODE_URL).post(body).build())
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        val verificationUrl = json.optString("verification_url")
            .ifBlank { json.optString("verification_uri") }
        val expires = json.optLong("expires_in", 0)
        val interval = json.optLong("interval", 5)
        if (deviceCode.isBlank() || userCode.isBlank() || verificationUrl.isBlank() || expires <= 0) {
            throw IOException("Google returned an incomplete device authorization response")
        }
        return DriveDeviceCode(deviceCode, userCode, verificationUrl, expires, interval.coerceAtLeast(1))
    }

    suspend fun pollForToken(deviceCode: DriveDeviceCode) {
        val started = generation
        val deadline = System.currentTimeMillis() + deviceCode.expiresInSeconds.coerceAtMost(86_400) * 1_000
        var interval = deviceCode.intervalSeconds.coerceAtLeast(1)
        while (true) {
            delay(interval * 1_000)
            if (System.currentTimeMillis() >= deadline) throw IOException("Google Drive authorization expired")
            val form = FormBody.Builder()
                .add("client_id", clientId)
                .add("device_code", deviceCode.deviceCode)
                .add("grant_type", DEVICE_GRANT)
                .apply { if (clientSecret.isNotBlank()) add("client_secret", clientSecret) }
                .build()
            val request = Request.Builder().url(TOKEN_URL).post(form).build()
            val response = execute(request)
            val payload = response.use { readPayload(it) }
            val error = payload.optString("error")
            when (error) {
                "authorization_pending" -> continue
                "slow_down" -> { interval += 5; continue }
                "expired_token" -> throw IOException("Google Drive authorization expired")
                "access_denied" -> throw IOException("Google Drive authorization was denied")
                "" -> {
                    if (!response.isSuccessful || !responseSuccessful(payload)) throw IOException("Google OAuth request failed")
                    val accessToken = payload.optString("access_token")
                    val refreshToken = payload.optString("refresh_token")
                    val expiresIn = payload.optLong("expires_in", 0)
                    if (accessToken.isBlank() || expiresIn <= 0) throw IOException("Google returned an incomplete token response")
                    val previousRefresh = settings.driveTokens()?.refreshToken
                    val durableRefresh = refreshToken.ifBlank { previousRefresh.orEmpty() }
                    if (durableRefresh.isBlank()) throw IOException("Google did not return a refresh token")
                    if (GOOGLE_DRIVE_SCOPE !in payload.optString("scope").split(' ')) throw IOException("Google Drive permission was not granted")
                    refreshLock.withLock {
                        if (generation != started) throw kotlinx.coroutines.CancellationException()
                        settings.saveDriveTokens(durableRefresh, accessToken, expiryAt(expiresIn))
                    }
                    return
                }
                else -> throw IOException("Google OAuth request failed: $error")
            }
        }
    }

    suspend fun getValidAccessToken(): String = refreshLock.withLock {
        val stored = settings.driveTokens() ?: throw IOException("Google Drive is not connected")
        if (stored.accessToken.isNotBlank() && stored.expiresAtMs > System.currentTimeMillis() + TOKEN_EXPIRY_MARGIN_MS) {
            return@withLock stored.accessToken
        }
        refresh(stored)
    }

    suspend fun disconnect() {
        val token = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            refreshLock.withLock {
                generation++
                val token = settings.driveTokens()?.refreshToken
                settings.disconnectDrive()
                token
            }
        }
        if (token != null) try {
            execute(Request.Builder().url("https://oauth2.googleapis.com/revoke")
                .post(FormBody.Builder().add("token", token).build()).build()).close()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: IOException) { }
    }

    suspend fun authorized(request: Request): Response {
        val token = getValidAccessToken()
        val first = execute(request.newBuilder().header("Authorization", "Bearer $token").build())
        if (first.code != 401) return first
        first.close()
        val next = refreshLock.withLock {
            val stored = settings.driveTokens() ?: throw IOException("Google Drive is not connected")
            if (stored.accessToken != token) stored.accessToken else refresh(stored)
        }
        return execute(request.newBuilder().header("Authorization", "Bearer $next").build())
    }

    private suspend fun refresh(stored: DriveStoredTokens): String {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("refresh_token", stored.refreshToken)
            .add("grant_type", "refresh_token")
            .apply { if (clientSecret.isNotBlank()) add("client_secret", clientSecret) }
            .build()
        val payload = execute(Request.Builder().url(TOKEN_URL).post(form).build()).use { response ->
            val json = readPayload(response)
            if (!response.isSuccessful) {
                if (json.optString("error") == "invalid_grant") { generation++; settings.disconnectDrive() }
                throw IOException("Google Drive authorization must be renewed")
            }
            json
        }
        if (payload.has("scope") && GOOGLE_DRIVE_SCOPE !in payload.optString("scope").split(' ')) { generation++; settings.disconnectDrive(); throw IOException("Google Drive permission was removed") }
        val accessToken = payload.optString("access_token")
        val expiresIn = payload.optLong("expires_in", 0)
        if (accessToken.isBlank() || expiresIn <= 0) throw IOException("Google returned an incomplete refresh response")
        val refreshed = payload.optString("refresh_token").ifBlank { stored.refreshToken }
        settings.saveDriveTokens(refreshed, accessToken, expiryAt(expiresIn))
        return accessToken
    }

    private fun expiryAt(expiresInSeconds: Long): Long =
        System.currentTimeMillis() + expiresInSeconds.coerceAtMost(86_400) * 1_000

    private suspend fun executeJson(request: Request): JSONObject {
        val response = execute(request)
        return response.use {
            val payload = readPayload(it)
            if (!it.isSuccessful) {
                val error = payload.optString("error_description").ifBlank { payload.optString("error") }
                throw IOException(error.ifBlank { "Google OAuth request failed (HTTP ${it.code})" })
            }
            payload
        }
    }

    private suspend fun execute(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

    private fun readPayload(response: Response): JSONObject {
        val text = response.body?.string().orEmpty()
        val payload = try { JSONObject(text) } catch (e: Exception) {
            if (!response.isSuccessful) throw IOException("Google OAuth request failed (HTTP ${response.code})", e)
            throw IOException("Google returned an invalid OAuth response", e)
        }
        if (!response.isSuccessful && payload.optString("error").isBlank()) {
            throw IOException("Google OAuth request failed (HTTP ${response.code})")
        }
        return payload
    }

    private fun responseSuccessful(payload: JSONObject) = payload.has("access_token")

    private companion object {
        const val DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code"
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
        const val TOKEN_EXPIRY_MARGIN_MS = 60_000L
    }
}
