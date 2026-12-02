package org.imdtv.iptvtv.ui.vod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.data.settings.VodPreviewMode
import org.imdtv.iptvtv.player.PlayerManager
import org.imdtv.iptvtv.player.PreviewPlaybackState
import org.imdtv.iptvtv.player.PreviewSessionId
import org.imdtv.iptvtv.player.PreviewStartResult
import org.imdtv.iptvtv.player.VodPreviewRequest
import java.util.concurrent.atomic.AtomicLong

data class PosterFocusEvent(val item: VodItem?, val posterInstanceId: Long, val focused: Boolean,
    val areaId: String = "", val episodeRemoteId: String? = null)

/** Only stable IDs participate: metadata updates must not restart the same episode. */
data class PreviewKey(val providerId: Long, val kind: org.imdtv.iptvtv.data.model.Kind, val itemId: Long,
    val remoteId: String, val posterInstanceId: Long, val screenId: String, val areaId: String,
    val episodeRemoteId: String? = null)

data class VodPreviewTarget(val item: VodItem, val posterInstanceId: Long, val screenId: String,
    val areaId: String, val episodeRemoteId: String? = null) {
    val key get() = PreviewKey(item.providerId, item.kind, item.id, item.remoteId,
        posterInstanceId, screenId, areaId, episodeRemoteId)
}
enum class VodPreviewPhase { WAITING, RESOLVING, LOADING, PLAYING, FINISHED }
data class VodPreviewState(val sessionId: PreviewSessionId, val target: VodPreviewTarget,
    val phase: VodPreviewPhase, val firstFrameRendered: Boolean = false)

/** Main-thread confined. Session IDs are process-wide, including across ViewModel replacements. */
class VodPreviewController(
    private val scope: CoroutineScope,
    private val player: PlayerManager,
    private val prefetch: suspend (VodPreviewTarget, () -> Boolean) -> Unit,
    private val resolve: suspend (VodPreviewTarget, PreviewSessionId, VodPreviewMode, () -> Boolean) -> VodPreviewRequest?,
) {
    private val mutableState = MutableStateFlow<VodPreviewState?>(null)
    val state: StateFlow<VodPreviewState?> = mutableState
    private var target: VodPreviewTarget? = null
    private var mode = VodPreviewMode.OFF
    private var job: Job? = null

    init {
        scope.launch {
            player.previewStatus.collect { status ->
                val current = mutableState.value ?: return@collect
                if (status?.sessionId == current.sessionId &&
                    status.state in listOf(PreviewPlaybackState.Ended, PreviewPlaybackState.Failed)) finish(current.sessionId)
            }
        }
    }

    fun focus(event: PosterFocusEvent, screenId: String) {
        if (event.focused && event.item == null) { cancelPreview(); return }
        if (!event.focused || event.item == null) {
            val item = event.item ?: return
            val lost = VodPreviewTarget(item, event.posterInstanceId, screenId, event.areaId, event.episodeRemoteId)
            if (target?.key == lost.key) cancelPreview()
            return
        }
        val next = VodPreviewTarget(event.item, event.posterInstanceId, screenId, event.areaId, event.episodeRemoteId)
        if (target?.key == next.key) return
        cancelPreview()
        target = next
        begin()
    }

    fun setMode(next: VodPreviewMode) {
        if (next == mode) return
        mode = next
        if (next == VodPreviewMode.OFF) { invalidate(); return }
        val current = mutableState.value
        if (current?.phase in listOf(VodPreviewPhase.LOADING, VodPreviewPhase.PLAYING)) {
            player.setVodPreviewMuted(current!!.sessionId, next == VodPreviewMode.MUTED)
        } else {
            invalidate()
            begin()
        }
    }

    fun cancelPreview() { target = null; invalidate() }

    fun cancelScreen(screenId: String) { if (target?.screenId == screenId) cancelPreview() }

    private fun invalidate() {
        val old = mutableState.value?.sessionId
        mutableState.value = null // invalidate before cancellation or player callbacks
        job?.cancel(); job = null
        old?.let(player::stopVodPreview)
    }

    private fun begin() {
        val selected = target ?: return
        val selectedMode = mode.takeIf { it != VodPreviewMode.OFF } ?: return
        val id = PreviewSessionId(sessions.incrementAndGet())
        mutableState.value = VodPreviewState(id, selected, VodPreviewPhase.WAITING)
        fun current() = mutableState.value?.sessionId == id && target?.key == selected.key && mode == selectedMode
        job = scope.launch {
            try {
                // Only the waiter belongs to this focus job; provider IO is ViewModel-owned.
                launch { prefetch(selected, ::current) }
                delay(325)
                if (!current()) return@launch
                mutableState.value = mutableState.value?.copy(phase = VodPreviewPhase.RESOLVING)
                val request = resolve(selected, id, selectedMode, ::current)
                if (!current()) return@launch
                if (request == null) { finish(id); return@launch }
                // Stay RESOLVING during the suspended acquisition: a mode change restarts this generation.
                val result = player.startVodPreview(request)
                if (!current()) { player.stopVodPreview(id); return@launch }
                if (result != PreviewStartResult.Started) { finish(id); return@launch }
                mutableState.value = mutableState.value?.let {
                    it.copy(phase = if (it.firstFrameRendered) VodPreviewPhase.PLAYING else VodPreviewPhase.LOADING)
                }
                delay(35_000)
                if (mutableState.value?.sessionId == id) finish(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (mutableState.value?.sessionId == id) finish(id)
            }
        }
    }

    fun renderedFirstFrame(id: PreviewSessionId) {
        val current = mutableState.value?.takeIf { it.sessionId == id } ?: return
        if (player.previewStatus.value?.sessionId != id) return
        mutableState.value = current.copy(firstFrameRendered = true, phase = VodPreviewPhase.PLAYING)
    }

    private fun finish(id: PreviewSessionId) {
        val current = mutableState.value?.takeIf { it.sessionId == id } ?: return
        mutableState.value = current.copy(phase = VodPreviewPhase.FINISHED, firstFrameRendered = false)
        player.stopVodPreview(id)
    }

    companion object { private val sessions = AtomicLong() }
}
