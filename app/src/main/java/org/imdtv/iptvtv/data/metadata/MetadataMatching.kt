package org.imdtv.iptvtv.data.metadata

import java.text.Normalizer
import java.util.Locale
import org.imdtv.iptvtv.data.model.Kind

internal fun validMetadataYear(year: Int?): Int? = year?.takeIf { it in 1800..2099 }

/** Genre evidence is positive only, and capped at one bonus regardless of tag count. */
internal fun metadataGenres(value: String?, kind: Kind): Set<Int> {
    val aliases = listOf(
        "animation|animationsfilm|animacija|animirani|animirani film" to 16,
        "horror|horor" to 27,
        "comedy|komodie|komoedie|komedija" to 35,
        "documentary|dokumentarfilm|dokumentarac|dokumentarni|dokumentarni film" to 99,
        "drama" to 18,
        "action|actionfilm|akcija|akcioni|akcijski" to 28,
        "thriller|triler" to 53,
        "sci-fi|sci fi|science fiction|sf|naucna fantastika|znanstvena fantastika" to 878,
        "romance|romantik|romanze|romantika|romanticni" to 10749,
        "crime|krimi|kriminal|kriminalisticki" to 80,
        "family|familie|familienfilm|porodicni|obiteljski" to 10751,
        "adventure|abenteuer|avantura|avanturisticki|pustolovni" to 12
    )
    val lookup = aliases.flatMap { (names, id) -> names.split('|').map { it to id } }.toMap()
    return value.orEmpty().split(Regex("[,/|;]")).mapNotNull { token ->
        val normalized = Normalizer.normalize(token.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace('\u0111', 'd').replace(Regex("\\s+"), " ")
        lookup[normalized]?.let { id ->
            if (kind == Kind.MOVIE) id else when (id) {
                28, 12 -> 10759 // TV combines Action & Adventure.
                878 -> 10765 // TV combines Sci-Fi & Fantasy.
                27, 53, 10749 -> null // No corresponding standalone TV genre.
                else -> id
            }
        }
    }.toSet()
}
