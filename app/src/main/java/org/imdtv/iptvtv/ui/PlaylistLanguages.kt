package org.imdtv.iptvtv.ui

import java.text.Normalizer

/** Whole playlist tokens; punctuation and brackets act as boundaries. */
internal object PlaylistLanguages {
    private val tokens = mapOf(
        "de" to "DE GE GER DEU DEUTSCH GERMAN AT AUT CH DACH",
        "bs" to "BS BA BOS BIH BOSANSKI EXYU EX-YU YU BALKAN HR CRO HRVATSKI RS SR SRB SRPSKI",
        "en" to "EN ENG ENGLISH UK GB US USA",
        "fr" to "FR FRA FRE FRANCAIS FRANÇAIS",
        "es" to "ES ESP SPA ESPANOL ESPAÑOL",
        "it" to "IT ITA ITALIANO",
        "nl" to "NL NLD DUT NEDERLANDS",
        "pl" to "PL POL POLSKI",
        "pt" to "PT PRT POR PORTUGUES PORTUGUÊS BR",
        "tr" to "TR TUR TURKCE TÜRKÇE",
        "ro" to "RO ROU ROM ROMANA ROMÂNĂ",
        "el" to "EL GR GRE GREEK ΕΛ",
        "sv" to "SV SE SWE SVENSKA",
        "sq" to "SQ SQI AL ALB SHQIP",
    )

    private fun normalized(value: String): String = Normalizer.normalize(
        Normalizer.normalize(value, Normalizer.Form.NFKC), Normalizer.Form.NFD,
    ).replace(Regex("[\\p{M}\\p{Cf}]+"), "")

    private fun alternatives(value: String): String = value.split(' ').map { normalized(it) }
        .distinct().joinToString("|") { token ->
            token.split('-').joinToString("[^\\p{L}\\p{N}]*") { Regex.escape(it) }
        }

    private val patterns = tokens.mapValues { (_, aliases) ->
        Regex("(?<![\\p{L}\\p{N}])(?:${alternatives(aliases)})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    }
    private val prefixes = tokens.mapValues { (_, aliases) ->
        Regex("^[^\\p{L}\\p{N}]*(?:${alternatives(aliases)})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    }

    private val titlePrefixes = tokens.mapValues { (_, aliases) ->
        // Require a playlist separator, so titles like "It Follows" remain ordinary titles.
        Regex("^[^\\p{L}\\p{N}]*(?:${alternatives(aliases)})(?=\\s*[\\p{P}\\p{S}])", RegexOption.IGNORE_CASE)
    }

    private fun titleLanguages(name: String): Set<String> {
        val text = normalized(name)
        return titlePrefixes.filterValues { it.containsMatchIn(text) }.keys
    }

    /** Only leading markers count in titles; words later in the title are not language tags. */
    fun prefixLanguages(name: String): Set<String> {
        val text = normalized(name)
        return prefixes.filterValues { it.containsMatchIn(text) }.keys
    }

    /** A category prefix overrides incidental language tokens later in its name. */
    fun categoryLanguages(name: String): Set<String> = prefixLanguages(name).ifEmpty { languages(name) }

    private val multiAudio = Regex(
        "(?<![\\p{L}\\p{N}])(?:MULTI(?:[\\s._-]*(?:LANG(?:UAGE)?|AUDIO|LINGUAL))?|DUAL[\\s._-]*AUDIO)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private val multiSubtitles = Regex(
        "(?<![\\p{L}\\p{N}])MULTI[\\s._-]*SUB(?:S|TITLES)?(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private val subtitleMarker = "(?:SUB(?:S|BED|TITLES)?|UT|OMU|VOST)"
    private val targetSubtitles = tokens.mapValues { (_, aliases) ->
        val language = "(?:${alternatives(aliases)})"
        val separator = "[^\\p{L}\\p{N}]*"
        Regex("(?<![\\p{L}\\p{N}])(?:$language$separator$subtitleMarker|$subtitleMarker$separator$language)(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE)
    }

    /** Unknown language is not proof of a suitable audio/subtitle track. */
    fun heroTier(language: String, title: String, category: String): Int? {
        val titleText = normalized(title)
        val categoryText = normalized(category)
        val titleLanguages = titleLanguages(title)
        val audioLanguages = titleLanguages.ifEmpty { categoryLanguages(category) }
        val subtitles = targetSubtitles[language]
        val matchingSubtitles = subtitles?.containsMatchIn(titleText) == true ||
            subtitles?.containsMatchIn(categoryText) == true
        val titleMulti = multiAudio.containsMatchIn(titleText) || multiSubtitles.containsMatchIn(titleText)
        val categoryMulti = multiAudio.containsMatchIn(categoryText) || multiSubtitles.containsMatchIn(categoryText)
        val multi = titleMulti || (titleLanguages.isEmpty() && categoryMulti)
        return when {
            matchingSubtitles -> 1
            language in audioLanguages -> 0
            multi -> 1
            audioLanguages == setOf("en") -> 2
            else -> null
        }
    }

    fun platformMatches(language: String, title: String, category: String): Boolean =
        language in titleLanguages(title).ifEmpty { categoryLanguages(category) }

    fun languages(name: String): Set<String> {
        val text = normalized(name)
        return patterns.filterValues { it.containsMatchIn(text) }.keys
    }
}
