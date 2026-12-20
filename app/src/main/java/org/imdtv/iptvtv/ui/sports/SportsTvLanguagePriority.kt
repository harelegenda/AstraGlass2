package org.imdtv.iptvtv.ui.sports

import android.content.Context
import org.imdtv.iptvtv.ui.AppLanguage
import org.imdtv.iptvtv.ui.PlaylistLanguages

internal fun sportsTvEffectiveLanguage(context: Context): String =
    AppLanguage.run { refresh(context); effectiveLanguage.value }

/** An unambiguous channel token overrides the category; ambiguous channel names use the category. */
internal fun sportsTvDetectedLanguages(channelName: String, categoryName: String): Set<String> {
    val channelLanguages = PlaylistLanguages.languages(channelName)
    if (channelLanguages.size == 1) return channelLanguages
    return PlaylistLanguages.languages(categoryName)
}

internal fun sportsTvMatchesLanguage(language: String, channelName: String, categoryName: String): Boolean =
    language in sportsTvDetectedLanguages(channelName, categoryName)

internal data class SportsTvCandidates(
    val preferred: List<PickableChannel>,
    val fallback: List<PickableChannel>,
    val general: List<PickableChannel>,
)

/** Filtering preserves the existing category/channel order within each tier. */
internal fun sportsTvCandidates(channels: List<PickableChannel>, language: String): SportsTvCandidates {
    val (sports, general) = channels.partition { isSportsCategoryOrChannel(it.categoryName, it.channel.name) }
    val (preferred, fallback) = sports.partition { sportsTvMatchesLanguage(language, it.channel.name, it.categoryName) }
    return SportsTvCandidates(preferred.take(80), fallback.take(60),
        general.filter { sportsTvMatchesLanguage(language, it.channel.name, it.categoryName) }.take(40))
}
