package org.imdtv.iptvtv.data.source

/** Preserve explicit schemes and the entire path/query. Bare provider addresses default to HTTP. */
fun playlistUrl(value: String): String =
    if (value.isBlank() || "://" in value) value else "http://$value"
