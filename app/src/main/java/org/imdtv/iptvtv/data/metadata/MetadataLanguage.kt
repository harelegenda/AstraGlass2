package org.imdtv.iptvtv.data.metadata

import java.util.Locale
import org.imdtv.iptvtv.ui.vod.VodItem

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

fun vodDisplayTitle(raw: String): String {
    val title = seriesPrefix(raw).first
        .trim { it.isWhitespace() || it in "|-:" }
        .trim()
    return title.ifBlank { raw.trim() }
}

fun VodItem.displayTitle(): String = vodDisplayTitle(name)

private const val providerTag = "(?:MULTI(?:-?LANG|[- ]?SUB)?|4K|UHD|FHD|HD|HEVC|1080P|720P)"
private val titleTags = Regex(
    "(?:\\s+[-|:]\\s*)?(?:\\[\\s*(?:$providerTag|SUB)\\s*]|\\(\\s*(?:$providerTag|SUB)\\s*\\)|\\(\\s*-?\\s*\\)|\\[\\s*-?\\s*]|(?<![\\p{L}\\p{N}])$providerTag(?![\\p{L}\\p{N}]))(?:\\s*[-|:]\\s+)?",
    RegexOption.IGNORE_CASE
)
private fun trimTitleSeparators(title: String): String = title
    .trim { it.isWhitespace() || it in "-|:" }
    .trimEnd { it.isWhitespace() || it in "-|:/" }
private val titleWhitespace = Regex("\\s+")
private fun withoutTitleTags(title: String): String = trimTitleSeparators(
    titleTags.replace(title, " ").replace(titleWhitespace, " "))

internal data class MetadataSearchTitle(val title: String, val year: Int?)

/** Candidate aliases only; callers must confirm them against one unambiguous external identity.
 * Never use split components as independent evidence for ordinary title/year deduplication.
 */
private val editionBrackets = Regex("[\\[(]([^\\[\\]()]{3,})[\\])]")
private val editionSeparators = Regex("\\s+(?:[/|=]|[-–—]|(?i:aka))\\s+")
internal fun editionSearchTitles(raw: String, year: Int?): List<String> {
    val full = metadataSearchTitle(raw, year).title
    val parts = full.split(editionSeparators)
    return (listOf(full) + editionBrackets.findAll(full).map { it.groupValues[1] }.toList() +
        listOf(editionBrackets.replace(full, " ").trim()) + if (parts.size > 1) parts else emptyList())
        .map { it.trim() }.filter { it.length >= 3 }.distinct().take(5)
}
private val titleYear = Regex("\\(\\s*((?:19|20)\\d{2})\\s*\\)|\\[\\s*((?:19|20)\\d{2})\\s*]|(?:-\\s*|(?<!\\S))((?:19|20)\\d{2})$")

private val seriesAliases = mapOf(
    "tbbt" to "the big bang theory",
    "himym" to "how i met your mother",
    "got" to "game of thrones",
    "twd" to "the walking dead",
    "bcs" to "better call saul",
    "brba" to "breaking bad",
)

private val seriesHalf = Regex("(?i)\\b(?:and|&)\\s+a\\s+½")
private val seriesPunctuation = Regex("[^\\p{L}\\p{N}]+")
private val duplicateAnd = Regex("\\band\\s+and\\b")
private fun unaliasedSeriesTitle(title: String): String {
    val normalized = title
        .replace(seriesHalf, " and a half")
        .replace("½", " and a half ")
        .replace("&", " and ")
    return normalized.replace(seriesPunctuation, " ")
        .trim().lowercase(Locale.ROOT).replace(titleWhitespace, " ")
        .replace(duplicateAnd, "and")
}

internal fun cleanSeriesTitle(title: String): String {
    val clean = unaliasedSeriesTitle(metadataSearchTitle(title, null).title)
    return seriesAliases[clean] ?: clean
}

/** Search aliases and provider detail titles without losing the literal title query. */
internal fun seriesSearchTitles(title: String, detailTitle: String? = null): List<String> =
    listOfNotNull(title, detailTitle).flatMap { candidate ->
        val clean = metadataSearchTitle(candidate, null).title
        listOf(unaliasedSeriesTitle(clean), cleanSeriesTitle(clean))
    }.filter(String::isNotBlank).distinct()

/** Extract release annotations, preserving numeric titles such as 1917 and 2001: A Space Odyssey. */
internal fun metadataSearchTitle(title: String, year: Int?): MetadataSearchTitle {
    val cacheKey = title to year
    synchronized(searchTitleCache) { searchTitleCache[cacheKey] }?.let { return it }
    val result = parseMetadataSearchTitle(title, year)
    synchronized(searchTitleCache) { searchTitleCache[cacheKey] = result }
    return result
}
private val searchTitleCache = object : LinkedHashMap<Pair<String, Int?>, MetadataSearchTitle>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int?>, MetadataSearchTitle>?) = size > 256
}
private fun parseMetadataSearchTitle(title: String, year: Int?): MetadataSearchTitle {
    val name = withoutTitleTags(seriesPrefix(withoutTitleTags(title)).first)
    val match = titleYear.findAll(name).lastOrNull()
    val stripped = match?.let { trimTitleSeparators(name.removeRange(it.range)) }
    if (match == null || stripped.isNullOrBlank()) return MetadataSearchTitle(name, year)
    val detectedYear = match.groupValues.drop(1).first { it.isNotEmpty() }.toInt()
    return MetadataSearchTitle(stripped, year ?: detectedYear)
}

/** Provider markers identify content, but never choose the description's output language. */
@Suppress("UNUSED_PARAMETER")
fun metadataLanguage(title: String, setting: String, appLanguage: String, categoryName: String? = null): String {
    val app = appLanguage.substringBefore(',').ifBlank { Locale.getDefault().toLanguageTag() }
    val effective = METADATA_LANGUAGES[app.substringBefore('-').lowercase(Locale.ROOT)] ?: app
    return effective
}

@Suppress("UNUSED_PARAMETER")
internal fun languageFallbacks(language: String, croatian: Boolean = true): List<String> =
    tmdbLanguageFallbacks(language)


// TMDB-only variants: retain the original and never erase sequel numbers.
private val tmdbEdition = Regex(
    """(?i)(?:unrated|director['\u2019]?s cut|extended(?: cut)?|theatrical cut|ultimate edition|DE|EN|OV|OmU|German|Dubbed)""")
internal fun tmdbWithoutEditions(value: String): String {
    var result = value.trim()
    val bracket = Regex("(?i)\\s*[\\[(]\\s*(?:" + tmdbEdition.pattern + ")\\s*[\\])]")
    result = bracket.replace(result, " ").trim()
    val suffix = Regex("(?i)(?:\\s+[-:|]\\s*|\\s+)(?:" + tmdbEdition.pattern + ")$")
    while (true) {
        val next = suffix.replace(result, "").trim()
        if (next == result) return result.replace(Regex("\\s+"), " ")
        result = next
    }
}
private fun tmdbFold(value: String, german: Boolean): String {
    var text = value.lowercase(Locale.ROOT).replace("\u00df", "ss").replace("\u0111", "dj")
    if (german) text = text.replace("\u00e4", "ae").replace("\u00f6", "oe").replace("\u00fc", "ue")
    return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
}
internal fun tmdbNumbers(value: String): String {
    val romans = listOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x",
        "xi", "xii", "xiii", "xiv", "xv", "xvi", "xvii", "xviii", "xix", "xx")
    // Standalone I is commonly a pronoun; only convert it in sequel position/context.
    val tokens = value.split(' ').mapIndexed { index, token ->
        val roman = romans.indexOf(token)
        if (roman >= 0 && index > 0) (roman + 1).toString() else token
    }.joinToString(" ")
    return tokens.replace(Regex("\\b(?:part|teil|vol|volume)\\s+(?=\\d+\\b)"), "")
}
internal fun tmdbTitleVariants(value: String): Map<String, Int> = buildMap {
    fun add(text: String, weight: Int) {
        if (text.isNotBlank()) put(text, maxOf(get(text) ?: 0, weight))
    }
    fun base(text: String) = cleanSeriesTitle(text.replace(Regex("['\u2019\u2018\u02bc]"), "").replace("&", " and "))
        .replace(Regex("\\b(?:and|und)\\b"), "and").replace(Regex("\\s+"), " ").trim()
    add(cleanSeriesTitle(value), 100)
    for ((text, penalty) in listOf(value to 0, tmdbWithoutEditions(value) to 5)) {
        add(base(text), 95 - penalty)
        for (german in listOf(false, true)) {
            val folded = base(tmdbFold(text, german))
            add(folded, 90 - penalty)
            val numbered = tmdbNumbers(folded)
            add(numbered, 85 - penalty)
            add(numbered.replace(Regex("^(?:the|der|die|das|a|an)\\s+"), ""), 75 - penalty)
        }
    }
}
internal fun tmdbSearchQueries(value: String): List<String> {
    val stripped = tmdbWithoutEditions(value)
    val cleaned = cleanSeriesTitle(stripped)
    val numbered = tmdbNumbers(cleaned).takeIf { it != cleaned } ?: stripped
    return listOf(value, stripped, numbered).filter { it.isNotBlank() }.distinct()
}

/** TMDB transport policy; never changes the resolved app/metadata target. */
internal fun tmdbLanguageFallbacks(language: String): List<String> =
    if (language == "bs-BA") listOf("hr-HR", "en-US")
    else listOf(language, "en-US").distinct()
