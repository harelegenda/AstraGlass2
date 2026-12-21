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
    private var scope: PlatformScope? = null
    private var job: Job? = null
    val rowOffsets = mutableMapOf<Kind, Pair<Int, Int>>()
    var returnKey: String? = null
    init {
        viewModelScope.launch {
            combine(selected, c.settings.settings.map { it.showHomePlatforms to it.parentalOn }.distinctUntilChanged(), AppLanguage.effectiveLanguage) { platform, settings, language -> Triple(platform, settings, language) }
                .flatMapLatest { (platform, settings, language) ->
                    if (platform == null || !settings.first) flowOf(null)
                    else c.vodPlatforms.observe(settings.second, language, resolveLanguage = true, only = platform).map { list -> list.find { it.platform == platform } }
                }.distinctUntilChanged().collectLatest { current ->
                    job?.cancel(); rowOffsets.clear(); scope = current; sections.value = emptyMap(); returnKey = null
                    if (current != null) {
                        loading.value = true
                        try {
                            val result = listOf(Kind.MOVIE, Kind.SERIES).associateWith { kind ->
                                val page = c.vodPlatforms.page(current, kind)
                                PlatformSection(page.items, next = page.category to page.after, done = page.done)
                            }
                            sections.value = result
                        } finally { loading.value = false }
                    } else loading.value = false
                }
        }
    }
    fun select(platform: VodPlatform) { selected.value = platform }
    fun page(kind: Kind, previous: Boolean) {
        if (loading.value) return
        val current = scope ?: return
        val section = sections.value[kind] ?: return
        if (previous && section.history.isEmpty() || !previous && section.done) return
        val cursor = if (previous) section.history.last() else section.next
        job = viewModelScope.launch {
            loading.value = true
            try {
                val page = c.vodPlatforms.page(current, kind, category = cursor.first, after = cursor.second)
                sections.value = sections.value + (kind to PlatformSection(page.items, cursor, page.category to page.after, page.done,
                    if (previous) section.history.dropLast(1) else section.history + section.cursor))
                returnKey = null
            } finally { loading.value = false }
        }
    }
}
