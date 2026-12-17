package org.imdtv.iptvtv.data.repo

import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProgrammeEntity
import org.imdtv.iptvtv.data.db.SQL_CHUNK
import org.imdtv.iptvtv.data.epg.effectiveOffsetMinutes

/** A programme on a channel's own clock (EPG offset already applied). */
data class GuideProgramme(val title: String, val desc: String?, val episodeNum: String?, val start: Long, val stop: Long, val ageRating: Int? = null,
    val subTitle: String? = null, val episodeSystem: String? = null)

class GuideRepository(private val db: AppDatabase) {
    /** Programmes overlapping [from, to) per channel id, in start order. Unlinked channels are absent. */
    suspend fun programmes(
        providerId: Long, channels: List<ChannelEntity>, from: Long, to: Long, globalOffsetMinutes: Int = 0, globalOffsetSeconds: Int = 0,
    ): Map<Long, List<GuideProgramme>> {
        val links = channels.map { it.id }.chunked(SQL_CHUNK).flatMap { db.epgDao().linksFor(it) }.associateBy { it.channelId }
        val sources = db.epgDao().sources(providerId).associateBy { it.id }
        val offsets = channels.mapNotNull { c ->
            val l = links[c.id] ?: return@mapNotNull null
            val s = sources[l.sourceId] ?: return@mapNotNull null
            c.id to (ProgrammeEntity.key(l.sourceId, l.xmltvId) to
                ((effectiveOffsetMinutes(c, s).toLong() + globalOffsetMinutes) * 60_000L + globalOffsetSeconds * 1_000L))
        }.toMap()
        if (offsets.isEmpty()) return emptyMap()
        // Widen the minute-based window by the fine adjustment, even when their signs differ.
        val slack = offsets.values.maxOf { kotlin.math.abs(it.second - globalOffsetSeconds * 1_000L) } +
            kotlin.math.abs(globalOffsetSeconds * 1_000L)
        val byKey = offsets.values.map { it.first }.distinct().chunked(SQL_CHUNK)
            .flatMap { db.programmeDao().window(it, from - slack, to + slack) }
            .groupBy { it.epgChannelKey }
        return offsets.mapValues { (_, ko) ->
            val (key, off) = ko
            byKey[key].orEmpty().map { GuideProgramme(it.title, it.desc ?: it.subTitle, it.episodeNum, it.start + off, it.stop + off, it.ageRating, it.subTitle, it.episodeSystem) }
                .filter { it.stop > from && it.start < to }
                .sortedBy { it.start }
        }
    }
}
