package org.imdtv.iptvtv.ui.vod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred

sealed interface ProviderDetailResult {
    data class Ready(val detail: VodDetail) : ProviderDetailResult
    data object Empty : ProviderDetailResult
    data class Failed(val cause: Exception) : ProviderDetailResult
}

/** ViewModel-owned IO: cancelling an awaiter never cancels another consumer's request. */
internal class ProviderDetailRequests(private val scope: CoroutineScope) {
    private val running = mutableMapOf<Triple<Long, org.imdtv.iptvtv.data.model.Kind, String>, Deferred<ProviderDetailResult>>()

    suspend fun await(item: VodItem, fetch: suspend () -> ProviderDetailResult): ProviderDetailResult {
        val key = Triple(item.providerId, item.kind, item.remoteId)
        val request = running[key] ?: scope.async(start = CoroutineStart.LAZY) {
            try { fetch() } finally { running.remove(key) }
        }.also { running[key] = it; it.start() }
        return request.await()
    }
}

/** Main-thread confined. Invalidating also prevents late, non-cancellable IO from publishing. */
internal class DetailRequests(private val scope: CoroutineScope) {
    private val jobs = mutableMapOf<Long, Job>()
    private var generation = 0L

    fun invalidate() {
        generation++
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
    }

    fun load(id: Long, block: suspend (isCurrent: () -> Boolean) -> Unit) {
        if (jobs[id]?.isActive == true) return
        val version = generation
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { block { version == generation } }
            finally { if (version == generation) jobs.remove(id) }
        }
        jobs[id] = job
        job.start()
    }
}

/** A single foreground episode: rapid focus traversal never becomes a request queue. */
internal class EpisodeRequests(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var selected: Any? = null
    private var generation = 0L
    fun cancel() { generation++; job?.cancel(); selected = null }
    fun select(key: Any, block: suspend (() -> Boolean) -> Unit): Job {
        if (selected == key && job?.isActive == true) return job!!
        cancel()
        selected = key
        val version = generation
        return scope.launch {
            kotlinx.coroutines.delay(300)
            block { version == generation && selected == key }
        }.also { job = it }
    }
}
