package org.imdtv.iptvtv.data.metadata

import java.util.Locale

val METADATA_LANGUAGES = mapOf("de" to "de-DE", "tr" to "tr-TR", "fr" to "fr-FR", "es" to "es-ES",
    "it" to "it-IT", "bs" to "bs-BA", "hr" to "hr-HR", "sr" to "sr-RS", "nl" to "nl-NL",
    "pl" to "pl-PL", "pt" to "pt-PT", "ro" to "ro-RO", "sq" to "sq-AL", "sv" to "sv-SE",
    "el" to "el-GR", "en" to "en-US")

internal fun seriesPrefix(title: String): Pair<String, String?> {
    val match = Regex("^\\s*(?:\\[([A-Za-z]{2})\\]|([A-Za-z]{2})\\s*(?:\\||-))\\s*").find(title)
        ?: return title.trim() to null
    val code = match.groupValues[1].ifEmpty { match.groupValues[2] }.lowercase(Locale.ROOT)
    return if (code in METADATA_LANGUAGES) title.substring(match.range.last + 1).trim() to METADATA_LANGUAGES[code]
        else title.trim() to null
}

fun metadataLanguage(title: String, setting: String, appLanguage: String): String {
    val app = appLanguage.substringBefore(',').ifBlank { Locale.getDefault().toLanguageTag() }
    val effective = METADATA_LANGUAGES[app.substringBefore('-').lowercase(Locale.ROOT)] ?: app
    return when (setting) { "auto" -> seriesPrefix(title).second ?: effective; "app" -> effective; else -> setting }
}

internal fun languageFallbacks(language: String, croatian: Boolean): List<String> =
    (listOf(language) + (if (language == "bs-BA" && croatian) listOf("hr-HR") else emptyList()) + "en-US").distinct()
