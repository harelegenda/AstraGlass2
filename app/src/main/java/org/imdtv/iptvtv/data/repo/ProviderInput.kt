package org.imdtv.iptvtv.data.repo

import android.net.Uri
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.source.playlistUrl

/** Contains only a field name and a fixed reason, never an input value. */
enum class ConfigurationErrorReason {
    INVALID_CONFIGURATION, UNKNOWN_PLAYLIST_TYPE, MISSING_BODY, INVALID_JSON, EXPECTED_OBJECT,
    UNSUPPORTED_VERSION, INVALID_PLAYLIST_OBJECT, UNKNOWN_STATUS, MISSING_FIELD, INVALID_TYPE,
    PLAYLIST_TYPE_CHANGED, MISSING_HOST,
}

data class ConfigurationError(val field: String, val reason: ConfigurationErrorReason)

class ProviderInputException(val field: String, val reason: ConfigurationErrorReason) : IllegalArgumentException("$field: $reason")

/** The normalization and host check shared by the provider form and remote imports. */
fun normalizeProvider(
    type: ProviderType, url: String, username: String?, password: String?, userAgent: String?,
    name: String? = null, epgUrls: List<String>? = null, old: ProviderEntity? = null,
    streamFormat: StreamFormat = old?.streamFormat ?: StreamFormat.TS,
): ProviderEntity {
    val local = type == ProviderType.M3U && org.imdtv.iptvtv.data.source.LocalPlaylistStore.isReference(url.trim())
    val address = if (local) url.trim() else if (type == ProviderType.M3U || type == ProviderType.XTREAM)
        playlistUrl(url.trim()) else url.trim().trimEnd('/')
    val host = if (local) "M3U" else Uri.parse(address).host?.takeIf { it.isNotEmpty() }
        ?: throw ProviderInputException("url", ConfigurationErrorReason.MISSING_HOST)
    val login = username?.trim()?.ifEmpty { null }?.let { if (type == ProviderType.STALKER) it.uppercase() else it }
    val pass = password?.ifEmpty { null }
    val agent = userAgent?.trim()?.ifEmpty { null }
    val title = name?.trim()?.ifEmpty { null } ?: host
    val guides = epgUrls?.flatMap { it.split('\n', ',', ' ') }?.map { it.trim() }?.filter { it.isNotEmpty() }
    return old?.copy(name = title, url = address, username = login, password = pass, userAgent = agent,
        streamFormat = streamFormat, epgOverrideUrls = guides ?: old.epgOverrideUrls)
        ?: ProviderEntity(name = title, type = type, url = address, username = login, password = pass,
            userAgent = agent, streamFormat = streamFormat, epgOverrideUrls = guides.orEmpty(), lastSync = null)
}
