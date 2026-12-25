package org.imdtv.iptvtv.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import org.imdtv.iptvtv.ui.vod.VodItem

/** One small, private, restart-safe header. Never relies on the evictable image cache. */
internal class HomeHeaderStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "home_header")
    private val manifest get() = AtomicFile(File(directory, "header.json"))
    data class Entry(val data: JSONObject, val image: File)

    fun read(): Entry? = try {
        val data = JSONObject(manifest.openRead().bufferedReader().use { it.readText() })
        val name = data.getString("image")
        require(name.matches(Regex("[a-f0-9-]+\\.jpg")))
        val image = File(directory, name)
        require(image.isFile && image.length() > 0)
        Entry(data, image)
    } catch (_: Exception) { null }

    fun write(item: VodItem, language: String, genres: Set<String>, plot: String?, bitmap: Bitmap): Entry {
        directory.mkdirs()
        val image = File(directory, "${java.util.UUID.randomUUID()}.jpg")
        try {
            image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            val data = JSONObject().put("id", item.id).put("kind", item.kind.name)
                .put("provider", item.providerId).put("remote", item.remoteId)
                .put("language", language).put("genres", genres.sorted().joinToString(","))
                .put("plot", plot.orEmpty()).put("image", image.name)
            val output = manifest.startWrite()
            try {
                output.write(data.toString().toByteArray(Charsets.UTF_8))
                manifest.finishWrite(output)
            } catch (e: Exception) { manifest.failWrite(output); throw e }
            directory.listFiles()?.filter { it.extension == "jpg" && it != image }?.forEach { it.delete() }
            return Entry(data, image)
        } catch (e: Exception) { image.delete(); throw e }
    }
}
