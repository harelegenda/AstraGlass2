package org.imdtv.iptvtv.data.metadata

import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.imdtv.iptvtv.data.repo.VodPlatform
import org.imdtv.iptvtv.ui.vod.VodItem
import org.imdtv.iptvtv.data.db.PlatformSeriesIdentityRow
import java.io.IOException
import org.imdtv.iptvtv.data.model.Kind

data class PlatformSeriesMetadata(val tmdbId: Long? = null, val imdbId: String? = null,
    val tvmazeId: Int? = null, val names: Set<String> = emptySet(), val year: Int? = null,
    val networkIds: Set<Int> = emptySet(), val networkNames: Set<String> = emptySet())
data class PlatformLookup(val imdbId: String? = null, val tvmazeId: Int? = null,
    val onRequest: (() -> Boolean)? = null)
data class PlatformConfirmedIdentity(val ids: Map<String, String>, val conflicting: Boolean)
internal class PlatformRateLimit(val waitMillis: Long) : IOException("TVmaze rate limit")

/** Disk-backed confirmed series identities; never maps production companies. */
class PlatformNetworkIndex(private val directory: File) {
    private val contentIdentities by lazy { PlatformContentIdentities(database) }
    private val scanLock = kotlinx.coroutines.sync.Mutex()
    private val catalogueLock = kotlinx.coroutines.sync.Mutex()
    private val workerLock = kotlinx.coroutines.sync.Mutex()
    private val workerWake = MutableStateFlow(0L)
    fun wakeReconcile() { workerWake.update { it + 1 } }
    private var epoch = 0L
    val configuration = MutableStateFlow(false to 0L)
    @Volatile private var mirrorRevision: Long? = null
    private var catalogueKey: Pair<Long, Long>? = null
    private var catalogueCache: Map<VodPlatform, Map<Long, List<Long>>> = emptyMap()
    @Volatile private var enabled = false
    @Synchronized fun configure(value: Boolean) {
        val changed = enabled != value
        if (changed) epoch++
        enabled = value
        if (!value) {
            contentIdentities.clear()
            database.execSQL("DELETE FROM identity"); database.execSQL("DELETE FROM networks"); database.execSQL("DELETE FROM scanned")
            database.execSQL("DELETE FROM series_metadata")
            for (table in listOf("external_id", "subject_platform", "subject_title", "local_subject", "legacy_maze", "lookup_attempt", "catalog_series")) database.execSQL("DELETE FROM $table")
            mirrorRevision = null
            normalizedTitles.clear()
            database.execSQL("DELETE FROM platform_state WHERE name!='sources_v1'")
            revision.update { it + 1 }
        } else if (changed) revision.update { it + 1 }
        configuration.value = value to epoch
        if (changed) wakeReconcile()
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
            execSQL("CREATE TABLE IF NOT EXISTS catalog_series(id INTEGER PRIMARY KEY,provider INTEGER,remote TEXT,category INTEGER,name TEXT,year INTEGER,title TEXT,imdb TEXT)")
            execSQL("CREATE INDEX IF NOT EXISTS catalog_title ON catalog_series(title,year)")
            execSQL("CREATE INDEX IF NOT EXISTS catalog_local ON catalog_series(provider,remote)")
            execSQL("CREATE INDEX IF NOT EXISTS catalog_imdb ON catalog_series(imdb)")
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
                val workerUpdated = rawQuery("SELECT 1 FROM platform_state WHERE name='worker_v2'", null).use { it.moveToFirst() }
                if (!workerUpdated) {
                    execSQL("DELETE FROM platform_state WHERE name IN ('next_run','cursor','cycle_pending','cycle_parental','complete')")
                    execSQL("INSERT INTO platform_state VALUES('worker_v2',1)")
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
        if (!enabled) return
        val contentChanged = contentIdentities.record(data)
        if (recordData(data) || contentChanged) revision.update { it + 1 }
    }
    // Called under this index's monitor; a disk-cache scan publishes one revision.
    private fun recordData(data: JsonObject): Boolean {
        return tmdbSeriesMetadata(data)?.let(::recordMetadata) ?: false
    }
    @Synchronized fun bind(item: VodItem, id: Long) {
        if (!enabled) return
        bindContent(item.kind, PlatformSeriesIdentityRow(id = item.id, providerId = item.providerId,
            remoteId = item.remoteId, categoryId = item.categoryId, name = item.name, year = item.year), id)
        if (item.kind != org.imdtv.iptvtv.data.model.Kind.SERIES) return
        if (id <= 0) return
        var changed = recordMetadata(PlatformSeriesMetadata(tmdbId = id))
        val subject = database.rawQuery("SELECT subject FROM external_id WHERE source='TMDB' AND value=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else return }
        if (insert("local_subject", "provider" to item.providerId, "remote" to item.remoteId, "subject" to subject)) changed = true
        if (changed) revision.update { it + 1 }
    }
    @Synchronized fun bindContent(kind: Kind, row: PlatformSeriesIdentityRow, id: Long) {
        if (enabled && contentIdentities.bind(kind, row, id)) revision.update { it + 1 }
    }
    @Synchronized fun needsContentLookup(kind: Kind, row: PlatformSeriesIdentityRow): Boolean =
        enabled && contentIdentities.needsLookup(kind, row)
    @Synchronized fun contentAttempted(kind: Kind, row: PlatformSeriesIdentityRow) {
        if (enabled) contentIdentities.attempted(kind, row)
    }
    // Callers hold the index monitor. Bound repeated provider-title normalization.
    private val normalizedTitles = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }
    private fun titleKey(name: String) = normalizedTitles.getOrPut(name) {
        cleanSeriesTitle(name).trim().lowercase(java.util.Locale.ROOT)
    }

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

    private data class Resolved(val platforms: Set<VodPlatform>, val hint: PlatformLookup,
        val externalIds: Map<String, String> = emptyMap(), val conflicting: Boolean = false)

    /** Bounded batches; reuse the same conflict checks as platform assignment. */
    @Synchronized fun confirmedIdentities(rows: List<PlatformSeriesIdentityRow>, kind: Kind = Kind.SERIES): Map<Long, PlatformConfirmedIdentity> {
        val legacy = if (kind == Kind.SERIES) resolve(rows).mapValues {
            PlatformConfirmedIdentity(it.value.externalIds, it.value.conflicting)
        } else emptyMap()
        if (!enabled) return legacy
        val content = contentIdentities.resolve(kind, rows)
        return (legacy.keys + content.keys).associateWith { id ->
            val old = legacy[id]; val current = content[id]
            val conflicting = old?.conflicting == true || current?.conflicting == true ||
                old?.ids.orEmpty().any { (source, value) -> current?.ids?.get(source)?.let { it != value } == true }
            PlatformConfirmedIdentity(old?.ids.orEmpty() + current?.ids.orEmpty(), conflicting)
        }
    }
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
        val remotes = rows.map { it.remoteId }.filter(imdbPattern::matches).distinct()
        if (remotes.isNotEmpty()) database.rawQuery("SELECT value,subject FROM external_id WHERE source='IMDB' AND value IN (${remotes.joinToString { "?" }})", remotes.toTypedArray()).use {
            while (it.moveToNext()) imdb[it.getString(0)] = it.getString(1)
        }
        val titleRows = rows.filter { it.year != null && local[it.providerId to it.remoteId] == null && imdb[it.remoteId] == null }
        val normalized = titleRows.associate { it.id to titleKey(it.name) }
        if (titleRows.isNotEmpty()) database.rawQuery("SELECT name,year,subject FROM subject_title WHERE " + titleRows.joinToString(" OR ") { "(name=? AND year=?)" },
            titleRows.flatMap { listOf(normalized.getValue(it.id), it.year.toString()) }.toTypedArray()).use {
            while (it.moveToNext()) titles.getOrPut(it.getString(0) to it.getInt(1)) { mutableSetOf() }.add(it.getString(2))
        }
        val candidates = rows.associate { row -> row.id to (local[row.providerId to row.remoteId]
            ?: imdb[row.remoteId] ?: row.year?.let { titles[normalized.getValue(row.id) to it]?.singleOrNull() }) }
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
            row.id to if (conflict) Resolved(emptySet(), PlatformLookup(imdbId = remoteImdb), conflicting = true) else
                Resolved(platforms[candidate].orEmpty(), PlatformLookup(ids["IMDB"] ?: remoteImdb, ids["TVMAZE"]?.toIntOrNull()), ids.toMap())
        }
    }

    /** Mirror only compact identity columns. Unchanged names never need normalizing again. */
    private suspend fun mirror(db: org.imdtv.iptvtv.data.db.AppDatabase, catalog: Long, token: Pair<Boolean, Long>): Boolean {
        if (mirrorRevision == catalog) return true
        var after = 0L
        var changed = false
        while (configuration.value == token && token.first) {
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            currentCoroutineContext().ensureActive()
            val batch = db.seriesDao().platformIdentities(after, 100)
            if (batch.isEmpty()) break
            synchronized(this) {
                if (configuration.value != token) return false
                val old = mutableMapOf<Long, Pair<PlatformSeriesIdentityRow, String>>()
                database.rawQuery("SELECT id,provider,remote,category,name,year,title FROM catalog_series WHERE id IN (${batch.joinToString { "?" }})",
                    batch.map { it.id.toString() }.toTypedArray()).use {
                    while (it.moveToNext()) {
                        val row = PlatformSeriesIdentityRow(it.getLong(0), it.getLong(1), it.getString(2),
                            if (it.isNull(3)) null else it.getLong(3), it.getString(4), if (it.isNull(5)) null else it.getInt(5))
                        old[row.id] = row to it.getString(6)
                    }
                }
                database.beginTransaction()
                try {
                    for (row in batch) {
                        val previous = old[row.id]
                        if (previous?.first == row.copy(categoryName = null)) continue
                        val title = previous?.takeIf { it.first.name == row.name }?.second ?: titleKey(row.name)
                        database.execSQL("INSERT OR REPLACE INTO catalog_series VALUES(?,?,?,?,?,?,?,?)",
                            arrayOf(row.id, row.providerId, row.remoteId, row.categoryId, row.name, row.year, title,
                                row.remoteId.takeIf(imdbPattern::matches)))
                        changed = true
                    }
                    // Remove vanished IDs in this cursor interval without writing a
                    // seen marker for every unchanged catalogue row.
                    database.execSQL("DELETE FROM catalog_series WHERE id>? AND id<=? AND id NOT IN (${batch.joinToString { "?" }})",
                        (listOf(after, batch.last().id) + batch.map { it.id }).toTypedArray())
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
            }
            after = batch.last().id
            // Small pages and a yield keep the first indexing pass off the hot path.
            delay(50)
            if (batch.size < 100) break
        }
        synchronized(this) {
            if (configuration.value != token || !token.first) return false
            database.execSQL("DELETE FROM catalog_series WHERE id>?", arrayOf(after))
            mirrorRevision = catalog
        }
        if (changed) wakeReconcile()
        return true
    }

    /** One shared background build. Metadata changes join the persisted title mirror
     * through indexed SQL, without another Room scan or Kotlin title-normalization pass.
     */
    suspend fun catalogue(db: org.imdtv.iptvtv.data.db.AppDatabase, catalog: Long, network: Long): Map<VodPlatform, Map<Long, List<Long>>> = withContext(Dispatchers.IO) {
        catalogueLock.withLock {
            val key = catalog to network
            if (catalogueKey == key) return@withLock catalogueCache
            val result = mutableMapOf<VodPlatform, MutableMap<Long, MutableList<Long>>>()
            val token = configuration.value
            if (!token.first) return@withLock emptyMap()
            val hasPlatforms = synchronized(this@PlatformNetworkIndex) {
                database.rawQuery("SELECT 1 FROM subject_platform LIMIT 1", null).use { it.moveToFirst() }
            }
            if (!hasPlatforms) {
                catalogueCache = emptyMap(); catalogueKey = key
                return@withLock catalogueCache
            }
            if (!mirror(db, catalog, token)) return@withLock emptyMap()
            synchronized(this@PlatformNetworkIndex) {
                if (configuration.value != token) return@withLock emptyMap()
                database.rawQuery("""WITH titles AS (
                    SELECT name,year,MIN(subject) AS subject FROM subject_title
                    GROUP BY name,year HAVING count(DISTINCT subject)=1)
                    SELECT DISTINCT c.id,c.category,p.platform FROM catalog_series c
                    LEFT JOIN local_subject l ON l.provider=c.provider AND l.remote=c.remote
                    LEFT JOIN external_id r ON r.source='IMDB' AND r.value=c.imdb
                    LEFT JOIN titles t ON t.name=c.title AND t.year=c.year
                    JOIN subject_platform p ON p.subject=coalesce(l.subject,r.subject,t.subject)
                    LEFT JOIN external_id known ON known.source='IMDB' AND known.subject=p.subject
                    WHERE c.category IS NOT NULL
                    AND (l.subject IS NULL OR r.subject IS NULL OR l.subject=r.subject)
                    AND (c.imdb IS NULL OR known.value IS NULL OR c.imdb=known.value)
                    ORDER BY c.id""", null).use {
                    while (it.moveToNext()) {
                        result.getOrPut(VodPlatform.valueOf(it.getString(2))) { mutableMapOf() }
                            .getOrPut(it.getLong(1)) { mutableListOf() }.add(it.getLong(0))
                    }
                }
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
            org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
            ensureActive()
            if (!enabled) return@withContext
            if (file.extension != "json" || file.length() > 2L * 1024 * 1024) continue
            val key = "${if (tmdb) "tmdb" else "maze"}:${file.name}:${file.lastModified()}:content-v1"
            val seen = synchronized(this@PlatformNetworkIndex) {
                database.rawQuery("SELECT 1 FROM scanned WHERE name=?", arrayOf(key)).use { it.moveToFirst() }
            }
            if (seen) continue
            try {
                // Release each decoded file before opening the next one.
                val data = if (tmdb) {
                    val entry = json.decodeFromString<TmdbCache>(file.readText())
                    val body = json.parseToJsonElement(entry.body).jsonObject
                    synchronized(this@PlatformNetworkIndex) {
                        if (enabled && contentIdentities.record(body)) changed = true
                    }
                    tmdbSeriesMetadata(body)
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

    private data class Round(val changed: Boolean, val complete: Boolean = false, val pause: Long = 120_000L)

    /** One cancellable scheduler, including its pauses. Duplicate callers only wake it.
     * A round has 30 real requests and a bounded amount of local work, never a busy loop.
     */
    suspend fun reconcile(db: org.imdtv.iptvtv.data.db.AppDatabase, policy: suspend () -> Pair<Boolean, Boolean>,
        fetch: suspend (PlatformSeriesIdentityRow, PlatformLookup) -> PlatformSeriesMetadata?) = withContext(Dispatchers.IO) {
        wakeReconcile()
        if (!workerLock.tryLock()) return@withContext
        try {
            var observedWake = workerWake.value - 1
            while (enabled && policy().first) {
                org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                currentCoroutineContext().ensureActive()
                val wake = workerWake.value
                if (wake != observedWake) {
                    observedWake = wake
                    if (state("complete") == 1L) state("next_run", 0)
                }
                val wait = maxOf(state("next_run"), state("retry_after")) - System.currentTimeMillis()
                if (wait > 0) {
                    withTimeoutOrNull(minOf(wait, 60_000L)) { workerWake.first { it != wake } }
                    // A newly visible catalogue may invalidate a completed six-hour
                    // idle period. Never bypass the short round pause or HTTP backoff.
                    if (workerWake.value != wake && state("complete") == 1L) state("next_run", 0)
                    continue
                }
                try {
                    val round = reconcileRound(db, policy, fetch)
                    if (!enabled || !policy().first) break
                    state("complete", if (round.complete) 1 else 0)
                    state("next_run", System.currentTimeMillis() + if (round.complete) 6 * 60 * 60 * 1000L else round.pause)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    android.util.Log.w("VodPlatforms", "Platform reconciliation postponed", e)
                    state("complete", 0)
                    state("next_run", System.currentTimeMillis() + 300_000L)
                }
            }
        } finally { workerLock.unlock() }
    }

    private suspend fun reconcileRound(db: org.imdtv.iptvtv.data.db.AppDatabase,
        policy: suspend () -> Pair<Boolean, Boolean>,
        fetch: suspend (PlatformSeriesIdentityRow, PlatformLookup) -> PlatformSeriesMetadata?): Round {
        var changed = false
        var cursor = state("cursor")
        var pending = state("cycle_pending") != 0L
        val configurationToken = configuration.value
        val parental = policy().second
        val parentalKey = if (parental) 1L else 0L
        if (state("cycle_parental") != parentalKey) { cursor = 0; pending = false }
        state("cycle_parental", parentalKey)
        var requests = 0
        var examined = 0
        var lastStart = 0L
        val named = db.categoryDao().platformCategories(parental)
            .filter { cat -> VodPlatform.entries.any { it.matches(cat.name) } }.map { it.id }
        // Leave room for scalar bind parameters on Android's older SQLite versions.
        val skipNamed = named.isNotEmpty() && named.size <= 896
        val excluded = if (skipNamed) named else emptyList()
        try {
            while (requests < 30 && examined < 200 && enabled) {
                val current = policy()
                if (!current.first) return Round(changed)
                if (current.second != parental) { cursor = 0; pending = false; return Round(changed) }
                val batch = db.seriesDao().visiblePlatformIdentities(cursor, 20, parental, excluded, skipNamed)
                if (batch.isEmpty()) {
                    val complete = !pending
                    cursor = 0; pending = false
                    return Round(changed, complete)
                }
                val candidates = batch.filterNot { row -> VodPlatform.entries.any { it.matches(row.categoryName.orEmpty()) } }
                val resolved = resolve(candidates)
                val recent = recentAttempts(candidates)
                for (row in batch) {
                    org.imdtv.iptvtv.player.VodPlaybackWork.awaitIdle()
                    currentCoroutineContext().ensureActive()
                    if (requests >= 30 || examined >= 200) break
                    cursor = row.id; examined++
                    val known = resolved[row.id] ?: continue
                    if (known.platforms.isNotEmpty()) continue
                    pending = true
                    if (row.providerId to row.remoteId in recent) continue
                    delay((lastStart + 3_000L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    val before = policy()
                    if (!enabled || !before.first) return Round(changed)
                    val visible = db.seriesDao().visiblePlatformIdentity(row.id, before.second) ?: continue
                    if (visible != row) continue
                    val fresh = resolve(listOf(visible))[row.id] ?: continue
                    if (fresh.platforms.isNotEmpty()) continue
                    val token = synchronized(this@PlatformNetworkIndex) { epoch }
                    try {
                        val result = fetch(visible, fresh.hint.copy(onRequest = {
                            synchronized(this@PlatformNetworkIndex) {
                                if (!enabled || epoch != token || requests >= 30 ||
                                    resolve(listOf(visible))[visible.id]?.platforms?.isNotEmpty() == true) false else {
                                    database.execSQL("INSERT OR REPLACE INTO lookup_attempt VALUES(?,?,?)", arrayOf(row.providerId, row.remoteId, System.currentTimeMillis()))
                                    requests++; lastStart = android.os.SystemClock.elapsedRealtime()
                                    true
                                }
                            }
                        }))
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
                        state("retry_after", System.currentTimeMillis() + maxOf(120_000L, e.waitMillis))
                        return Round(changed)
                    } catch (e: CancellationException) { throw e }
                    catch (_: IOException) { return Round(changed, pause = 300_000L) }
                }
                // Even a page consisting entirely of assigned titles yields to UI work.
                delay(25)
            }
            // Assigned/ineligible rows must not turn a local page boundary into a
            // two-minute network-budget pause. Continue that bounded scan shortly.
            return Round(changed, pause = if (requests == 0) 1_000L else 120_000L)
        } finally {
            if (changed) revision.update { it + 1 }
            if (configuration.value == configurationToken) {
                state("cursor", cursor)
                state("cycle_pending", if (pending) 1 else 0)
            }
        }
    }

    @Synchronized private fun recentAttempts(rows: List<PlatformSeriesIdentityRow>): Set<Pair<Long, String>> {
        if (rows.isEmpty()) return emptySet()
        val result = mutableSetOf<Pair<Long, String>>()
        database.rawQuery("SELECT provider,remote FROM lookup_attempt WHERE at>? AND (" +
            rows.joinToString(" OR ") { "(provider=? AND remote=?)" } + ")",
            (listOf((System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L).toString()) +
                rows.flatMap { listOf(it.providerId.toString(), it.remoteId) }).toTypedArray()).use {
            while (it.moveToNext()) result.add(it.getLong(0) to it.getString(1))
        }
        return result
    }
}
