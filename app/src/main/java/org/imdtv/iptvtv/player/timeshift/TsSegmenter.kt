package org.imdtv.iptvtv.player.timeshift

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream

internal data class TsChunk(val bytes: ByteArray, val durationMs: Long)
/** Bounded TS demux metadata only; encoded audio/video packets are never transcoded. */
internal class TsSegmenter(private val maxBytes: Int = 8 * 1024 * 1024) {
    private var pmtPid = -1
    private var videoPid = -1
    private var videoType = -1
    private var pcrPid = -1
    private var pat = emptyList<ByteArray>()
    private var pmt = emptyList<ByteArray>()
    private val tables = mutableMapOf<Int, Psi>()
    private var bytes = ByteArrayOutputStream()
    private var start = -1L
    private var clock = -1L
    private var lastRaw = -1L
    private var elapsed = 0L
    private var packets = 0
    private fun u(b: Byte) = b.toInt() and 255
    private fun time(raw: Long) {
        if (lastRaw >= 0) {
            val delta = (raw - lastRaw + (1L shl 33)) % (1L shl 33)
            if (delta < 90000L * 30) elapsed += delta else throw IOException("TS clock discontinuity")
        }
        lastRaw = raw; clock = elapsed / 90
    }
    /** PSI sections may span packets; keep their original packet headers/continuity counters. */
    private class Psi {
        val data = ByteArrayOutputStream()
        val packets = mutableListOf<ByteArray>()
        var size = -1
        var cc = -1
    }
    private fun table(packet: ByteArray, pid: Int, offset: Int, unitStart: Boolean) {
        var o = offset
        if (unitStart) {
            val pointer = u(packet[o++]); o += pointer
            tables[pid] = Psi()
        }
        val psi = tables[pid] ?: return
        if (o >= 188) return
        val cc = u(packet[3]) and 15
        if (psi.cc >= 0 && cc != (psi.cc + 1) % 16) { tables.remove(pid); return }
        psi.cc = cc
        psi.packets += packet.copyOf()
        psi.data.write(packet, o, 188 - o)
        val data = psi.data.toByteArray()
        if (data.size >= 3 && psi.size < 0) psi.size = 3 + ((u(data[1]) and 15) shl 8) + u(data[2])
        if (psi.size !in 3..1024) { if (data.size >= 3) tables.remove(pid); return }
        if (data.size < psi.size) return
        if (pid == 0 && u(data[0]) == 0) {
            var i = 8
            while (i + 4 <= psi.size - 4) {
                if (u(data[i]) != 0 || u(data[i + 1]) != 0) {
                    pmtPid = ((u(data[i + 2]) and 31) shl 8) + u(data[i + 3]); pat = psi.packets.toList(); break
                }
                i += 4
            }
        } else if (pid == pmtPid && u(data[0]) == 2 && data.size >= 12) {
            pcrPid = ((u(data[8]) and 31) shl 8) + u(data[9])
            var i = 12 + ((u(data[10]) and 15) shl 8) + u(data[11])
            while (i + 5 <= psi.size - 4) {
                val type = u(data[i])
                if (type in listOf(2, 0x1b, 0x24)) {
                    videoType = type
                    videoPid = ((u(data[i + 1]) and 31) shl 8) + u(data[i + 2]); pmt = psi.packets.toList(); break
                }
                i += 5 + ((u(data[i + 3]) and 15) shl 8) + u(data[i + 4])
            }
        }
        tables.remove(pid)
    }
    suspend fun packet(packet: ByteArray, emit: suspend (TsChunk) -> Unit) {
        require(packet.size == 188 && u(packet[0]) == 0x47)
        if (++packets > 150_000 && start < 0) throw IOException("No timed random access point")
        if (u(packet[1]) and 128 != 0 || u(packet[3]) and 192 != 0) throw IOException("Corrupt or scrambled TS")
        val pid = ((u(packet[1]) and 31) shl 8) + u(packet[2])
        val unitStart = u(packet[1]) and 64 != 0
        val control = (u(packet[3]) shr 4) and 3
        if (control == 0) throw IOException("Invalid adaptation control")
        var offset = 4
        var random = false
        if (control and 2 != 0) {
            val len = u(packet[4]); if (5 + len > 188) throw IOException("Invalid adaptation field")
            if (len > 0) {
                val flags = u(packet[5])
                if (flags and 128 != 0) throw IOException("TS discontinuity")
                random = flags and 64 != 0
                if (pid == pcrPid && flags and 16 != 0 && len >= 7) {
                    val raw = (u(packet[6]).toLong() shl 25) or (u(packet[7]).toLong() shl 17) or
                        (u(packet[8]).toLong() shl 9) or (u(packet[9]).toLong() shl 1) or (u(packet[10]).toLong() shr 7)
                    time(raw)
                }
            }
            offset = 5 + len
        }
        if (control and 1 != 0 && offset < 188 && (pid == 0 || pid == pmtPid)) table(packet, pid, offset, unitStart)
        // Some encoders omit random_access_indicator; recognize H.264/H.265 IDR/CRA NAL starts too.
        if (pid == videoPid && unitStart && offset + 9 < 188) {
            for (i in offset until 183) {
                if (packet[i] == 0.toByte() && packet[i + 1] == 0.toByte() && packet[i + 2] == 1.toByte()) {
                    val nal = u(packet[i + 3])
                    if ((videoType == 0x1b && nal and 31 == 5) || (videoType == 0x24 && ((nal shr 1) and 63) in 16..21)) random = true
                }
            }
        }
        if (random && unitStart && pid == videoPid && clock >= 0 && pat.isNotEmpty() && pmt.isNotEmpty()) {
            if (start >= 0 && clock - start >= 1200) {
                emit(TsChunk(bytes.toByteArray(), clock - start)); bytes = ByteArrayOutputStream(); start = -1
            }
            if (start < 0) {
                start = clock
                (pat + pmt).forEach { bytes.write(it) }
            }
        }
        if (start >= 0) {
            if (clock - start > 12_000 || bytes.size() + 188 > maxBytes) throw IOException("TS segment limit")
            bytes.write(packet)
        }
    }
    /** Require three sync markers before locking; truncated tails are never published. */
    suspend fun read(input: InputStream, emit: suspend (TsChunk) -> Unit) {
        val buffered = PushbackInputStream(input.buffered(64 * 1024), TS_PACKET_SIZE * SYNC_MARKERS)
        val packet = ByteArray(188)
        if (!findAndPushSync(buffered, MAX_SYNC_SEARCH_BYTES, null, "Not MPEG-TS")) return
        while (true) {
            val first = buffered.read()
            if (first < 0) return
            if (first != 0x47) {
                if (!findAndPushSync(buffered, MAX_SYNC_SEARCH_BYTES, first, "Lost TS sync")) return
                continue
            }
            packet[0] = 0x47
            var n = 1
            while (n < 188) { val got = buffered.read(packet, n, 188 - n); if (got < 0) return; n += got }
            packet(packet, emit)
        }
    }

    private fun findAndPushSync(
        input: PushbackInputStream,
        maxSearchBytes: Int,
        firstByte: Int?,
        failureMessage: String,
    ): Boolean {
        val window = ByteArray(TS_PACKET_SIZE * SYNC_MARKERS)
        var searched = 0

        fun check(value: Int): Boolean {
            window[searched % window.size] = value.toByte()
            searched++
            if (searched < window.size) return false
            val start = searched - window.size
            if (u(window[start % window.size]) != 0x47 ||
                u(window[(start + TS_PACKET_SIZE) % window.size]) != 0x47 ||
                u(window[(start + TS_PACKET_SIZE * 2) % window.size]) != 0x47
            ) return false
            val replay = ByteArray(window.size) { index -> window[(start + index) % window.size] }
            input.unread(replay)
            return true
        }

        if (firstByte != null && check(firstByte)) return true
        while (searched < maxSearchBytes) {
            val next = input.read()
            if (next < 0) return false
            if (check(next)) return true
        }
        throw IOException(failureMessage)
    }

    private companion object {
        const val TS_PACKET_SIZE = 188
        const val SYNC_MARKERS = 3
        const val MAX_SYNC_SEARCH_BYTES = 256 * 1024
    }
}
