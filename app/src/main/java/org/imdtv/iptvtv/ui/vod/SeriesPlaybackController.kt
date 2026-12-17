package org.imdtv.iptvtv.ui.vod

import android.os.SystemClock
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.imdtv.iptvtv.data.model.Episode
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.SeriesAutoNextMode
import org.imdtv.iptvtv.player.PlaybackPurpose
import org.imdtv.iptvtv.player.PlayerManager

data class NextEpisodePrompt(val episode: Episode, val remainingSeconds: Int, val progress: Float)
data class SeriesOverlayState(
    val nextEpisodePrompt: NextEpisodePrompt? = null,
    val introSkipPrompt: Boolean = false,
)

/** Owned by VodViewModel, independently of translated or invalidated detail caches. Main thread only. */
class SeriesPlaybackController(
    scope: CoroutineScope,
    private val player: PlayerManager,
    private val autoNext: () -> Unit,
) {
    data class Session(
        val providerId: Long,
        val item: VodItem,
        val episode: Episode,
        val episodes: List<Episode>,
        val url: String,
        val playbackGeneration: Long,
    )

    var session: Session? = null
        private set
    var playbackGeneration = 0L
        private set
    var cancelledForEpisodeId: String? = null
        private set
    var dismissalGeneration = 0L
        private set
    private var introDismissed = false
    private var elapsedMs = 0L
    private var lastTick = SystemClock.elapsedRealtime()
    private var advancing = false
    private var fullScreen = false
    private var dialogOpen = false
    private var settings = AppSettings()
    private val mutableState = MutableStateFlow(SeriesOverlayState())
    val state: StateFlow<SeriesOverlayState> = mutableState.asStateFlow()

    init {
        scope.launch {
            while (true) {
                delay(250)
                tick()
            }
        }
    }

    fun start(providerId: Long, item: VodItem, episode: Episode, episodes: List<Episode>, url: String) {
        playbackGeneration++
        session = Session(providerId, item.copy(), episode.copy(),
            episodes.filter { it.season > 0 }.sortedWith(compareBy<Episode> { it.season }.thenBy { it.number })
                .distinctBy { it.remoteId }.map { it.copy() }, url, playbackGeneration)
        cancelledForEpisodeId = null
        introDismissed = false
        advancing = false
        resetCountdown()
    }

    fun clear() {
        playbackGeneration++
        session = null
        cancelledForEpisodeId = null
        introDismissed = false
        advancing = false
        resetCountdown()
    }

    /** A source change keeps episode ordering and all per-episode prompt state. */
    fun updateSource(previousUrl: String, url: String) {
        val current = session ?: return
        if (current.url != previousUrl) return
        playbackGeneration++
        session = current.copy(url = url, playbackGeneration = playbackGeneration)
        advancing = false
        resetCountdown()
    }

    fun setSettings(value: AppSettings) {
        if (settings.seriesAutoNextMode != value.seriesAutoNextMode) resetCountdown()
        settings = value
        tick()
    }

    fun setDialogOpen(value: Boolean) {
        dialogOpen = value
        lastTick = SystemClock.elapsedRealtime()
        tick()
    }

    fun setFullScreen(value: Boolean) {
        fullScreen = value
        lastTick = SystemClock.elapsedRealtime()
        tick()
    }

    fun isCurrent(value: Session): Boolean = session === value && player.currentUrl == value.url &&
        (player.playingUrl.value == null || (player.playbackOwner.value?.purpose == PlaybackPurpose.NORMAL &&
            player.playbackOwner.value?.providerId == value.providerId))

    fun canTransition(value: Session, automatic: Boolean): Boolean {
        if (!isCurrent(value) || player.playingUrl.value != value.url || !fullScreen) return false
        if (!automatic) return true
        val p = player.player
        return !dialogOpen && !player.seriesPromptsBlocked && player.playerWindowFocused &&
            settings.seriesAutoNextMode != SeriesAutoNextMode.OFF &&
            (p.isPlaying || (p.playbackState == Player.STATE_ENDED && p.playWhenReady))
    }

    fun nextEpisode(value: Session? = session): Episode? {
        if (value == null || value.episode.season <= 0) return null
        val index = value.episodes.indexOfFirst { it.remoteId == value.episode.remoteId }
        return if (index >= 0) value.episodes.getOrNull(index + 1) else null
    }

    /** Claim before any provider/parental IO, preventing repeat ticks and double presses. */
    fun beginNext(): Session? {
        val current = session ?: return null
        if (advancing || !isCurrent(current) || nextEpisode(current) == null) return null
        advancing = true
        mutableState.value = SeriesOverlayState()
        return current
    }

    fun finishNext(value: Session) {
        if (session === value) {
            advancing = false
            // Suppress another timer while a provider guard may still own the accepted retry callback.
            cancelledForEpisodeId = value.episode.remoteId
            resetCountdown()
        }
    }

    fun dismissNextEpisode() {
        dismissalGeneration++
        cancelledForEpisodeId = session?.episode?.remoteId
        resetCountdown()
    }

    fun dismissIntro() {
        introDismissed = true
        mutableState.value = mutableState.value.copy(introSkipPrompt = false)
    }

    fun skipIntro() {
        tick()
        if (!mutableState.value.introSkipPrompt) return
        val p = player.player
        if (!p.isCurrentMediaItemSeekable) return
        p.seekTo((p.currentPosition + 85_000L).coerceAtMost(p.duration - 15_000L))
        dismissIntro()
    }

    private fun resetCountdown() {
        elapsedMs = 0
        lastTick = SystemClock.elapsedRealtime()
        mutableState.value = SeriesOverlayState()
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val delta = (now - lastTick).coerceIn(0L, 500L)
        lastTick = now
        val current = session ?: return
        if (!isCurrent(current)) { clear(); return }
        val p = player.player
        val available = fullScreen && player.playingUrl.value == current.url &&
            !dialogOpen && !player.seriesPromptsBlocked && player.playerWindowFocused && !advancing
        // Background releases the media item, making duration/state temporarily unknown. Keep countdown time.
        if (!available) { mutableState.value = SeriesOverlayState(); return }
        if (p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_IDLE) {
            mutableState.value = mutableState.value.copy(introSkipPrompt = false)
            return
        }
        val duration = p.duration
        val position = p.currentPosition
        val regular = current.episode.season > 0
        val intro = available && regular && settings.seriesIntroSkipButton && !introDismissed &&
            p.isCurrentMediaItemSeekable && duration > 180_000L && position in 5_000L..150_000L
        val next = nextEpisode(current)
        val ended = p.playbackState == Player.STATE_ENDED
        val inWindow = ended || (settings.seriesAutoNextMode == SeriesAutoNextMode.COUNTDOWN &&
            duration > 45_000L && position >= duration - 40_000L && position < duration)
        val eligible = regular && next != null && settings.seriesAutoNextMode != SeriesAutoNextMode.OFF &&
            cancelledForEpisodeId != current.episode.remoteId && inWindow
        if (!eligible) elapsedMs = 0L
        // ENDED inherently has isPlaying=false; playWhenReady distinguishes it from an explicit pause.
        val running = available && eligible && (p.isPlaying || (ended && p.playWhenReady))
        val countdownToEnd = settings.seriesAutoNextMode == SeriesAutoNextMode.COUNTDOWN
        if (running && !countdownToEnd) elapsedMs = (elapsedMs + delta).coerceAtMost(10_000L)
        // Follow media time through pauses, buffering, seeks and playback-speed changes.
        val remainingSeconds = if (countdownToEnd)
            ((duration - position) / 1000L).toInt().coerceAtLeast(1)
        else ((10_000L - elapsedMs + 999L) / 1000L).toInt()
        val progress = if (countdownToEnd) (1f - (duration - position) / 40_000f).coerceIn(0f, 1f)
            else (elapsedMs / 10_000f).coerceIn(0f, 1f)
        mutableState.value = SeriesOverlayState(
            nextEpisodePrompt = if (available && eligible) NextEpisodePrompt(next!!,
                remainingSeconds, progress) else null,
            introSkipPrompt = intro,
        )
        if (running && (if (countdownToEnd) ended else elapsedMs >= 10_000L)) autoNext()
    }
}

