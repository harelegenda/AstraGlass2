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
    val counts = MutableStateFlow<Map<Kind, Int>>(emptyMap())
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
            combine(selected, c.settings.settings.map { it.showHomePlatforms to it.parentalOn }.distinctUntilChanged(), AppLanguage.effectiveLanguage) { platform, settings, language -> Triple(platform, settings, language) }
                .distinctUntilChanged().collectLatest { (platform, settings, language) ->
                    generation++
                    val token = generation
                    session?.cancelAndJoin(); paging?.cancelAndJoin(); ahead?.cancelAndJoin()
                    prepared = null; scope = null; sections.value = emptyMap(); counts.value = emptyMap()
                    rowOffsets.clear(); returnKey = null; loading.value = platform != null && settings.first
                    if (platform == null || !settings.first) return@collectLatest
                    session = launch {
                        c.vodPlatforms.observe(settings.second, language, only = platform).collect { scopes ->
                            val incoming = scopes.firstOrNull() ?: run {
                                paging?.cancelAndJoin(); ahead?.cancelAndJoin(); prepared = null
                                scope = null; sections.value = emptyMap(); counts.value = emptyMap()
                                loading.value = false; return@collect
                            }
                            // Freeze category ordering during a visit: page cursors and history remain valid.
                            if (scope != null && scope?.categories == incoming.categories) return@collect
                            if (scope != null) {
                                paging?.cancelAndJoin(); ahead?.cancelAndJoin(); prepared = null
                                sections.value = emptyMap(); counts.value = emptyMap()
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
                            } finally { if (generation == token) loading.value = false }
                            delay(500)
                            for (kind in listOf(Kind.MOVIE, Kind.SERIES)) {
                                val count = c.vodPlatforms.count(incoming, kind)
                                if (generation == token) counts.update { it + (kind to count) }
                                yield()
                            }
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
