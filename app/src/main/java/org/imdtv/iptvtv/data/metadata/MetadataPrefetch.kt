package org.imdtv.iptvtv.data.metadata

import kotlinx.coroutines.*

/** One queue for the application. Foreground leases cancel only background work. */
class MetadataPrefetch<T>(private val scope: CoroutineScope,
    private val select: suspend () -> List<T>, private val fetch: suspend (T) -> Unit,
    private val startupDelay: Long = 3000, private val spacing: Long = 1000,
    private val quiet: Long = 2000) {
    private var queue: Job? = null
    private var active = 0
    private var resumeAt = 0L
        @Synchronized fun restart() {
        queue?.cancel()
        queue = scope.launch {
            delay(startupDelay)
            val candidates = select().distinct().take(250)
            for (candidate in candidates) supervisorScope {
                var done = false
                var backoff = 2000L
                while (!done) {
                    while (!idle()) delay(100)
                    val child = async(start = CoroutineStart.LAZY) { fetch(candidate) }
                    synchronized(this@MetadataPrefetch) {
                        if (idle()) running = child else child.cancel()
                    }
                    child.start()
                    try { child.await(); done = true }
                    catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
                    catch (_: Exception) { delay(backoff); backoff = (backoff * 2).coerceAtMost(60000) }
                    finally { synchronized(this@MetadataPrefetch) { if (running === child) running = null } }
                }
                delay(spacing)
            }
        }
    }
    private var running: Job? = null
    @Synchronized private fun idle() = active == 0 && System.nanoTime() >= resumeAt
    @Synchronized fun foreground(): AutoCloseable {
        active++
        running?.cancel()
        var closed = false
        return AutoCloseable {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    active--
                    resumeAt = System.nanoTime() + quiet * 1000000
                }
            }
        }
    }
}
