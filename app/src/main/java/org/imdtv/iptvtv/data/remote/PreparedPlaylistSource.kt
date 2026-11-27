package org.imdtv.iptvtv.data.remote

import java.io.Closeable
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.imdtv.iptvtv.data.model.*
import org.imdtv.iptvtv.data.source.PlaylistSource

/** Private encrypted disk staging, one kind at a time; the ephemeral key never reaches disk.
 * Only objects written by this instance are deserialized. No network object serialization is accepted.
 */
internal class PreparedPlaylistSource private constructor(private val directory: File) : PlaylistSource, Closeable {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var guides = emptyList<String>()
    private var skippedCount = 0

    private fun write(name: String, value: Any) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        File(directory, name).outputStream().buffered().use { output ->
            output.write(cipher.iv)
            ObjectOutputStream(CipherOutputStream(output, cipher)).use { it.writeObject(value) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> read(name: String): List<T> = File(directory, name).inputStream().buffered().use { input ->
        val iv = ByteArray(12)
        java.io.DataInputStream(input).readFully(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        ObjectInputStream(CipherInputStream(input, cipher)).use { it.readObject() as List<T> }
    }

    override suspend fun liveCategories(): List<Category> = read("live-categories")
    override suspend fun liveChannels(): List<Channel> = read("live")
    override suspend fun vodCategories(): List<Category> = read("movie-categories")
    override suspend fun movies(): List<Movie> = read("movies")
    override suspend fun seriesCategories(): List<Category> = read("series-categories")
    override suspend fun series(): List<Series> = read("series")
    override suspend fun movieDetail(id: String): MovieDetail = error("Staged catalogues contain no details")
    override suspend fun seriesDetail(id: String): SeriesDetail = error("Staged catalogues contain no details")
    override fun epgUrls() = guides
    override suspend fun skipped() = skippedCount
    override fun close() { directory.deleteRecursively() }

    companion object {
        suspend fun prepare(source: PlaylistSource, cache: File, loads: (Kind) -> Boolean, progress: (String) -> Unit): PreparedPlaylistSource {
            cache.mkdirs()
            val directory = File.createTempFile("remote-", ".stage", cache)
            check(directory.delete() && directory.mkdir())
            val staged = PreparedPlaylistSource(directory)
            try {
                progress("Preparing live channels")
                staged.write("live-categories", if (loads(Kind.LIVE)) source.liveCategories() else emptyList<Category>())
                staged.write("live", if (loads(Kind.LIVE)) source.liveChannels() else emptyList<Channel>())
                progress("Preparing movies")
                staged.write("movie-categories", if (loads(Kind.MOVIE)) source.vodCategories() else emptyList<Category>())
                staged.write("movies", if (loads(Kind.MOVIE)) source.movies() else emptyList<Movie>())
                progress("Preparing series")
                staged.write("series-categories", if (loads(Kind.SERIES)) source.seriesCategories() else emptyList<Category>())
                staged.write("series", if (loads(Kind.SERIES)) source.series() else emptyList<Series>())
                staged.guides = source.epgUrls()
                staged.skippedCount = source.skipped()
                return staged
            } catch (e: Throwable) {
                staged.close()
                throw e
            }
        }
    }
}
