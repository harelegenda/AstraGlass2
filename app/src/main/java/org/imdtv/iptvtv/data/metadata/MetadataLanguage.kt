package org.imdtv.iptvtv.data.metadata

import java.util.Locale

val METADATA_LANGUAGES = mapOf("de" to "de-DE", "tr" to "tr-TR", "fr" to "fr-FR", "es" to "es-ES",
    "it" to "it-IT", "bs" to "bs-BA", "hr" to "hr-HR", "sr" to "sr-RS", "nl" to "nl-NL",
    "pl" to "pl-PL", "pt" to "pt-PT", "ro" to "ro-RO", "sq" to "sq-AL", "sv" to "sv-SE",
    "el" to "el-GR", "en" to "en-US")

// Provider country codes differ from ISO language codes (GE means German here).
private val providerLanguages = buildMap {
    fun aliases(language: String, vararg codes: String) = codes.forEach { put(it, language) }
    aliases("de-DE", "GE", "GER", "DE", "DEUTSCH")
    aliases("bs-BA", "EXYU", "YU", "BIH", "BS", "BOS", "HR", "CRO", "SRB", "SR", "BALKAN")
    aliases("tr-TR", "TR", "TUR")
    aliases("fr-FR", "FR", "FRA")
    aliases("es-ES", "ES", "ESP")
    aliases("it-IT", "IT", "ITA")
    aliases("nl-NL", "NL", "NLD")
    aliases("pl-PL", "PL", "POL")
    aliases("pt-PT", "PT", "POR")
    aliases("ro-RO", "RO", "ROM")
    aliases("sq-AL", "AL", "ALB", "SQ")
    aliases("sv-SE", "SE", "SV", "SWE")
    aliases("el-GR", "GR", "GRE", "EL")
    aliases("en-US", "EN", "ENG", "UK", "US", "USA")
}
private val neutralPrefixes = setOf("MULTI", "MULTI-LANG", "MULTILANG", "MULTI-SUB", "MULTISUB")
private val providerPrefix = Regex(
    "^\\s*(?:\\[\\s*((?i:MULTI-(?:LANG|SUB))|[A-Za-z]+)\\s*\\]\\s*[|:-]?|\\(\\s*((?i:MULTI-(?:LANG|SUB))|[A-Za-z]+)\\s*\\)\\s*[|:-]?|((?i:MULTI-(?:LANG|SUB))|[A-Za-z]+)\\s*[|:-])\\s*"
)

internal fun seriesPrefix(title: String): Pair<String, String?> {
    var name = title.trim()
    var language: String? = null
    while (true) {
        val match = providerPrefix.find(name) ?: break
        val code = match.groupValues.drop(1).first { it.isNotEmpty() }.uppercase(Locale.ROOT)
        val detected = providerLanguages[code]
        if (detected == null && code !in neutralPrefixes) break
        if (language == null) language = detected
        name = name.substring(match.range.last + 1).trim()
    }
    return name to language
}

private const val providerTag = "(?:MULTI(?:-?LANG|[- ]?SUB)?|4K|UHD|FHD|HD|HEVC|1080P|720P)"
private val titleTags = Regex(
    "(?:\\s+[-|:]\\s*)?(?:\\[\\s*(?:$providerTag|SUB)\\s*]|\\(\\s*(?:$providerTag|SUB)\\s*\\)|\\(\\s*-?\\s*\\)|\\[\\s*-?\\s*]|(?<![\\p{L}\\p{N}])$providerTag(?![\\p{L}\\p{N}]))(?:\\s*[-|:]\\s+)?",
    RegexOption.IGNORE_CASE
)
private fun withoutTitleTags(title: String): String = titleTags.replace(title, " ")
    .replace(Regex("\\s+"), " ")
    .trim { it.isWhitespace() || it in "-|:" }
    .trimEnd { it.isWhitespace() || it in "-|:/" }

internal data class MetadataSearchTitle(val title: String, val year: Int?)
private val titleYear = Regex("\\(\\s*((?:19|20)\\d{2})\\s*\\)|\\[\\s*((?:19|20)\\d{2})\\s*]|(?:-\\s*|(?<!\\S))((?:19|20)\\d{2})$")

/** Extract release annotations, preserving numeric titles such as 1917 and 2001: A Space Odyssey. */
internal fun metadataSearchTitle(title: String, year: Int?): MetadataSearchTitle {
    val name = withoutTitleTags(seriesPrefix(withoutTitleTags(title)).first)
    val match = titleYear.findAll(name).lastOrNull()
    val stripped = match?.let { name.removeRange(it.range).trim().trim('-', '|', ':').trim() }
    if (match == null || stripped.isNullOrBlank()) return MetadataSearchTitle(name, year)
    val detectedYear = match.groupValues.drop(1).first { it.isNotEmpty() }.toInt()
    return MetadataSearchTitle(stripped, year ?: detectedYear)
}

/** Provider prefixes always win; legacy metadata settings no longer override this policy. */
@Suppress("UNUSED_PARAMETER")
fun metadataLanguage(title: String, setting: String, appLanguage: String, categoryName: String? = null): String {
    val app = appLanguage.substringBefore(',').ifBlank { Locale.getDefault().toLanguageTag() }
    val effective = METADATA_LANGUAGES[app.substringBefore('-').lowercase(Locale.ROOT)] ?: app
    return seriesPrefix(withoutTitleTags(title)).second ?: categoryName?.let { seriesPrefix(it).second } ?: effective
}

@Suppress("UNUSED_PARAMETER")
internal fun languageFallbacks(language: String, croatian: Boolean = true): List<String> =
    (listOf(language) + (if (language == "bs-BA") listOf("hr-HR", "sr-RS") else emptyList()) + "en-US").distinct()
