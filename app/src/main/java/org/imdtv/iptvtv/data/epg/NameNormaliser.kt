package org.imdtv.iptvtv.data.epg

import org.imdtv.iptvtv.data.db.NameRuleEntity
import org.imdtv.iptvtv.data.db.NameRuleType
import org.imdtv.iptvtv.data.catalogue.canonicalCountryCode
import java.text.Normalizer

/**
 * Applies a provider's enabled name rules in `order`, then lower-cases, collapses whitespace and trims
 * (spec §4.4). Used on both channel names and XMLTV display names so they compare equal.
 */
internal fun collapseSpaces(s: String): String {
    val out = StringBuilder(s.length)
    var gap = false
    // Same internal characters as the previous [\\s\\p{Z}] expression.
    for (c in s) if (c in '\t'..'\r' || c == ' ' || Character.isSpaceChar(c)) gap = true else {
        if (gap && out.isNotEmpty()) out.append(' ')
        gap = false
        out.append(c)
    }
    return out.toString().trim()
}

class NameNormaliser(rules: List<NameRuleEntity>) {

    private val steps: List<(String) -> String> = rules.filter { it.enabled }.sortedBy { it.order }.mapNotNull(::step)

    fun normalise(name: String): String =
        steps.fold(name) { acc, f -> f(acc) }.lowercase().let(::collapseSpaces)

    /** Strict matching key: the country is captured before provider rules can remove a prefix. */
    fun channelName(name: String): NormalizedChannelName {
        val original = normaliseChannelName(name)
        val ruled = normalise(name)
        val normalized = normaliseChannelName(ruled)
        return normalized.copy(country = original.country, ambiguousCountry = original.ambiguousCountry)
    }

    private fun step(rule: NameRuleEntity): ((String) -> String)? = when (rule.type) {
        NameRuleType.BUILTIN -> BuiltinRule.entries.firstOrNull { it.name == rule.pattern }?.let(::builtin)
        NameRuleType.FIND_REPLACE -> rule.pattern.takeIf { it.isNotEmpty() }?.let { find ->
            { s: String -> s.replace(find, rule.replacement.orEmpty(), ignoreCase = true) }
        }
        NameRuleType.REGEX -> runCatching { Regex(rule.pattern) }.getOrNull()?.let { re ->
            { s: String -> runCatching { re.replace(s, rule.replacement.orEmpty()) }.getOrDefault(s) }
        }
    }

    private fun builtin(rule: BuiltinRule): (String) -> String = { s -> applyBuiltin(rule, s) }

    companion object {
        fun applyBuiltin(rule: BuiltinRule, s: String): String = when (rule) {
            BuiltinRule.COUNTRY_PREFIX -> s.replace(COUNTRY_PREFIX, "")
            BuiltinRule.QUALITY_SUFFIX -> s.replace(QUALITY_TOKEN, " ")
            BuiltinRule.PLUS_ONE -> if ('+' !in s) s else s.replace(PLUS_ONE, " ")
            BuiltinRule.BRACKETS -> s.replace(BRACKETS, " ")
            BuiltinRule.VIP -> if (!s.contains("vip", ignoreCase = true)) s else s.replace(VIP, " ")
        }

        private val WHITESPACE = Regex("""[\s\p{Z}]+""")
        /** `UK:`, `|UK|`, `[UK]`, `UK -` — an upper-case 2–3 letter code at the start. */
        private val COUNTRY_PREFIX = Regex("""^[\s\p{Z}]*(?:\|[A-Z]{2,3}\||\[[A-Z]{2,3}\]|[A-Z]{2,3}[\s\p{Z}]*[:|]|[A-Z]{2,3}[\s\p{Z}]+-)[\s\p{Z}]*""")
        /** Quality and encoding tags are whole tokens and may appear anywhere in provider names. */
        private val QUALITY_TOKEN = Regex("""(?i)(?<![\p{L}\p{N}])(?:FHD|UHD|HD|SD|4K|HEVC|H\.?265|RAW|VIP)(?![\p{L}\p{N}])""")
        private val PLUS_ONE = Regex("""[\s\p{Z}]*\+[\s\p{Z}]*1(?!\d)""")
        private val BRACKETS = Regex("""\([^)]*\)|\[[^\]]*\]|\{[^}]*\}""")
        private val VIP = Regex("""(?i)\[VIP\]|\bVIP\b""")
    }
}

data class NormalizedChannelName(
    val name: String,
    val country: String? = null,
    val ambiguousCountry: Boolean = false,
)

private val COUNTRY_TOKEN = Regex("""(?<![\p{L}\p{N}])([A-Z]{2,4})(?![\p{L}\p{N}])""")
private val QUALITY_OR_ENCODING_TOKEN =
    Regex("""(?i)(?<![\p{L}\p{N}])(?:FHD|UHD|HD|SD|4K|HEVC|H\.?265|RAW|VIP)(?![\p{L}\p{N}])""")
private val CHANNEL_BRACKETS = Regex("""\([^)]*\)|\[[^\]]*\]|\{[^}]*\}""")
private val CHANNEL_SEPARATORS = Regex("""[|:\-]+""")
private val CHANNEL_SYMBOLS = Regex("""[\p{So}]+""")
private val CHANNEL_PLUS_ONE = Regex("""\+[\s\p{Z}]*1(?!\d)""")
private val LETTER_DIGIT_BOUNDARY = Regex("""(?<=[\p{L}])(?=[\p{N}])""")
private val CHANNEL_WHITESPACE = Regex("""[\s\p{Z}]+""")
private val NUMBER_WORDS = mapOf(
    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
)

/** Strip channel-name annotations while preserving every channel number and extracting a country hint. */
fun normaliseChannelName(name: String): NormalizedChannelName {
    val text = Normalizer.normalize(name, Normalizer.Form.NFKC)
    val countries = COUNTRY_TOKEN.findAll(text).mapNotNull { canonicalCountryCode(it.groupValues[1]) }.toSet()
    val clean = text
        .replace(CHANNEL_BRACKETS, " ")
        .replace(QUALITY_OR_ENCODING_TOKEN, " ")
        .replace(CHANNEL_PLUS_ONE, " ")
        .replace(COUNTRY_TOKEN) { match ->
            if (canonicalCountryCode(match.groupValues[1]) != null) " " else match.value
        }
        .replace(CHANNEL_SEPARATORS, " ")
        .replace(CHANNEL_SYMBOLS, " ")
        .replace(LETTER_DIGIT_BOUNDARY, " ")
        .lowercase()
        .split(CHANNEL_WHITESPACE)
        .filter(String::isNotBlank)
        .map { NUMBER_WORDS[it] ?: it }
        .joinToString(" ")
    return NormalizedChannelName(
        name = clean,
        country = countries.singleOrNull(),
        ambiguousCountry = countries.size > 1,
    )
}

/** Picker search fallback for a channel family, dropping numeric channel tokens only. */
fun channelCoreName(name: String): String =
    normaliseChannelName(name).name.split(' ').filterNot { it.all(Char::isDigit) }.joinToString(" ")
