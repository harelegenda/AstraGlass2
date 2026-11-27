package org.imdtv.iptvtv.data.remote

import org.imdtv.iptvtv.data.repo.ConfigurationErrorReason
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.imdtv.iptvtv.data.repo.normalizeProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.db.RemotePlaylistBinding
import org.imdtv.iptvtv.data.model.StreamFormat

@Serializable
data class RemotePlaylist(
    val id: String,
    val revision: Long,
    @SerialName("updated_at") val updatedAt: String,
    val type: String,
    val name: String = "",
    val url: String,
    val username: String? = null,
    val password: String? = null,
    @SerialName("user_agent") val userAgent: String? = null,
    @SerialName("stream_format") val streamFormat: String = "ts",
    @SerialName("epg_urls") val epgUrls: List<String> = emptyList(),
) {
    fun validate() { provider(null) }

    fun provider(old: ProviderEntity?): ProviderEntity {
        val providerType = when (type) {
            "xtream" -> ProviderType.XTREAM
            "m3u" -> ProviderType.M3U
            else -> throw RemoteResponseException("playlist.type", ConfigurationErrorReason.UNKNOWN_PLAYLIST_TYPE)
        }
        return normalizeProvider(providerType, url, username, password, userAgent, name, epgUrls, old,
            if (streamFormat == "hls") StreamFormat.HLS else StreamFormat.TS)
    }
}

internal fun needsRemoteUpdate(p: RemotePlaylist, binding: RemotePlaylistBinding?): Boolean {
    if (binding == null) return true
    require(binding.remotePlaylistId == p.id)
    return p.revision > binding.appliedRevision
}

@Serializable
data class RemoteResponse(@SerialName("schema_version") val schemaVersion: Int, val status: String, val playlist: RemotePlaylist? = null)

@Serializable
private data class RemoteRequest(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_key") val deviceKey: String,
)

class RemoteHttpException(val status: Int, code: String? = null) : IOException("Remote HTTP $status") {
    // Only protocol constants may reach the UI; never echo arbitrary server content.
    val errorCode: String? = code?.takeIf { it in setOf(
        "invalid_request", "invalid_device_credentials", "rate_limited", "temporarily_unavailable",
        "method_not_allowed", "json_required", "body_too_large",
    ) }
}

class RemoteResponseException(
    val field: String = "response", val reason: ConfigurationErrorReason = ConfigurationErrorReason.INVALID_CONFIGURATION, cause: Throwable? = null,
) : Exception("$field: $reason", cause)

@Serializable
private data class RemoteErrorResponse(val error: RemoteError)
@Serializable
private data class RemoteError(val code: String)

class RemoteConfigApi(private val http: OkHttpClient, baseUrl: String) {
    private val endpoint = baseUrl.trimEnd('/').toHttpUrl().also {
        require(it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.encodedPath == "/" && it.query == null)
    }.resolve("/functions/v1/get-device-playlist")!!
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    suspend fun fetch(identity: DeviceIdentity): RemoteResponse = withContext(Dispatchers.IO) {
        val body = json.encodeToString(RemoteRequest(schemaVersion = 1, deviceId = identity.id, deviceKey = identity.key))
        val request = Request.Builder().url(endpoint).post(body.toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                // Bounded read, including for HTML/gateway errors. Keep the HTTP status if parsing fails.
                var parsingFailure: SerializationException? = null
                val code = try {
                    json.decodeFromString<RemoteErrorResponse>(response.peekBody(4096).string()).error.code
                } catch (e: SerializationException) { parsingFailure = e; null }
                throw RemoteHttpException(response.code, code).also { error -> parsingFailure?.let { error.initCause(it) } }
            }
            val input = response.body ?: throw RemoteResponseException("response", ConfigurationErrorReason.MISSING_BODY)
            val document = try { json.parseToJsonElement(input.string()) }
                catch (e: SerializationException) { throw RemoteResponseException("response", ConfigurationErrorReason.INVALID_JSON, e) }
            val obj = document as? JsonObject ?: throw RemoteResponseException("response", ConfigurationErrorReason.EXPECTED_OBJECT)
            val schema = obj.field<Int>("schema_version")
            if (schema != 1) throw RemoteResponseException("schema_version", ConfigurationErrorReason.UNSUPPORTED_VERSION)
            val status = obj.field<String>("status")
            val playlist = when (status) {
                "configured" -> {
                    val p = obj["playlist"] as? JsonObject
                        ?: throw RemoteResponseException("playlist", ConfigurationErrorReason.INVALID_PLAYLIST_OBJECT)
                    RemotePlaylist(
                        id = p.field("id", "playlist."), revision = p.field("revision", "playlist."),
                        updatedAt = p.field("updated_at", "playlist."), type = p.field("type", "playlist."),
                        name = p.field("name", "playlist.") { "" }, url = p.field("url", "playlist."),
                        username = p.field("username", "playlist.") { null },
                        password = p.field("password", "playlist.") { null },
                        userAgent = p.field("user_agent", "playlist.") { null },
                        streamFormat = p.field("stream_format", "playlist.") { "ts" },
                        epgUrls = p.field("epg_urls", "playlist.") { emptyList() },
                    ).let { p ->
                        val provider = p.provider(null)
                        p.copy(name = provider.name, url = provider.url, username = provider.username,
                            password = provider.password, userAgent = provider.userAgent, epgUrls = provider.epgOverrideUrls)
                    }
                }
                "unchanged", "not_configured" -> null
                else -> throw RemoteResponseException("status", ConfigurationErrorReason.UNKNOWN_STATUS)
            }
            RemoteResponse(schema, status, playlist)
        }
    }

    // Decode each known field separately so errors name the field without echoing JSON or credentials.
    private inline fun <reified T> JsonObject.field(name: String, prefix: String = "", noinline default: (() -> T)? = null): T {
        val value = get(name)
        if ((value == null || value == JsonNull) && default != null) return default()
        if (value == null) throw RemoteResponseException(prefix + name, ConfigurationErrorReason.MISSING_FIELD)
        return try { json.decodeFromString<T>(value.toString()) }
            catch (e: SerializationException) {
                throw RemoteResponseException(prefix + name, ConfigurationErrorReason.INVALID_TYPE, e)
            }
    }
}
