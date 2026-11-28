package org.imdtv.iptvtv.data.epg

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.login
import org.imdtv.iptvtv.data.security.withLogin

internal const val EPG_USER_AGENT = "VLC/3.0.21 LibVLC/3.0.21"

internal fun epgRequest(url: String, provider: ProviderEntity? = null): Request {
    val target = url.toHttpUrlOrNull()
    val origin = provider?.url?.toHttpUrlOrNull()
    val providerHost = target != null && origin != null && target.host == origin.host
    val resolved = if (providerHost) withLogin(url, provider?.login()) else url
    return Request.Builder().url(resolved)
        .header("User-Agent", if (providerHost) provider?.userAgent?.takeIf { it.isNotBlank() } ?: EPG_USER_AGENT else EPG_USER_AGENT)
        .build()
}

internal fun logEpgForbidden(response: Response) {
    if (response.code != 403) return
    // Only allow a single-line bounded agent value; never log URLs, queries or response bodies.
    val agent = response.request.header("User-Agent").orEmpty().replace(Regex("[\\r\\n]"), " ").take(256)
    Log.w(EpgImporter.TAG, "EPG refused: host=${response.request.url.host}, userAgent=$agent, HTTP 403")
}
