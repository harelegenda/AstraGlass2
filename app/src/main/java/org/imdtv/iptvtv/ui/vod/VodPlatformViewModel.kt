package org.imdtv.iptvtv.ui.vod

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.*
import org.imdtv.iptvtv.ui.AppLanguage

data class PlatformSection(val items: List<VodItem> = emptyList(), val next: Int = 0, val done: Boolean = true,
    val available: Int = items.size)

/** Stored with the cached platform, including while details or another platform are open. */
class PlatformPosition {
    var overview = 0 to 0
    val rows = mutableMapOf<Kind, Pair<Int, Int>>()
    val grids = mutableMapOf<Kind, Pair<Int, Int>>()
    val rowFocus = mutableMapOf<Kind, String>()
    val gridFocus = mutableMapOf<Kind, String>()
    var focusedRow: Kind? = null
    var grid: Kind? = null
    var returnToMore: Kind? = null
}

class VodPlatformViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    private val selected = MutableStateFlow<VodPlatform?>(null)
    val sections = MutableStateFlow<Map<Kind, PlatformSection>>(emptyMap())
    val loading = MutableStateFlow(false)
    val gridKind = MutableStateFlow<Kind?>(null)
    val position = MutableStateFlow(PlatformPosition())
    private data class CacheKey(val platform: VodPlatform, val language: String, val parental: Boolean)
    private class Cached(val position: PlatformPosition = PlatformPosition()) {
        var catalog: PlatformCatalog? = null
        var source: PlatformCatalog? = null
        var sections: Map<Kind, PlatformSection> = emptyMap()
        val awaitingMore = mutableSetOf<Kind>()
    }
    private data class Request(val platform: VodPlatform?, val enabled: Boolean, val parental: Boolean, val language: String)
    private val cache = object : LinkedHashMap<CacheKey, Cached>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Cached>?) = size > 6
    }
    private val mutation = Mutex()
    private var active: Cached? = null
    private var parental: Boolean? = null
    private var generation = 0L
    private var paging: Job? = null

    init {
        viewModelScope.launch {
            combine(selected, c.settings.settings.map { it.showHomePlatforms to it.parentalOn }.distinctUntilChanged(),
                AppLanguage.effectiveLanguage) { platform, settings, language ->
                Request(platform, settings.first, settings.second, language)
            }.distinctUntilChanged().collectLatest { request ->
                generation++
                // Policy changes must never display an earlier, less restricted snapshot.
                if (parental != request.parental || !request.enabled) cache.clear()
                parental = request.parental
                active = null
                sections.value = emptyMap(); gridKind.value = null
                paging?.cancelAndJoin()
                loading.value = request.enabled && request.platform != null
                val platform = request.platform
                if (platform == null || !request.enabled) { loading.value = false; return@collectLatest }
                // Validate inactive LRU entries before restoring them, too.
                prune(c.vodPlatforms.visibleCategories(request.parental).first().mapTo(mutableSetOf()) { it.id })
                val key = CacheKey(platform, request.language, request.parental)
                val saved = cache.getOrPut(key) { Cached() }
                active = saved; publish(saved)
                loading.value = saved.catalog == null
                coroutineScope {
                    // Independent of preparation: hiding/locking a category takes effect immediately.
                    launch {
                        c.vodPlatforms.visibleCategories(request.parental).collect { categories ->
                            prune(categories.mapTo(mutableSetOf()) { it.id })
                        }
                    }
                    // Finish the current preparation, then handle the newest pending revision.
                    // Visibility is enforced by the independent collector above, even during this work.
                    c.vodPlatforms.observe(request.parental, request.language, only = platform).conflate().collect { scopes ->
                        try {
                            val incoming = scopes.firstOrNull()
                            if (platform == VodPlatform.NETFLIX && incoming != null &&
                                (saved.catalog == null || saved.catalog?.pending?.isNotEmpty() == true ||
                                    saved.sections.values.all { it.items.isEmpty() })) {
                                val retained = saved.catalog?.entries.orEmpty().mapValues { (_, entries) -> entries.map { it.row.id } }
                                c.vodPlatforms.prepareNetflix(incoming, retained) { prepared ->
                                    withContext(Dispatchers.Main.immediate) {
                                        applyPrepared(saved, prepared, request.parental)
                                        if (saved.sections.values.any { it.items.isNotEmpty() } && paging?.isActive != true)
                                            loading.value = false
                                    }
                                }
                                return@collect
                            }
                            val retained = if (platform == VodPlatform.NETFLIX) saved.catalog?.entries.orEmpty()
                                .mapValues { (_, entries) -> entries.map { it.row.id } } else emptyMap()
                            val prepared = if (incoming == null) PlatformCatalog(emptyMap()) else c.vodPlatforms.prepare(incoming, retained)
                            applyPrepared(saved, prepared, request.parental)
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { android.util.Log.w("VodPlatforms", "Platform refresh failed", e) }
                        finally { if (active === saved) loading.value = false }
                    }
                }
            }
        }
    }

    private suspend fun applyPrepared(saved: Cached, prepared: PlatformCatalog, parental: Boolean) = mutation.withLock {
        if (active !== saved || prepared == saved.source) return@withLock
        // A resumed partial cache must not shrink back to the first stage while preparation catches up.
        val available = prepared.entries.toMutableMap()
        for (kind in prepared.pending) {
            val old = saved.catalog?.entries?.get(kind).orEmpty()
            if (old.size > available[kind].orEmpty().size) available[kind] = old
        }
        val ordered = prepared.copy(entries = available.mapValues { (kind, entries) ->
            val byId = entries.associateBy { it.row.id }
            val retained = saved.sections[kind]?.items.orEmpty().mapNotNull { byId[it.id] }
            val retainedIds = retained.mapTo(mutableSetOf()) { it.row.id }
            // Keep the visible order stable within each tier, without pinning MULTI/foreign
            // entries ahead of newly available app-language content.
            (retained + entries.filter { it.row.id !in retainedIds }).sortedBy { it.languageTier }
        })
        val ready = mutableMapOf<Kind, PlatformSection>()
        val fulfilled = mutableSetOf<Kind>()
        for (kind in listOf(Kind.MOVIE, Kind.SERIES)) {
            val total = ordered.entries[kind].orEmpty().size
            val old = saved.sections[kind]
            val requested = kind in saved.awaitingMore && total > (old?.next ?: 0)
            val count = minOf(total, maxOf(8, (old?.items?.size ?: 0) + if (requested) 24 else 0))
            val items = mutableListOf<VodItem>()
            for (offset in 0 until count step 100) {
                items += c.vodPlatforms.page(ordered, kind, offset, minOf(100, count - offset), parental)
            }
            ready[kind] = PlatformSection(items, count, count >= total && kind !in ordered.pending, total)
            if (requested || kind !in ordered.pending) fulfilled.add(kind)
        }
        val visible = c.vodPlatforms.visibleCategories(parental).first().mapTo(mutableSetOf()) { it.id }
        saved.catalog = ordered; saved.source = prepared; saved.sections = ready
        saved.awaitingMore.removeAll(fulfilled)
        prune(visible)
        publish(saved)
    }

    private fun publish(saved: Cached) {
        if (active !== saved) return
        sections.value = saved.sections
        position.value = saved.position
        gridKind.value = saved.position.grid
    }

    private fun prune(visible: Set<Long>) {
        for (saved in cache.values) {
            val old = saved.catalog ?: continue
            val filtered = old.copy(entries = old.entries.mapValues { (_, entries) -> entries.filter { it.row.categoryId in visible } })
            if (filtered == old) continue
            saved.sections = saved.sections.mapValues { (kind, section) ->
                val consumed = old.entries[kind].orEmpty().take(section.next).count { it.row.categoryId in visible }
                section.copy(items = section.items.filter { it.categoryId in visible }, next = consumed,
                    available = filtered.entries[kind].orEmpty().size,
                    done = consumed >= filtered.entries[kind].orEmpty().size && kind !in filtered.pending)
            }
            saved.catalog = filtered
            saved.source = saved.source?.let { source ->
                source.copy(entries = source.entries.mapValues { (_, entries) -> entries.filter { it.row.categoryId in visible } })
            }
            publish(saved)
        }
    }

    fun select(platform: VodPlatform) { selected.value = platform }

    fun openGrid(kind: Kind) {
        active?.position?.let { it.grid = kind; it.returnToMore = null }
        gridKind.value = kind
    }

    fun closeGrid() {
        val kind = gridKind.value ?: return
        active?.position?.let { it.grid = null; it.returnToMore = kind }
        gridKind.value = null
    }

    fun loadMore(kind: Kind) {
        val saved = active ?: return
        if (paging?.isActive == true || saved.sections[kind]?.done != false) return
        val available = saved.catalog ?: return
        if (saved.sections.getValue(kind).next >= available.entries[kind].orEmpty().size && kind in available.pending) {
            saved.awaitingMore.add(kind)
            return
        }
        val token = generation
        paging = viewModelScope.launch {
            mutation.withLock {
                if (active !== saved || generation != token) return@withLock
                val catalog = saved.catalog ?: return@withLock
                val section = saved.sections[kind] ?: return@withLock
                if (section.done) return@withLock
                if (section.next >= catalog.entries[kind].orEmpty().size && kind in catalog.pending) {
                    saved.awaitingMore.add(kind)
                    return@withLock
                }
                loading.value = true
                try {
                    val page = c.vodPlatforms.page(catalog, kind, section.next, 24, parental == true)
                    val visible = c.vodPlatforms.visibleCategories(parental == true).first().mapTo(mutableSetOf()) { it.id }
                    if (active !== saved || generation != token || saved.catalog != catalog) return@withLock
                    val next = minOf(section.next + 24, catalog.entries[kind].orEmpty().size)
                    saved.sections = saved.sections + (kind to section.copy(items = section.items + page, next = next,
                        done = next >= catalog.entries[kind].orEmpty().size && kind !in catalog.pending))
                    prune(visible)
                    publish(saved)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("VodPlatforms", "Platform page failed", e) }
                finally { if (active === saved) loading.value = false }
            }
        }
    }
}
