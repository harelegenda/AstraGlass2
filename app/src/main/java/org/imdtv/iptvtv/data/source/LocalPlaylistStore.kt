package org.imdtv.iptvtv.data.source

import android.content.Context
import org.imdtv.iptvtv.R
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.UUID

/** Only opaque references minted here can address app-private playlist files. */
class LocalPlaylistStore(context: Context) {
    private val directory = File(context.filesDir, "playlists")
    private val pending = mutableSetOf<String>()

    /** Direct storage imports use exactly the same bounded validation as documents and phone uploads. */
    fun importFromFile(file: File): String = try {
        require(file.isFile)
        importFromStream(file.inputStream(), file.name)
    } catch (_: Exception) {
        throw invalidFile()
    }

    fun importFromStream(input: InputStream, displayName: String): String = import(input, displayName)

    @Synchronized
    fun import(input: InputStream, displayName: String): String {
        var temporary: File? = null
        try {
            input.use { source ->
                require(displayName.substringAfterLast('.', "").lowercase() in setOf("m3u", "m3u8"))
                check(directory.isDirectory || directory.mkdirs())
                val temp = File.createTempFile("import-", ".tmp", directory)
                temporary = temp
                temp.outputStream().buffered().use { target ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_BYTES)
                        target.write(buffer, 0, count)
                    }
                }
                val header = temp.inputStream().use { stream ->
                    val bytes = ByteArray(4096)
                    val count = stream.read(bytes)
                    if (count <= 0) "" else String(bytes, 0, count, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
                }
                require(header.startsWith("#EXTM3U", ignoreCase = true) && header.getOrNull(7).let { it == null || it.isWhitespace() })
                require(temp.inputStream().use { M3uParser.parse(it) }.entries.any { entry ->
                    runCatching {
                        val uri = URI(entry.url.substringBefore('|'))
                        uri.scheme?.lowercase() in setOf("http", "https", "rtsp", "rtmp", "udp", "rtp") && !uri.host.isNullOrBlank()
                    }.getOrDefault(false)
                })
                val reference = PREFIX + UUID.randomUUID().toString() + ".m3u"
                check(temp.renameTo(file(reference)))
                pending += reference
                return reference
            }
        } catch (_: Exception) {
            throw invalidFile()
        } finally {
            temporary?.delete()
        }
    }

    @Synchronized
    fun open(reference: String): InputStream = try { file(reference).inputStream() } catch (_: Exception) { throw invalidFile() }

    @Synchronized
    fun discard(reference: String, retained: Collection<String>) {
        pending -= reference
        if (isReference(reference) && reference !in retained) file(reference).delete()
    }

    /** Called once after loading providers; only this store's filenames are eligible. */
    @Synchronized
    fun cleanup(retained: Collection<String>) {
        directory.listFiles()?.forEach { candidate ->
            val reference = PREFIX + candidate.name
            if ((isReference(reference) && reference !in retained && reference !in pending) ||
                (candidate.name.startsWith("import-") && candidate.name.endsWith(".tmp"))) candidate.delete()
        }
    }

    private fun file(reference: String): File {
        require(isReference(reference))
        val result = File(directory, reference.removePrefix(PREFIX))
        require(result.canonicalFile.parentFile == directory.canonicalFile)
        return result
    }

    companion object {
        const val MAX_BYTES = 20L * 1024 * 1024
        private const val PREFIX = "local-playlist:"
        private val REFERENCE = Regex("local-playlist:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.m3u")
        fun isReference(value: String) = REFERENCE.matches(value)
        fun invalidFile() = UiIOException("Invalid playlist file", R.string.set_b_m3u_invalid_file)
    }
}
