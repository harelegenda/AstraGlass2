package org.imdtv.iptvtv.recording

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal class TsSyncLostException : Exception()

/** Frames a single PVR response body when it can be reliably identified as MPEG-TS. */
internal class TsCaptureFramer(
    private val maxSearchBytes: Int = DEFAULT_MAX_SEARCH_BYTES,
) {
    init {
        require(maxSearchBytes >= TS_PACKET_SIZE * SYNC_MARKERS)
    }

    suspend fun copy(
        input: InputStream,
        declaredTs: Boolean,
        declaredNonTs: Boolean = false,
        shouldContinue: () -> Boolean = { true },
        emit: suspend (ByteArray) -> Unit,
    ): Boolean {
        if (declaredNonTs) {
            copyRaw(input, shouldContinue, emit)
            return false
        }
        val probe = ByteArrayOutputStream()
        val readBuffer = ByteArray(READ_BUFFER_SIZE)
        var syncOffset = -1

        while (shouldContinue() && syncOffset < 0 && probe.size() < maxSearchBytes) {
            val remaining = maxSearchBytes - probe.size()
            val read = input.read(readBuffer, 0, minOf(readBuffer.size, remaining))
            if (read < 0) break
            if (read == 0) continue
            probe.write(readBuffer, 0, read)
            syncOffset = findSync(probe.toByteArray())
        }

        if (syncOffset < 0) {
            if (!shouldContinue()) return true
            if (declaredTs) return false
            val raw = probe.toByteArray()
            if (raw.isNotEmpty()) emit(raw)
            copyRaw(input, shouldContinue, emit)
            return false
        }

        var pending = probe.toByteArray().copyOfRange(syncOffset, probe.size())
        var synced = true
        while (shouldContinue()) {
            if (synced) {
                val packetBytes = pending.size / TS_PACKET_SIZE * TS_PACKET_SIZE
                var lostOffset = -1
                for (offset in 0 until packetBytes step TS_PACKET_SIZE) {
                    if (pending[offset] != SYNC_BYTE) {
                        lostOffset = offset
                        break
                    }
                }
                if (lostOffset >= 0) {
                    if (lostOffset > 0) emit(pending.copyOfRange(0, lostOffset))
                    pending = pending.copyOfRange(lostOffset, pending.size)
                    synced = false
                } else {
                    if (packetBytes > 0) emit(pending.copyOf(packetBytes))
                    pending = pending.copyOfRange(packetBytes, pending.size)
                }
            }

            if (!shouldContinue()) break
            if (!synced) {
                var resyncOffset = findSync(pending)
                while (resyncOffset < 0 && pending.size < maxSearchBytes) {
                    val remaining = maxSearchBytes - pending.size
                    val read = input.read(readBuffer, 0, minOf(readBuffer.size, remaining))
                    if (read < 0) return true
                    if (read == 0) continue
                    val combined = ByteArray(pending.size + read)
                    pending.copyInto(combined)
                    readBuffer.copyInto(combined, pending.size, 0, read)
                    pending = combined
                    resyncOffset = findSync(pending)
                }
                if (resyncOffset < 0) throw TsSyncLostException()
                pending = pending.copyOfRange(resyncOffset, pending.size)
                synced = true
                continue
            }

            val read = input.read(readBuffer)
            if (read < 0) break
            if (read == 0) continue
            val combined = ByteArray(pending.size + read)
            pending.copyInto(combined)
            readBuffer.copyInto(combined, pending.size, 0, read)
            pending = combined
        }
        return true
    }

    private suspend fun copyRaw(
        input: InputStream,
        shouldContinue: () -> Boolean,
        emit: suspend (ByteArray) -> Unit,
    ) {
        val buffer = ByteArray(READ_BUFFER_SIZE)
        while (shouldContinue()) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) emit(buffer.copyOf(read))
        }
    }

    private fun findSync(bytes: ByteArray): Int {
        val lastStart = bytes.size - TS_PACKET_SIZE * (SYNC_MARKERS - 1)
        for (start in 0 until lastStart) {
            if (bytes[start] == SYNC_BYTE &&
                bytes[start + TS_PACKET_SIZE] == SYNC_BYTE &&
                bytes[start + TS_PACKET_SIZE * 2] == SYNC_BYTE
            ) return start
        }
        return -1
    }

    companion object {
        const val TS_PACKET_SIZE = 188
        const val DEFAULT_MAX_SEARCH_BYTES = 256 * 1024
        private const val SYNC_MARKERS = 3
        private const val READ_BUFFER_SIZE = 16 * 1024
        private const val SYNC_BYTE: Byte = 0x47
    }
}
