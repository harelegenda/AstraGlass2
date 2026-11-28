package org.imdtv.iptvtv.data.epg

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.imdtv.iptvtv.data.db.ProviderEntity

internal const val EPG_USER_AGENT = "VLC/3.0.21 LibVLC/3.0.21"

internal fun epgRequest(url: String, provider: ProviderEntity? = null): Request {
    val target = url.toHttpUrlOrNull()
    val agent = if (target?.host == "epgshare01.online") EPG_USER_AGENT
        else provider?.userAgent?.takeIf { it.isNotBlank() }
    return Request.Builder().url(url).apply {
        if (agent != null) header("User-Agent", agent)
    }.build()
}

internal fun logEpgForbidden(response: Response) {
    if (response.code != 403) return
    // Only allow a single-line bounded agent value; never log URLs, queries or response bodies.
    val agent = response.request.header("User-Agent").orEmpty().replace(Regex("[\\r\\n]"), " ").take(256)
    Log.w(EpgImporter.TAG, "EPG refused: host=${response.request.url.host}, userAgent=$agent, HTTP 403")
}
