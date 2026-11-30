package org.imdtv.iptvtv.player.timeshift

import androidx.media3.common.C
import androidx.media3.common.Player

internal class TimeshiftControls(private val player: Player) {
    fun pause(paused: Boolean) { player.playWhenReady = !paused }
    fun toggle() = pause(player.playWhenReady)
    fun seek(deltaMs: Long) {
        if (player.duration != C.TIME_UNSET && player.duration >= 0)
            player.seekTo((player.currentPosition + deltaMs).coerceIn(0, player.duration))
    }
    fun live() { player.seekToDefaultPosition(); player.play() }
}
internal fun expiredPosition(pausedAbsoluteMs: Long?, oldestMs: Long): Boolean =
    pausedAbsoluteMs != null && pausedAbsoluteMs < oldestMs
internal fun delayLabel(offsetMs: Long): String = "-%02d:%02d".format(java.util.Locale.ROOT, offsetMs / 60000, offsetMs / 1000 % 60)
