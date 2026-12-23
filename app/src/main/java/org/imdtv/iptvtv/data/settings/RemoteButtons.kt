package org.imdtv.iptvtv.data.settings

import android.content.Context
import android.view.KeyEvent
import androidx.annotation.StringRes
import org.imdtv.iptvtv.R

enum class RemoteAction(@StringRes val labelRes: Int) {
    LAST_CHANNEL(R.string.set_b_btn_last_channel), LIVE_TV(R.string.live_tab_live), HOME(R.string.home_tab),
    MOVIES(R.string.live_tab_movies), SERIES(R.string.live_tab_series), SEARCH(R.string.live_tab_search),
    RECORDINGS(R.string.live_tab_recordings), RECORD(R.string.set_b_btn_record), SETTINGS(R.string.live_tab_settings),
}

fun parseRemoteButtons(s: String): Map<Int, RemoteAction> = s.split(',').mapNotNull { part ->
    val parts = part.split(':')
    if (parts.size != 2) return@mapNotNull null
    val code = parts[0].toIntOrNull() ?: return@mapNotNull null
    RemoteAction.entries.find { it.name == parts[1] }?.let { code to it }
}.toMap()

fun encodeRemoteButtons(m: Map<Int, RemoteAction>): String = m.entries.joinToString(",") { "${it.key}:${it.value.name}" }

private fun digitKey(code: Int) = code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
    code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9

private val reservedKeys = setOf(
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_UP_LEFT, KeyEvent.KEYCODE_DPAD_UP_RIGHT,
    KeyEvent.KEYCODE_DPAD_DOWN_LEFT, KeyEvent.KEYCODE_DPAD_DOWN_RIGHT,
    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
    KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP,
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
    KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_UNKNOWN,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_CLOSE,
    KeyEvent.KEYCODE_MEDIA_EJECT, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, KeyEvent.KEYCODE_MEDIA_TOP_MENU,
    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
    KeyEvent.KEYCODE_MEDIA_STEP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
    KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL,
)

fun assignableKey(code: Int, numbersForChannels: Boolean = true): Boolean =
    code > 0 && code <= KeyEvent.getMaxKeyCode() && code !in reservedKeys && !(numbersForChannels && digitKey(code))

fun remoteRecordKey(code: Int) = code == KeyEvent.KEYCODE_MEDIA_RECORD || code == KeyEvent.KEYCODE_DVR

/** Filtering affects execution only; saved digit mappings survive a switch back to channel numbers. */
fun activeRemoteButtons(s: AppSettings): Map<Int, RemoteAction> = parseRemoteButtons(s.remoteButtons).filter { (code, action) ->
    assignableKey(code, s.numberButtonsForChannels) && (!remoteRecordKey(code) || action == RemoteAction.RECORD)
}

fun suggestedAction(code: Int): RemoteAction = when (code) {
    KeyEvent.KEYCODE_LAST_CHANNEL -> RemoteAction.LAST_CHANNEL
    KeyEvent.KEYCODE_DVR, KeyEvent.KEYCODE_MEDIA_RECORD -> RemoteAction.RECORD
    KeyEvent.KEYCODE_SEARCH -> RemoteAction.SEARCH
    KeyEvent.KEYCODE_SETTINGS -> RemoteAction.SETTINGS
    else -> RemoteAction.LIVE_TV
}

fun keyName(context: Context, code: Int): String = when (code) {
    KeyEvent.KEYCODE_PROG_RED -> context.getString(R.string.set_b_btn_red)
    KeyEvent.KEYCODE_PROG_GREEN -> context.getString(R.string.set_b_btn_green)
    KeyEvent.KEYCODE_PROG_YELLOW -> context.getString(R.string.set_b_btn_yellow)
    KeyEvent.KEYCODE_PROG_BLUE -> context.getString(R.string.set_b_btn_blue)
    KeyEvent.KEYCODE_LAST_CHANNEL -> context.getString(R.string.set_b_btn_last_channel)
    KeyEvent.KEYCODE_DVR, KeyEvent.KEYCODE_MEDIA_RECORD -> context.getString(R.string.set_b_btn_record)
    KeyEvent.KEYCODE_SEARCH -> context.getString(R.string.live_tab_search)
    KeyEvent.KEYCODE_SETTINGS -> context.getString(R.string.live_tab_settings)
    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> (code - KeyEvent.KEYCODE_0).toString()
    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> (code - KeyEvent.KEYCODE_NUMPAD_0).toString()
    // Other keys retain Android's unambiguous technical identifier rather than an untranslated English label.
    else -> KeyEvent.keyCodeToString(code)
}

/** Owned by the visible settings rows; disposed or cancelled when the Activity loses the foreground. */
object RemoteCapture { var listener: ((Int) -> Unit)? = null }

/** A shortcut can open a dialog with its own window before the physical button is released. */
internal object RemoteKeyPresses {
    private val accepted = mutableMapOf<Pair<Int, Int>, Long>()
    fun accept(event: KeyEvent) { accepted[event.deviceId to event.keyCode] = event.downTime }
    fun consume(event: KeyEvent): Boolean {
        val key = event.deviceId to event.keyCode
        val downTime = accepted[key] ?: return false
        if (downTime != event.downTime) { accepted.remove(key); return false }
        if (event.action == KeyEvent.ACTION_UP || event.isCanceled) accepted.remove(key)
        return true
    }
    fun clear() { accepted.clear() }
}
