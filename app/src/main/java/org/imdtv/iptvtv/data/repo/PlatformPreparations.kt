package org.imdtv.iptvtv.data.repo

import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.imdtv.iptvtv.data.metadata.MetadataCacheController
import org.imdtv.iptvtv.data.model.Kind

/** Optional disk snapshots follow the existing local-metadata cache policy and clear operation. */
class PlatformCatalogStore(private val directory: File, private val policy: MetadataCacheController) {
    private fun file(key: String) = AtomicFile(File(directory, "$key.json"))
    fun token() = policy.token()
    fun read(key: String): PlatformCatalog? = policy.read {
        runCatching { Json.decodeFromString<PlatformCatalog>(file(key).openRead().bufferedReader().use { it.readText() }) }
            .getOrNull()
    }
    fun write(key: String, token: Long, catalog: PlatformCatalog) = policy.write(token) {
        directory.mkdirs()
        val target = file(key)
        val output = target.startWrite()
        try {
            output.write(Json.encodeToString(catalog).toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
        // Bound disk use across language changes as well as platform changes.
        directory.listFiles().orEmpty().filter { it.extension == "json" }
            .sortedByDescending { it.lastModified() }.drop(12).forEach { it.delete() }
    }
}

/** Application-owned work: closing a screen only detaches its observer, never its preparation. */
internal class PlatformPreparations(
    private val background: CoroutineScope,
    private val store: PlatformCatalogStore?,
    private val prepare: suspend (PlatformScope, Map<Kind, List<Long>>, suspend (PlatformCatalog) -> Unit) -> Unit,
) {
    private data class Key(val platform: VodPlatform, val language: String, val parental: Boolean) {
        fun disk() = "v1-${platform.name}-${language.replace(Regex("[^A-Za-z0-9_-]"), "_")}-$parental"
    }
    private data class Update(val catalog: PlatformCatalog? = null, val done: Boolean = false)
    private class Work(val scope: PlatformScope, val policyToken: Long?) {
        val updates = MutableStateFlow(Update())
        lateinit var job: Job
        var complete = false
    }
    private val work = LinkedHashMap<Key, Work>(6, 0.75f, true)
    private class Waiting(val key: Key) {
        val ready = CompletableDeferred<Unit>()
        var granted = false
    }
    private val gate = Any()
    private val waiting = mutableListOf<Waiting>()
    private var selectedKey: Key? = null
    private var running = 0

    /** Preserve running work, but let the current selection overtake queued background work. */
    private suspend fun withSlot(key: Key, block: suspend () -> Unit) {
        val ticket = Waiting(key)
        synchronized(gate) {
            if (running < 2) {
                running++
                ticket.granted = true
                ticket.ready.complete(Unit)
            } else waiting.add(ticket)
        }
        try {
            ticket.ready.await()
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            block()
        } finally {
            synchronized(gate) {
                if (ticket.granted) running-- else waiting.remove(ticket)
                while (running < 2 && waiting.isNotEmpty()) {
                    val next = waiting.firstOrNull { it.key == selectedKey } ?: waiting.first()
                    waiting.remove(next)
                    next.granted = true
                    running++
                    next.ready.complete(Unit)
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(scope: PlatformScope, parental: Boolean): Flow<PlatformCatalog> = flow {
        val key = Key(scope.platform, scope.language, parental)
        synchronized(gate) { selectedKey = key }
        val current = synchronized(work) {
            val previous = work[key]
            val token = store?.token()
            if (previous != null && previous.scope == scope && previous.policyToken == token &&
                (previous.job.isActive || previous.complete)) previous else {
                val next = Work(scope, token)
                work[key] = next
                next.job = background.launch {
                    var latest: PlatformCatalog? = null
                    try {
                        // Revisions of one platform finish in order; screen changes do not cancel them.
                        previous?.job?.join()
                        org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                        latest = previous?.updates?.value?.catalog ?: store?.read(key.disk())
                        latest?.let { next.updates.value = Update(it.copy(pending = setOf(Kind.MOVIE, Kind.SERIES))) }
                        withSlot(key) {
                            val retained = latest?.entries.orEmpty().mapValues { (_, rows) -> rows.map { it.row.id } }
                            prepare(scope, retained) { catalog ->
                                latest = catalog
                                next.updates.value = Update(catalog)
                            }
                        }
                        org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                        val catalog = latest
                        if (catalog != null && catalog.pending.isEmpty()) {
                            if (token != null) runCatching { store?.write(key.disk(), token, catalog) }
                                .onFailure { android.util.Log.w("VodPlatforms", "Saving platform snapshot failed", it) }
                            synchronized(work) { next.complete = true }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { android.util.Log.w("VodPlatforms", "Platform preparation failed", e) }
                    finally {
                        next.updates.value = Update(latest, done = true)
                        synchronized(work) {
                            val iterator = work.entries.iterator()
                            while (work.size > 6 && iterator.hasNext()) {
                                val entry = iterator.next()
                                if (entry.value !== next && !entry.value.job.isActive) iterator.remove()
                            }
                        }
                    }
                }
                next
            }
        }
        current.updates.transformWhile { update ->
            update.catalog?.let { emit(it) }
            !update.done
        }.distinctUntilChanged().collect { emit(it) }
    }
}
