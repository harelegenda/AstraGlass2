package org.imdtv.iptvtv.data.search

import java.text.Normalizer
import java.util.Locale

private val searchWhitespace = Regex("\\s+")
private val sportsCombiningMarks = Regex("\\p{M}+")

/** NFKC (small-letter tags ᴴᴰ ³⁸⁴⁰ᴾ become HD 3840P) then lower case. Accents stay: `tele` doesn't find `Télé`. */
fun foldForSearch(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

/** Folded words of the query; empty for a blank query (which searches nothing). */
fun queryWords(q: String): List<String> = foldForSearch(q).split(searchWhitespace).filter { it.isNotEmpty() }

/** Every word appears somewhere in [folded], in any order. */
fun matchesAll(folded: String, words: List<String>): Boolean = words.all { it in folded }

data class Hit<T>(val item: T, val folded: String, val number: Int? = null)

/** Names starting with the first word first, then by folded name, then by number (none last). */
fun <T> rank(hits: List<Hit<T>>, words: List<String>): List<T> {
    val first = words.firstOrNull().orEmpty()
    return hits.sortedWith(compareBy<Hit<T>>({ !it.folded.startsWith(first) }, { it.folded }, { it.number ?: Int.MAX_VALUE }))
        .map { it.item }
}

/** Sports-only folding, shared by candidate search and the final fixture check. */
fun foldForSports(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    .replace("\u00e4", "ae").replace("\u00f6", "oe").replace("\u00fc", "ue").replace("\u00df", "ss").replace("\u0111", "dj")
    .let { Normalizer.normalize(it, Normalizer.Form.NFD) }.replace(sportsCombiningMarks, "")
