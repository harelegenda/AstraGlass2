package org.imdtv.iptvtv.data.metadata

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** All disk access and policy transitions share this monitor. Network IO never holds it. */
class MetadataCacheController(private val metadata: File, private val translations: File) {
    private val monitor = Any()
    private var enabled = false
    private var generation = 0L
    private val size = MutableStateFlow(0L)
    val bytes: StateFlow<Long> = size
    fun token(): Long = synchronized(monitor) { generation }
    fun <T> read(block: () -> T): T? = synchronized(monitor) { if (enabled) block() else null }
    fun write(token: Long, block: () -> Unit) = synchronized(monitor) {
        if (enabled && token == generation) { block(); refreshLocked() }
    }
    fun configure(value: Boolean) = synchronized(monitor) {
        if (enabled != value) generation++
        enabled = value
        if (!value) clearLocked() else refreshLocked()
    }
    private fun files(): List<File> = metadata.walkTopDown().filter { it.isFile }.toList() +
        translations.walkTopDown().filter { it.isFile }.toList()
    private fun refreshLocked() { size.value = files().sumOf { it.length() } }
    fun refresh() = synchronized(monitor) { refreshLocked() }
    private fun clearLocked(): Boolean {
        generation++
        files().forEach { it.delete() }
        refreshLocked()
        return files().isEmpty()
    }
    fun clear(): Boolean = synchronized(monitor) { clearLocked() }
}
