package org.imdtv.iptvtv.data.source

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Resolve only relative references; absolute URLs (including non-HTTP schemes) stay intact. */
internal fun relativeImageUrl(value: String?, base: String): String? {
    val path = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(path)) return path
    val baseUrl = base.toHttpUrlOrNull() ?: return path
    return baseUrl.resolve(path)?.toString() ?: path
}
