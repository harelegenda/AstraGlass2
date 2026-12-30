package org.imdtv.iptvtv.data.repo

import androidx.room.InvalidationTracker
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.*
import org.imdtv.iptvtv.data.db.*
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.ui.PlaylistLanguages
import org.imdtv.iptvtv.ui.vod.*

enum class VodPlatform(val label: String, val accent: Long, pattern: String) {
    NETFLIX("Netflix", 0xFFE50914, "netflix"),
    HBO("HBO / Max", 0xFF7865EF, "hbo|max[ ._-]+(?:tv|streaming)"),
    PARAMOUNT("Paramount+", 0xFF4389FF, "paramount(?:[ ._-]*plus)?(?:[ ]*\\+)?"),
    DISNEY("Disney+", 0xFF469CFF, "disney(?:[ ._-]*plus)?(?:[ ]*\\+)?"),
    PRIME("Prime Video", 0xFF00A8E1, "prime(?:[ ._-]+video)?|amazon(?:[ ._-]+(?:prime|video))?"),
    APPLE("Apple TV+", 0xFFBFC4CC, "apple(?:[ ._-]*tv)?(?:[ ]*\\+)?"),
    SKY("Sky / Peacock", 0xFFFF9466, "sky(?:[ ._-]*showtime)?|peacock"),
    HULU("Hulu", 0xFF1CE783, "hulu");
    private val regex = Regex("(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    private val maxName = Regex("(?<![\\p{L}\\p{N}])max(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    private val streamingContext = Regex("(?<![\\p{L}\\p{N}])(?:streaming|platforms?|plattformen?|vod|ott)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    fun matches(name: String): Boolean = regex.containsMatchIn(name) ||
        (this == HBO && (name.trim().equals("max", ignoreCase = true) ||
            maxName.containsMatchIn(name) && streamingContext.containsMatchIn(name)))
}

data class PlatformRevision(val catalog: Long, val index: Long)
data class PlatformScope(val platform: VodPlatform, val categories: List<PlatformCategoryRow>, val language: String,
    val namedCategories: Set<Long>, val indexedSeries: Map<Long, List<Long>>, val revision: PlatformRevision,
    val editionCategories: List<PlatformCategoryRow> = categories)
@kotlinx.serialization.Serializable
data class PlatformCandidate(val row: PlatformSeriesIdentityRow, val externalIds: Map<String, String>, val languageTier: Int,
    val conflicting: Boolean = false)
@kotlinx.serialization.Serializable
data class PlatformCatalog(val entries: Map<Kind, List<PlatformCandidate>>, val pending: Set<Kind> = emptySet())

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class VodPlatformRepository(private val db: AppDatabase, private val index: org.imdtv.iptvtv.data.metadata.PlatformNetworkIndex,
    private val lookupIdentity: (suspend (Kind, PlatformSeriesIdentityRow, String) -> Boolean)? = null,
    private val catalogStore: PlatformCatalogStore? = null) {
    private val catalogRevision = MutableStateFlow(0L)
    private val seriesRevision = MutableStateFlow(0L)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preparations = PlatformPreparations(background, catalogStore) { scope, retained, publish ->
        prepareProgressively(scope, retained, publish)
    }

    fun prepared(scope: PlatformScope, parental: Boolean): Flow<PlatformCatalog> {
        selectIdentityPlatform(scope.platform)
        return preparations.observe(scope, parental).onEach { catalog ->
            // Returning to a completed cache must also resume any deferred metadata lookups.
            if (catalog.pending.isEmpty()) withContext(Dispatchers.IO) {
                for ((kind, rows) in catalog.entries) requestIdentityLookups(scope, kind, rows)
            }
        }
    }
    private val lookupGate = kotlinx.coroutines.sync.Mutex()
    private val lookupJobs = mutableMapOf<Kind, Job>()
    private var lookupPlatform: VodPlatform? = null

    @Synchronized private fun selectIdentityPlatform(platform: VodPlatform) {
        if (lookupPlatform == platform) return
        lookupJobs.values.forEach { it.cancel() }
        lookupJobs.clear()
        lookupPlatform = platform
    }

    /** At most one network lookup at a time, two bounded queues for the selected platform.
     * This never blocks catalogue preparation, pages or playback. Attempts survive restarts.
     */
    @Synchronized private fun requestIdentityLookups(scope: PlatformScope, kind: Kind, rows: List<PlatformCandidate>) {
        val lookup = lookupIdentity ?: return
        // An older platform may finish in the background after a new selection.
        if (lookupPlatform != scope.platform) return
        if (lookupJobs[kind]?.isActive == true) return
        val seeds = rows.filterNot { it.conflicting }.sortedBy { it.languageTier }.map { it.row }.distinctBy { it.id }
        lookupJobs[kind] = background.launch {
            var attempts = 0
            for (row in seeds) {
                org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                ensureActive()
                if (!index.needsContentLookup(kind, row)) continue
                lookupGate.lock()
                val attempted = try {
                    if (!index.needsContentLookup(kind, row)) continue
                    val didAttempt = try {
                        withTimeoutOrNull(20_000L) { lookup(kind, row, scope.language) } ?: true
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { true }
                    if (didAttempt) {
                        index.contentAttempted(kind, row)
                        android.util.Log.i("VodPlatforms", "identityLookup kind=$kind title=${row.name}")
                        delay(3_000L)
                    }
                    didAttempt
                } finally { lookupGate.unlock() }
                if (!attempted) break // Policy disabled, syncing, or no TMDB credential.
                attempts++
                if (attempts % 12 == 0) delay(120_000L)
            }
        }
    }
    private data class Snapshot(val serial: Long = 0, val configuration: Long = -1, val network: Long = -1,
        val items: Map<VodPlatform, Map<Long, List<Long>>> = emptyMap())
    private data class State(val revision: PlatformRevision,
        val items: Map<VodPlatform, Map<Long, List<Long>>>)
    private val published = MutableStateFlow(Snapshot())
    private val state = combine(catalogRevision.debounce(250), published, index.configuration) { catalog, snapshot, configuration ->
        val valid = configuration.first && snapshot.configuration == configuration.second
        State(PlatformRevision(catalog, if (valid) snapshot.serial else -configuration.second - 1),
            if (valid) snapshot.items else emptyMap())
    }.stateIn(background, SharingStarted.Eagerly, State(PlatformRevision(0, -1), emptyMap()))
    private val observer = object : InvalidationTracker.Observer("provider", "category", "movie", "series") {
        override fun onInvalidated(tables: Set<String>) {
            catalogRevision.update { it + 1 }
            if ("series" in tables) seriesRevision.update { it + 1 }
            if ("provider" in tables || "category" in tables) index.wakeReconcile()
        }
    }
    // This repository belongs to the application container, as does the database.
    init {
        db.invalidationTracker.addObserver(observer)
        background.launch {
            var lastInput: Pair<Long, Long>? = null
            var nextBuild = 0L
            combine(seriesRevision, index.revision) { series, network -> series to network }
                .conflate().collect {
                    // Never cancel a scan for a metadata ping. Finish it, then process
                    // only the newest pending revision, at most once every 30 seconds.
                    delay((nextBuild - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(250))
                    val input = seriesRevision.value to index.revision.value
                    if (input == lastInput) return@collect
                    val configuration = index.configuration.value
                    if (!configuration.first) { lastInput = input; return@collect }
                    try {
                        org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                        val items = index.catalogue(db, input.first, input.second)
                        if (index.configuration.value == configuration) {
                            val previous = published.value
                            if (previous.configuration != configuration.second || previous.items != items || previous.network != input.second)
                                published.value = Snapshot(previous.serial + 1, configuration.second, input.second, items)
                            lastInput = input
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { android.util.Log.w("VodPlatforms", "Series index refresh failed", e) }
                    nextBuild = android.os.SystemClock.elapsedRealtime() + 30_000L
                }
        }
    }

    fun revisions(): Flow<PlatformRevision> = state.map { it.revision }.distinctUntilChanged()

    fun visibleCategories(parental: Boolean): Flow<List<PlatformCategoryRow>> =
        db.categoryDao().observePlatformCategories(parental).distinctUntilChanged()

    fun observe(parental: Boolean, language: String, only: VodPlatform? = null): Flow<List<PlatformScope>> =
        combine(state, visibleCategories(parental)) { current, cats ->
            VodPlatform.entries.filter { only == null || it == only }.mapNotNull { platform ->
                val named = cats.filter { platform.matches(it.name) }.mapTo(mutableSetOf()) { it.id }
                val indexed = current.items[platform].orEmpty()
                val matching = cats.filter { it.id in named || it.kind == Kind.SERIES && it.id in indexed }
                if (matching.isEmpty()) null else PlatformScope(platform, matching, language, named,
                    indexed.filterKeys { id -> matching.any { it.id == id } }, current.revision, cats)
            }
    }

    /** Scan compact identities off the UI thread, never poster/detail/playback payloads.
     * Named categories and network-index hits share the same title-first language tiers,
     * using original provider names rather than cleaned display names.
     */
    suspend fun prepare(scope: PlatformScope, retained: Map<Kind, List<Long>> = emptyMap()): PlatformCatalog = withContext(Dispatchers.IO) {
        val candidates = mutableMapOf<Kind, MutableList<PlatformCandidate>>()
        for (cat in scope.categories) {
            var after = 0L
            var indexedOffset = 0
            val indexed = scope.indexedSeries[cat.id].orEmpty()
            val useIndex = cat.kind == Kind.SERIES && cat.id !in scope.namedCategories
            while (true) {
                org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                currentCoroutineContext().ensureActive()
                val batch = if (cat.kind == Kind.MOVIE) db.movieDao().platformCandidates(cat.id, after, 100)
                    else if (!useIndex) db.seriesDao().platformCandidates(cat.id, after, 100)
                    else {
                        val ids = indexed.subList(indexedOffset, minOf(indexedOffset + 100, indexed.size))
                        if (ids.isEmpty()) emptyList() else db.seriesDao().platformCandidatesByIds(cat.id, ids)
                    }
                indexedOffset = minOf(indexedOffset + 100, indexed.size)
                if (useIndex && batch.isEmpty() && indexedOffset < indexed.size) continue
                if (batch.isEmpty()) break
                val rows = batch
                val identities = index.confirmedIdentities(rows, cat.kind)
                for (row in rows) {
                    val identity = identities[row.id]
                    val ids = identity?.ids.orEmpty().toMutableMap()
                    // Numeric provider IDs are not TMDB IDs; only explicit IMDb remote IDs are global.
                    if (row.remoteId.matches(Regex("tt\\d+"))) ids.putIfAbsent("IMDB", row.remoteId)
                    candidates.getOrPut(cat.kind) { mutableListOf() }.add(PlatformCandidate(row, ids,
                        PlaylistLanguages.platformTier(scope.language, row.name, cat.name), identity?.conflicting == true))
                }
                after = batch.last().id
                if (if (useIndex) indexedOffset >= indexed.size else batch.size < 100) break
                yield()
            }
        }
        for ((kind, rows) in candidates) {
            requestIdentityLookups(scope, kind, rows)
            addEditions(scope, kind, rows)
        }
        val prepared = candidates.mapValues { (kind, rows) -> deduplicate(rows, retained[kind].orEmpty()) }
        prepared.forEach { (kind, rows) -> logLanguageGroups(scope, kind, rows) }
        PlatformCatalog(prepared)
    }

    /** Publish preferred-language shelves before scanning the entire catalogue for any platform.
     * Each kind progresses independently through 8, 40, then the complete identity catalogue.
     * Other visible movie/series categories are scanned for matching editions before final publication.
     * This uses compact local identities only, never remote requests or playback payloads.
     */
    suspend fun prepareProgressively(scope: PlatformScope, retainedIds: Map<Kind, List<Long>> = emptyMap(),
        onReady: suspend (PlatformCatalog) -> Unit) = withContext(Dispatchers.IO) {
        val publication = kotlinx.coroutines.sync.Mutex()
        val entries = mutableMapOf<Kind, List<PlatformCandidate>>()
        val pending = mutableSetOf(Kind.MOVIE, Kind.SERIES)
        val imdb = Regex("tt\\d+")
        suspend fun publish(kind: Kind, rows: List<PlatformCandidate>, complete: Boolean) {
            publication.lock()
            try {
                entries[kind] = rows
                if (complete) pending.remove(kind)
                onReady(PlatformCatalog(entries.toMap(), pending.toSet()))
            } finally { publication.unlock() }
        }
        coroutineScope {
            for (kind in listOf(Kind.MOVIE, Kind.SERIES)) launch {
                val candidates = mutableListOf<PlatformCandidate>()
                val preferred = mutableListOf<PlatformCandidate>()
                var retained = retainedIds[kind].orEmpty()
                var stage = 8
                var nextCheck = 8
                // Category markers schedule the scan; an explicit title marker can override them.
                val cats = scope.categories.filter { it.kind == kind }.sortedBy {
                    PlaylistLanguages.platformTier(scope.language, "", it.name)
                }
                for (cat in cats) {
                    var after = 0L
                    var offset = 0
                    val indexed = scope.indexedSeries[cat.id].orEmpty()
                    val useIndex = kind == Kind.SERIES && cat.id !in scope.namedCategories
                    while (true) {
                        org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                        currentCoroutineContext().ensureActive()
                        val batch = if (kind == Kind.MOVIE) db.movieDao().platformCandidates(cat.id, after, 100)
                            else if (!useIndex) db.seriesDao().platformCandidates(cat.id, after, 100)
                            else {
                                val ids = indexed.subList(offset, minOf(offset + 100, indexed.size))
                                if (ids.isEmpty()) emptyList() else db.seriesDao().platformCandidatesByIds(cat.id, ids)
                            }
                        offset = minOf(offset + 100, indexed.size)
                        if (batch.isEmpty()) {
                            if (useIndex && offset < indexed.size) continue
                            break
                        }
                        val identities = index.confirmedIdentities(batch, kind)
                        for (row in batch) {
                            val identity = identities[row.id]
                            val ids = identity?.ids.orEmpty().toMutableMap()
                            if (imdb.matches(row.remoteId)) ids.putIfAbsent("IMDB", row.remoteId)
                            val candidate = PlatformCandidate(row, ids,
                                PlaylistLanguages.platformTier(scope.language, row.name, cat.name), identity?.conflicting == true)
                            candidates.add(candidate)
                            // Do not publish ambiguous identities or a foreign-language fallback prematurely.
                            if (stage <= 40 && candidate.languageTier == 0 && !candidate.conflicting) preferred.add(candidate)
                        }
                        while (stage <= 40 && preferred.size >= maxOf(stage, nextCheck)) {
                            val ready = deduplicate(preferred, retained).take(stage)
                            if (ready.size < stage) { nextCheck = maxOf(stage, preferred.size * 2); break }
                            retained = (retained + ready.map { it.row.id }).distinct()
                            publish(kind, ready, false)
                            stage = if (stage == 8) 40 else 41
                            nextCheck = stage
                            if (stage > 40) preferred.clear()
                        }
                        after = batch.last().id
                        if (if (useIndex) offset >= indexed.size else batch.size < 100) break
                        // Once the first grid page is available, leave breathing room for weak devices.
                        if (stage > 40) delay(10) else yield()
                    }
                }
                requestIdentityLookups(scope, kind, candidates)
                addEditions(scope, kind, candidates)
                val ready = deduplicate(candidates, retained)
                logLanguageGroups(scope, kind, ready)
                publish(kind, ready, true)
            }
        }
    }

    private val titlePunctuation = Regex("[^\\p{L}\\p{N}]+")

    private fun editionTitleKey(row: PlatformSeriesIdentityRow): Pair<String, Int>? {
        val title = org.imdtv.iptvtv.data.metadata.metadataSearchTitle(row.name, row.year)
        val year = title.year ?: return null
        val name = java.text.Normalizer.normalize(title.title, java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT).replace(titlePunctuation, " ").trim()
        return name.takeIf { it.isNotBlank() }?.let { it to year }
    }

    /** Platform membership comes from a known seed, never merely from a matching language. */
    private suspend fun addEditions(scope: PlatformScope, kind: Kind, candidates: MutableList<PlatformCandidate>) {
        if (candidates.isEmpty()) return
        val seeds = candidates.toList()
        // Named categories were scanned in full. Indexed categories may still contain unindexed
        // editions, so keep them in the scan and skip only the individual rows already selected.
        val seedIds = seeds.mapTo(mutableSetOf()) { it.row.id }
        val categories = scope.editionCategories.filter { it.kind == kind && it.id !in scope.namedCategories }
            .associateBy { it.id }
        if (categories.isEmpty()) return
        val imdb = Regex("tt\\d+")
        val safeSeeds = seeds.filter { !it.conflicting }
        val identities = safeSeeds.flatMap { seed -> seed.externalIds.map { (source, id) -> (source to id) to seed } }
            .groupBy({ it.first }, { it.second })
        val remote = safeSeeds.filter { it.row.remoteId.isNotBlank() }.groupBy { it.row.providerId to it.row.remoteId }
        val titles = seeds.groupBy { editionTitleKey(it.row) }.filter { (key, rows) ->
            key != null && rows.none { it.conflicting } &&
                rows.flatMap { it.externalIds.entries }.groupBy { it.key }
                    .values.none { ids -> ids.map { it.value }.distinct().size > 1 }
        }
        val before = candidates.size
        val batchSize = if (kind == Kind.MOVIE) 1000 else 100
        // Keep SQLite bind counts bounded and filter categories before allocating rows.
        for (categoryIds in categories.keys.toList().chunked(400)) {
            var after = 0L
            while (true) {
                org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                currentCoroutineContext().ensureActive()
                val batch = if (kind == Kind.MOVIE) db.movieDao().platformEditionCandidates(categoryIds, after, batchSize)
                    else db.seriesDao().platformEditionCandidates(categoryIds, after, batchSize)
                if (batch.isEmpty()) break
                val visible = batch.filter { it.id !in seedIds && it.categoryId in categories }
                val confirmed = index.confirmedIdentities(visible, kind)
                for (row in visible) {
                    val category = categories[row.categoryId] ?: continue
                    val identity = confirmed[row.id]
                    if (identity?.conflicting == true) continue
                    val ids = identity?.ids.orEmpty().toMutableMap()
                    if (imdb.matches(row.remoteId)) ids.putIfAbsent("IMDB", row.remoteId)
                    val matching = (remote[row.providerId to row.remoteId].orEmpty() +
                        ids.flatMap { (source, id) -> identities[source to id].orEmpty() } +
                        editionTitleKey(row)?.let(titles::get).orEmpty()).distinctBy { it.row.id }
                    if (matching.isEmpty() || matching.any { seed ->
                            ids.any { (source, id) -> seed.externalIds[source]?.let { it != id } == true }
                        }) continue
                    candidates.add(PlatformCandidate(row, ids,
                        PlaylistLanguages.platformTier(scope.language, row.name, category.name)))
                }
                after = batch.last().id
                if (batch.size < batchSize) break
                yield()
            }
        }
        // Chunking must not change the previous ID order used to break language-tier ties.
        if (categories.size > 400) candidates.subList(before, candidates.size).sortBy { it.row.id }
        android.util.Log.i("VodPlatforms", "platform=${scope.platform} kind=$kind language=${scope.language} " +
            "seeds=$before matchedVisibleEditions=${candidates.size - before}")
    }

    private fun logLanguageGroups(scope: PlatformScope, kind: Kind, rows: List<PlatformCandidate>) {
        android.util.Log.i("VodPlatforms", "platform=${scope.platform} kind=$kind language=${scope.language} " +
            "app=${rows.count { it.languageTier == 0 }} multi=${rows.count { it.languageTier == 1 }} " +
            "rest=${rows.count { it.languageTier == 2 }}")
        val names = scope.editionCategories.associate { it.id to it.name }
        rows.take(8).forEach { candidate ->
            android.util.Log.i("VodPlatforms", "platform=${scope.platform} kind=$kind tier=${candidate.languageTier} " +
                "title=${candidate.row.name} category=${names[candidate.row.categoryId]}")
        }
    }

    /** Strong identities first; ambiguous title/year buckets never bridge conflicting IDs. */
    private suspend fun deduplicate(input: List<PlatformCandidate>, retained: List<Long> = emptyList()): List<PlatformCandidate> {
        val ranks = retained.withIndex().associate { it.value to it.index }
        val rows = if (retained.isEmpty()) input.sortedBy { it.languageTier } else
            input.sortedWith(compareBy<PlatformCandidate> { it.languageTier }
                .thenBy { ranks[it.row.id] ?: Int.MAX_VALUE })
        val parent = IntArray(rows.size) { it }
        val ids = rows.map { it.externalIds.toMutableMap() }
        fun root(value: Int): Int {
            var at = value
            while (parent[at] != at) { parent[at] = parent[parent[at]]; at = parent[at] }
            return at
        }
        fun merge(a: Int, b: Int) {
            val x = root(a); val y = root(b)
            if (x == y || rows[x].conflicting || rows[y].conflicting ||
                ids[x].any { (source, id) -> ids[y][source]?.let { it != id } == true }) return
            val first = minOf(x, y); val other = maxOf(x, y)
            parent[other] = first; ids[first].putAll(ids[other])
        }
        val external = mutableMapOf<Pair<String, String>, Int>()
        val remote = mutableMapOf<Pair<Long, String>, Int>()
        val titles = mutableMapOf<Pair<String, Int>, MutableList<Int>>()
        val punctuation = Regex("[^\\p{L}\\p{N}]+")
        rows.forEachIndexed { i, candidate ->
            if (i % 100 == 0) currentCoroutineContext().ensureActive()
            for (id in candidate.externalIds.entries) external.putIfAbsent(id.key to id.value, i)?.let { merge(it, i) }
            val row = candidate.row
            if (row.remoteId.isNotBlank()) remote.putIfAbsent(row.providerId to row.remoteId, i)?.let { merge(it, i) }
            val title = org.imdtv.iptvtv.data.metadata.metadataSearchTitle(row.name, row.year)
            val name = java.text.Normalizer.normalize(title.title, java.text.Normalizer.Form.NFKC)
                .lowercase(java.util.Locale.ROOT).replace(punctuation, " ").trim()
            if (name.isNotBlank() && title.year != null) titles.getOrPut(name to title.year) { mutableListOf() }.add(i)
        }
        for (bucket in titles.values) {
            currentCoroutineContext().ensureActive()
            val groups = bucket.map(::root).distinct()
            val known = groups.flatMap { ids[it].entries }.groupBy { it.key }
            if (known.values.any { values -> values.map { it.value }.distinct().size > 1 }) continue
            groups.drop(1).forEach { merge(groups.first(), it) }
        }
        return rows.filterIndexed { i, _ -> root(i) == i }
    }

    suspend fun page(catalog: PlatformCatalog, kind: Kind, offset: Int, limit: Int, parental: Boolean): List<VodItem> = withContext(Dispatchers.IO) {
        val ids = catalog.entries[kind].orEmpty().drop(offset).take(limit).map { it.row.id }
        if (ids.isEmpty()) return@withContext emptyList()
        val rows = if (kind == Kind.MOVIE) db.movieDao().visiblePlatformItems(ids, parental)
            else db.seriesDao().visiblePlatformItems(ids, parental)
        val byId = rows.associateBy { it.id }
        val expected = catalog.entries[kind].orEmpty().drop(offset).take(limit).associateBy { it.row.id }
        ids.mapNotNull { byId[it] }.filter { row ->
            val old = expected[row.id]?.row
            old != null && old.providerId == row.providerId && old.remoteId == row.remoteId &&
                old.categoryId == row.categoryId && old.name == row.name && old.year == row.year
        }.map { VodItem(it.id, kind, it.remoteId, it.name, it.poster, it.year,
            it.rating, it.categoryId, it.streamUrl, it.providerId) }
    }
}
