package org.imdtv.iptvtv.ui.vod

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.imdtv.iptvtv.IptvApp
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.*
import org.imdtv.iptvtv.ui.AppLanguage

data class PlatformSection(val items: List<VodItem> = emptyList(), val cursor: Pair<Int, Long> = 0 to 0L,
    val next: Pair<Int, Long> = 0 to 0L, val done: Boolean = true, val history: List<Pair<Int, Long>> = emptyList())

@OptIn(ExperimentalCoroutinesApi::class)
class VodPlatformViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as IptvApp).container
    private val selected = MutableStateFlow<VodPlatform?>(null)
    val sections = MutableStateFlow<Map<Kind, PlatformSection>>(emptyMap())
    val loading = MutableStateFlow(false)
    private data class CacheKey(val platform: VodPlatform, val language: String, val parental: Boolean)
    private data class Cached(val scope: PlatformScope, val sections: Map<Kind, PlatformSection>)
    private data class Request(val platform: VodPlatform?, val enabled: Boolean, val parental: Boolean,
        val language: String, val revision: PlatformRevision)
    private val cache = object : LinkedHashMap<CacheKey, Cached>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Cached>?) = size > 6
    }
    private var cacheRevision: PlatformRevision? = null
    private var cacheParental: Boolean? = null
    private var scope: PlatformScope? = null
    private var session: Job? = null
    private var generation = 0L
    private var paging: Job? = null
    private var ahead: Job? = null
    // At most one extra page across both rows.
    private var prepared: Triple<Kind, Pair<Int, Long>, PlatformPage>? = null
    val rowOffsets = mutableMapOf<Kind, Pair<Int, Int>>()
    var returnKey: String? = null
    init {
        viewModelScope.launch {
            combine(selected, c.settings.settings.map { it.showHomePlatforms to it.parentalOn }.distinctUntilChanged(),
                AppLanguage.effectiveLanguage, c.vodPlatforms.revisions()) { platform, settings, language, revision ->
                Request(platform, settings.first, settings.second, language, revision)
            }.distinctUntilChanged().collectLatest { request ->
                    generation++
                    val token = generation
                    session?.cancelAndJoin(); paging?.cancelAndJoin(); ahead?.cancelAndJoin()
                    if (cacheRevision != request.revision || cacheParental != request.parental || !request.enabled) cache.clear()
                    cacheRevision = request.revision; cacheParental = request.parental
                    prepared = null; scope = null; sections.value = emptyMap()
                    rowOffsets.clear(); returnKey = null; loading.value = request.platform != null && request.enabled
                    val platform = request.platform ?: return@collectLatest
                    if (!request.enabled) return@collectLatest
                    val key = CacheKey(platform, request.language, request.parental)
                    cache[key]?.let { cached ->
                        scope = cached.scope; sections.value = cached.sections; loading.value = false
                    }
                    session = launch {
                        c.vodPlatforms.observe(request.parental, request.language, only = platform).collectLatest { scopes ->
                            // A newer revision is handled by the outer collector, which also
                            // invalidates every cached platform and cancels paging jobs.
                            if (scopes.any { it.revision != request.revision }) return@collectLatest
                            val incoming = scopes.firstOrNull() ?: run {
                                paging?.cancelAndJoin(); ahead?.cancelAndJoin(); prepared = null
                                cache.remove(key); scope = null; sections.value = emptyMap()
                                loading.value = false; return@collectLatest
                            }
                            if (scope == incoming) return@collectLatest
                            if (scope != null) {
                                paging?.cancelAndJoin(); ahead?.cancelAndJoin(); prepared = null
                                sections.value = emptyMap()
                                rowOffsets.clear(); returnKey = null; loading.value = true
                            }
                            scope = incoming
                            try {
                                coroutineScope {
                                    for (kind in listOf(Kind.MOVIE, Kind.SERIES)) launch {
                                        val page = c.vodPlatforms.page(incoming, kind, limit = 8)
                                        if (generation == token) sections.update { it + (kind to PlatformSection(page.items, next = page.category to page.after, done = page.done)) }
                                    }
                                }
                                if (generation == token) cache[key] = Cached(incoming, sections.value)
                            } finally { if (generation == token) loading.value = false }
                        }
                    }
                }
        }
    }
    fun select(platform: VodPlatform) { selected.value = platform }
    fun prefetch(kind: Kind) {
        val current = scope ?: return
        val section = sections.value[kind] ?: return
        if (section.done || loading.value || ahead?.isActive == true || prepared != null) return
        val token = generation
        ahead = viewModelScope.launch {
            delay(150)
            val page = c.vodPlatforms.page(current, kind, limit = 8, category = section.next.first, after = section.next.second)
            if (generation == token && sections.value[kind]?.next == section.next) prepared = Triple(kind, section.next, page)
        }
    }
    fun page(kind: Kind, previous: Boolean) {
        if (loading.value) return
        val current = scope ?: return
        val section = sections.value[kind] ?: return
        if (previous && section.history.isEmpty() || !previous && section.done) return
        val cursor = if (previous) section.history.last() else section.next
        val token = generation
        paging = viewModelScope.launch {
            loading.value = true
            try {
                ahead?.cancelAndJoin()
                val cached = prepared?.takeIf { it.first == kind && it.second == cursor }?.third
                prepared = null
                val page = cached ?: c.vodPlatforms.page(current, kind, limit = 8, category = cursor.first, after = cursor.second)
                if (generation != token) return@launch
                if (!previous && page.items.isEmpty()) {
                    sections.update { it + (kind to section.copy(done = true)) }
                    return@launch
                }
                returnKey = page.items.firstOrNull()?.let { "${it.providerId}:${it.kind}:${it.id}" }
                sections.update { it + (kind to PlatformSection(page.items, cursor, page.category to page.after, page.done,
                    if (previous) section.history.dropLast(1) else section.history + section.cursor)) }
            } finally { if (generation == token) loading.value = false }
        }
    }
}
