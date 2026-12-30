package org.imdtv.iptvtv.data.db

import androidx.room.withTransaction

/** SQLite before Android 11 takes at most 999 values in a statement. */
private const val MAX_VALUES = 999

/**
 * New rows, many per statement, in one transaction: a third of the time Room's row by row upsert takes on a TV box (156,000 films).
 * A row that is there already (a unique index says so) is left as it is. Columns not in [columns] get their SQL default or null.
 */
suspend fun AppDatabase.insertRows(table: String, columns: List<String>, rows: List<Array<Any?>>) = withTransaction { insertAll(table, columns, rows) }

/** [insertRows] on a background thread of the caller's own. */
fun AppDatabase.insertRowsBlocking(table: String, columns: List<String>, rows: List<Array<Any?>>) = runInTransaction { insertAll(table, columns, rows) }

private fun AppDatabase.insertAll(table: String, columns: List<String>, rows: List<Array<Any?>>) {
    require(columns.isNotEmpty() && columns.size <= MAX_VALUES)
    require(rows.all { it.size == columns.size })
    val db = openHelper.writableDatabase
    rows.chunked(MAX_VALUES / columns.size).groupBy { it.size }.forEach { (size, batches) ->
        val row = columns.joinToString(",", "(", ")") { "?" }
        db.compileStatement("INSERT OR IGNORE INTO `$table` (${columns.joinToString(",") { "`$it`" }}) VALUES " + List(size) { row }.joinToString(",")).use { s ->
            batches.forEach { batch ->
                var i = 1
                batch.forEach { values -> values.forEach { v -> when (v) {
                    null -> s.bindNull(i++); is String -> s.bindString(i++, v); is Double -> s.bindDouble(i++, v); else -> s.bindLong(i++, (v as Number).toLong())
                } } }
                s.execute()
            }
        }
    }
}
