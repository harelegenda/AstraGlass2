package org.imdtv.iptvtv.player.timeshift

import java.io.*
import kotlin.math.ceil

internal data class Segment(val id: Long, val durationMs: Long, val bytes: Long, val startMs: Long, val discontinuity: Boolean = false, val discontinuitySequence: Long = 0) {
    val name get() = "$id.ts"
}
/** Metadata lock only. Network reads/deletes are always outside this monitor. */
internal class TimeshiftWindow(private val storage: TimeshiftStorage, private val maxMs: Long, private val maxBytes: Long) {
    private val lock = Any()
    private val segments = mutableListOf<Segment>()
    private val readers = mutableMapOf<String, InputStream>()
    private var closed = false
    fun snapshot(): List<Segment> = synchronized(lock) { segments.toList() }
    fun makeRoom(bytes: Long, durationMs: Long) {
        require(bytes <= maxBytes && durationMs <= maxMs)
        while (true) {
            val old = synchronized(lock) {
                check(!closed)
                if (segments.sumOf { it.bytes } + bytes <= maxBytes && segments.sumOf { it.durationMs } + durationMs <= maxMs) return
                val first = segments.firstOrNull() ?: throw IOException("segment exceeds budget")
                if (readers.containsKey(first.name)) throw IOException("reader holds expired window")
                segments.removeAt(0)
            }
            storage.delete(old.name)
        }
    }
    fun publish(segment: Segment) = synchronized(lock) { check(!closed); segments.add(segment); Unit }
    fun input(name: String, offset: Long): InputStream {
        // Reserve the segment before opening its potentially slow remote handle.
        val token = object : InputStream() { override fun read() = -1 }
        synchronized(lock) {
            check(!closed && segments.any { it.name == name } && !readers.containsKey(name))
            readers[name] = token
        }
        val source = try { storage.input(name, offset) } catch (e: Exception) {
            synchronized(lock) { readers.remove(name) }; throw e
        }
        val wrapped = object : FilterInputStream(source) {
            override fun close() { try { super.close() } finally { synchronized(lock) { readers.remove(name) } } }
        }
        val rejected = synchronized(lock) {
            if (closed) true else { readers[name] = wrapped; false }
        }
        if (rejected) { source.close(); throw IOException("closed") }
        return wrapped
    }
    fun closeReaders() {
        val active = synchronized(lock) { closed = true; readers.values.toList().also { readers.clear() } }
        active.forEach { runCatching { it.close() } }
    }
}
internal fun playlist(segments: List<Segment>): String {
    require(segments.isNotEmpty())
    return buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:")
        append(ceil(segments.maxOf { it.durationMs } / 1000.0).toInt().coerceAtLeast(1))
        append("\n#EXT-X-MEDIA-SEQUENCE:${segments.first().id}\n")
        append("#EXT-X-DISCONTINUITY-SEQUENCE:${segments.first().discontinuitySequence - if (segments.first().discontinuity) 1 else 0}\n")
        for (s in segments) {
            if (s.discontinuity) append("#EXT-X-DISCONTINUITY\n")
            append("#EXTINF:${s.durationMs / 1000.0},\n${s.name}\n")
        }
    }
}
internal fun liveOffset(durationMs: Long, positionMs: Long) = (durationMs - positionMs).coerceAtLeast(0)
