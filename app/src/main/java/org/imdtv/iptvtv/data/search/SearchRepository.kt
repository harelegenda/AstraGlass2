package org.imdtv.iptvtv.data.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.room.InvalidationTracker
import kotlinx.coroutines.flow.update
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.catalogue.isHeaderChannel
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.SearchRow
import org.imdtv.iptvtv.data.db.ProgrammeEntity
import org.imdtv.iptvtv.data.db.SQL_CHUNK
import org.imdtv.iptvtv.data.epg.effectiveOffsetMinutes
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.ui.vod.item

data class Section<T>(val items: List<T>, val total: Int)

/** A guide search result: a programme (on the channel's clock) and the channel showing it. */
data class GuideHit(val ch: ChannelEntity, val p: org.imdtv.iptvtv.data.repo.GuideProgramme)

data class SearchResults(val channels: Section<ChannelEntity>, val movies: Section<VodItem>, val series: Section<VodItem>) {
    companion object { val EMPTY = SearchResults(Section(emptyList(), 0), Section(emptyList(), 0), Section(emptyList(), 0)) }
}

/** Equal shares of ranked matches; unused places go to the remaining playlists, in playlist order. */
internal fun <T> share(lists: List<List<T>>, cap: Int): List<T> {
    val take = IntArray(lists.size)
    var left = cap
    while (left > 0) {
        var added = false
        for (i in lists.indices) if (left > 0 && take[i] < lists[i].size) {
            take[i]++
            left--
            added = true
        }
        if (!added) break
    }
    return lists.flatMapIndexed { i, list -> list.take(take[i]) }
}

/**
 * Name search over the active playlist's visible items (search spec). The folded names are cached per
 * (provider, kind) and rebuilt after any write to the tables they come from (Room's invalidation tracker: a sync,
 * hide/show, rename) or a clean-up list change, so a query is a scan of folded strings in memory, off the main thread.
 */
class SearchRepository(private val db: AppDatabase) {
    internal class SportsContext(
        val channels: Map<Long, ChannelEntity>,
        val categoryNames: Map<Long, String>,
        val names: List<Hit<ChannelEntity>>,
        val sportsNames: Map<Long, String>,
        val links: Map<String, org.imdtv.iptvtv.data.db.EpgLinkEntity>,
        val channelLinks: Map<Long, org.imdtv.iptvtv.data.db.EpgLinkEntity>,
        val sources: Map<Long, org.imdtv.iptvtv.data.db.EpgSourceEntity>,
        val offsets: Map<String, Long>,
        val globalOffsetMinutes: Int,
        val globalOffsetSeconds: Int,
        val slack: Long,
    )

    internal data class SportsQuery(val query: String, val now: Long, val startsBy: Long,
                                    val sports: Boolean, val inDesc: Boolean = true, val cap: Int = 300)

    /** Refresh-local metadata; never retains programme candidates between refreshes. */
    internal suspend fun sportsContext(providerId: Long, strip: List<String>, globalOffsetMinutes: Int, globalOffsetSeconds: Int = 0): SportsContext {
        val categories = db.categoryDao().all(providerId, Kind.LIVE).filter { !it.hidden }
        val visibleCategories = categories.map { it.id }.toSet()
        val entries = index(providerId, Kind.LIVE, strip).filter { it.categoryId in visibleCategories }
        val channels = entries.map { it.id }.chunked(SQL_CHUNK)
            .flatMap { db.channelDao().byIds(it) }.associateBy { it.id }
        val order = entries.withIndex().associate { (i, e) -> e.id to i }
        val channelLinks = db.epgDao().links(providerId).associateBy { it.channelId }
        val links = channelLinks.values.filter { it.channelId in channels }
            .sortedBy { order[it.channelId] }.distinctBy { ProgrammeEntity.key(it.sourceId, it.xmltvId) }
            .associateBy { ProgrammeEntity.key(it.sourceId, it.xmltvId) }
        val sources = db.epgDao().sources(providerId).associateBy { it.id }
        val maxOffset = maxOf(channels.values.maxOfOrNull { kotlin.math.abs(it.epgOffsetMinutes ?: 0) } ?: 0,
            sources.values.maxOfOrNull { kotlin.math.abs(it.offsetMinutes) } ?: 0)
        val offsets = links.mapValues { (_, link) ->
            sources[link.sourceId]?.let { source ->
                (effectiveOffsetMinutes(channels.getValue(link.channelId), source).toLong() + globalOffsetMinutes) * 60_000L + globalOffsetSeconds * 1_000L
            } ?: 0L
        }
        return SportsContext(channels, categories.associate { it.id to it.name }, entries.mapNotNull { e -> channels[e.id]?.let { Hit(it, e.folded, e.number) } },
            entries.associate { it.id to foldForSports(it.folded) },
            links, channelLinks, sources, offsets, globalOffsetMinutes, globalOffsetSeconds,
            (maxOffset + kotlin.math.abs(globalOffsetMinutes)) * 60_000L + kotlin.math.abs(globalOffsetSeconds * 1_000L))
    }

    internal suspend fun sportsProgramme(context: SportsContext, channel: ChannelEntity, now: Long): org.imdtv.iptvtv.data.repo.GuideProgramme? {
        val link = context.channelLinks[channel.id] ?: return null
        val source = context.sources[link.sourceId] ?: return null
        val offset = (effectiveOffsetMinutes(channel, source).toLong() + context.globalOffsetMinutes) * 60_000L + context.globalOffsetSeconds * 1_000L
        return db.programmeDao().window(listOf(ProgrammeEntity.key(link.sourceId, link.xmltvId)), now - offset, now + 1 - offset)
            .firstOrNull()?.let { org.imdtv.iptvtv.data.repo.GuideProgramme(it.title, it.desc ?: it.subTitle,
                it.episodeNum, it.start + offset, it.stop + offset, it.ageRating, it.subTitle, it.episodeSystem) }
    }

    internal fun sportsChannels(context: SportsContext, query: String, sports: Boolean, cap: Int = 100): List<ChannelEntity> {
        val words = queryWords(if (sports) foldForSports(query) else query)
        if (words.isEmpty()) return emptyList()
        return rank(context.names.filter { matchesAll(if (sports) context.sportsNames.getValue(it.item.id) else it.folded, words) }, words).take(cap)
    }

    /** One paged EPG traversal for every query in a playlist. Only capped matches survive each page. */
    internal suspend fun sportsGuide(context: SportsContext, queries: List<SportsQuery>): Map<SportsQuery, List<GuideHit>> =
        withContext(Dispatchers.Default) {
            val words = queries.distinct().associateWith { queryWords(if (it.sports) foldForSports(it.query) else it.query) }
                .filter { (q, w) -> q.cap > 0 && w.isNotEmpty() }
            if (words.isEmpty() || context.links.isEmpty()) return@withContext emptyMap()
            val comparator = compareBy<GuideHit> { it.p.start }
            val matches = words.keys.associateWith { java.util.PriorityQueue(comparator.reversed()) }
            val from = if (words.keys.any { !it.inDesc }) Long.MIN_VALUE
                else words.keys.minOf { it.startsBy - 86_400_000L } - context.slack
            val until = if (words.keys.any { !it.inDesc }) Long.MAX_VALUE
                else words.keys.maxOf { it.startsBy } + context.slack
            val now = words.keys.minOf { it.now } - context.slack
            for (keys in context.links.keys.chunked(SQL_CHUNK)) {
                var afterKey = ""
                var afterStart = Long.MIN_VALUE
                var afterId = Long.MIN_VALUE
                do {
                    val page = db.programmeDao().sportsPage(keys, now, from, until, afterKey, afterStart, afterId, 256)
                    for (row in page) {
                        val channel = context.channels[context.links[row.epgChannelKey]?.channelId] ?: continue
                        val offset = context.offsets.getValue(row.epgChannelKey)
                        val start = row.start + offset
                        val stop = row.stop + offset
                        // Normalize each requested text variant once, independent of the number of team aliases/games.
                        var title: String? = null
                        var text: String? = null
                        var sportsTitle: String? = null
                        var sportsText: String? = null
                        var hit: GuideHit? = null
                        for ((q, w) in words) {
                            if (stop <= q.now || (q.inDesc && (row.start < q.startsBy - 86_400_000L - context.slack ||
                                row.start > q.startsBy + context.slack))) continue
                            val queue = matches.getValue(q)
                            if (queue.size >= q.cap && start >= requireNotNull(queue.peek()).p.start) continue
                            val folded = when {
                                q.sports && q.inDesc -> sportsText ?: foldForSports(row.title + " " + row.desc.orEmpty()).also { sportsText = it }
                                q.sports -> sportsTitle ?: foldForSports(row.title).also { sportsTitle = it }
                                q.inDesc -> text ?: foldForSearch(row.title + " " + row.desc.orEmpty()).also { text = it }
                                else -> title ?: foldForSearch(row.title).also { title = it }
                            }
                            if (!matchesAll(folded, w)) continue
                            val found = hit ?: GuideHit(channel, org.imdtv.iptvtv.data.repo.GuideProgramme(
                                row.title, row.desc ?: row.subTitle, row.episodeNum, start, stop,
                                row.ageRating, row.subTitle, row.episodeSystem)).also { hit = it }
                            if (queue.size == q.cap) queue.poll()
                            queue.add(found)
                        }
                    }
                    page.lastOrNull()?.let { afterKey = it.epgChannelKey; afterStart = it.start; afterId = it.id }
                } while (page.size == 256)
            }
            matches.mapValues { (_, queue) -> queue.sortedWith(comparator) }
        }

    /** Bumped by every write that could change results; screens re-run their query on it. */
    val version = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Writes per table, so a channel write (logo/guide rematch) rebuilds only the channel index. */
    private val writes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    init {
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(arrayOf("provider", "category", "channel", "movie", "series")) {
            override fun onInvalidated(tables: Set<String>) {
                tables.forEach { t -> writes.merge(t, 1L, Long::plus) }
                version.update { it + 1 }
            }
        })
    }

    /** Writes seen so far to [table] ("category", "channel"…), for callers caching their own results. */
    fun writesTo(table: String): Long = writes[table] ?: 0

    private fun tableOf(kind: Kind) = when (kind) { Kind.LIVE -> "channel"; Kind.MOVIE -> "movie"; Kind.SERIES -> "series" }

    private class Entry(val id: Long, val folded: String, val number: Int?, val categoryId: Long?)
    private class Index(val key: String, val entries: List<Entry>)

    private val lock = Mutex()
    private val cache = HashMap<Pair<Long, Kind>, Index>()
    suspend fun releaseVodCaches() = lock.withLock {
        cache.keys.removeAll { it.second != Kind.LIVE }
    }

    /** Builds the indexes ahead of the first query (about 4 s for the whole catalogue on a Chromecast). */
    suspend fun warm(providerId: Long, strip: List<String>, kinds: List<Kind> = Kind.entries) =
        withContext(Dispatchers.Default) { kinds.forEach { index(providerId, it, strip) } }

    /** Channels from [providerId]; movies and series from every playlist [vod] gives (that one's matches first). */
    suspend fun universal(providerId: Long, strip: List<String>, query: String, cap: Int = 50,
                          sports: Boolean = false, vod: suspend (Kind) -> List<Long> = { listOf(providerId) }): SearchResults = withContext(Dispatchers.Default) {
        val words = queryWords(if (sports) foldForSports(query) else query)
        if (words.isEmpty()) return@withContext SearchResults.EMPTY
        val ch = find(providerId, Kind.LIVE, strip, words, null, sports)
        val mv = vod(Kind.MOVIE).map { find(it, Kind.MOVIE, strip, words, null) }
        val se = vod(Kind.SERIES).map { find(it, Kind.SERIES, strip, words, null) }
        SearchResults(
            Section(load(ch.take(cap)) { db.channelDao().byIds(it).associateBy { c -> c.id } }, ch.size),
            Section(load(share(mv, cap)) { db.movieDao().byIds(it).associate { m -> m.id to m.item() } }, mv.sumOf { it.size }),
            Section(load(share(se, cap)) { db.seriesDao().byIds(it).associate { s -> s.id to s.item() } }, se.sumOf { it.size }),
        )
    }

    /**
     * Programmes not yet ended whose title has every word, on the playlist's searchable channels, soonest first (at most
     * [cap]). A guide channel shown by several channels (HD and SD) lists once, on the best-ranked of them.
     */
    suspend fun guide(providerId: Long, strip: List<String>, query: String, now: Long, cap: Int = 300,
                      /** SportsHub: descriptions count too, and only programmes starting by [startsBy] (and at most a day before). */
                      inDesc: Boolean = false, startsBy: Long = Long.MAX_VALUE / 2, sports: Boolean = false,
                      globalOffsetMinutes: Int = 0, globalOffsetSeconds: Int = 0): List<GuideHit> = withContext(Dispatchers.Default) {
        val words = queryWords(if (sports) foldForSports(query) else query)
        if (words.isEmpty()) return@withContext emptyList()
        if (sports) {
            val context = sportsContext(providerId, strip, globalOffsetMinutes, globalOffsetSeconds)
            val request = SportsQuery(query, now, startsBy, sports = true, inDesc = inDesc, cap = cap)
            return@withContext sportsGuide(context, listOf(request))[request].orEmpty()
        }
        val order = index(providerId, Kind.LIVE, strip).withIndex().associate { (i, e) -> e.id to i }
        val links = order.keys.chunked(SQL_CHUNK).flatMap { db.epgDao().linksFor(it) }
            .sortedBy { order[it.channelId] }.distinctBy { ProgrammeEntity.key(it.sourceId, it.xmltvId) }
        if (links.isEmpty()) return@withContext emptyList()
        val byKey = links.associateBy { ProgrammeEntity.key(it.sourceId, it.xmltvId) }
        // shortcut: SQLite LIKE folds ASCII case only, so the longest word narrows in SQL and the rest (and non-ASCII case) are checked here.
        val longest = words.maxBy { it.length }
        val pattern = "%" + longest.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val sources = db.epgDao().sources(providerId).associateBy { it.id }
        // Rows are on the guide's clock until shifted below: widen by the largest offset, so none ending "now" is missed.
        val maxExistingOffset = maxOf(db.channelDao().maxEpgOffset(providerId), sources.values.maxOfOrNull { kotlin.math.abs(it.offsetMinutes) } ?: 0)
        val slack = (maxExistingOffset + kotlin.math.abs(globalOffsetMinutes)) * 60_000L + kotlin.math.abs(globalOffsetSeconds * 1_000L)
        val rows = byKey.keys.chunked(SQL_CHUNK).flatMap { if (inDesc) db.programmeDao().searchWithDesc(it, now - slack, pattern, cap, startsBy - 86_400_000L - slack, startsBy + slack) else db.programmeDao().search(it, now - slack, pattern, cap) }
            .filter { matchesAll(foldForSearch(if (inDesc) it.title + " " + it.desc.orEmpty() else it.title), words) }
        val channels = rows.mapNotNull { byKey[it.epgChannelKey]?.channelId }.distinct().chunked(SQL_CHUNK).flatMap { db.channelDao().byIds(it) }.associateBy { it.id }
        rows.mapNotNull { r ->
            val ch = channels[byKey[r.epgChannelKey]?.channelId] ?: return@mapNotNull null
            val off = sources[r.sourceId]?.let { (effectiveOffsetMinutes(ch, it).toLong() + globalOffsetMinutes) * 60_000L + globalOffsetSeconds * 1_000L } ?: 0L
            GuideHit(ch, org.imdtv.iptvtv.data.repo.GuideProgramme(r.title, r.desc ?: r.subTitle, r.episodeNum, r.start + off, r.stop + off, r.ageRating, r.subTitle, r.episodeSystem))
        }.filter { it.p.stop > now }.sortedBy { it.p.start }.take(cap)
    }

    /** Each playlist uses its own clean-up rules; one cap applies after globally sorting the hits. */
    suspend fun guide(playlists: List<Pair<Long, List<String>>>, query: String, now: Long,
                      cap: Int = 100, globalOffsetMinutes: Int = 0, globalOffsetSeconds: Int = 0): List<GuideHit> =
        playlists.flatMap { (id, strip) ->
            guide(id, strip, query, now, cap = cap, globalOffsetMinutes = globalOffsetMinutes, globalOffsetSeconds = globalOffsetSeconds)
        }.sortedBy { it.p.start }.take(cap)

    /** [categoryId] null = every visible item of [kind]. No cap. */
    suspend fun inCategory(providerId: Long, kind: Kind, categoryId: Long?, query: String): List<VodItem> {
        val words = queryWords(query)
        if (words.isEmpty()) return emptyList()
        val ids = find(providerId, kind, emptyList(), words, categoryId)
        return withContext(Dispatchers.Default) { ids.chunked(500).flatMap { part ->
            load(part) { if (kind == Kind.MOVIE) db.movieDao().byIds(it).associate { m -> m.id to m.item() } else db.seriesDao().byIds(it).associate { s -> s.id to s.item() } }
        } }
    }

    /** Ranked ids of the matches. */
    private suspend fun find(providerId: Long, kind: Kind, strip: List<String>, words: List<String>, categoryId: Long?, sports: Boolean = false): List<Long> {
        val entries = index(providerId, kind, strip)
        return withContext(Dispatchers.Default) {
            val hits = entries.filter { (categoryId == null || it.categoryId == categoryId) && matchesAll(if (sports) foldForSports(it.folded) else it.folded, words) }
            rank(hits.map { Hit(it.id, it.folded, it.number) }, words)
        }
    }

    private suspend fun index(providerId: Long, kind: Kind, strip: List<String>): List<Entry> = lock.withLock {
        // Read before loading: a write during the build bumps it again, so the next query rebuilds.
        val key = listOf("provider", "category", tableOf(kind)).joinToString(",") { "${writes[it] ?: 0}" } + "|" + (if (kind == Kind.LIVE) strip.joinToString("\u001f") else "")
        cache[providerId to kind]?.takeIf { it.key == key }?.let { return it.entries }
        val rows: List<SearchRow> = when (kind) {
            Kind.LIVE -> db.channelDao().searchable(providerId)
            Kind.MOVIE -> db.movieDao().searchable(providerId)
            Kind.SERIES -> db.seriesDao().searchable(providerId)
        }
        val entries = withContext(Dispatchers.Default) {
            rows.mapNotNull { r ->
                when {
                    kind != Kind.LIVE -> Entry(r.id, foldForSearch(r.name), null, r.categoryId)
                    isHeaderChannel(r.name) -> null // "#### SKY CINEMA ####" divider rows are not channels
                    // Shown name first (ranking reads its start), then the provider name so a stripped tag still matches.
                    else -> Entry(r.id, foldForSearch(displayName(r.name, r.customName, strip)) + " " + foldForSearch(r.name), r.number, r.categoryId)
                }
            }
        }
        cache[providerId to kind] = Index(key, entries)
        entries
    }

    /** Full rows for [ids], kept in [ids] order. */
    private suspend fun <T> load(ids: List<Long>, fetch: suspend (List<Long>) -> Map<Long, T>): List<T> {
        if (ids.isEmpty()) return emptyList()
        val byId = fetch(ids)
        return ids.mapNotNull { byId[it] }
    }
}
