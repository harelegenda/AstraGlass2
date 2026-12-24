package org.imdtv.iptvtv.data.metadata

import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.json.*
import org.imdtv.iptvtv.data.db.PlatformSeriesIdentityRow
import org.imdtv.iptvtv.data.model.Kind
import java.text.Normalizer
import java.util.Locale

/** Uses the platform index's connection and monitor. Movie and series TMDB IDs are separate namespaces. */
internal class PlatformContentIdentities(private val db: SQLiteDatabase) {
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS content_identity(kind TEXT,tmdb INTEGER,imdb TEXT,complete INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(kind,tmdb))")
        db.execSQL("CREATE TABLE IF NOT EXISTS content_title(kind TEXT,tmdb INTEGER,name TEXT,year INTEGER,PRIMARY KEY(kind,tmdb,name,year))")
        db.execSQL("CREATE TABLE IF NOT EXISTS content_binding(kind TEXT,provider INTEGER,remote TEXT,name TEXT,year INTEGER,tmdb INTEGER,conflicting INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(kind,provider,remote))")
        db.execSQL("CREATE TABLE IF NOT EXISTS content_attempt(kind TEXT,provider INTEGER,remote TEXT,at INTEGER,PRIMARY KEY(kind,provider,remote))")
    }
    private data class Identity(val imdb: String?, val complete: Boolean)
    private data class Binding(val name: String, val year: Int?, val id: Long, val conflicting: Boolean)
    private data class Snapshot(
        val ids: Map<Pair<Kind, Long>, Identity>,
        val titles: Map<Triple<Kind, String, Int>, Set<Long>>,
        val bindings: Map<Triple<Kind, Long, String>, Binding>,
        val attempts: MutableMap<Triple<Kind, Long, String>, Long>,
    )
    private var snapshot: Snapshot? = null
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val imdbPattern = Regex("tt\\d+")
    private fun key(name: String) = Normalizer.normalize(name, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(punctuation, " ").trim()
    fun clear() {
        for (table in listOf("content_identity", "content_title", "content_binding", "content_attempt")) db.execSQL("DELETE FROM $table")
        snapshot = null
    }
    private fun state(): Snapshot {
        snapshot?.let { return it }
        val ids = mutableMapOf<Pair<Kind, Long>, Identity>()
        db.rawQuery("SELECT kind,tmdb,imdb,complete FROM content_identity", null).use {
            while (it.moveToNext()) ids[Kind.valueOf(it.getString(0)) to it.getLong(1)] = Identity(it.getString(2), it.getInt(3) != 0)
        }
        val titles = mutableMapOf<Triple<Kind, String, Int>, MutableSet<Long>>()
        db.rawQuery("SELECT kind,tmdb,name,year FROM content_title", null).use {
            while (it.moveToNext()) titles.getOrPut(Triple(Kind.valueOf(it.getString(0)), it.getString(2), it.getInt(3))) { mutableSetOf() }.add(it.getLong(1))
        }
        val bindings = mutableMapOf<Triple<Kind, Long, String>, Binding>()
        db.rawQuery("SELECT kind,provider,remote,name,year,tmdb,conflicting FROM content_binding", null).use {
            while (it.moveToNext()) bindings[Triple(Kind.valueOf(it.getString(0)), it.getLong(1), it.getString(2))] =
                Binding(it.getString(3), if (it.isNull(4)) null else it.getInt(4), it.getLong(5), it.getInt(6) != 0)
        }
        val attempts = mutableMapOf<Triple<Kind, Long, String>, Long>()
        db.rawQuery("SELECT kind,provider,remote,at FROM content_attempt", null).use {
            while (it.moveToNext()) attempts[Triple(Kind.valueOf(it.getString(0)), it.getLong(1), it.getString(2))] = it.getLong(3)
        }
        return Snapshot(ids, titles, bindings, attempts).also { snapshot = it }
    }

    /** Accept detail objects only, not search hits, seasons, episodes or production-company guesses. */
    fun record(data: JsonObject): Boolean {
        fun text(obj: JsonObject, field: String) = (obj[field] as? JsonPrimitive)?.contentOrNull
        val kind = when {
            data["release_date"] != null && data["title"] != null -> Kind.MOVIE
            data["first_air_date"] != null && data["seasons"] is JsonArray -> Kind.SERIES
            else -> return false
        }
        val id = text(data, "id")?.toLongOrNull()?.takeIf { it > 0 } ?: return false
        val date = if (kind == Kind.MOVIE) "release_date" else "first_air_date"
        val year = text(data, date)?.take(4)?.toIntOrNull()
        val external = data["external_ids"] as? JsonObject
        val imdb = (text(data, "imdb_id") ?: external?.let { text(it, "imdb_id") })?.takeIf(imdbPattern::matches)
        val previous = state().ids[kind to id]
        if (previous?.imdb != null && imdb != null && previous.imdb != imdb) return false
        val names = listOfNotNull(text(data, "title"), text(data, "original_title"), text(data, "name"), text(data, "original_name")).toMutableSet()
        val translations = data["translations"] as? JsonObject
        (translations?.get("translations") as? JsonArray).orEmpty().forEach { entry ->
            val translated = (entry as? JsonObject)?.get("data") as? JsonObject ?: return@forEach
            listOfNotNull(text(translated, "title"), text(translated, "name")).forEach(names::add)
        }
        val alternatives = data["alternative_titles"] as? JsonObject
        ((alternatives?.get("titles") ?: alternatives?.get("results")) as? JsonArray).orEmpty().forEach { entry ->
            (entry as? JsonObject)?.let { text(it, "title") }?.let(names::add)
        }
        val complete = previous?.complete == true || translations?.get("translations") is JsonArray
        var changed = previous == null || previous.imdb == null && imdb != null || previous.complete != complete
        val titleKeys = names.map(::key).filter(String::isNotBlank)
        if (!changed && (year == null || titleKeys.all { id in state().titles[Triple(kind, it, year)].orEmpty() })) return false
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR REPLACE INTO content_identity VALUES(?,?,?,?)", arrayOf(kind.name, id, imdb ?: previous?.imdb, if (complete) 1 else 0))
            if (year != null) for (name in titleKeys) {
                val values = android.content.ContentValues().apply {
                    put("kind", kind.name); put("tmdb", id); put("name", name); put("year", year)
                }
                if (db.insertWithOnConflict("content_title", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) changed = true
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if (changed) snapshot = null
        return changed
    }

    fun bind(kind: Kind, row: PlatformSeriesIdentityRow, id: Long): Boolean {
        if (id <= 0) return false
        val previous = state().bindings[Triple(kind, row.providerId, row.remoteId)]
        if (previous?.name == row.name && previous.year == row.year && previous.id == id) return false
        val conflicting = previous?.name == row.name && previous.year == row.year && (previous.id != id || previous.conflicting)
        db.execSQL("INSERT OR REPLACE INTO content_binding VALUES(?,?,?,?,?,?,?)",
            arrayOf(kind.name, row.providerId, row.remoteId, row.name, row.year, id, if (conflicting) 1 else 0))
        snapshot = null
        return true
    }

    fun resolve(kind: Kind, rows: List<PlatformSeriesIdentityRow>): Map<Long, PlatformConfirmedIdentity> {
        val state = state()
        return rows.mapNotNull { row ->
            val binding = state.bindings[Triple(kind, row.providerId, row.remoteId)]?.takeIf { it.name == row.name && it.year == row.year }
            val ids = mutableSetOf<Long>()
            binding?.let { ids.add(it.id) }
            if (imdbPattern.matches(row.remoteId)) state.ids.filter { it.key.first == kind && it.value.imdb == row.remoteId }.keys.forEach { ids.add(it.second) }
            val search = metadataSearchTitle(row.name, row.year)
            search.year?.let { year ->
                val full = state.titles[Triple(kind, key(search.title), year)].orEmpty()
                // Prefer a complete title. Compound fragments only count against confirmed aliases.
                if (full.isNotEmpty()) ids.addAll(full) else {
                    val parts = editionSearchTitles(row.name, row.year).drop(1)
                        .map { state.titles[Triple(kind, key(it), year)].orEmpty() }.filter { it.isNotEmpty() }
                    if (parts.size >= 2) ids.addAll(parts.flatten())
                }
            }
            if (ids.isEmpty()) return@mapNotNull null
            val id = ids.singleOrNull()
            val imdb = id?.let { state.ids[kind to it]?.imdb }
            val conflicting = binding?.conflicting == true || ids.size != 1 ||
                (imdb != null && imdbPattern.matches(row.remoteId) && row.remoteId != imdb)
            row.id to PlatformConfirmedIdentity(if (id == null) emptyMap() else buildMap {
                put("TMDB", id.toString()); imdb?.let { put("IMDB", it) }
            }, conflicting)
        }.toMap()
    }

    fun needsLookup(kind: Kind, row: PlatformSeriesIdentityRow): Boolean {
        val resolved = resolve(kind, listOf(row))[row.id]
        if (resolved?.conflicting == true) return false
        val id = resolved?.ids?.get("TMDB")?.toLongOrNull()
        if (id != null && state().ids[kind to id]?.complete == true) return false
        val last = state().attempts[Triple(kind, row.providerId, row.remoteId)] ?: 0L
        return System.currentTimeMillis() - last >= 30 * 60_000L
    }
    fun attempted(kind: Kind, row: PlatformSeriesIdentityRow) {
        val time = System.currentTimeMillis()
        db.execSQL("INSERT OR REPLACE INTO content_attempt VALUES(?,?,?,?)", arrayOf(kind.name, row.providerId, row.remoteId, time))
        state().attempts[Triple(kind, row.providerId, row.remoteId)] = time
    }
}
