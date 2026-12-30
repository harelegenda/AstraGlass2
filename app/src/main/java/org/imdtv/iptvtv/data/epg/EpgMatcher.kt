package org.imdtv.iptvtv.data.epg

import androidx.room.withTransaction
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.settings.GuideKind
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ProgrammeEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.EpgLinkEntity
import org.imdtv.iptvtv.data.db.EpgSourceEntity

/** [matched] includes [borrowed]. */
data class MatchResult(val matched: Int, val unmatched: Int, val borrowed: Int = 0)

/** Channel override if set, otherwise its EPG source's offset (spec §4.4). */
fun effectiveOffsetMinutes(channel: ChannelEntity, source: EpgSourceEntity): Int =
    channel.epgOffsetMinutes ?: source.offsetMinutes

/**
 * Resolves each channel's EPG link (spec §4.4), first hit wins: manual link (never touched) →
 * exact tvg-id across sources by priority → normalised name equality across sources by priority.
 * Only changed automatic links are written.
 */
class EpgMatcher(
    private val db: AppDatabase,
    /** Guide source and borrowing settings; read on each rematch so every caller follows them. */
    private val settings: suspend () -> AppSettings = { AppSettings() },
    private val now: () -> Long = System::currentTimeMillis,
    /** The guide URLs the playlist supplies, which tell Playlist from Your EPG sources; null = not known (all Playlist). */
    private val ownUrls: suspend (Long) -> Set<String>? = { null },
) {

    suspend fun rematch(providerId: Long, mode: List<GuideKind>? = null, borrow: Boolean? = null): MatchResult {
        val s = settings()
        return rematchWith(providerId, mode ?: s.guideOrder, borrow ?: s.borrowSiblingGuide, s.guidesOff)
    }

    /**
     * Matching (~46k channels, tens of seconds on a TV box) runs outside any transaction, so user writes (favourites,
     * rename, manual links) aren't queued behind it; only replacing the automatic links is one short transaction.
     */
    private suspend fun rematchWith(providerId: Long, mode: List<GuideKind>, borrow: Boolean, off: Set<String>): MatchResult = withContext(GuideWork) {
        val epg = db.epgDao()
        val clock = System.currentTimeMillis(); val phases = StringBuilder()
        fun phase(name: String) { phases.append(" $name=${System.currentTimeMillis() - clock}") }
        val normaliser = NameNormaliser(db.ruleDao().nameRules(providerId))
        val sources = selectSources(epg.sources(providerId), mode, ownUrls(providerId), off)

        // Per source, in priority order: explicit ids, then strict token-normalised names.
        val ids = ArrayList<Pair<Long, Set<String>>>(sources.size)
        val names = ArrayList<NameIndex>(sources.size)
        for (s in sources) {
            val rows = epg.channels(s.id)
            ids += s.id to rows.mapTo(HashSet()) { it.xmltvId }
            val index = NameIndex(s.id)
            for (r in rows) {
                val key = normaliser.channelName(r.displayName)
                if (key.name.isNotEmpty()) index.names.getOrPut(key.name) { ArrayList() } +=
                    Candidate(r.xmltvId, key.country, key.ambiguousCountry, PLUS_ONE.containsMatchIn(r.displayName))
            }
            names += index
        }

        phase("index")
        val manualLinks = epg.links(providerId).filter { it.manual }
        val manual = manualLinks.mapTo(HashSet()) { it.channelId }
        val channels = db.channelDao().byProvider(providerId)
        // A guide that has run out (provider feeds sometimes stop hours early) gives way to a later source that still has one.
        val live = db.programmeDao().liveKeys(now()).toHashSet()
        phase("live")
        // One low-priority thread (GuideWork), not every core: on every core it starved a playing stream.
        val links = ArrayList(channels.filter { it.id !in manual }.stream().map { c ->
            // Same precedence as before (ids across sources, then names across sources); the first one still on air wins.
            val keys = NameKeys(c.name, normaliser)  // once per channel, not once per source
            val candidates = sequence {
                for (i in ids) byIdIn(c, i)?.let { yield(it) }
                for (n in names) byName(c, keys, n)?.let { yield(it) }
            }
            var first: EpgLinkEntity? = null
            for (l in candidates) {
                if (first == null) first = l
                if (ProgrammeEntity.key(l.sourceId, l.xmltvId) in live) { first = l; break }
            }
            java.util.Optional.ofNullable(first)
        }.filter { it.isPresent }.map { it.get() }.collect(java.util.stream.Collectors.toList()))
        phase("match")
        val borrowed = if (!borrow) emptyList() else {
            val country = db.categoryDao().allKinds(providerId).associate { it.id to it.country }
            borrowSiblings(channels, { ch -> ch.categoryId?.let(country::get) }, links + manualLinks)
        }
        links += borrowed
        db.withTransaction {
            // A manual link made while matching ran wins over the automatic one computed for that channel.
            val (manualLinksNow, autoLinks) = epg.links(providerId).partition { it.manual }
            val manualNow = manualLinksNow.mapTo(HashSet()) { it.channelId }
            // A playlist sync may have removed channels while matching ran outside this transaction.
            val exists = db.channelDao().remoteIds(providerId).mapTo(HashSet()) { it.id }
            val want = links.filter { it.channelId !in manualNow && it.channelId in exists }.associateBy { it.channelId }
            val have = autoLinks.associateBy { it.channelId }
            (have.keys - want.keys).chunked(900).forEach { epg.deleteLinks(it) }
            want.values.filter { have[it.channelId] != it }.chunked(500).forEach { epg.upsertLinks(it) }
            epg.refreshEpgLogos(providerId)
        }
        phase("write")
        android.util.Log.i(EpgImporter.TAG, "rematch $providerId phases (ms, cumulative):$phases")
        val matched = links.size + manual.size
        MatchResult(matched = matched, unmatched = channels.size - matched, borrowed = borrowed.size)
    }

    private class Candidate(val xmltvId: String, val country: String?, val ambiguousCountry: Boolean, val plusOne: Boolean)
    private class NameIndex(val sourceId: Long) {
        val names = HashMap<String, MutableList<Candidate>>()
    }

    /**
     * Per source by priority: an exact name match first, then rule-normalised equality. Rules strip "+1",
     * so "Channel 4" and "Channel 4 +1" share a key; prefer the candidate whose +1-ness matches the channel,
     * falling back to the other (a +1 channel with no +1 guide uses the main guide).
     */
    private fun byIdIn(c: ChannelEntity, ids: Pair<Long, Set<String>>): EpgLinkEntity? =
        c.tvgId?.takeIf { it.isNotBlank() && it in ids.second }?.let { EpgLinkEntity(c.id, ids.first, it, manual = false) }

    private class NameKeys(name: String, normaliser: NameNormaliser) {
        val normalized = normaliser.channelName(name)
        val plusOne = PLUS_ONE.containsMatchIn(name)
    }

    private fun byName(c: ChannelEntity, k: NameKeys, n: NameIndex): EpgLinkEntity? {
        if (k.normalized.name.isEmpty() || k.normalized.ambiguousCountry) return null
        val candidates = n.names[k.normalized.name]?.filterNot { it.ambiguousCountry } ?: return null
        val compatible = candidates.filter { candidate ->
            k.normalized.country == null || candidate.country == null || k.normalized.country == candidate.country
        }
        if (compatible.isEmpty()) return null
        if (k.normalized.country == null && compatible.mapNotNull { it.country }.distinct().size > 1) return null
        val plusOneCandidates = compatible.filter { it.plusOne == k.plusOne }.ifEmpty { compatible }
        val exactCountry = k.normalized.country?.let { country -> plusOneCandidates.filter { it.country == country } }
        val resolved = (exactCountry?.takeIf { it.isNotEmpty() } ?: plusOneCandidates)
            .distinctBy { it.xmltvId }
            .singleOrNull() ?: return null
        return EpgLinkEntity(c.id, n.sourceId, resolved.xmltvId, manual = false)
    }

    private companion object {
        val PLUS_ONE = Regex("""\+\s*1(?!\d)""")
    }
}
