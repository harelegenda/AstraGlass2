package org.imdtv.iptvtv.data.repo

import androidx.room.InvalidationTracker
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.data.db.*
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.ui.PlaylistLanguages
import org.imdtv.iptvtv.ui.vod.*

enum class VodPlatform(val label: String, val accent: Long, pattern: String) {
    NETFLIX("Netflix", 0xFFE50914, "netflix"),
    HBO("HBO / Max", 0xFF7865EF, "hbo|max[ ._-]+(?:tv|streaming)"),
    PARAMOUNT("Paramount+", 0xFF4389FF, "paramount(?:[ ]*\\+)?"),
    DISNEY("Disney+", 0xFF469CFF, "disney(?:[ ]*\\+)?"),
    PRIME("Prime Video", 0xFF00A8E1, "prime[ ._-]+video|amazon[ ._-]+prime"),
    APPLE("Apple TV+", 0xFFBFC4CC, "apple[ ._-]+tv[ ]*\\+|apple[ ]*\\+"),
    SKY("Sky / Peacock", 0xFFFF9466, "sky|peacock"),
    HULU("Hulu", 0xFF1CE783, "hulu");
    private val regex = Regex("(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    fun matches(name: String) = regex.containsMatchIn(name)
}

data class PlatformScope(val platform: VodPlatform, val categories: List<PlatformCategoryRow>, val language: String, val preferred: Boolean)
data class PlatformPage(val items: List<VodItem>, val category: Int, val after: Long, val done: Boolean)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class VodPlatformRepository(private val db: AppDatabase) {
    private fun revisions() = callbackFlow {
        val observer = object : InvalidationTracker.Observer("provider", "category", "movie", "series") {
            override fun onInvalidated(tables: Set<String>) { trySend(Unit) }
        }
        db.invalidationTracker.addObserver(observer)
        trySend(Unit)
        awaitClose { db.invalidationTracker.removeObserver(observer) }
    }.conflate().debounce(250)

    fun observe(parental: Boolean, language: String, resolveLanguage: Boolean = false, only: VodPlatform? = null): Flow<List<PlatformScope>> = revisions().mapLatest {
        withContext(Dispatchers.IO) {
            val cats = db.categoryDao().platformCategories(parental)
            VodPlatform.entries.filter { only == null || it == only }.mapNotNull { platform ->
                val matching = cats.filter { platform.matches(it.name) }
                if (matching.isEmpty()) null else {
                    val scope = PlatformScope(platform, matching, language, false)
                    if (resolveLanguage) scope.copy(preferred = page(scope.copy(preferred = true), null, 1).items.isNotEmpty()) else scope
                }
            }
        }
    }

    suspend fun page(scope: PlatformScope, kind: Kind?, limit: Int = 40, category: Int = 0, after: Long = 0): PlatformPage = withContext(Dispatchers.IO) {
        val cats = scope.categories.filter { kind == null || it.kind == kind }
        val out = mutableListOf<VodItem>()
        var index = category
        var cursor = after
        while (index < cats.size && out.size < limit) {
            val cat = cats[index]
            val rows = if (cat.kind == Kind.MOVIE) db.movieDao().platformPage(cat.id, cursor, 100).map { VodItem(it.id, cat.kind, it.remoteId, it.name, it.poster, it.year, it.rating, it.categoryId, it.streamUrl, it.providerId) }
                else db.seriesDao().platformPage(cat.id, cursor, 100).map { VodItem(it.id, cat.kind, it.remoteId, it.name, it.poster, it.year, it.rating, it.categoryId, it.streamUrl, it.providerId) }
            if (rows.isEmpty()) { index++; cursor = 0; continue }
            for (item in rows) {
                cursor = item.id
                if (!scope.preferred || PlaylistLanguages.platformMatches(scope.language, item.name, cat.name)) out.add(item)
                if (out.size == limit) break
            }
        }
        PlatformPage(out, index, cursor, index >= cats.size)
    }
}
