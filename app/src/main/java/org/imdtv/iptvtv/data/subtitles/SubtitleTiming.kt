package org.imdtv.iptvtv.data.subtitles

import kotlin.math.abs
import kotlin.math.roundToLong

enum class SubtitleFpsMode { AUTO, NORMAL, PAL_TO_FILM, FILM_TO_PAL }
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)
const val FILM_FPS = 24000.0 / 1001.0
fun subtitleFactor(mode: SubtitleFpsMode, subtitleFps: Double?, videoFps: Double?): Double {
    fun near(value: Double?, target: Double) = value != null && value.isFinite() && value > 0 && abs(value - target) <= .02
    return when (mode) {
        SubtitleFpsMode.NORMAL -> 1.0
        SubtitleFpsMode.PAL_TO_FILM -> 25.0 / FILM_FPS
        SubtitleFpsMode.FILM_TO_PAL -> FILM_FPS / 25.0
        SubtitleFpsMode.AUTO -> when {
            near(subtitleFps, 25.0) && near(videoFps, FILM_FPS) -> 25.0 / FILM_FPS
            near(subtitleFps, FILM_FPS) && near(videoFps, 25.0) -> FILM_FPS / 25.0
            else -> 1.0
        }
    }
}
fun subtitleSyncDelay(positionMs: Long, cueStartMs: Long, factor: Double): Long? {
    if (positionMs < 0 || cueStartMs < 0 || !factor.isFinite() || factor <= 0) return null
    val delay = positionMs - (cueStartMs * factor).roundToLong()
    return delay.takeIf { it in -600000L..600000L }
}
