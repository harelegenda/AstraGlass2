package org.imdtv.iptvtv.data.metadata

import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*
import org.imdtv.iptvtv.data.repo.VodPlatform
import org.imdtv.iptvtv.ui.vod.VodItem

/** Disk-backed confirmed series identities; never maps production companies. */
class PlatformNetworkIndex(private val directory: File) {
    private val scanLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var enabled = false
    @Synchronized fun configure(value: Boolean) {
        enabled = value
        if (!value) {
            database.execSQL("DELETE FROM identity"); database.execSQL("DELETE FROM networks"); database.execSQL("DELETE FROM scanned")
            revision.update { it + 1 }
        }
    }
    val revision = MutableStateFlow(0L)
    private val database by lazy {
        directory.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(File(directory.parentFile, "platforms.sqlite"), null).apply {
            execSQL("CREATE TABLE IF NOT EXISTS networks(tmdb INTEGER, platform TEXT, PRIMARY KEY(tmdb,platform))")
            execSQL("CREATE TABLE IF NOT EXISTS identity(provider INTEGER, remote TEXT, kind TEXT, tmdb INTEGER, PRIMARY KEY(provider,remote,kind))")
            execSQL("CREATE TABLE IF NOT EXISTS scanned(name TEXT PRIMARY KEY)")
        }
    }
    // TMDB /network IDs, verified against the network pages (not provider IDs).
    private val networks = mapOf(213 to VodPlatform.NETFLIX, 49 to VodPlatform.HBO,
        3186 to VodPlatform.HBO, 6783 to VodPlatform.HBO, 4330 to VodPlatform.PARAMOUNT,
        2739 to VodPlatform.DISNEY, 1024 to VodPlatform.PRIME, 2552 to VodPlatform.APPLE,
        3353 to VodPlatform.SKY, 1063 to VodPlatform.SKY, 453 to VodPlatform.HULU)
    @Synchronized fun record(data: JsonObject) {
        if (!enabled) return
        val id = (data["id"] as? JsonPrimitive)?.longOrNull ?: return
        val rows = data["networks"] as? JsonArray ?: return
        if (data["first_air_date"] == null || data["seasons"] == null) return
        var changed = false
        for (row in rows) {
            val platform = ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.intOrNull?.let(networks::get) ?: continue
            val values = android.content.ContentValues().apply { put("tmdb", id); put("platform", platform.name) }
            if (database.insertWithOnConflict("networks", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) changed = true
        }
        if (changed) revision.update { it + 1 }
    }
    @Synchronized fun bind(item: VodItem, id: Long) {
        if (!enabled) return
        if (item.kind != org.imdtv.iptvtv.data.model.Kind.SERIES) return
        val same = database.rawQuery("SELECT tmdb FROM identity WHERE provider=? AND remote=? AND kind=?", arrayOf(item.providerId.toString(), item.remoteId, item.kind.name)).use { it.moveToFirst() && it.getLong(0) == id }
        if (same) return
        val values = android.content.ContentValues().apply {
            put("provider", item.providerId); put("remote", item.remoteId); put("kind", item.kind.name); put("tmdb", id)
        }
        database.insertWithOnConflict("identity", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        revision.update { it + 1 }
    }
    @Synchronized fun matches(item: VodItem, platform: VodPlatform): Boolean = database.rawQuery(
        "SELECT 1 FROM identity i JOIN networks n ON n.tmdb=i.tmdb WHERE i.provider=? AND i.remote=? AND i.kind=? AND n.platform=? LIMIT 1",
        arrayOf(item.providerId.toString(), item.remoteId, item.kind.name, platform.name)).use { it.moveToFirst() }
    @Synchronized fun categories(db: org.imdtv.iptvtv.data.db.AppDatabase, platform: VodPlatform): Set<Long> {
        val result = mutableSetOf<Long>()
        database.rawQuery("SELECT i.provider,i.remote FROM identity i JOIN networks n ON n.tmdb=i.tmdb WHERE n.platform=? AND i.kind='SERIES'", arrayOf(platform.name)).use { rows ->
            while (rows.moveToNext()) db.openHelper.readableDatabase.query(
                "SELECT categoryId FROM series WHERE providerId=? AND remoteId=?", arrayOf(rows.getLong(0), rows.getString(1))).use {
                if (it.moveToFirst() && !it.isNull(0)) result.add(it.getLong(0))
            }
        }
        return result
    }
    suspend fun scan() = withContext(Dispatchers.IO) {
        if (!scanLock.tryLock()) return@withContext
        try {
        val json = Json { ignoreUnknownKeys = true }
        for (file in File(directory, "tmdb").listFiles().orEmpty()) {
            ensureActive()
            if (!enabled) return@withContext
            if (file.extension != "json") continue
            val key = file.name + ":" + file.lastModified()
            val seen = synchronized(this@PlatformNetworkIndex) {
                database.rawQuery("SELECT 1 FROM scanned WHERE name=?", arrayOf(key)).use { it.moveToFirst() }
            }
            if (seen) continue
            try {
                val entry = json.decodeFromString<TmdbCache>(file.readText())
                record(json.parseToJsonElement(entry.body).jsonObject)
                synchronized(this@PlatformNetworkIndex) { database.execSQL("INSERT OR IGNORE INTO scanned VALUES(?)", arrayOf(key)) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Retry unreadable files later. */ }
            delay(10)
        }
        } finally { scanLock.unlock() }
    }
}
