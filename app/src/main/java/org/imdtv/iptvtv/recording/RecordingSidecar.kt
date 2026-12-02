package org.imdtv.iptvtv.recording

import org.json.JSONException
import org.json.JSONObject

/** Portable metadata stored next to a finalized TS file. Never contains stream URLs or credentials. */
data class RecordingSidecar(
    val channelName: String,
    val title: String,
    val description: String?,
    val scheduledStart: Long,
    val scheduledEnd: Long,
    val actualStart: Long?,
    val actualEnd: Long?,
    val status: RecStatus,
    val bytes: Long,
    val positionMs: Long,
    val watched: Boolean,
) {
    fun toJson(): String = JSONObject().apply {
        put("version", VERSION)
        put("channelName", channelName)
        put("title", title)
        put("description", description ?: JSONObject.NULL)
        put("scheduledStart", scheduledStart)
        put("scheduledEnd", scheduledEnd)
        put("actualStart", actualStart ?: JSONObject.NULL)
        put("actualEnd", actualEnd ?: JSONObject.NULL)
        put("status", status.name)
        put("bytes", bytes)
        put("positionMs", positionMs)
        put("watched", watched)
    }.toString()

    companion object {
        const val VERSION = 1

        fun fromJson(json: String): RecordingSidecar {
            val o = JSONObject(json)
            if (o.optInt("version", -1) != VERSION) throw JSONException("Unsupported recording sidecar version")
            val watched = o.getBoolean("watched")
            return RecordingSidecar(
                channelName = o.getString("channelName"),
                title = o.getString("title"),
                description = o.optString("description").takeIf { it.isNotEmpty() && it != "null" },
                scheduledStart = o.getLong("scheduledStart"),
                scheduledEnd = o.getLong("scheduledEnd"),
                actualStart = o.longOrNull("actualStart"),
                actualEnd = o.longOrNull("actualEnd"),
                status = RecStatus.valueOf(o.getString("status")),
                bytes = o.getLong("bytes").coerceAtLeast(0),
                positionMs = if (watched) 0 else o.getLong("positionMs").coerceAtLeast(0),
                watched = watched,
            )
        }

        private fun JSONObject.longOrNull(key: String): Long? =
            if (!has(key) || isNull(key)) null else getLong(key)
    }
}

fun RecordingEntity.sidecar() = RecordingSidecar(
    channelName, title, description, scheduledStart, scheduledEnd, actualStart, actualEnd,
    status, bytes, positionMs, watched,
)

data class RecordingFile(val location: String, val name: String, val bytes: Long, val modified: Long)
