package org.imdtv.iptvtv.ui.home

import androidx.annotation.StringRes
import java.text.Normalizer
import java.util.Locale
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.settings.HomeContentType

enum class HomeGenre(@StringRes val labelRes: Int) {
    ACTION(R.string.set_home_genre_action),
    COMEDY(R.string.set_home_genre_comedy),
    THRILLER(R.string.set_home_genre_thriller),
    SCIFI_FANTASY(R.string.set_home_genre_scifi_fantasy),
    DRAMA(R.string.set_home_genre_drama),
    HORROR(R.string.set_home_genre_horror),
    DOCUMENTARY(R.string.set_home_genre_documentary),
    ANIMATION_FAMILY(R.string.set_home_genre_animation_family),
    CRIME(R.string.set_home_genre_crime)
}

object HomeContentFilter {
    fun allows(type: HomeContentType, kind: Kind) = when (type) {
        HomeContentType.BOTH -> kind == Kind.MOVIE || kind == Kind.SERIES
        HomeContentType.MOVIES_ONLY -> kind == Kind.MOVIE
        HomeContentType.SERIES_ONLY -> kind == Kind.SERIES
    }
    private fun normalize(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT).replace('ı', 'i').replace('đ', 'd'), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private val aliases = mapOf(
        "ACTION" to "action|aktion|akcija|akcioni|akcijski|accion|azione|actie|akcja|acao|actiune|aksiyon|aksion|δραση",
        "COMEDY" to "comedy|komodie|komedija|comedie|comedia|commedia|komedie|komedi|κωμωδια",
        "THRILLER" to "thriller|triler|suspense|suspans|gerilim|θριλερ",
        "SCIFI_FANTASY" to "sciencefiction|fantashkence|fantezie|fantazija|science fiction|sci fi|scifi|fantasy|fantasie|fantastique|fantastica|fantastico|fantascienza|fantastika|ficcao cientifica|ciencia ficcion|naucna fantastika|znanstvena fantastika|bilim kurgu|fantastik|shkencore|fantazi|sf|επιστημονικη φαντασια|φαντασια",
        "DRAMA" to "dramat|drama|drame|dramma|dram|δραμα",
        "HORROR" to "skrack|horror|horor|horreur|terror|orrore|groaza|korku|tmerr|τρομου",
        "DOCUMENTARY" to "dokumentar|documentary|documentaries|dokumentation|dokumentarfilm|dokumentarci|dokumentarni|documentaire|documental|documentario|dokumentalny|documentar|dokumentar|belgesel|ντοκιμαντερ",
        "ANIMATION_FAMILY" to "animacion|familijne|animation|animated|family|familie|familien|animacija|animirani|porodicni|obiteljski|dessin anime|famille|animacion|familia|animazione|famiglia|animatie|gezin|animacja|rodzinny|animacao|animerat|familj|animasyon|aile|animuar|familjar|crtani|οικογενειακη|κινουμενα σχεδια",
        "CRIME" to "poliziesco|kriminalare|crima|kryminal|crime|krimi|kriminal|kriminalisticki|kriminalisticka|policier|crimen|crimine|misdaad|kryminal|kryminalny|criminal|suc|krim|kriminalistik|εγκλημα|αστυνομικα"
    ).mapValues { (_, words) -> words.split('|').map(::normalize) }
    private fun resolve(value: String?): Set<String> {
        val text = " " + normalize(value.orEmpty()) + " "
        return aliases.filterValues { words -> words.any { " $it " in text } }.keys
    }
    fun matches(selected: Set<String>, metadata: String?, category: String?): Boolean {
        if (selected.isEmpty()) return true
        val genres = resolve(metadata).ifEmpty { resolve(category) }
        return genres.any { it in selected }
    }
}
