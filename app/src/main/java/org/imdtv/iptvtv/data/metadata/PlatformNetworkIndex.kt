package org.imdtv.iptvtv.data.metadata

import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.imdtv.iptvtv.data.repo.VodPlatform
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.data.db.PlatformSeriesIdentityRow
import java.io.IOException

data class PlatformSeriesMetadata(val tmdbId: Long? = null, val imdbId: String? = null,
    val tvmazeId: Int? = null, val names: Set<String> = emptySet(), val year: Int? = null,
    val networkIds: Set<Int> = emptySet(), val networkNames: Set<String> = emptySet())
data class PlatformLookup(val imdbId: String? = null, val tvmazeId: Int? = null)
internal class PlatformRateLimit(val waitMillis: Long) : IOException("TVmaze rate limit")

/** Disk-backed confirmed series identities; never maps production companies. */
class PlatformNetworkIndex(private val directory: File) {
    private val scanLock = kotlinx.coroutines.sync.Mutex()
    private val catalogueLock = kotlinx.coroutines.sync.Mutex()
    private val workerLock = kotlinx.coroutines.sync.Mutex()
    private var epoch = 0L
    private var catalogueKey: Pair<Long, Long>? = null
    private var catalogueCache: Map<VodPlatform, Map<Long, List<Long>>> = emptyMap()
    @Volatile private var enabled = false
    @Synchronized fun configure(value: Boolean) {
        val changed = enabled != value
        if (changed) epoch++
        enabled = value
        if (!value) {
            database.execSQL("DELETE FROM identity"); database.execSQL("DELETE FROM networks"); database.execSQL("DELETE FROM scanned")
            database.execSQL("DELETE FROM series_metadata")
            for (table in listOf("external_id", "subject_platform", "subject_title", "local_subject", "legacy_maze", "lookup_attempt")) database.execSQL("DELETE FROM $table")
            database.execSQL("DELETE FROM platform_state WHERE name!='sources_v1'")
            revision.update { it + 1 }
        } else if (changed) revision.update { it + 1 }
    }
    val revision = MutableStateFlow(0L)
    private val database by lazy {
        directory.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(File(directory.parentFile, "platforms.sqlite"), null).apply {
            execSQL("CREATE TABLE IF NOT EXISTS networks(tmdb INTEGER, platform TEXT, PRIMARY KEY(tmdb,platform))")
            execSQL("CREATE TABLE IF NOT EXISTS identity(provider INTEGER, remote TEXT, kind TEXT, tmdb INTEGER, PRIMARY KEY(provider,remote,kind))")
            execSQL("CREATE TABLE IF NOT EXISTS scanned(name TEXT PRIMARY KEY)")
            execSQL("CREATE TABLE IF NOT EXISTS series_metadata(tmdb INTEGER, name TEXT, year INTEGER, PRIMARY KEY(tmdb,name,year))")
            execSQL("CREATE TABLE IF NOT EXISTS external_id(source TEXT,value TEXT,subject TEXT,PRIMARY KEY(source,value))")
            execSQL("CREATE INDEX IF NOT EXISTS external_subject ON external_id(subject)")
            execSQL("CREATE TABLE IF NOT EXISTS subject_platform(subject TEXT,source TEXT,platform TEXT,PRIMARY KEY(subject,source,platform))")
            execSQL("CREATE TABLE IF NOT EXISTS subject_title(subject TEXT,name TEXT,year INTEGER,PRIMARY KEY(subject,name,year))")
            execSQL("CREATE INDEX IF NOT EXISTS title_lookup ON subject_title(name,year)")
            execSQL("CREATE TABLE IF NOT EXISTS local_subject(provider INTEGER,remote TEXT,subject TEXT,PRIMARY KEY(provider,remote))")
            execSQL("CREATE TABLE IF NOT EXISTS legacy_maze(cacheKey TEXT PRIMARY KEY,showId INTEGER)")
            execSQL("CREATE TABLE IF NOT EXISTS lookup_attempt(provider INTEGER,remote TEXT,at INTEGER,PRIMARY KEY(provider,remote))")
            execSQL("CREATE TABLE IF NOT EXISTS platform_state(name TEXT PRIMARY KEY,value INTEGER)")
            beginTransaction()
            try {
                val migrated = rawQuery("SELECT 1 FROM platform_state WHERE name='sources_v1'", null).use { it.moveToFirst() }
                if (!migrated) {
                    execSQL("INSERT OR IGNORE INTO external_id SELECT 'TMDB',CAST(tmdb AS TEXT),'TMDB:' || tmdb FROM networks UNION SELECT 'TMDB',CAST(tmdb AS TEXT),'TMDB:' || tmdb FROM series_metadata UNION SELECT 'TMDB',CAST(tmdb AS TEXT),'TMDB:' || tmdb FROM identity WHERE kind='SERIES'")
                    execSQL("INSERT OR IGNORE INTO subject_platform SELECT 'TMDB:' || tmdb,'TMDB',platform FROM networks")
                    execSQL("INSERT OR IGNORE INTO subject_title SELECT 'TMDB:' || tmdb,name,year FROM series_metadata")
                    execSQL("INSERT OR IGNORE INTO local_subject SELECT provider,remote,'TMDB:' || tmdb FROM identity WHERE kind='SERIES'")
                    execSQL("INSERT INTO platform_state VALUES('sources_v1',1)")
                }
                setTransactionSuccessful()
            } finally { endTransaction() }
        }
    }
    // TMDB /network IDs, verified against the network pages (not provider IDs).
    private val networks = mapOf(213 to VodPlatform.NETFLIX, 49 to VodPlatform.HBO,
        3186 to VodPlatform.HBO, 6783 to VodPlatform.HBO, 4330 to VodPlatform.PARAMOUNT,
        2739 to VodPlatform.DISNEY, 1024 to VodPlatform.PRIME, 2552 to VodPlatform.APPLE,
        3353 to VodPlatform.SKY, 1063 to VodPlatform.SKY, 453 to VodPlatform.HULU)
    @Synchronized fun record(data: JsonObject) {
        if (recordData(data)) revision.update { it + 1 }
    }
    // Called under this index's monitor; a disk-cache scan publishes one revision.
    private fun recordData(data: JsonObject): Boolean {
        return tmdbSeriesMetadata(data)?.let(::recordMetadata) ?: false
    }
    @Synchronized fun bind(item: VodItem, id: Long) {
        if (!enabled) return
        if (item.kind != org.imdtv.iptvtv.data.model.Kind.SERIES) return
        if (id <= 0) return
        var changed = recordMetadata(PlatformSeriesMetadata(tmdbId = id))
        val subject = database.rawQuery("SELECT subject FROM external_id WHERE source='TMDB' AND value=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else return }
        if (insert("local_subject", "provider" to item.providerId, "remote" to item.remoteId, "subject" to subject)) changed = true
        if (changed) revision.update { it + 1 }
    }
    private fun titleKey(name: String) = cleanSeriesTitle(name).trim().lowercase(java.util.Locale.ROOT)

    private val imdbPattern = Regex("tt\\d+")
    private val aliases = mapOf(
        "netflix" to VodPlatform.NETFLIX, "hbo" to VodPlatform.HBO, "hbomax" to VodPlatform.HBO, "max" to VodPlatform.HBO,
        "paramount" to VodPlatform.PARAMOUNT, "paramountplus" to VodPlatform.PARAMOUNT,
        "disney" to VodPlatform.DISNEY, "disneyplus" to VodPlatform.DISNEY,
        "amazon" to VodPlatform.PRIME, "prime" to VodPlatform.PRIME, "primevideo" to VodPlatform.PRIME,
        "amazonprime" to VodPlatform.PRIME, "amazonprimevideo" to VodPlatform.PRIME,
        "apple" to VodPlatform.APPLE, "appletv" to VodPlatform.APPLE, "appletvplus" to VodPlatform.APPLE,
        "sky" to VodPlatform.SKY, "skyone" to VodPlatform.SKY, "skyatlantic" to VodPlatform.SKY,
        "skyshowtime" to VodPlatform.SKY, "peacock" to VodPlatform.SKY, "hulu" to VodPlatform.HULU)
    private fun alias(name: String) = aliases[name.lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")]
    private fun insert(table: String, vararg fields: Pair<String, Any?>): Boolean {
        val values = android.content.ContentValues().apply { for ((name, value) in fields) when (value) {
            is Long -> put(name, value); is Int -> put(name, value); else -> put(name, value?.toString())
        } }
        return database.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }
    @Synchronized fun record(data: PlatformSeriesMetadata) {
        if (recordMetadata(data)) revision.update { it + 1 }
    }

    /** Only shared external IDs join subjects. Conflicting IDs never overwrite a group. */
    private fun recordMetadata(data: PlatformSeriesMetadata): Boolean {
        if (!enabled) return false
        val ids = listOfNotNull(data.tmdbId?.takeIf { it > 0 }?.let { "TMDB" to it.toString() },
            data.imdbId?.takeIf(imdbPattern::matches)?.let { "IMDB" to it },
            data.tvmazeId?.takeIf { it > 0 }?.let { "TVMAZE" to it.toString() })
        if (ids.isEmpty()) return false
        database.beginTransaction()
        try {
            val subjects = ids.mapNotNull { (source, value) -> database.rawQuery(
                "SELECT subject FROM external_id WHERE source=? AND value=?", arrayOf(source, value)).use { if (it.moveToFirst()) it.getString(0) else null } }.toSet()
            val allIds = ids.toMutableSet()
            for (subject in subjects) database.rawQuery("SELECT source,value FROM external_id WHERE subject=?", arrayOf(subject)).use {
                while (it.moveToNext()) allIds.add(it.getString(0) to it.getString(1))
            }
            if (allIds.groupBy { it.first }.any { it.value.size > 1 }) return false
            val target = subjects.sorted().firstOrNull() ?: "${ids.first().first}:${ids.first().second}"
            var changed = false
            for (subject in subjects - target) {
                database.execSQL("INSERT OR IGNORE INTO subject_platform SELECT ?,source,platform FROM subject_platform WHERE subject=?", arrayOf(target, subject))
                database.execSQL("INSERT OR IGNORE INTO subject_title SELECT ?,name,year FROM subject_title WHERE subject=?", arrayOf(target, subject))
                database.execSQL("UPDATE external_id SET subject=? WHERE subject=?", arrayOf(target, subject))
                database.execSQL("UPDATE local_subject SET subject=? WHERE subject=?", arrayOf(target, subject))
                database.execSQL("DELETE FROM subject_platform WHERE subject=?", arrayOf(subject))
                database.execSQL("DELETE FROM subject_title WHERE subject=?", arrayOf(subject))
                changed = true
            }
            for ((source, value) in ids) if (insert("external_id", "source" to source, "value" to value, "subject" to target)) changed = true
            val mapped = data.networkIds.mapNotNull(networks::get).map { "TMDB" to it } + data.networkNames.mapNotNull(::alias).map { "TVMAZE" to it }
            for ((source, platform) in mapped) if (insert("subject_platform", "subject" to target, "source" to source, "platform" to platform.name)) changed = true
            data.year?.let { year -> for (name in data.names.map(::titleKey).filter(String::isNotBlank)) {
                if (insert("subject_title", "subject" to target, "name" to name, "year" to year)) changed = true
            } }
            database.setTransactionSuccessful()
            return changed
        } finally { database.endTransaction() }
    }

    private data class Resolved(val platforms: Set<VodPlatform>, val hint: PlatformLookup)
    /** All temporary lookup maps are bounded by a single DAO page (100 rows). */
    @Synchronized private fun resolve(rows: List<PlatformSeriesIdentityRow>): Map<Long, Resolved> {
        if (!enabled || rows.isEmpty()) return emptyMap()
        val local = mutableMapOf<Pair<Long, String>, String>()
        val titles = mutableMapOf<Pair<String, Int>, MutableSet<String>>()
        val imdb = mutableMapOf<String, String>()
        database.rawQuery("SELECT provider,remote,subject FROM local_subject WHERE " + rows.joinToString(" OR ") { "(provider=? AND remote=?)" },
            rows.flatMap { listOf(it.providerId.toString(), it.remoteId) }.toTypedArray()).use {
            while (it.moveToNext()) local[it.getLong(0) to it.getString(1)] = it.getString(2)
        }
        val titleRows = rows.filter { it.year != null }
        if (titleRows.isNotEmpty()) database.rawQuery("SELECT name,year,subject FROM subject_title WHERE " + titleRows.joinToString(" OR ") { "(name=? AND year=?)" },
            titleRows.flatMap { listOf(titleKey(it.name), it.year.toString()) }.toTypedArray()).use {
            while (it.moveToNext()) titles.getOrPut(it.getString(0) to it.getInt(1)) { mutableSetOf() }.add(it.getString(2))
        }
        val remotes = rows.map { it.remoteId }.filter(imdbPattern::matches).distinct()
        if (remotes.isNotEmpty()) database.rawQuery("SELECT value,subject FROM external_id WHERE source='IMDB' AND value IN (${remotes.joinToString { "?" }})", remotes.toTypedArray()).use {
            while (it.moveToNext()) imdb[it.getString(0)] = it.getString(1)
        }
        val candidates = rows.associate { row -> row.id to (local[row.providerId to row.remoteId]
            ?: imdb[row.remoteId] ?: row.year?.let { titles[titleKey(row.name) to it]?.singleOrNull() }) }
        val subjects = candidates.values.filterNotNull().distinct()
        val external = mutableMapOf<String, MutableMap<String, String>>()
        val platforms = mutableMapOf<String, MutableSet<VodPlatform>>()
        if (subjects.isNotEmpty()) {
            val marks = subjects.joinToString { "?" }
            database.rawQuery("SELECT subject,source,value FROM external_id WHERE subject IN ($marks)", subjects.toTypedArray()).use {
                while (it.moveToNext()) external.getOrPut(it.getString(0)) { mutableMapOf() }[it.getString(1)] = it.getString(2)
            }
            database.rawQuery("SELECT subject,platform FROM subject_platform WHERE subject IN ($marks)", subjects.toTypedArray()).use {
                while (it.moveToNext()) platforms.getOrPut(it.getString(0)) { mutableSetOf() }.add(VodPlatform.valueOf(it.getString(1)))
            }
        }
        return rows.associate { row ->
            val candidate = candidates[row.id]
            val ids = external[candidate].orEmpty()
            val remoteImdb = row.remoteId.takeIf(imdbPattern::matches)
            val conflict = remoteImdb != null && ids["IMDB"] != null && ids["IMDB"] != remoteImdb ||
                local[row.providerId to row.remoteId]?.let { saved -> imdb[row.remoteId]?.let { it != saved } } == true
            row.id to if (conflict) Resolved(emptySet(), PlatformLookup(imdbId = remoteImdb)) else
                Resolved(platforms[candidate].orEmpty(), PlatformLookup(ids["IMDB"] ?: remoteImdb, ids["TVMAZE"]?.toIntOrNull()))
        }
    }

    /** One bounded catalogue pass per revision, shared by Home and platform details.
     * SeriesEntity has no TMDB column: use saved identities first, otherwise only an
     * unambiguous exact cached title AND year. Never equate a provider remote ID with TMDB.
     */
    suspend fun catalogue(db: org.imdtv.iptvtv.data.db.AppDatabase, catalog: Long, network: Long): Map<VodPlatform, Map<Long, List<Long>>> = withContext(Dispatchers.IO) {
        catalogueLock.withLock {
            val key = catalog to network
            if (catalogueKey == key) return@withLock catalogueCache
            val result = mutableMapOf<VodPlatform, MutableMap<Long, MutableList<Long>>>()
            var after = 0L
            val hasPlatforms = synchronized(this@PlatformNetworkIndex) {
                enabled && database.rawQuery("SELECT 1 FROM subject_platform LIMIT 1", null).use { it.moveToFirst() }
            }
            while (enabled && hasPlatforms) {
                ensureActive()
                val batch = db.seriesDao().platformIdentities(after, 100)
                if (batch.isEmpty()) break
                val resolved = resolve(batch)
                for (row in batch) {
                    val category = row.categoryId ?: continue
                    for (platform in resolved[row.id]?.platforms.orEmpty()) {
                        result.getOrPut(platform) { mutableMapOf() }.getOrPut(category) { mutableListOf() }.add(row.id)
                    }
                }
                after = batch.last().id
                if (batch.size < 100) break
            }
            catalogueCache = result
            catalogueKey = key
            catalogueCache
        }
    }
    suspend fun scan() = withContext(Dispatchers.IO) {
        if (!scanLock.tryLock()) return@withContext
        var changed = false
        try {
        val json = Json { ignoreUnknownKeys = true }
        for ((folder, tmdb) in listOf(File(directory, "tmdb") to true, directory to false)) {
        for (file in folder.listFiles().orEmpty()) {
            ensureActive()
            if (!enabled) return@withContext
            if (file.extension != "json" || file.length() > 2L * 1024 * 1024) continue
            val key = "${if (tmdb) "tmdb" else "maze"}:${file.name}:${file.lastModified()}:sources-v1"
            val seen = synchronized(this@PlatformNetworkIndex) {
                database.rawQuery("SELECT 1 FROM scanned WHERE name=?", arrayOf(key)).use { it.moveToFirst() }
            }
            if (seen) continue
            try {
                // Release each decoded file before opening the next one.
                val data = if (tmdb) {
                    val entry = json.decodeFromString<TmdbCache>(file.readText())
                    tmdbSeriesMetadata(json.parseToJsonElement(entry.body).jsonObject)
                } else {
                    val entry = json.decodeFromString<MetadataEntry>(file.readText())
                    synchronized(this@PlatformNetworkIndex) {
                        if (enabled && entry.showId != null) insert("legacy_maze", "cacheKey" to file.nameWithoutExtension, "showId" to entry.showId)
                    }
                    entry.platformMetadata()
                }
                synchronized(this@PlatformNetworkIndex) {
                    if (enabled) {
                        if (data != null && recordMetadata(data)) changed = true
                        database.execSQL("INSERT OR IGNORE INTO scanned VALUES(?)", arrayOf(key))
                    }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Retry unreadable files later. */ }
            delay(10)
        }
        }
        } finally {
            if (changed) revision.update { it + 1 }
            scanLock.unlock()
        }
    }

    @Synchronized fun legacyMazeId(key: String): Int? = if (!enabled) null else database.rawQuery(
        "SELECT showId FROM legacy_maze WHERE cacheKey=?", arrayOf(key)).use { if (it.moveToFirst()) it.getInt(0) else null }
    @Synchronized private fun state(name: String): Long = database.rawQuery("SELECT value FROM platform_state WHERE name=?", arrayOf(name)).use { if (it.moveToFirst()) it.getLong(0) else 0L }
    @Synchronized private fun state(name: String, value: Long) { database.execSQL("INSERT OR REPLACE INTO platform_state VALUES(?,?)", arrayOf(name, value)) }

    /** Single worker: at most 200 examined rows / 30 requests, then six hours of cooldown.
     * policy returns current (enabled, parental), re-read before and after each request.
     */
    suspend fun reconcile(db: org.imdtv.iptvtv.data.db.AppDatabase, policy: suspend () -> Pair<Boolean, Boolean>,
        fetch: suspend (PlatformSeriesIdentityRow, PlatformLookup) -> PlatformSeriesMetadata?) = withContext(Dispatchers.IO) {
        if (!workerLock.tryLock()) return@withContext
        var changed = false
        try {
            if (!enabled || !policy().first || state("next_run") > System.currentTimeMillis()) return@withContext
            state("next_run", System.currentTimeMillis() + 6 * 60 * 60 * 1000L)
            var cursor = state("cursor")
            var requests = 0
            var examined = 0
            var lastStart = 0L
            while (requests < 30 && examined < 200 && enabled) {
                val current = policy()
                if (!current.first) break
                val batch = db.seriesDao().visiblePlatformIdentities(cursor, 20, current.second)
                if (batch.isEmpty()) { state("cursor", 0); break }
                val resolved = resolve(batch)
                for (row in batch) {
                    ensureActive()
                    if (requests >= 30 || examined >= 200) break
                    cursor = row.id; examined++
                    state("cursor", cursor)
                    val known = resolved[row.id] ?: continue
                    if (known.platforms.isNotEmpty() || VodPlatform.entries.any { it.matches(row.categoryName.orEmpty()) }) continue
                    val recent = synchronized(this@PlatformNetworkIndex) { database.rawQuery("SELECT at FROM lookup_attempt WHERE provider=? AND remote=?",
                        arrayOf(row.providerId.toString(), row.remoteId)).use { it.moveToFirst() && it.getLong(0) > System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L } }
                    if (recent) continue
                    delay((lastStart + 3_000L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    val before = policy()
                    if (!enabled || !before.first) return@withContext
                    val visible = db.seriesDao().visiblePlatformIdentity(row.id, before.second) ?: continue
                    if (visible != row) continue
                    val fresh = resolve(listOf(visible))[row.id] ?: continue
                    if (fresh.platforms.isNotEmpty()) continue
                    val token = synchronized(this@PlatformNetworkIndex) { epoch }
                    synchronized(this@PlatformNetworkIndex) { database.execSQL("INSERT OR REPLACE INTO lookup_attempt VALUES(?,?,?)", arrayOf(row.providerId, row.remoteId, System.currentTimeMillis())) }
                    requests++; lastStart = android.os.SystemClock.elapsedRealtime()
                    try {
                        val result = fetch(visible, fresh.hint)
                        val after = policy()
                        if (result != null && after.first && db.seriesDao().visiblePlatformIdentity(row.id, after.second) == visible) {
                            synchronized(this@PlatformNetworkIndex) {
                                if (enabled && epoch == token) {
                                    if (recordMetadata(result)) changed = true
                                    val id = result.tvmazeId?.toString()
                                    if (id != null) database.rawQuery("SELECT subject FROM external_id WHERE source='TVMAZE' AND value=?", arrayOf(id)).use {
                                        if (it.moveToFirst()) {
                                            val subject = it.getString(0)
                                            val agrees = result.imdbId?.let { imdb -> database.rawQuery(
                                                "SELECT 1 FROM external_id WHERE subject=? AND source='IMDB' AND value=?", arrayOf(subject, imdb)).use { ids -> ids.moveToFirst() } } ?: true
                                            if (agrees && insert("local_subject", "provider" to row.providerId, "remote" to row.remoteId, "subject" to subject)) changed = true
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: PlatformRateLimit) {
                        state("next_run", System.currentTimeMillis() + maxOf(6 * 60 * 60 * 1000L, e.waitMillis))
                        return@withContext
                    } catch (e: CancellationException) { throw e } catch (_: IOException) { return@withContext }
                }
            }
        } finally {
            if (changed) revision.update { it + 1 }
            workerLock.unlock()
        }
    }
}
