package org.imdtv.iptvtv.data.repo

import androidx.room.InvalidationTracker
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val namedCategories: Set<Long>, val indexedSeries: Map<Long, List<Long>>, val revision: PlatformRevision)
data class PlatformPage(val items: List<VodItem>, val category: Int, val after: Long, val done: Boolean)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class VodPlatformRepository(private val db: AppDatabase, private val index: org.imdtv.iptvtv.data.metadata.PlatformNetworkIndex) {
    private val catalogRevision = MutableStateFlow(0L)
    private val observer = object : InvalidationTracker.Observer("provider", "category", "movie", "series") {
        override fun onInvalidated(tables: Set<String>) { catalogRevision.update { it + 1 } }
    }
    // This repository belongs to the application container, as does the database.
    init { db.invalidationTracker.addObserver(observer) }

    fun revisions(): Flow<PlatformRevision> = combine(catalogRevision, index.revision) { catalog, network ->
        PlatformRevision(catalog, network)
    }.distinctUntilChanged()

    fun observe(parental: Boolean, language: String, only: VodPlatform? = null): Flow<List<PlatformScope>> = revisions().mapLatest { revision ->
        withContext(Dispatchers.IO) {
            val cats = db.categoryDao().platformCategories(parental)
            val local = index.catalogue(db, revision.catalog, revision.index)
            VodPlatform.entries.filter { only == null || it == only }.mapNotNull { platform ->
                val named = cats.filter { platform.matches(it.name) }.mapTo(mutableSetOf()) { it.id }
                val indexed = local[platform].orEmpty()
                val matching = cats.filter { it.id in named || it.kind == Kind.SERIES && it.id in indexed }
                if (matching.isEmpty()) null else PlatformScope(platform, matching, language, named,
                    indexed.filterKeys { id -> matching.any { it.id == id } }, revision)
            }
        }
    }

    suspend fun page(scope: PlatformScope, kind: Kind?, limit: Int = 40, category: Int = 0, after: Long = 0): PlatformPage = withContext(Dispatchers.IO) {
        val cats = scope.categories.filter { kind == null || it.kind == kind }
        if (cats.isEmpty()) return@withContext PlatformPage(emptyList(), 0, 0, true)
        val out = mutableListOf<VodItem>()
        var index = category
        var cursor = after
        while (index < cats.size * 2 && out.size < limit) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val cat = cats[index % cats.size]
            val rows = if (cat.kind == Kind.MOVIE) db.movieDao().platformPage(cat.id, cursor, 100).map { VodItem(it.id, cat.kind, it.remoteId, it.name, it.poster, it.year, it.rating, it.categoryId, it.streamUrl, it.providerId) }
                else (if (cat.id in scope.namedCategories) db.seriesDao().platformPage(cat.id, cursor, 100)
                    else {
                        val ids = scope.indexedSeries[cat.id].orEmpty()
                        val start = ids.binarySearch(cursor).let { if (it >= 0) it + 1 else -it - 1 }
                        val batch = ids.subList(start, minOf(start + 100, ids.size))
                        if (batch.isEmpty()) emptyList() else db.seriesDao().platformIndexedPage(cat.id, batch)
                    }).map { VodItem(it.id, cat.kind, it.remoteId, it.name, it.poster, it.year, it.rating, it.categoryId, it.streamUrl, it.providerId) }
            if (rows.isEmpty()) { index++; cursor = 0; continue }
            for (item in rows) {
                cursor = item.id
                val preferred = PlaylistLanguages.platformMatches(scope.language, item.name, cat.name)
                if ((index < cats.size) == preferred) out.add(item)
                if (out.size == limit) break
            }
        }
        PlatformPage(out, index, cursor, index >= cats.size * 2)
    }
}
