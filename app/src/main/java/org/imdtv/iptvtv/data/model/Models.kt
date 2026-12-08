package org.imdtv.iptvtv.data.model

/** Source-level models produced by a [org.imdtv.iptvtv.data.source.PlaylistSource]. */

enum class Kind { LIVE, MOVIE, SERIES }

enum class StreamFormat { TS, HLS }

data class Category(val remoteId: String, val name: String, val kind: Kind) : java.io.Serializable

data class Channel(
    val remoteId: String,
    val categoryRemoteId: String?,
    val name: String,
    val logo: String?,
    val number: Int?,
    val tvgId: String?,
    val streamUrl: String,
    val drm: org.imdtv.iptvtv.data.source.Drm? = null,
    /** Days of past programmes the provider keeps (Xtream tv_archive_duration); null = no catch-up. */
    val archiveDays: Int? = null,
    /** M3U catch-up, packed "type|template"; see ChannelEntity. */
    val catchupSource: String? = null,
) : java.io.Serializable

data class Movie(
    val remoteId: String,
    val categoryRemoteId: String?,
    val name: String,
    val poster: String?,
    val year: Int?,
    val rating: Double?,
    val streamUrl: String?,
    /** When the provider added it (epoch ms); null = it doesn't say (M3U). */
    val added: Long? = null,
) : java.io.Serializable

data class Series(
    val remoteId: String,
    val categoryRemoteId: String?,
    val name: String,
    val poster: String?,
    val year: Int?,
    val rating: Double?,
    /** When the provider added or last changed it (epoch ms); null = it doesn't say. */
    val added: Long? = null,
) : java.io.Serializable

data class Episode(
    val remoteId: String,
    val season: Int,
    val number: Int,
    val title: String,
    val plot: String?,
    val thumb: String?,
    val durationSecs: Int?,
    val streamUrl: String,
)

internal fun episodeCoordinates(season: Int, number: Int, title: String): Pair<Int, Int> {
    val parsed = Regex("""(?i)\bS\s*(\d{1,3})\s*E\s*(\d{1,3})\b""").find(title)
        ?.let { it.groupValues[1].toIntOrNull() to it.groupValues[2].toIntOrNull() }
    return (season.takeIf { it > 0 } ?: parsed?.first ?: season) to
        (number.takeIf { it > 0 } ?: parsed?.second ?: number)
}

data class SeriesDetail(
    val series: Series,
    val backdrop: String?,
    val plot: String?,
    val genre: String?,
    val episodes: List<Episode>,
    val tmdbId: Int? = null,
)

data class MovieDetail(
    val movie: Movie,
    val backdrop: String?,
    val plot: String?,
    val genre: String?,
    val director: String?,
    val cast: String?,
    val durationSecs: Int?,
    /** Picture height from the provider's info, when it gives one. */
    val height: Int? = null,
    val tmdbId: Int? = null,
    val imdbId: String? = null,
    val metadataTitle: String? = null,
)
