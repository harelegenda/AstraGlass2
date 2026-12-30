package org.imdtv.iptvtv.player

import org.imdtv.iptvtv.data.subtitles.*

import org.imdtv.iptvtv.data.source.uiText
import org.imdtv.iptvtv.R
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException
import androidx.media3.exoplayer.video.MediaCodecVideoDecoderException
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import org.imdtv.iptvtv.data.security.Login
import org.imdtv.iptvtv.data.source.Drm
import org.imdtv.iptvtv.data.source.DrmException
import org.imdtv.iptvtv.data.source.DrmScheme
import org.imdtv.iptvtv.data.source.DrmSpec
import org.imdtv.iptvtv.data.source.drmSpec
import org.imdtv.iptvtv.data.source.isStalkerLink
import org.imdtv.iptvtv.data.source.StreamRequest
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import org.imdtv.iptvtv.data.security.withLogin
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.imdtv.iptvtv.data.settings.AudioDecoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** #52 Audio sync: the audio clock reported [delayMs] ahead, so video keeps that far in front of the sound. */
internal fun delayedPositionUs(positionUs: Long, delayMs: Int): Long =
    if (positionUs == androidx.media3.exoplayer.audio.AudioSink.CURRENT_POSITION_NOT_SET) positionUs else positionUs + delayMs * 1000L

/** #53 Buffer before playing, in seconds: (start, after a stall) in ms; null (0) = Media3's defaults, as before. */
internal fun bufferMs(seconds: Int): Pair<Int, Int>? = if (seconds <= 0) null else
    maxOf(seconds * 1000, androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS) to
        maxOf(seconds * 1000, androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)

/** #50: closed captions assumed in a live .ts that declares none: CEA-608 CC1 first (picked on a tie), then CEA-708 service 1. */
@OptIn(UnstableApi::class)
private val LIVE_CAPTIONS = listOf(
    Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).build(),
    Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA708).setAccessibilityChannel(1)
        .setInitializationData(androidx.media3.common.util.CodecSpecificDataUtil.buildCea708InitializationData(false)).build(),
)

/**
 * Plex/Jellyfin read-ahead (#32): a quarter of the RAM free now, 16Ã¢â‚¬â€œ256 MiB, leaving 256 MiB of the heap for Media3's own
 * buffer (~125 MiB of video) and the app (~60 MiB with a 4K movie open; 192 left only ~15 MiB free on the Chromecast). ART keeps direct buffers on the Java heap: ~200 MiB on a 256 MB heap crashed 4K
 * movies ~40 s in (OOM, 26 Nov).
 */
internal fun readAheadFor(availRam: Long, maxHeap: Long): Long = minOf(availRam / 4, maxHeap - (256L shl 20)).coerceIn(16L shl 20, 256L shl 20)


/** A byte budget, not a reservation. Explicit longer thresholds scale with selected tracks. */
@OptIn(UnstableApi::class)
private class VodLoadControl(allocator: DefaultAllocator, private val seconds: Int) : DefaultLoadControl(
    allocator, maxOf(15_000, seconds * 1_000), maxOf(20_000, seconds * 1_000),
    maxOf(2_500, seconds * 1_000), maxOf(5_000, seconds * 1_000),
    -1, seconds > 5, 0, false,
) {
    override fun calculateTargetBufferBytes(trackSelections: Array<out ExoTrackSelection?>): Int {
        if (seconds <= 5) return 24 * 1024 * 1024
        // Unknown bitrate: conservative 20 Mbit/s estimate; time priority still honors the user.
        val bitrate = trackSelections.filterNotNull().sumOf {
            it.selectedFormat.bitrate.takeIf { rate -> rate > 0 }?.toLong()
                ?: if (MimeTypes.isVideo(it.selectedFormat.sampleMimeType)) 20_000_000L else 512_000L
        }
        val required = bitrate * maxOf(15, seconds).toLong() / 8 * 11 / 10
        return maxOf(24L * 1024 * 1024, required).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

/** Keep delegate lifecycles in sync; select the policy without rebuilding the player. */
@OptIn(UnstableApi::class)
private class PurposeLoadControl(
    private val normal: DefaultLoadControl,
    private val preview: DefaultLoadControl,
    private val live: DefaultLoadControl,
    private val vodPolicy: DefaultLoadControl,
    private val fullVod: () -> Boolean,
    private val fastLive: () -> Boolean,
    private val purpose: () -> PlaybackPurpose,
) : LoadControl {
    private val active get() = when {
        purpose() == PlaybackPurpose.VOD_PREVIEW -> preview
        fullVod() -> vodPolicy
        fastLive() -> live
        else -> normal
    }

    // Kotlin delegation leaves Java default methods on LoadControl itself. Media3's
    // back-buffer defaults throw, so forward its current API explicitly (also in debug).
    override fun getAllocator() = normal.allocator
    private var selected: DefaultLoadControl? = null
    private var tracks: (() -> Unit)? = null
    private fun select(): DefaultLoadControl {
        val policy = active
        if (selected !== policy) { selected = policy; tracks?.invoke() }
        return policy
    }

    // ExoPlayer reads these during construction; keep them stable across purpose changes.
    override fun getBackBufferDurationUs(playerId: PlayerId) = normal.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId) = normal.retainBackBufferFromKeyframe(playerId)

    override fun onPrepared(playerId: PlayerId) {
        normal.onPrepared(playerId)
        preview.onPrepared(playerId)
        live.onPrepared(playerId)
        vodPolicy.onPrepared(playerId)
    }

    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>) {
        normal.onTracksSelected(parameters, trackGroups, trackSelections)
        preview.onTracksSelected(parameters, trackGroups, trackSelections)
        live.onTracksSelected(parameters, trackGroups, trackSelections)
        vodPolicy.onTracksSelected(parameters, trackGroups, trackSelections)
        tracks = { active.onTracksSelected(parameters, trackGroups, trackSelections) }
        selected = null
        select()
    }

    override fun onStopped(playerId: PlayerId) {
        normal.onStopped(playerId)
        preview.onStopped(playerId)
        live.onStopped(playerId)
        vodPolicy.onStopped(playerId)
        selected = null; tracks = null
    }

    override fun onReleased(playerId: PlayerId) {
        normal.onReleased(playerId)
        preview.onReleased(playerId)
        live.onReleased(playerId)
        vodPolicy.onReleased(playerId)
        selected = null; tracks = null
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters) = select().shouldContinueLoading(parameters)
    override fun shouldStartPlayback(parameters: LoadControl.Parameters) = select().shouldStartPlayback(parameters)
    override fun shouldContinuePreloading(timeline: androidx.media3.common.Timeline,
        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId,
        bufferedDurationUs: Long) = select().shouldContinuePreloading(timeline, mediaPeriodId, bufferedDurationUs)
}

enum class PlaybackContentKind { LIVE, CATCH_UP, VOD }

internal data class FrameRateSession(
    val generation: Long,
    val kind: PlaybackContentKind,
    val fps: Double? = null,
    val rendered: Boolean = false,
    val ended: Boolean = false,
    val stableSinceMs: Long = 0,
)

/** The app's single ExoPlayer. Create and use on the main thread. */
@OptIn(UnstableApi::class)
class PlayerManager(private val context: Context) {
    private val _frameRateSession = MutableStateFlow<FrameRateSession?>(null)
    internal val frameRateSession: StateFlow<FrameRateSession?> = _frameRateSession
    private val _fullScreenBound = MutableStateFlow(false)
    internal val fullScreenBound: StateFlow<Boolean> = _fullScreenBound

    private val _playbackOwner = MutableStateFlow<PlaybackOwner?>(null)
    val playbackOwner: StateFlow<PlaybackOwner?> = _playbackOwner
    private val _previewStatus = MutableStateFlow<VodPreviewStatus?>(null)
    val previewStatus: StateFlow<VodPreviewStatus?> = _previewStatus
    private var previewSession: PreviewSessionId? = null
    private var previewPermit: PreviewPermit? = null
    private var previewConnections: PreviewConnections? = null
    private var previewCleanup: kotlinx.coroutines.Job? = null
    private var previewMuted = true
    private var previewEpoch = 0L
    private val purpose get() = _playbackOwner.value?.purpose ?: PlaybackPurpose.NORMAL
    var acquirePreview: suspend (Long, PreviewSessionId) -> PreviewPermit? = { _, _ -> null }
    var releasePreview: (PreviewSessionId) -> Unit = {}

    /** Main dispatcher owns all player/session mutations, including after each suspension. */
    suspend fun startVodPreview(request: VodPreviewRequest): PreviewStartResult =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            if (previewSession?.let { request.sessionId.value <= it.value } == true)
                return@withContext PreviewStartResult.Cancelled
            if (resume != null || (url != null && purpose != PlaybackPurpose.VOD_PREVIEW) ||
                (previewSession == null && (player.playbackState != Player.STATE_IDLE || timeshift != null || timeshiftTransition?.isActive == true)))
                return@withContext PreviewStartResult.Skipped
            previewSession?.let(::stopVodPreview)
            val epoch = ++previewEpoch
            previewSession = request.sessionId
            previewMuted = request.muted
            _previewStatus.value = VodPreviewStatus(request.sessionId, PreviewPlaybackState.Loading)
            var started = false
            try {
                previewCleanup?.join()
                timeshiftCleanup?.join()
                // Startup file cleanup is independent of provider connection release.
                if (epoch != previewEpoch || previewSession != request.sessionId) return@withContext PreviewStartResult.Cancelled
                val permit = acquirePreview(request.providerId, request.sessionId)
                    ?: return@withContext if (epoch == previewEpoch) PreviewStartResult.Skipped else PreviewStartResult.Cancelled
                if (epoch != previewEpoch || previewSession != request.sessionId || !permit.isValid || url != null || resume != null) {
                    releasePreview(request.sessionId)
                    return@withContext PreviewStartResult.Cancelled
                }
                previewPermit = permit
                previewConnections = PreviewConnections()
                sideSubs = emptyList(); fallback = null; clipMs = 0; parallel = false; channelDelayMs = null
                beforePreview() // save and close a former progress context before preview ownership
                _playbackOwner.value = PlaybackOwner(request.providerId, PlaybackPurpose.VOD_PREVIEW)
                play(request.url, request.userAgent, request.login, true, null, guarded = false,
                    startMs = request.startMs, providerId = request.providerId, purpose = PlaybackPurpose.VOD_PREVIEW)
                if (previewSession != request.sessionId) {
                    return@withContext if (_previewStatus.value == VodPreviewStatus(request.sessionId, PreviewPlaybackState.Failed))
                        PreviewStartResult.Failed(IllegalStateException("Preview failed to load"))
                    else PreviewStartResult.Cancelled
                }
                started = true
                PreviewStartResult.Started
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == previewEpoch) finishPreview(PreviewPlaybackState.Failed)
                PreviewStartResult.Failed(e)
            } finally {
                if (!started && epoch == previewEpoch && previewSession == request.sessionId) stopVodPreview(request.sessionId)
            }
        }

    fun stopVodPreview(sessionId: PreviewSessionId) {
        if (previewSession != sessionId) return
        if (purpose == PlaybackPurpose.VOD_PREVIEW) stop()
        else {
            previewEpoch++; previewSession = null; previewPermit = null
            disposePreviewConnections()
            releasePreview(sessionId); player.volume = 1f
        }
        _previewStatus.value = null
    }

    /** Called on Main after stopVodPreview; no network/storage work is performed on Main. */
    internal suspend fun awaitPreviewRelease() { previewCleanup?.join() }

    private fun disposePreviewConnections() {
        val connections = previewConnections ?: return
        previewConnections = null
        connections.stop()
        val previousCleanup = previewCleanup
        previewCleanup = scope.launch { previousCleanup?.join(); connections.awaitReleased() }
    }

    fun setVodPreviewMuted(sessionId: PreviewSessionId, muted: Boolean) {
        if (previewSession != sessionId) return
        previewMuted = muted
        if (purpose == PlaybackPurpose.VOD_PREVIEW) player.volume = if (muted) 0f else 1f
    }

    private fun finishPreview(state: PreviewPlaybackState) {
        val id = previewSession ?: return
        stopVodPreview(id)
        _previewStatus.value = VodPreviewStatus(id, state)
    }

    /** The mode [player] was built with. A change waits until the player is idle (spec Ã‚Â§4.4). */
    var audioDecoder: AudioDecoder = AudioDecoder.SOFTWARE
        private set
    private var wantedDecoder = audioDecoder
    private var videoSoftwareFallback = false
    private data class SkippedVideoDecoders(val url: String, val generation: Long, val names: Set<String>)
    @Volatile private var skippedVideoDecoders: SkippedVideoDecoders? = null
    private data class StartingVideoDecoder(val name: String, val url: String, val generation: Long,
        val counters: androidx.media3.exoplayer.DecoderCounters)
    private var startingVideoDecoder: StartingVideoDecoder? = null
    private var firstVideoStartMs = 0L

    private fun skippingVideoDecoders(real: MediaCodecSelector) = MediaCodecSelector { mime, secure, tunneling ->
        val all = real.getDecoderInfos(mime, secure, tunneling)
        val skipped = skippedVideoDecoders
        if (skipped == null || skipped.url != url || skipped.generation != playbackGeneration) all
        else all.filter { it.name !in skipped.names }.ifEmpty { all }
    }
    /** #53 Buffer before playing (s, 0 = default): like the decoder, a change rebuilds the player at the next stream. */
    private var bufferSeconds = 0
    private var wantedBufferSeconds = 0
    /** #52 Audio sync (ms); read by the audio sink on the playback thread when a stream starts or seeks. */
    @Volatile var audioDelayMs = 0
    /** The live channel's own audio sync (Player menu), overriding [audioDelayMs] for the stream passed to [play]. */
    @Volatile private var channelDelayMs: Int? = null
    private val effectiveDelayMs get() = channelDelayMs ?: audioDelayMs

    /** Rebuilt when the audio decoder changes: read it at use time, don't keep a reference. */
    var player: ExoPlayer = build(audioDecoder, bufferSeconds)
        private set
    @Volatile private var fullScreen = false
    @Volatile private var mainLive = false
    private var desiredVolume: Float = 1f

    fun setVolume(volume: Float) {
        desiredVolume = volume.coerceIn(0f, 1f)
        player.volume = desiredVolume
    }

    private fun build(d: AudioDecoder, bufferS: Int): ExoPlayer = ExoPlayer.Builder(
        context,
        // SOFTWARE (PREFER): the FFmpeg audio renderer handles AC3/E-AC3/DTS that many TV boxes can't decode.
        // HARDWARE (ON): the platform decoders or passthrough to the TV/receiver first; FFmpeg only for audio the box can't
        // play (with OFF, Dolby channels were silent or failed on boxes/TVs without Dolby; Reddit, 2026-11-19).
        // Keep the aspect-aware platform renderer; extensions follow Media3's ON/PREFER ordering.
        object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
            ) {
                val platformIndex = out.size
                out += StreamAspectVideoRenderer(context, codecAdapterFactory, skippingVideoDecoders(mediaCodecSelector), allowedVideoJoiningTimeMs,
                    enableDecoderFallback, eventHandler, eventListener)
                if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return
                try {
                    val renderer = Class.forName("androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer")
                        .getConstructor(Long::class.javaPrimitiveType, Handler::class.java,
                            VideoRendererEventListener::class.java, Int::class.javaPrimitiveType)
                        .newInstance(allowedVideoJoiningTimeMs, eventHandler, eventListener, 50) as Renderer
                    out.add(if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) platformIndex else out.size, renderer)
                } catch (_: ClassNotFoundException) {
                    // Optional extension is not packaged on every build.
                } catch (e: ReflectiveOperationException) {
                    Log.w(TAG, "FFmpeg video renderer unavailable", e)
                } catch (e: LinkageError) {
                    Log.w(TAG, "FFmpeg video renderer unavailable", e)
                }
            }
            // One delay per stream (taken at flush, i.e. start or seek): changed mid-stream, the renderer won't let the clock go back.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)?.let { sink ->
                    object : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
                        private var delay = effectiveDelayMs
                        override fun flush() { delay = effectiveDelayMs; super.flush() }
                        override fun getCurrentPositionUs(sourceEnded: Boolean) = delayedPositionUs(super.getCurrentPositionUs(sourceEnded), delay)
                    }
                }
        }.apply {
            if (videoSoftwareFallback) setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                if (MimeTypes.isVideo(mimeType)) decoders.sortedByDescending { info ->
                    info.softwareOnly || info.name.startsWith("OMX.google.") || info.name.startsWith("c2.android.")
                } else decoders
            }
        }.setEnableDecoderFallback(true).setExtensionRendererMode(
            if (d == AudioDecoder.SOFTWARE) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
        ),
    ).apply {
        // All policies use the allocator ExoPlayer reads from. Policy changes need no rebuild.
        val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        val normal = DefaultLoadControl.Builder().setAllocator(allocator).apply {
            bufferMs(bufferS)?.let { (start, stall) ->
                setBufferDurationsMs(maxOf(DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, start),
                    maxOf(DefaultLoadControl.DEFAULT_MAX_BUFFER_MS, start), start, stall)
            }
        }.build()
        val preview = DefaultLoadControl.Builder().setAllocator(allocator)
            .setBufferDurationsMs(5_000, 10_000, 600, 1_500).build()
        val stall = bufferMs(bufferS)?.second ?: DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
        val liveStart = maxOf(1_500, if (bufferS > 0) bufferS * 1_000 else 0)
        val live = DefaultLoadControl.Builder().setAllocator(allocator)
            .setBufferDurationsMs(maxOf(DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, stall),
                maxOf(DefaultLoadControl.DEFAULT_MAX_BUFFER_MS, stall), liveStart, stall).build()
        val vodPolicy = VodLoadControl(allocator, bufferS)
        setLoadControl(PurposeLoadControl(normal, preview, live, vodPolicy,
            { fullScreen && vod && currentContentKind == PlaybackContentKind.VOD }, { mainLive }) { purpose })
    }.build()

    fun setAudioDecoder(d: AudioDecoder) { wantedDecoder = d; rebuildIfIdle() }
    fun setBufferSeconds(s: Int) { wantedBufferSeconds = s; rebuildIfIdle() }

    private fun rebuildIfIdle() {
        if (player.playbackState != Player.STATE_IDLE || wantedDecoder == audioDecoder && wantedBufferSeconds == bufferSeconds) return
        // Idle with a stream (a failed one waiting to retry): the new player must load it again, or it stays empty.
        val u = url
        if (purpose == PlaybackPurpose.VOD_PREVIEW) {
            applyDecoder(); player.volume = if (previewMuted) 0f else 1f
        } else if (u != null) { this.url = null; reload(u, userAgent, login, vod, drm, null) } else applyDecoder()
    }

    /** Swaps in a player built for [wantedDecoder], keeping the listener and the attached view. */
    private fun applyDecoder(forceRebuild: Boolean = false) {
        player.setSeekParameters(SeekParameters.DEFAULT)
        if (!forceRebuild && wantedDecoder == audioDecoder && wantedBufferSeconds == bufferSeconds) return
        val old = player
        old.removeListener(listener)
        old.removeAnalyticsListener(diagnostics)
        player = build(wantedDecoder, wantedBufferSeconds).also { it.addListener(listener); it.addAnalyticsListener(diagnostics); applySubtitles(it) }
        player.volume = if (forceRebuild) old.volume else desiredVolume
        if (forceRebuild) player.trackSelectionParameters = old.trackSelectionParameters
        player.setSeekParameters(SeekParameters.DEFAULT)
        audioDecoder = wantedDecoder
        bufferSeconds = wantedBufferSeconds
        view?.let { PlayerView.switchTargetView(player, null, it) }
        old.release()
        Log.i(TAG, "audio decoder $audioDecoder, buffer ${bufferSeconds}s")
    }

    private var subtitlesOn = false
    private var liveSubtitlesOn = false
    private var subtitleLanguage = java.util.Locale.getDefault().language

    /** The Subtitles setting; [language] null = the TV's language. Applies now and to every title played after. */
    fun setSubtitles(on: Boolean, language: String?, liveOn: Boolean = false) {
        subtitlesOn = on
        liveSubtitlesOn = liveOn
        subtitleLanguage = language ?: java.util.Locale.getDefault().language
        applySubtitles(player)
    }

    /** Movies and series follow the Subtitles setting, live channels "Subtitles Ã¢â‚¬Âº Live TV". */
    private fun applySubtitles(p: ExoPlayer) {
        p.trackSelectionParameters = if (vod) subtitleParams(p.trackSelectionParameters, subtitlesOn, subtitleLanguage)
            else if (liveSubtitlesOn) liveSubtitleParams(p.trackSelectionParameters, subtitleLanguage)
            else liveOffParams(p.trackSelectionParameters)
    }
    /** The stream loaded now is a movie/episode (else live). */
    @Volatile private var vod = false
        set(value) { field = value; updateVodWork() }
    private fun updateVodWork() {
        VodPlaybackWork.update(this, fullScreen && vod && url != null && purpose == PlaybackPurpose.NORMAL && currentContentKind == PlaybackContentKind.VOD)
    }
    private var isRadio = false
    private var timeshiftSettings = org.imdtv.iptvtv.data.settings.AppSettings()
    private var timeshift: org.imdtv.iptvtv.player.timeshift.HlsTimeshiftEngine? = null
    private var timeshiftTransition: kotlinx.coroutines.Job? = null
    private var delayedTimeshift: kotlinx.coroutines.Job? = null
    private var timeshiftFirstFrame: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    private var timeshiftStabilityRevision = 0L
    private var timeshiftCleanup: kotlinx.coroutines.Job? = null
    private var timeshiftRecovery: kotlinx.coroutines.Job? = null
    private var timeshiftRecoveryAttempts = 0
    private var timeshiftStableSinceMs: Long? = null
    private val timeshiftEnabled get() = timeshiftSettings.timeshiftPreset != org.imdtv.iptvtv.data.settings.TimeshiftPreset.OFF
    @Volatile var activeTimeshiftTsRequest: org.imdtv.iptvtv.data.source.StreamRequest? = null
        private set
    internal var createTimeshiftEngine: (Context, org.imdtv.iptvtv.data.settings.AppSettings,
        org.imdtv.iptvtv.data.source.StreamRequest) -> org.imdtv.iptvtv.player.timeshift.HlsTimeshiftEngine =
        { ctx, settings, request -> org.imdtv.iptvtv.player.timeshift.HlsTimeshiftEngine.create(ctx, settings, request) }
    internal enum class TimeshiftPlaybackMode { DIRECT, SWITCHING_TO_LOCAL, LOCAL }
    internal var timeshiftPlaybackMode = TimeshiftPlaybackMode.DIRECT
        private set
    var timeshiftDualAvailable: (Long?) -> Boolean = { false }
    private val dualBlockedProviders = mutableSetOf<Long?>()
    internal fun dualBlocked(provider: Long?) = provider in dualBlockedProviders
    private var dualTimeshift = false
    private var timeshiftAvailable = false
    private var pendingLocalPause = false
    private var pendingLocalDelta = 0L
    private var timeshiftGeneration = 0L
    private val _timeshiftUiState = MutableStateFlow(org.imdtv.iptvtv.player.timeshift.TimeshiftUiState())
    val timeshiftUiState: StateFlow<org.imdtv.iptvtv.player.timeshift.TimeshiftUiState> = _timeshiftUiState
    private var timeshiftStartupCleaned = false
    private var timeshiftStartupCleanup: kotlinx.coroutines.Job? = null
    fun setTimeshiftSettings(settings: org.imdtv.iptvtv.data.settings.AppSettings) {
        timeshiftSettings = settings
        if (!timeshiftEnabled) {
            cancelTimeshiftRecovery()
            val local = timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT
            disposeTimeshift()
            if (local && currentContentKind == PlaybackContentKind.LIVE) resolvedAddress?.let(::loadDirect)
        }
        if (!timeshiftStartupCleaned) {
            timeshiftStartupCleaned = true
            timeshiftStartupCleanup = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { org.imdtv.iptvtv.player.timeshift.LocalTimeshiftStorage.cleanup(java.io.File(context.cacheDir, "timeshift")) }
                if (settings.smbServer.isNotBlank() && settings.smbShare.isNotBlank()) runCatching {
                    val smb = org.imdtv.iptvtv.recording.TimeshiftSmbSession(
                        org.imdtv.iptvtv.recording.SmbSettings(settings.smbServer, settings.smbShare, settings.smbFolder, settings.smbUser, settings.smbPassword),
                        java.util.UUID.randomUUID().toString())
                    try { smb.cleanupOrphans() } finally { smb.close() }
                }
                org.imdtv.iptvtv.recording.usbDirs(context).forEach {
                    runCatching { org.imdtv.iptvtv.player.timeshift.LocalTimeshiftStorage.cleanup(java.io.File(it.parentFile, "timeshift")) }
                }
            }
        }
    }
    private var pausedTimeshiftPosition: Long? = null
    fun setTimeshiftPaused(paused: Boolean) {
        if (timeshift == null && timeshiftTransition?.isActive != true && delayedTimeshift?.isActive != true) return
        if (timeshiftPlaybackMode != TimeshiftPlaybackMode.LOCAL) {
            if (paused) switchToLocal(true, 0) else {
                pendingLocalPause = false
                player.playWhenReady = true
                _timeshiftUiState.value = _timeshiftUiState.value.copy(isPaused = false)
            }
            return
        }
        org.imdtv.iptvtv.player.timeshift.TimeshiftControls(player).pause(paused)
        updateTimeshiftState()
    }
    fun togglePause() { setTimeshiftPaused(player.playWhenReady) }
    internal var onPlaybackStopped: (() -> Unit)? = null

    fun seekRelativeMs(deltaMs: Long) {
        if (timeshift == null && timeshiftTransition?.isActive != true && delayedTimeshift?.isActive != true) return
        if (timeshiftPlaybackMode != TimeshiftPlaybackMode.LOCAL) {
            if (deltaMs < 0) switchToLocal(false, deltaMs)
            return
        }
        org.imdtv.iptvtv.player.timeshift.TimeshiftControls(player).seek(deltaMs)
        pausedTimeshiftPosition = null
        updateTimeshiftState()
    }
    fun jumpToLive() {
        if (timeshiftPlaybackMode != TimeshiftPlaybackMode.LOCAL) return
        org.imdtv.iptvtv.player.timeshift.TimeshiftControls(player).live()
        pausedTimeshiftPosition = null
        _timeshiftUiState.value = _timeshiftUiState.value.copy(bufferTrimmedNotice = false)
        updateTimeshiftState()
    }
    private fun switchToLocal(paused: Boolean, deltaMs: Long) {
        timeshiftPlaybackMode = TimeshiftPlaybackMode.SWITCHING_TO_LOCAL
        pendingLocalPause = paused
        pendingLocalDelta = deltaMs
        if (paused) player.playWhenReady = false
        _timeshiftUiState.value = _timeshiftUiState.value.copy(isPaused = paused)
        if (timeshiftAvailable) attachLocal()
    }
    private fun attachLocal() {
        val engine = timeshift ?: return
        if (!timeshiftAvailable) return
        val source = androidx.media3.exoplayer.hls.HlsMediaSource.Factory(engine.factory())
            .createMediaSource(MediaItem.Builder().setUri(engine.uri).setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(org.imdtv.iptvtv.player.timeshift.timeshiftLiveOffset(engine.segments))
                    .setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build()).build())
        val duration = engine.segments.sumOf { it.durationMs }
        // Pause at the published end; rewind relative to that same end. Only complete segments are exposed.
        val position = if (pendingLocalPause || pendingLocalDelta < 0)
            (duration + pendingLocalDelta).coerceIn(0, (duration - 1).coerceAtLeast(0)) else C.TIME_UNSET
        player.setMediaSource(source, position)
        player.playWhenReady = !pendingLocalPause
        timeshiftPlaybackMode = TimeshiftPlaybackMode.LOCAL
        player.prepare()
        updateTimeshiftState()
    }
    private fun updateTimeshiftState() {
        val engine = timeshift ?: return
        if (timeshiftPlaybackMode != TimeshiftPlaybackMode.LOCAL) {
            val duration = engine.segments.sumOf { it.durationMs }
            _timeshiftUiState.value = org.imdtv.iptvtv.player.timeshift.TimeshiftUiState(
                canTimeshift = timeshiftAvailable, isPreparing = !timeshiftAvailable, isActive = timeshiftAvailable,
                isPaused = !player.playWhenReady, positionMs = duration, bufferDurationMs = duration,
                storageTarget = engine.target)
            return
        }
        if (!player.playWhenReady && !player.currentTimeline.isEmpty) {
            val oldest = engine.segments.firstOrNull()?.startMs ?: 0
            if (pausedTimeshiftPosition == null) pausedTimeshiftPosition =
                player.currentTimeline.getWindow(player.currentMediaItemIndex, androidx.media3.common.Timeline.Window()).positionInFirstPeriodMs + player.currentPosition
            if (org.imdtv.iptvtv.player.timeshift.expiredPosition(pausedTimeshiftPosition, oldest)) {
                pausedTimeshiftPosition = oldest
                player.seekTo(0)
                if (!_timeshiftUiState.value.bufferTrimmedNotice) timeshiftNotice(R.string.ts_trimmed)
                _timeshiftUiState.value = _timeshiftUiState.value.copy(bufferTrimmedNotice = true)
            }
        } else pausedTimeshiftPosition = null
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
        val livePosition = if (!player.currentTimeline.isEmpty)
            player.currentTimeline.getWindow(player.currentMediaItemIndex, androidx.media3.common.Timeline.Window()).defaultPositionMs
                .takeIf { it != C.TIME_UNSET } ?: duration else duration
        val offset = org.imdtv.iptvtv.player.timeshift.liveOffset(livePosition, player.currentPosition)
        _timeshiftUiState.value = org.imdtv.iptvtv.player.timeshift.TimeshiftUiState(
            canTimeshift = timeshiftAvailable, isActive = duration > 0, isPaused = !player.playWhenReady, liveOffsetMs = offset,
            positionMs = player.currentPosition.coerceAtLeast(0), bufferDurationMs = duration, isAtLiveEdge = offset <= 2_000, storageTarget = engine.target,
            bufferTrimmedNotice = _timeshiftUiState.value.bufferTrimmedNotice)
    }
    private fun timeshiftNotice(id: Int) { android.widget.Toast.makeText(context, id, android.widget.Toast.LENGTH_LONG).show() }
    private fun cancelTimeshiftRecovery() {
        timeshiftRecovery?.cancel(); timeshiftRecovery = null
        timeshiftRecoveryAttempts = 0
        timeshiftStableSinceMs = null
    }

    /** Main-thread single flight; every suspension revalidates the complete live request. */
    private fun recoverTimeshift() {
        if (isRadio) return
        if (timeshiftRecovery?.isActive == true || !timeshiftEnabled ||
            currentContentKind != PlaybackContentKind.LIVE || vod || drm != null) return
        val address = resolvedAddress ?: return
        val liveUrl = url ?: return
        val playback = playbackGeneration
        val local = timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT
        disposeTimeshift()
        val generation = timeshiftGeneration
        if (local) {
            player.stop(); player.clearMediaItems()
            loadDirect(address)
        }
        fun valid() = playback == playbackGeneration && generation == timeshiftGeneration &&
            currentContentKind == PlaybackContentKind.LIVE && purpose == PlaybackPurpose.NORMAL &&
            !vod && drm == null && timeshiftEnabled && url == liveUrl && resolvedAddress == address
        if (!valid()) return
        val coolingDown = timeshiftRecoveryAttempts >= 3
        val delayMs = if (coolingDown) 0L else longArrayOf(1_000, 3_000, 6_000)[timeshiftRecoveryAttempts++]
        timeshiftRecovery = scope.launch {
            try {
                kotlinx.coroutines.delay(delayMs)
                var stableSince: Long? = null
                var revision = timeshiftStabilityRevision
                while (valid()) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (revision != timeshiftStabilityRevision) {
                        stableSince = null
                        revision = timeshiftStabilityRevision
                    }
                    if (player.playbackState == Player.STATE_READY && player.isPlaying && player.playerError == null) {
                        val since = stableSince ?: now.also { stableSince = it }
                        if (now - since >= if (coolingDown) 20_000L else 1_000L) {
                            if (coolingDown) timeshiftRecoveryAttempts = 0
                            timeshiftRecovery = null
                            loadTimeshift(address, backgroundRecovery = true)
                            return@launch
                        }
                    } else stableSince = null
                    kotlinx.coroutines.delay(100L)
                }
            } finally {
                if (timeshiftRecovery === kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                    timeshiftRecovery = null
            }
        }
    }

    private fun resumeMissingTimeshift() {
        if (mainLive && timeshiftEnabled && timeshift == null && timeshiftTransition?.isActive != true &&
            delayedTimeshift?.isActive != true && timeshiftRecovery?.isActive != true &&
            player.playbackState == Player.STATE_READY && player.isPlaying) recoverTimeshift()
    }

    private fun disposeTimeshift(): kotlinx.coroutines.Job? {
        timeshiftStableSinceMs = null
        timeshiftGeneration++
        delayedTimeshift?.cancel(); delayedTimeshift = null
        timeshiftFirstFrame?.cancel(); timeshiftFirstFrame = null
        val pendingTransition = timeshiftTransition
        val old = timeshift; timeshift = null
        activeTimeshiftTsRequest = null
        old?.cancelNow()
        pausedTimeshiftPosition = null
        view?.keepScreenOn = player.isPlaying
        // Generation checks retire pending creations; let them return so their storage can be closed.
        timeshiftTransition = null
        timeshiftPlaybackMode = TimeshiftPlaybackMode.DIRECT
        timeshiftAvailable = false
        pendingLocalPause = false
        pendingLocalDelta = 0
        _timeshiftUiState.value = org.imdtv.iptvtv.player.timeshift.TimeshiftUiState()
        return scope.launch {
            pendingTransition?.join()
            if (old != null) try { old.close() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                // The session directory remains an orphan for the next startup cleanup.
                Log.w(TAG, "Timeshift cleanup deferred to next startup", e)
            }
        }.also { timeshiftCleanup = it }
    }


    private val _errors = MutableSharedFlow<PlaybackException>(extraBufferCapacity = 1)
    val errors: SharedFlow<PlaybackException> = _errors

    private val handler = Handler(Looper.getMainLooper())
    private var url: String? = null
        set(v) { field = v; _playingUrl.value = v; updateVodWork() }
    private val _playingUrl = MutableStateFlow<String?>(null)
    /** The stream loaded now; null once stopped (including while the app is in the background). */
    val playingUrl: StateFlow<String?> = _playingUrl

    private val _icyTitle = MutableStateFlow<String?>(null)
    val icyTitle: StateFlow<String?> = _icyTitle
    private val _audioOnly = MutableStateFlow(false)
    val audioOnly: StateFlow<Boolean> = _audioOnly
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _buffering = MutableStateFlow(false)
    /** Loading (a new stream starting or a rebuffer): full screen shows a spinner instead of a bare black screen. */
    val buffering: StateFlow<Boolean> = _buffering
    private val _renderedFirstFrame = MutableStateFlow(false)
    val renderedFirstFrame: StateFlow<Boolean> = _renderedFirstFrame

    private val _formats = MutableStateFlow(StreamFormats.UNKNOWN)
    /** The selected video/audio formats of the stream playing now; all-null after [play] of a new URL and [stop]. */
    val formats: StateFlow<StreamFormats> = _formats

    private fun readFormats() {
        fun selected(type: Int): Format? = player.currentTracks.groups.firstOrNull { it.type == type && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        val v = selected(C.TRACK_TYPE_VIDEO)
        val a = selected(C.TRACK_TYPE_AUDIO)
        val size = player.videoSize.height.takeIf { it > 0 && v != null } // the old stream's size lingers until the new one decodes
        val f = StreamFormats(
            height = size ?: v?.height?.takeIf { it != Format.NO_VALUE },
            frameRate = v?.frameRate?.takeIf { it.isFinite() && it > 0f },
            audioChannels = a?.channelCount?.takeIf { it != Format.NO_VALUE },
        )
        if (f != _formats.value) Log.i(TAG, "formats $f ${a?.sampleMimeType} stream par ${v?.pixelWidthHeightRatio} ${tail(url)}" +
            " text " + player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.joinToString { g ->
                g.getTrackFormat(0).let { "${it.sampleMimeType}/${it.language}${if (g.isSelected) "*" else ""}" } })
        _formats.value = f
        val active = onlineSubtitle.value
        val repository = timingRepository
        if (active != null && repository != null && f.frameRate != null && active.fpsMode == SubtitleFpsMode.AUTO &&
            subtitleFactor(active.fpsMode, active.fps, videoFps()) != active.factor) {
            setOnlineSubtitleDelay(repository, active.delayMs)
        }
    }
    private var userAgent: String? = null
    private data class AgentKey(val providerId: Long?, val host: String, val port: Int)
    private val successfulAgents = mutableMapOf<AgentKey, String>()
    private var agentRequest: StreamRequest? = null
    private var agentKey: AgentKey? = null
    private var agentGeneration = -1L
    private val attemptedAgents = mutableSetOf<String>()
    private var agentAttempts = 0
    private var phpRedirectCall: okhttp3.Call? = null
    private var formatProbe: kotlinx.coroutines.Job? = null
    private data class FormatHint(val hls: Boolean, val checkedAt: Long)
    private val formatHints = linkedMapOf<StreamRequest, FormatHint>()
    private var hlsRetryAttempted = false
    private var softwareRetryAttempted = false
    private var directMimeType: String? = null
    private var aviRetryAttempted = false
    private var directPreparedAt = 0L
    private var directStartPosition = 0L

    private fun retryEarlyMp3End(): Boolean {
        if (!vod || aviRetryAttempted || purpose == PlaybackPurpose.VOD_PREVIEW ||
            timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT || agentGeneration != playbackGeneration ||
            player.videoFormat != null || player.audioFormat?.sampleMimeType != MimeTypes.AUDIO_MPEG ||
            android.os.SystemClock.elapsedRealtime() - directPreparedAt !in 0L..3_000L) return false
        val address = resolvedAddress ?: return false
        val request = agentRequest ?: return false
        aviRetryAttempted = true
        directMimeType = null
        startAt = directStartPosition
        Log.i(TAG, "Retry early audio-only end with AVI extractor first")
        loadDirect(address, request)
        return true
    }

    private fun allowsAutomaticAgent(address: String): Boolean =
        (userAgent.isNullOrBlank() || userAgent in IPTV_AGENTS) &&
            !org.imdtv.iptvtv.data.source.splitStreamHeaders(address).second.containsKey("User-Agent")

    private fun automaticAgentRequest(address: String): StreamRequest {
        val request = org.imdtv.iptvtv.data.source.streamRequest(address, userAgent, login)
        if (!allowsAutomaticAgent(address)) return request
        val uri = android.net.Uri.parse(request.url)
        if (uri.scheme != "http" && uri.scheme != "https") return request
        val key = AgentKey(playbackOwner.value?.providerId, uri.host ?: return request, uri.port)
        return successfulAgents[key]?.let { request.copy(headers = request.headers + ("User-Agent" to it)) } ?: request
    }

    /** Retry the same resolved request, without re-entering play(), guards or portal resolution. */
    private fun retryAutomaticAgent(error: PlaybackException): Boolean {
        if ((!userAgent.isNullOrBlank() && userAgent !in IPTV_AGENTS) || agentGeneration != playbackGeneration || url == null ||
            timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT) return false
        val request = agentRequest ?: return false
        val key = agentKey ?: return false
        val status = generateSequence<Throwable>(error) { it.cause }.take(16)
            .mapNotNull {
                when (it) {
                    is HttpDataSource.InvalidResponseCodeException -> it.responseCode
                    is org.imdtv.iptvtv.recording.SharedTsIngestException -> it.failure.httpCode
                    else -> null
                }
            }
            .firstOrNull { it in AGENT_RESPONSE_CODES } ?: return false
        request.headers["User-Agent"]?.let { attemptedAgents.add(it) }
        successfulAgents.remove(key)
        val agent = IPTV_AGENTS.firstOrNull { it !in attemptedAgents } ?: return false
        attemptedAgents.add(agent)
        val address = resolvedAddress ?: return false
        handler.removeCallbacks(retry)
        startAt = if (vod) player.currentPosition.coerceAtLeast(
            if (currentContentKind == PlaybackContentKind.CATCH_UP) startAt else 0) else 0
        val profile = IPTV_AGENT_PROFILES.entries.first { it.value == agent }.key
        Log.i(TAG, "profile=$profile status=$status attempt=${++agentAttempts}")
        loadDirect(address, request.copy(headers = request.headers + ("User-Agent" to agent)))
        stall.reset()
        return true
    }

    private var retries = 0
    // A portal link is usually good for one connection: a retry asks the portal again.
    private val retry = Runnable { if (url?.let(::isStalkerLink) == true) start() else player.prepare() }

    /** Turns a saved `stalker://` link into a playable one (set by the app container); may throw with a message for the user. */
    var resolveLink: suspend (String) -> String = { it }
    var sharedTsIngest: org.imdtv.iptvtv.recording.SharedTsIngest? = null
    @Volatile var activeSharedTsRequest: StreamRequest? = null
        private set
    private val scope = kotlinx.coroutines.MainScope()
    private var resolving: kotlinx.coroutines.Job? = null
    private var view: PlayerView? = null

    private val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && retryEarlyMp3End()) return
                if (state != Player.STATE_READY) timeshiftStabilityRevision++
                if (state != Player.STATE_READY) resetFreezeWindow()
                Log.i(TAG, "state ${arrayOf("?", "IDLE", "BUFFERING", "READY", "ENDED")[state]} ${tail(url)}")
                if (state == Player.STATE_READY) {
                    retries = 0
                    if (agentGeneration == playbackGeneration) {
                        val key = agentKey
                        val agent = agentRequest?.headers?.get("User-Agent")
                        if (key != null && agent in IPTV_AGENTS) successfulAgents[key] = agent!!
                    }
                }
                _frameRateSession.value?.let { session ->
                    if (state == Player.STATE_ENDED || state == Player.STATE_READY && session.ended)
                        _frameRateSession.value = session.copy(ended = state == Player.STATE_ENDED)
                }
                _buffering.value = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED && timeshiftPlaybackMode == TimeshiftPlaybackMode.LOCAL &&
                    currentContentKind == PlaybackContentKind.LIVE) recoverTimeshift()
                if (purpose == PlaybackPurpose.VOD_PREVIEW) {
                    val id = previewSession ?: return
                    if (state == Player.STATE_READY) _previewStatus.value = VodPreviewStatus(id, PreviewPlaybackState.Playing)
                    if (state == Player.STATE_ENDED) finishPreview(PreviewPlaybackState.Ended)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) resetFreezeWindow()
                _isPlaying.value = isPlaying
                onPlayingChanged(isPlaying)
                if (isPlaying) resumeMissingTimeshift()
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                resetFreezeWindow()
            }

            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
                val artist = mediaMetadata.artist?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val title = mediaMetadata.title?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val displayTitle = mediaMetadata.displayTitle?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                _icyTitle.value = if (artist != null && title != null) "$artist Ã¢â‚¬â€œ $title" else title ?: displayTitle
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (!tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) resetFreezeWindow()
                readFormats()
                val hasAudio = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }
                val hasVideo = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                _audioOnly.value = hasAudio && !hasVideo
                val online = onlineSubtitle.value ?: return
                if (!acceptsSubtitleGeneration(online.generation)) return
                val expectedId = pendingOnlineSubtitleId ?: return
                val group = tracks.groups.firstOrNull { g -> g.type == C.TRACK_TYPE_TEXT &&
                    (0 until g.length).any { g.getTrackFormat(it).id?.let { it == expectedId || it.endsWith(":" + expectedId) } == true } } ?: return
                if (!selectPendingOnline) return
                val index = (0 until group.length).first { group.getTrackFormat(it).id?.let { it == expectedId || it.endsWith(":" + expectedId) } == true }
                if (group.isTrackSelected(index)) {
                    selectPendingOnline = false
                    pendingOnlineSubtitleId = null
                    subtitleDelayStatus.value = R.string.vod_os_delay_applied
                } else {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, index)).build()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0) Log.i(TAG, "video ${videoSize.width}x${videoSize.height} par ${videoSize.pixelWidthHeightRatio} ${tail(url)}")
                readFormats()
            }

            override fun onPlayerError(error: PlaybackException) = streamError(error)

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) timeshiftStabilityRevision++
            }

            override fun onRenderedFirstFrame() {
                startingVideoDecoder = null
                firstVideoStartMs = 0L
                updateFrameRate(videoFps(), firstFrame = true)
                _renderedFirstFrame.value = true
                timeshiftFirstFrame?.complete(Unit)
                if (attachedAt > 0) Log.i(TAG, "first frame ${android.os.SystemClock.elapsedRealtime() - attachedAt} ms after attach")
                attachedAt = 0
            }
        }
    private var attachedAt = 0L

    private var freezeWindowStartMs: Long = 0L
    private var freezeBaseRendered: Int = -1
    private var freezeBaseDropped: Int = -1
    private var freezeLastRecoveryMs: Long = 0L
    private var freezeRecoveryAttempts: Int = 0

    private fun resetFreezeWindow() {
        freezeWindowStartMs = 0L
        freezeBaseRendered = -1
        freezeBaseDropped = -1
    }

    @androidx.annotation.VisibleForTesting
    internal var playbackGeneration = 0L
        private set(value) {
            field = value
            freezeRecoveryAttempts = 0
            freezeLastRecoveryMs = 0L
            resetFreezeWindow()
        }
    private val _subtitleSearchContext = kotlinx.coroutines.flow.MutableStateFlow<org.imdtv.iptvtv.data.subtitles.SubtitleSearchContext?>(null)
    val subtitleSearchContext: kotlinx.coroutines.flow.StateFlow<org.imdtv.iptvtv.data.subtitles.SubtitleSearchContext?> = _subtitleSearchContext
    data class ActiveOnlineSubtitle(val generation: Long, val original: java.io.File, val file: java.io.File,
        val language: String, val delayMs: Long, val fps: Double? = null,
        val fpsMode: SubtitleFpsMode = SubtitleFpsMode.NORMAL, val factor: Double = 1.0, val cues: List<SubtitleCue> = emptyList())
    val onlineSubtitle = kotlinx.coroutines.flow.MutableStateFlow<ActiveOnlineSubtitle?>(null)
    var onSubtitleFilesChanged: (List<java.io.File>) -> Unit = {}
    private var selectPendingOnline = false
    private var pendingOnlineSubtitleId: String? = null
    private var timingRepository: OnlineSubtitleRepository? = null
    private var subtitleDelayJob: kotlinx.coroutines.Job? = null
    val subtitleDelayStatus = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    internal fun onlineSubtitleId(delayMs: Long, factor: Double = 1.0, mode: SubtitleFpsMode = SubtitleFpsMode.NORMAL) =
        "$ONLINE_LABEL-$delayMs-${mode.name}-${java.lang.Double.doubleToLongBits(factor)}"
    fun videoFps(): Double? = player.videoFormat?.frameRate?.toDouble()?.takeIf { it.isFinite() && it > 0 }
        ?: formats.value.frameRate?.toDouble()?.takeIf { it.isFinite() && it > 0 }
    fun syncOnlineSubtitle(repository: OnlineSubtitleRepository, cue: SubtitleCue): Boolean {
        val source = onlineSubtitle.value ?: return false
        val delay = subtitleSyncDelay(player.currentPosition, cue.startMs, source.factor) ?: return false
        setOnlineSubtitleDelay(repository, delay)
        return true
    }

    fun setOnlineSubtitleDelay(repository: org.imdtv.iptvtv.data.subtitles.OnlineSubtitleRepository, delayMs: Long, mode: SubtitleFpsMode? = null) {
        require(delayMs in -600000L..600000L)
        val source = onlineSubtitle.value ?: return
        timingRepository = repository
        subtitleDelayJob?.cancel()
        subtitleDelayStatus.value = R.string.vod_os_delay_applying
        subtitleDelayJob = scope.launch {
            try {
                val chosenMode = mode ?: source.fpsMode
                val factor = subtitleFactor(chosenMode, source.fps, videoFps())
                val file = repository.shiftedFile(source.original, delayMs, factor, chosenMode)
                if (acceptsSubtitleGeneration(source.generation) && onlineSubtitle.value?.original == source.original) {
                    if (!loadOnlineSubtitle(source.generation, source.original, file, source.language, delayMs, source.fps, chosenMode, factor, source.cues))
                        subtitleDelayStatus.value = R.string.vod_os_stale
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { subtitleDelayStatus.value = R.string.vod_os_error }
        }
    }
    private var resolvedAddress: String? = null
    fun acceptsSubtitleGeneration(generation: Long): Boolean =
        subtitleGenerationMatches(playbackGeneration, _subtitleSearchContext.value?.generation, generation)
    private fun clearOnlineSubtitle() {
        timingRepository = null
        subtitleDelayJob?.cancel(); pendingOnlineSubtitleId = null; subtitleDelayStatus.value = null
        _subtitleSearchContext.value = null; onlineSubtitle.value = null; selectPendingOnline = false
        resolvedAddress = null; onSubtitleFilesChanged(emptyList())
    }
    /** Rebuild the existing source, retaining all provider configuration and playback state. Main thread only. */
    fun loadOnlineSubtitle(generation: Long, original: java.io.File, file: java.io.File, language: String, delayMs: Long = 0, fps: Double? = null, fpsMode: SubtitleFpsMode = SubtitleFpsMode.NORMAL, factor: Double = 1.0, cues: List<SubtitleCue> = emptyList(), repository: OnlineSubtitleRepository? = null): Boolean {
        if (!acceptsSubtitleGeneration(generation) || !vod || !file.isFile) return false
        val address = resolvedAddress ?: return false
        val position = player.currentPosition
        val playing = player.playWhenReady
        val speed = player.playbackParameters
        timingRepository = repository ?: timingRepository
        onlineSubtitle.value = ActiveOnlineSubtitle(generation, original, file, language, delayMs, fps, fpsMode, factor, cues)
        onSubtitleFilesChanged(listOf(original, file))
        pendingOnlineSubtitleId = onlineSubtitleId(delayMs, factor, fpsMode)
        selectPendingOnline = true
        startAt = position
        load(address)
        player.playbackParameters = speed
        player.playWhenReady = playing
        return true
    }
    var liveProviderId: Long? = null
    var liveFailure: ((Long?, () -> Unit) -> Boolean)? = null

    internal fun streamError(error: PlaybackException) {
        if (retryDirectFormatOrDecoder(error)) return
        if (retryAutomaticAgent(error)) return
        if (delayedTimeshift != null) {
            disposeTimeshift()
            recoverTimeshift()
        }
        if (purpose == PlaybackPurpose.VOD_PREVIEW) { finishPreview(PreviewPlaybackState.Failed); return }
        if (timeshiftPlaybackMode == TimeshiftPlaybackMode.LOCAL && error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            _timeshiftUiState.value = _timeshiftUiState.value.copy(bufferTrimmedNotice = true)
            timeshiftNotice(R.string.ts_trimmed)
        }
        if (timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT) {
            timeshiftNotice(R.string.ts_failed)
            recoverTimeshift()
            return
        }
        val failedUrl = url
        val networkFailure = generateSequence<Throwable>(error) { it.cause }.take(16).any { it is java.io.IOException }
        if (!vod && failedUrl != null && networkFailure && activeSharedTsRequest == null &&
            !org.imdtv.iptvtv.recording.isRecordingLocation(failedUrl)) {
            val ua = userAgent; val credentials = login; val protection = drm
            val expectedGeneration = playbackGeneration + 1 // stop() below invalidates the failed attempt.
            if (liveFailure?.invoke(liveProviderId) {
                    if (playbackGeneration == expectedGeneration) play(failedUrl, ua, credentials, false, protection, providerId = liveProviderId)
                } == true) {
                stop() // Only the failed live attempt; the recording owns its own HTTP connection.
                return
            }
        }

        Log.w(TAG, "error ${error.errorCodeName} ${tail(url)} (retry ${retries + 1}/$MAX_RETRIES)")
        fallback?.let { f -> fallback = null; Log.i(TAG, "trying the other link form"); return play(f, userAgent, login, vod, drm, guarded = false, startMs = startAt, providerId = playbackOwner.value?.providerId, contentKind = currentContentKind, isRadio = isRadio) }
        if (!scheduleRetry()) _errors.tryEmit(error)
    }

    private fun retryDirectFormatOrDecoder(error: PlaybackException): Boolean {
        if (url == null || agentGeneration != playbackGeneration ||
            timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT) return false
        val request = agentRequest ?: return false
        val address = resolvedAddress ?: return false
        val unrecognized = generateSequence<Throwable>(error) { it.cause }.take(16)
            .any { it is androidx.media3.exoplayer.source.UnrecognizedInputFormatException }
        val hls = vod && !hlsRetryAttempted && directMimeType != MimeTypes.APPLICATION_M3U8 &&
            player.currentMediaItem?.localConfiguration?.mimeType == null && unrecognized &&
            android.net.Uri.parse(request.url).scheme in listOf("http", "https")
        val software = !softwareRetryAttempted && audioDecoder != AudioDecoder.SOFTWARE &&
            error.errorCode in listOf(PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        val videoFailure = error.errorCode in listOf(PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) &&
            generateSequence<Throwable>(error) { it.cause }.take(16).any { cause ->
                cause is ExoPlaybackException && (MimeTypes.isVideo(cause.rendererFormat?.sampleMimeType) ||
                    cause.rendererName?.contains("Video", ignoreCase = true) == true) ||
                    cause is MediaCodecVideoDecoderException ||
                    cause is DecoderInitializationException && MimeTypes.isVideo(cause.mimeType)
            }
        val videoSoftware = !videoSoftwareFallback && videoFailure
        if (!hls && !software && !videoSoftware) return false
        handler.removeCallbacks(retry)
        startAt = maxOf(startAt, player.currentPosition.coerceAtLeast(0))
        val playWhenReady = player.playWhenReady
        if (hls) {
            hlsRetryAttempted = true
            directMimeType = MimeTypes.APPLICATION_M3U8
            formatHints[request] = FormatHint(true, android.os.SystemClock.elapsedRealtime())
        } else {
            softwareRetryAttempted = true
            if (videoSoftware) {
                videoSoftwareFallback = true
                Log.i(TAG, "Video software decoder fallback enabled for this stream")
            }
            val preference = wantedDecoder
            wantedDecoder = AudioDecoder.SOFTWARE
            try { applyDecoder(forceRebuild = true) } finally { wantedDecoder = preference }
        }
        Log.i(TAG, if (hls) "Retrying stream as HLS" else "Retrying stream with software decoders")
        loadDirect(address, request)
        player.playWhenReady = playWhenReady
        stall.reset()
        return true
    }

    /** Queues the next retry (1s, 2s, 4s); false once they are used up. */
    private fun scheduleRetry(): Boolean {
        if (retries >= MAX_RETRIES) { retries = 0; return false }
        handler.postDelayed(retry, 1000L shl retries++)
        return true
    }

    init { player.addListener(listener) }

    // Silent hiccups (users' "jumps back a second", 2026-11-18): a dropped connection that Media3 retries by itself.
    private fun updateFrameRate(fps: Double?, firstFrame: Boolean = false) {
        val session = _frameRateSession.value ?: return
        val rate = fps ?: if (firstFrame) session.fps else null
        if (rate != session.fps || firstFrame && !session.rendered) {
            _frameRateSession.value = session.copy(fps = rate, rendered = firstFrame || session.rendered,
                stableSinceMs = android.os.SystemClock.elapsedRealtime())
        }
    }

    private val diagnostics = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (firstVideoStartMs == 0L || initializedTimestampMs < firstVideoStartMs ||
                t.timeline != player.currentTimeline || t.mediaPeriodId != t.currentMediaPeriodId) return
            val u = url ?: return
            val counters = player.videoDecoderCounters ?: return
            startingVideoDecoder = StartingVideoDecoder(decoderName, u, playbackGeneration, counters)
        }
        override fun onVideoInputFormatChanged(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            format: Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
            if (t.timeline == player.currentTimeline && t.mediaPeriodId == t.currentMediaPeriodId)
                updateFrameRate(format.frameRate.toDouble().takeIf { it.isFinite() && it > 0 })
        }
        override fun onLoadError(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, l: androidx.media3.exoplayer.source.LoadEventInfo,
            m: androidx.media3.exoplayer.source.MediaLoadData, e: java.io.IOException, wasCanceled: Boolean) =
            Log.w(TAG, "load error (retried by the player) ${tail(url)}: ${e.javaClass.simpleName}").let { }
        override fun onAudioUnderrun(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
            Log.w(TAG, "audio underrun ${elapsedSinceLastFeedMs} ms since last feed ${tail(url)}").let { }
        override fun onDroppedVideoFrames(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
            Log.w(TAG, "dropped $droppedFrames video frames ${tail(url)}").let { }
        override fun onAudioDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) =
            Log.i(TAG, "audio decoder $decoderName ($audioDecoder setting)").let { }
    }
    init { player.addAnalyticsListener(diagnostics) }

    /** [login] fills the Xtream placeholders in [url] (saved links hold no login); [url] itself stays the key for comparisons. */
    /** [startMs]: a movie/episode starts there (resume), applied when the stream loads, also after the guard or a portal link. */
    /** [fallbackUrl]: played instead when [url] fails (catch-up's second link form), without the usual retries first. */
    /** [parallel]: a Plex/Jellyfin/Emby file, fetched over several connections (ParallelDataSource); never an IPTV provider. */
    /** [lengthMs]: catch-up's programme length; the item is cut there (a server's .ts can claim ~25 h, and the bar showed it). */
    fun play(url: String, userAgent: String?, login: Login? = null, vod: Boolean = false, drm: Drm? = null, startMs: Long = 0,
             fallbackUrl: String? = null, parallel: Boolean = false, lengthMs: Long = 0,
             subtitles: List<org.imdtv.iptvtv.data.source.SideSubtitle> = emptyList(), channelAudioDelayMs: Int? = null, subtitleContext: org.imdtv.iptvtv.data.subtitles.SubtitleSearchContext? = null,
             providerId: Long? = null, purpose: PlaybackPurpose = PlaybackPurpose.NORMAL,
             contentKind: PlaybackContentKind = if (vod) PlaybackContentKind.VOD else PlaybackContentKind.LIVE,
             forceRestart: Boolean = false, sportsPreview: Boolean = false, canStart: () -> Boolean = { true }, onStarted: (() -> Unit)? = null, isRadio: Boolean = false) {
        if (!canStart()) return
        require(purpose == PlaybackPurpose.NORMAL) { "Use startVodPreview for preview playback" }
        previewSession?.let(::stopVodPreview)
        player.volume = desiredVolume
        sideSubs = subtitles
        channelDelayMs = channelAudioDelayMs
        fallback = fallbackUrl
        clipMs = lengthMs
        this.parallel = parallel
        play(url, userAgent, login, vod, drm, guarded = true, startMs, subtitleContext, providerId, purpose, contentKind, forceRestart, canStart, {
            sportsPreviewPlayback = sportsPreview
            onStarted?.invoke()
        }, isRadio = isRadio)
    }
    private var fallback: String? = null
    /** #47: a media server's external subtitle files for the title passed to [play]. */
    private var sideSubs: List<org.imdtv.iptvtv.data.source.SideSubtitle> = emptyList()
    private var clipMs = 0L
    private var parallel = false
    private val readAheadBytes: Long get() {
        val m = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m)
        return readAheadFor(m.availMem, Runtime.getRuntime().maxMemory())
    }

    /** The playing channel's audio sync changed in the Player menu: applies now (the sink takes it when flushed). */
    fun setChannelAudioDelay(ms: Int?) {
        channelDelayMs = ms
        if (player.isCurrentMediaItemSeekable) player.seekTo(player.currentPosition) else start()
    }

    /** Apply global VOD audio sync immediately; the audio sink reads it when flushed. */
    fun applyGlobalAudioDelay(ms: Int) {
        audioDelayMs = ms
        if (player.isCurrentMediaItemSeekable) player.seekTo(player.currentPosition)
    }

    data class AudioTrackOption(val label: String, val selected: Boolean, val apply: () -> Unit)

    fun audioTrackOptions(): List<AudioTrackOption> = buildList {
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEach { group ->
            repeat(group.length) { trackIndex ->
                val format = group.getTrackFormat(trackIndex)
                val label = listOfNotNull(
                    format.label?.takeIf { it.isNotBlank() },
                    format.language?.takeIf { it.isNotBlank() && it != "und" }?.let {
                        java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.getDefault())
                    },
                    format.channelCount.takeIf { it > 0 }?.let { "$it KanÃƒÂ¤le" },
                    format.codecs?.takeIf { it.isNotBlank() }
                        ?: format.sampleMimeType?.substringAfter('/')
                ).distinct().joinToString(" Ã‚Â· ").ifBlank { "Spur ${size + 1}" }
                add(AudioTrackOption(label, group.isTrackSelected(trackIndex)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                        .build()
                })
            }
        }
    }

        /** Asked before a provider stream starts (a recording may hold the login's only connection); true = not now. It
     *  gets a retry that plays without asking again. */
    var guard: ((retry: () -> Unit) -> Boolean)? = null
    var providerGuard: ((Long?, () -> Unit) -> Boolean)? = null

    private fun play(url: String, userAgent: String?, login: Login?, vod: Boolean, drm: Drm?, guarded: Boolean, startMs: Long = 0, subtitleContext: org.imdtv.iptvtv.data.subtitles.SubtitleSearchContext? = null,
                     providerId: Long? = null, purpose: PlaybackPurpose = PlaybackPurpose.NORMAL,
             contentKind: PlaybackContentKind = if (vod) PlaybackContentKind.VOD else PlaybackContentKind.LIVE,
                     forceRestart: Boolean = false, canStart: () -> Boolean = { true }, onStarted: (() -> Unit)? = null, isRadio: Boolean = false) {
        if (!canStart()) return
        if (purpose == PlaybackPurpose.NORMAL) previewSession?.let(::stopVodPreview)
        if (purpose == PlaybackPurpose.NORMAL) player.setSeekParameters(SeekParameters.DEFAULT)
        if (!forceRestart && url == this.url && vod == this.vod && isRadio == this.isRadio && contentKind == _frameRateSession.value?.kind &&
            userAgent == this.userAgent && login == this.login && drm == this.drm &&
            providerId == _playbackOwner.value?.providerId &&
            purpose == this.purpose && player.playbackState != Player.STATE_IDLE &&
            player.playbackState != Player.STATE_ENDED && player.playerError == null) {
            if (purpose == PlaybackPurpose.NORMAL && contentKind == PlaybackContentKind.LIVE && !vod && startMs <= 0L) {
                player.playWhenReady = true
                onStarted?.invoke()
                return
            }
            if (startMs >= 0L && player.isCurrentMediaItemSeekable) {
                startAt = startMs
                player.seekTo(startMs)
                player.playWhenReady = true
                onStarted?.invoke()
                return
            }
        }
        _icyTitle.value = null
        _audioOnly.value = false
        _isPlaying.value = false
        if (timeshiftPlaybackMode == TimeshiftPlaybackMode.LOCAL) {
            player.stop(); player.clearMediaItems()
        }
        if (isRadio || timeshift != null || timeshiftTransition?.isActive == true || delayedTimeshift != null) disposeTimeshift()
        val retryPlay = { play(url, userAgent, login, vod, drm, guarded = false, startMs, subtitleContext, providerId, purpose, contentKind, forceRestart, canStart, onStarted, isRadio) }
        if (guarded && vod && (providerGuard?.invoke(providerId, retryPlay) ?: guard?.invoke(retryPlay)) == true) return
        _playbackOwner.value = PlaybackOwner(providerId, purpose)
        if (!vod) liveProviderId = providerId
        cancelTimeshiftRecovery()
        skippedVideoDecoders = null
        startingVideoDecoder = null
        firstVideoStartMs = 0L
        _frameRateSession.value = FrameRateSession(++playbackGeneration, contentKind)
        cancelPhpRedirect()
        formatProbe?.cancel(); formatProbe = null
        hlsRetryAttempted = false; softwareRetryAttempted = false; directMimeType = null
        aviRetryAttempted = false
        agentAttempts = 0
        attemptedAgents.clear(); agentRequest = null; agentKey = null
        clearOnlineSubtitle()
        _subtitleSearchContext.value = subtitleContext?.copy(generation = playbackGeneration)
        startAt = startMs
        handler.removeCallbacks(retry)
        retries = 0
        val resetVideoDecoder = videoSoftwareFallback
        videoSoftwareFallback = false
        applyDecoder(forceRebuild = resetVideoDecoder) // a new stream also restores the default video decoder order
        player.setSeekParameters(if (purpose == PlaybackPurpose.VOD_PREVIEW) SeekParameters.CLOSEST_SYNC else SeekParameters.DEFAULT)
        player.volume = if (purpose == PlaybackPurpose.VOD_PREVIEW && previewMuted) 0f else desiredVolume
        player.playWhenReady = true
        this.vod = vod
        this.isRadio = isRadio
        mainLive = !isRadio && !vod && purpose == PlaybackPurpose.NORMAL && sharedTsIngest != null
        if (fullScreen || sharedTsIngest != null) view?.setKeepContentOnPlayerReset(mainLive)
        _renderedFirstFrame.value = false
        applySubtitles(player) // a new title follows the setting again, not the last title's subtitles-button choice
        this.url = url
        this.userAgent = userAgent
        this.login = login
        this.drm = drm
        _formats.value = StreamFormats.UNKNOWN
        Log.i(TAG, "play ${tail(url)}${if (vod) " (vod)" else ""}${drm?.let { " drm=${it.type}" }.orEmpty()}" +
            if (vod && sideSubs.isNotEmpty()) " + ${sideSubs.size} subtitle files ${sideSubs.joinToString { "${it.language}/${it.mime}" }}" else "")
        start()
        stall.reset()
        handler.removeCallbacks(watchdog)
        if (!vod) handler.postDelayed(watchdog, WATCH_MS)
        onStarted?.invoke()
    }

    private val stall = StallClock(START_STALL_MS, STALL_MS)

    /** Only an initial live start with real decoder input can blacklist a decoder for this session. */
    private fun checkFirstVideoStart(nowElapsed: Long): Boolean {
        if (firstVideoStartMs == 0L) return false
        if (vod || isRadio || purpose != PlaybackPurpose.NORMAL || currentContentKind != PlaybackContentKind.LIVE ||
            timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT || !player.playWhenReady ||
            player.playbackState == Player.STATE_IDLE) {
            firstVideoStartMs = nowElapsed
            return false
        }
        val decoder = startingVideoDecoder ?: return false
        if (decoder.generation != playbackGeneration || decoder.url != url ||
            decoder.counters !== player.videoDecoderCounters || _renderedFirstFrame.value ||
            nowElapsed - firstVideoStartMs < START_STALL_MS) return false
        val counters = decoder.counters
        counters.ensureUpdated()
        if (counters.queuedInputBufferCount < 8 || counters.renderedOutputBufferCount != 0 ||
            counters.skippedOutputBufferCount != 0) return false
        val previous = skippedVideoDecoders?.takeIf { it.url == decoder.url && it.generation == decoder.generation }
        if (decoder.name in previous?.names.orEmpty()) return false
        skippedVideoDecoders = SkippedVideoDecoders(decoder.url, decoder.generation, previous?.names.orEmpty() + decoder.name)
        val stalledPlayer = player
        startingVideoDecoder = null
        firstVideoStartMs = 0L
        Log.w(TAG, "video decoder ${decoder.name} gave no first picture: trying the next decoder")
        // Stop the ExoPlayer, not the session: release the codec but retain the temporary exclusion.
        stalledPlayer.stop()
        if (decoder.generation == playbackGeneration && decoder.url == url && player === stalledPlayer) {
            stall.reset()
            start()
        }
        return true
    }

    /** A moving audio clock can hide a stuck hardware video decoder from the position watchdog. */
    private fun checkVideoFreeze(nowElapsed: Long): Boolean {
        val attachedView = view
        val surfaceReady = attachedView?.isAttachedToWindow == true && attachedView.player === player &&
            when (val surface = attachedView.videoSurfaceView) {
                is android.view.SurfaceView -> surface.holder.surface.isValid
                is android.view.TextureView -> surface.isAvailable
                else -> false
            }
        if (currentContentKind != PlaybackContentKind.LIVE || purpose != PlaybackPurpose.NORMAL ||
            timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT || player.playbackState != Player.STATE_READY ||
            !player.isPlaying || !surfaceReady || !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
            resetFreezeWindow()
            return false
        }
        val counters = player.videoDecoderCounters ?: run { resetFreezeWindow(); return false }
        counters.ensureUpdated()
        val rendered = counters.renderedOutputBufferCount
        val dropped = counters.droppedBufferCount
        if (freezeWindowStartMs == 0L || rendered < freezeBaseRendered || dropped < freezeBaseDropped ||
            rendered > freezeBaseRendered) {
            freezeWindowStartMs = nowElapsed
            freezeBaseRendered = rendered
            freezeBaseDropped = dropped
            return false
        }
        val droppedFrames = dropped - freezeBaseDropped
        if (rendered != freezeBaseRendered || droppedFrames < 150 || nowElapsed - freezeWindowStartMs < 8_000L ||
            freezeRecoveryAttempts >= 2 || nowElapsed - freezeLastRecoveryMs < 30_000L) return false

        val generation = playbackGeneration
        val frozenPlayer = player
        freezeRecoveryAttempts++
        freezeLastRecoveryMs = nowElapsed
        resetFreezeWindow()
        stall.reset()
        Log.w(TAG, "video freeze recovery $freezeRecoveryAttempts/2, dropped=$droppedFrames")
        if (generation != playbackGeneration || player !== frozenPlayer) return true
        if (freezeRecoveryAttempts == 1) {
            frozenPlayer.stop()
            if (generation != playbackGeneration || player !== frozenPlayer) return true
            frozenPlayer.prepare()
            if (generation == playbackGeneration && player === frozenPlayer) frozenPlayer.play()
        } else {
            applyDecoder(forceRebuild = true)
            if (generation != playbackGeneration) return true
            player.play()
            if (generation == playbackGeneration) start()
        }
        return true
    }

    // A live stream can freeze with no error (picture and sound stop); loading it again is what fixed it by hand.
    private val watchdog = object : Runnable {
        override fun run() {
            if (url == null || vod) return
            handler.postDelayed(this, WATCH_MS)
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            if (checkFirstVideoStart(nowElapsed)) return
            if (checkVideoFreeze(nowElapsed)) return
            if (timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT) return
            // IDLE = a retry is pending; not playing = paused on purpose.
            if (player.playbackState == Player.STATE_IDLE || !player.playWhenReady) return stall.reset()
            if (stall.update(player.currentPosition, nowElapsed)) {
                Log.w(TAG, "stalled in ${arrayOf("?", "IDLE", "BUFFERING", "READY", "ENDED")[player.playbackState]}, reloading ${tail(url)}")
                stall.reset() // the reconnect gets the start limit, or a slow provider would be reloaded in a loop
                start()
            }
        }
    }

    /** Loads the current [url]; a portal link is resolved first, and dropped if another stream was asked for meanwhile. */
    private fun start() {
        val url = url ?: return
        val generation = playbackGeneration
        resolving?.cancel()
        if (!isStalkerLink(url)) return load(url)
        player.stop() // the last stream mustn't keep playing (or hold the connection) while the portal answers
        resolving = scope.launch {
            val real = try { resolveLink(url) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                if (generation != playbackGeneration) return@launch
                Log.w(TAG, "link not resolved ${tail(url)}: $e")
                // In a retry the portal may be down with the stream: keep retrying (asking it again) like any lost stream.
                if (purpose == PlaybackPurpose.VOD_PREVIEW) {
                    finishPreview(PreviewPlaybackState.Failed)
                    return@launch
                }
                if (this@PlayerManager.url == url && (retries == 0 || !scheduleRetry()))
                    fail(e.message ?: context.getString(R.string.live_err_no_stream_link), e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                return@launch
            }
            if (generation == playbackGeneration && this@PlayerManager.url == url) load(real)
        }
    }

    /** [address]: the saved link, or what a portal link resolved to. */
    private fun load(address: String) {
        if (isRadio) {
            loadDirect(address)
        } else if (purpose == PlaybackPurpose.VOD_PREVIEW) {
            if (previewPermit?.isValid != true) { previewSession?.let(::stopVodPreview); return }
            loadDirect(address)
        } else loadTimeshift(address)
    }

    private fun loadTimeshift(address: String, forceSingle: Boolean = false, backgroundRecovery: Boolean = false) {
        if (isRadio) { loadDirect(address); return }
        if (!backgroundRecovery) { timeshiftRecovery?.cancel(); timeshiftRecovery = null }
        resolvedAddress = address
        disposeTimeshift()
        if (vod || drm != null || timeshiftSettings.timeshiftPreset == org.imdtv.iptvtv.data.settings.TimeshiftPreset.OFF) {
            loadDirect(address); return
        }
        val generation = ++timeshiftGeneration
        val playback = playbackGeneration
        val provider = liveProviderId
        val settings = timeshiftSettings
        val req = automaticAgentRequest(address)
        val sharedIngest = sharedTsIngest?.takeIf {
            url?.let(::isStalkerLink) != true && isHttpDirectTs(req.url)
        }
        // The main live player starts directly in both the guide and full screen. Timeshift
        // attaches to the same ingest after the first frame and the zap settling delay.
        val sharedDirect = mainLive && sharedIngest != null
        dualTimeshift = !forceSingle && !dualBlocked(provider) && when (settings.timeshiftConnectionMode) {
            org.imdtv.iptvtv.data.settings.TimeshiftConnectionMode.AUTO -> timeshiftDualAvailable(provider)
            org.imdtv.iptvtv.data.settings.TimeshiftConnectionMode.DUAL -> true
            org.imdtv.iptvtv.data.settings.TimeshiftConnectionMode.SINGLE -> false
        }
        val dual = (dualTimeshift || backgroundRecovery) && !sharedDirect
        _timeshiftUiState.value = org.imdtv.iptvtv.player.timeshift.TimeshiftUiState(
            isPreparing = true, storageTarget = settings.timeshiftTarget)
        val delayBackgroundStart = !backgroundRecovery && (sharedDirect || dual)
        val firstFrame = if (delayBackgroundStart) kotlinx.coroutines.CompletableDeferred<Unit>().also {
            timeshiftFirstFrame = it
        } else null
        if (backgroundRecovery) {
            // Direct live is already running; leave its media source and connection intact.
        } else if (dual || sharedDirect) loadDirect(address) else {
            player.stop(); player.clearMediaItems()
            timeshiftPlaybackMode = TimeshiftPlaybackMode.SWITCHING_TO_LOCAL
            pendingLocalPause = false; pendingLocalDelta = 0
            _buffering.value = true
        }
        fun validBackgroundStart() = generation == timeshiftGeneration && playback == playbackGeneration &&
            currentContentKind == PlaybackContentKind.LIVE && purpose == PlaybackPurpose.NORMAL &&
            timeshiftEnabled && !vod && drm == null && url != null && resolvedAddress == address &&
            agentRequest == req && (!sharedDirect ||
                (activeSharedTsRequest == req && sharedTsIngest === sharedIngest))
        var stableSince: Long? = null
        var stableRevision = timeshiftStabilityRevision
        suspend fun awaitStablePlayback(): Boolean {
            while (validBackgroundStart()) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (stableRevision != timeshiftStabilityRevision) {
                    stableSince = null
                    stableRevision = timeshiftStabilityRevision
                }
                val started = firstFrame?.isCompleted == true ||
                    (!player.currentTracks.isEmpty && player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO } &&
                        player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                if (started && player.playbackState == Player.STATE_READY &&
                    player.playWhenReady && player.playerError == null) {
                    val since = stableSince ?: now.also { stableSince = it }
                    if (now - since >= 7_500L) return true
                } else stableSince = null
                kotlinx.coroutines.delay(100L)
            }
            return false
        }
        val beginTimeshift: () -> Unit = {
            timeshiftTransition = scope.launch {
                // Old sessions are cancelled synchronously; their isolated directories are cleaned in the background.
                timeshiftStartupCleanup?.join()
                if (generation != timeshiftGeneration || playback != playbackGeneration || url == null) return@launch
                if (delayBackgroundStart && !awaitStablePlayback()) return@launch
                val engine = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        try { createTimeshiftEngine(context, settings, req) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            if (settings.timeshiftTarget == org.imdtv.iptvtv.data.settings.TimeshiftTarget.DEVICE) throw e
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { timeshiftNotice(R.string.ts_fallback) }
                            createTimeshiftEngine(context,
                                settings.copy(timeshiftTarget = org.imdtv.iptvtv.data.settings.TimeshiftTarget.DEVICE), req)
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) {
                    if (generation == timeshiftGeneration) {
                        timeshiftNotice(R.string.ts_failed)
                        recoverTimeshift()
                    }
                    return@launch
                }
                if (generation != timeshiftGeneration ||
                    (delayBackgroundStart && !validBackgroundStart())) { engine.close(); return@launch }
                if (delayBackgroundStart && !awaitStablePlayback()) { engine.close(); return@launch }
                if (delayBackgroundStart) timeshiftFirstFrame = null
                val engineIngest = if (url?.let(::isStalkerLink) == true) null else sharedTsIngest
                engine.shareDirectTs(engineIngest, provider)
                activeTimeshiftTsRequest = req.takeIf {
                    engineIngest != null && isHttpDirectTs(it.url)
                }
                timeshift = engine
                if (delayBackgroundStart) delayedTimeshift = null
                view?.keepScreenOn = true
                engine.start(ready = {
                    if (timeshift === engine && playback == playbackGeneration) {
                        timeshiftAvailable = true
                        timeshiftStableSinceMs = android.os.SystemClock.elapsedRealtime()
                        if (timeshiftPlaybackMode == TimeshiftPlaybackMode.SWITCHING_TO_LOCAL) attachLocal()
                        updateTimeshiftState()
                        scope.launch {
                            while (timeshift === engine) {
                                updateTimeshiftState()
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (player.playbackState == Player.STATE_READY && player.isPlaying) {
                                    val since = timeshiftStableSinceMs ?: now.also { timeshiftStableSinceMs = it }
                                    if (now - since > 20_000) timeshiftRecoveryAttempts = 0
                                } else timeshiftStableSinceMs = null
                                kotlinx.coroutines.delay(500)
                            }
                        }
                    }
                }, failed = { failure ->
                    if (timeshift === engine && playback == playbackGeneration) {
                        if (dual && failure.connectionRejected && !backgroundRecovery) {
                            dualBlockedProviders += provider
                            timeshiftNotice(R.string.ts_single_fallback)
                            player.stop(); player.clearMediaItems()
                            loadTimeshift(address, forceSingle = true)
                        } else {
                            timeshiftNotice(R.string.ts_failed)
                            recoverTimeshift()
                        }
                    }
                })
            }
        }
        if (!delayBackgroundStart) beginTimeshift() else {
            delayedTimeshift = scope.launch {
                if (!awaitStablePlayback()) return@launch
                beginTimeshift()
            }
        }
    }

    private fun isHttpDirectTs(address: String): Boolean {
        val uri = android.net.Uri.parse(address)
        return (uri.scheme == "http" || uri.scheme == "https") &&
            uri.lastPathSegment?.endsWith(".ts", ignoreCase = true) == true
    }

    private fun cancelPhpRedirect() {
        val call = phpRedirectCall
        phpRedirectCall = null
        call?.cancel()
    }

    /** Resolve PHP entry points like Kodi, without reading the media body or changing the saved link. */
    private fun resolvePhpRedirect(address: String, request: StreamRequest): Boolean {
        // Preview connection permits and local timeshift retain their existing data-source lifecycle.
        if (purpose == PlaybackPurpose.VOD_PREVIEW || timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT) return false
        val uri = android.net.Uri.parse(request.url)
        if ((uri.scheme != "http" && uri.scheme != "https") || uri.path?.endsWith(".php", ignoreCase = true) != true)
            return false
        val lookup = try {
            okhttp3.Request.Builder().url(request.url).apply {
                request.headers.forEach { (name, value) -> header(name, value) }
                val streamAgent = org.imdtv.iptvtv.data.source.splitStreamHeaders(address).second["User-Agent"]
                header("User-Agent", streamAgent ?: FIREFOX_AGENT)
            }.get().build()
        } catch (_: IllegalArgumentException) { return false }
        val generation = playbackGeneration
        val call = PHP_REDIRECT_HTTP.newCall(lookup)
        phpRedirectCall = call
        agentRequest = null; agentKey = null
        player.stop()
        fun complete(resolved: StreamRequest) {
            scope.launch {
                if (phpRedirectCall !== call) return@launch
                phpRedirectCall = null
                if (generation != playbackGeneration || url == null || timeshiftPlaybackMode != TimeshiftPlaybackMode.DIRECT)
                    return@launch
                loadDirect(address, resolved)
            }
        }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) = complete(request)
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val resolved = runCatching {
                    response.use { if (it.isSuccessful) request.copy(url = it.request.url.toString()) else request }
                }.getOrDefault(request)
                complete(resolved)
            }
        })
        return true
    }

    private fun loadDirect(address: String, retryRequest: StreamRequest? = null) {
        cancelPhpRedirect()
        formatProbe?.cancel(); formatProbe = null
        resolvedAddress = address
        // Headers on the link (M3U #EXTVLCOPT or Kodi "url|User-Agent=Ã¢â‚¬Â¦") win over the playlist's user agent.
        val original = org.imdtv.iptvtv.data.source.streamRequest(address, userAgent, login)
        val req = retryRequest ?: automaticAgentRequest(address)
        if (retryRequest == null && resolvePhpRedirect(address, req)) return
        agentRequest = req
        agentGeneration = playbackGeneration
        val uri = android.net.Uri.parse(original.url)
        agentKey = if (allowsAutomaticAgent(address) &&
            (uri.scheme == "http" || uri.scheme == "https"))
            uri.host?.let { AgentKey(playbackOwner.value?.providerId, it, uri.port) } else null
        // Some providers send live streams in bursts ~10 s apart: Media3's 8 s default dropped the connection in each gap.
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(READ_TIMEOUT_MS)
        req.headers["User-Agent"]?.let { http.setUserAgent(it) }
        (req.headers - "User-Agent").takeIf { it.isNotEmpty() }?.let { http.setDefaultRequestProperties(it) }
        if (vod && directMimeType == null && needsFormatProbe(req.url)) {
            val cached = formatHints[req]?.takeIf { android.os.SystemClock.elapsedRealtime() - it.checkedAt < 300_000L }
            if (cached == null) {
                val generation = playbackGeneration
                val probeSources = previewConnections?.wrap(http) ?: http
                player.stop()
                formatProbe = scope.launch {
                    val hint = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { probeHls(req, probeSources) }
                    if (generation != playbackGeneration || url == null || agentRequest != req) return@launch
                    if (formatHints.size >= 64) formatHints.remove(formatHints.keys.first())
                    formatHints[req] = FormatHint(hint, android.os.SystemClock.elapsedRealtime())
                    formatProbe = null
                    loadDirect(address, req)
                }
                return
            }
            if (cached.hls) directMimeType = MimeTypes.APPLICATION_M3U8
        }
        val spec = try { drm?.let(::drmSpec) } catch (e: DrmException) {
            return fail((e.uiText(context) ?: e.message!!), e, PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED)
        }
        // A live .ts stream reconnects by itself when the provider ends or stalls the connection (LiveTsDataSource).
        // A PHP redirect must not opt the entry point into the shared TS/PVR ingest path.
        val liveTs = !isRadio && !vod && spec == null && android.net.Uri.parse(original.url).lastPathSegment?.endsWith(".ts", ignoreCase = true) == true
        activeSharedTsRequest = null
        val sharedIngest = sharedTsIngest
        val upstream = when {
            liveTs && sharedIngest != null && (req.url.startsWith("http://") || req.url.startsWith("https://")) &&
                url?.let(::isStalkerLink) != true -> {
                activeSharedTsRequest = req
                androidx.media3.datasource.DataSource.Factory {
                    LiveTsDataSource(sharedIngest.dataSource(req, liveProviderId), reconnectOnEnd = false)
                }
            }
            liveTs -> androidx.media3.datasource.DataSource.Factory { LiveTsDataSource(http.createDataSource()) }
            // A file on a network share playlist (#27), read with that playlist's login.
            req.url.startsWith("smb://") -> { val l = login
                androidx.media3.datasource.DataSource.Factory { org.imdtv.iptvtv.recording.SmbDataSource { org.imdtv.iptvtv.recording.SmbSettings("", "", "", l?.username.orEmpty(), l?.password.orEmpty()) } } }
            parallel && vod && spec == null && req.url.startsWith("http") -> androidx.media3.datasource.DataSource.Factory { ParallelDataSource(http, aheadBytes = readAheadBytes) }
            else -> http
        }
        // #50: a live .ts whose PMT declares no captions (IPTV restreams drop it) got no caption track; HLS already gets CC1.
        val dataSources = DefaultDataSource.Factory(context, upstream)
        val factory = if (vod && aviRetryAttempted) DefaultMediaSourceFactory(
            previewConnections?.wrap(dataSources) ?: dataSources,
            androidx.media3.extractor.ExtractorsFactory {
                arrayOf<androidx.media3.extractor.Extractor>(androidx.media3.extractor.avi.AviExtractor()) +
                    androidx.media3.extractor.DefaultExtractorsFactory().createExtractors()
            }) else if (vod) DefaultMediaSourceFactory(previewConnections?.wrap(dataSources) ?: dataSources)
            else DefaultMediaSourceFactory(DefaultDataSource.Factory(context, upstream),
                androidx.media3.extractor.DefaultExtractorsFactory().setTsSubtitleFormats(LIVE_CAPTIONS))
        if (purpose == PlaybackPurpose.VOD_PREVIEW) factory.setLoadErrorHandlingPolicy(object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(0) {
            override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
        })
        spec?.let { factory.setDrmSessionManagerProvider(drmSessions(it, http)) }
        // A stream format with no module in the app (e.g. Smooth Streaming) throws here: report it, don't crash.
        val source = try {
            factory.createMediaSource(mediaItem(req.url, spec, directMimeType))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "unsupported stream format ${tail(url)}", e)
            return fail(context.getString(R.string.live_err_unsupported_format), e, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        }
        val at = startAt
        directStartPosition = at
        directPreparedAt = android.os.SystemClock.elapsedRealtime()
        startingVideoDecoder = null
        firstVideoStartMs = directPreparedAt
        if (currentContentKind != PlaybackContentKind.CATCH_UP) startAt = 0
        if (at > 0 || onlineSubtitle.value != null) player.setMediaSource(source, at) else player.setMediaSource(source)
        player.prepare()
    }
    private var startAt = 0L

    private fun needsFormatProbe(address: String): Boolean {
        val uri = android.net.Uri.parse(address)
        if (uri.scheme != "http" && uri.scheme != "https") return false
        val path = uri.path.orEmpty().lowercase(java.util.Locale.ROOT)
        return listOf(".mp4", ".mkv", ".avi", ".mov", ".webm", ".ts", ".m3u8", ".mpd", ".ism")
            .none { path.endsWith(it) }
    }

    /** Reuse the playback HTTP factory: identical headers, redirects and timeouts; read only the signature. */
    private fun probeHls(request: StreamRequest, factory: androidx.media3.datasource.DataSource.Factory): Boolean {
        val source = factory.createDataSource()
        return try {
            source.open(androidx.media3.datasource.DataSpec.Builder().setUri(request.url).build())
            val type = source.responseHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }
                ?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)
            if (source.uri?.path?.endsWith(".m3u8", true) == true ||
                type in listOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl")) true
            else {
                val prefix = ByteArray(7)
                var read = 0
                while (read < prefix.size) {
                    val count = source.read(prefix, read, prefix.size - read)
                    if (count <= 0) break
                    read += count
                }
                read == prefix.size && prefix.toString(Charsets.US_ASCII) == "#EXTM3U"
            }
        } catch (_: java.io.IOException) { false }
        finally { runCatching { source.close() } }
    }

    /** Ends the start of the current stream with [message] shown to the user (see [StreamProblem]). */
    private fun fail(message: String, cause: Throwable?, code: Int) {
        if (purpose == PlaybackPurpose.VOD_PREVIEW) { finishPreview(PreviewPlaybackState.Failed); return }
        url = null
        _playbackOwner.value = null
        player.stop(); player.clearMediaItems()
        _errors.tryEmit(PlaybackException(message, StreamProblem(message, cause), code))
    }

    private fun mediaItem(uri: String, spec: DrmSpec?, mimeType: String? = null): MediaItem = MediaItem.Builder().setUri(uri).apply {
        mimeType?.let { setMimeType(it) }
        if (vod) setSubtitleConfigurations(sideSubs.map {
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(withLogin(it.url, login))).setMimeType(it.mime)
                .setLanguage(it.language).setLabel(it.label).build()
        } + listOfNotNull(onlineSubtitle.value?.let {
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(it.file))
                .setMimeType(if (it.file.extension == "vtt") "text/vtt" else "application/x-subrip")
                .setLanguage(it.language).setLabel(context.getString(R.string.vod_os_title)).setId(onlineSubtitleId(it.delayMs, it.factor, it.fpsMode)).build()
        }))
        if (clipMs > 0) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(clipMs).build())
        spec ?: return@apply
        setDrmConfiguration(MediaItem.DrmConfiguration.Builder(if (spec.scheme == DrmScheme.WIDEVINE) C.WIDEVINE_UUID else C.CLEARKEY_UUID).apply {
            // The playlist's licence server wins over one named in the manifest, as in Kodi.
            spec.licenseUrl?.let { setLicenseUri(it); setForceDefaultLicenseUri(true) }
            setLicenseRequestHeaders(spec.headers)
        }.build())
    }.build()

    /** ClearKey keys from the playlist are answered locally; a licence server is asked with the stream's headers. */
    private fun drmSessions(spec: DrmSpec, http: DefaultHttpDataSource.Factory): DrmSessionManagerProvider =
        spec.keysJson?.let { keys ->
            DrmSessionManagerProvider {
                DefaultDrmSessionManager.Builder().setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(LocalMediaDrmCallback(keys.toByteArray()))
            }
        } ?: DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(http) }

    /** Network-share login for smb:// recordings (set by the app container). */
    var smbSettings: () -> org.imdtv.iptvtv.recording.SmbSettings = { org.imdtv.iptvtv.recording.SmbSettings("", "", "", "", "") }

    /** A recording (file path or smb://) from [startMs]; no guard: it uses no provider connection. */
    fun playRecording(location: String, startMs: Long) {
        cancelTimeshiftRecovery()
        previewSession?.let(::stopVodPreview)
        _playbackOwner.value = PlaybackOwner(null, PlaybackPurpose.NORMAL)
        if (delayedTimeshift != null) disposeTimeshift()
        mainLive = false
        if (fullScreen || sharedTsIngest != null) view?.setKeepContentOnPlayerReset(false)
        _renderedFirstFrame.value = false
        _frameRateSession.value = FrameRateSession(++playbackGeneration, PlaybackContentKind.VOD)
        clearOnlineSubtitle()
        fallback = null; clipMs = 0; channelDelayMs = null
        handler.removeCallbacks(retry)
        resolving?.cancel()
        cancelPhpRedirect()
        retries = 0
        val resetVideoDecoder = videoSoftwareFallback
        videoSoftwareFallback = false
        applyDecoder(forceRebuild = resetVideoDecoder)
        player.volume = 1f
        player.playWhenReady = true
        this.vod = true
        this.isRadio = false
        applySubtitles(player)
        this.url = location
        this.userAgent = null
        this.login = null
        this.drm = null
        _formats.value = StreamFormats.UNKNOWN
        val smb = location.startsWith("smb://")
        val factory: androidx.media3.datasource.DataSource.Factory =
            if (smb) androidx.media3.datasource.DataSource.Factory { org.imdtv.iptvtv.recording.SmbDataSource(smbSettings) } else DefaultDataSource.Factory(context)
        val uri = if (smb) android.net.Uri.parse(location) else android.net.Uri.fromFile(java.io.File(location))
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setTsSubtitleFormats(LIVE_CAPTIONS)
        player.setMediaSource(androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(factory, extractors).createMediaSource(MediaItem.fromUri(uri)))
        player.prepare()
        if (startMs > 0) player.seekTo(startMs)
    }

    private val currentContentKind get() = _frameRateSession.value?.kind ?: if (vod) PlaybackContentKind.VOD else PlaybackContentKind.LIVE

    private fun reload(u: String, userAgent: String?, login: Login?, vod: Boolean, drm: Drm?, positionMs: Long?, providerId: Long? = playbackOwner.value?.providerId,
                       contentKind: PlaybackContentKind = currentContentKind, isRadio: Boolean = this.isRadio) {
        if (org.imdtv.iptvtv.recording.isRecordingLocation(u)) playRecording(u, positionMs ?: 0)
        else play(u, userAgent, login, vod, drm, startMs = positionMs ?: 0, providerId = providerId, contentKind = contentKind, isRadio = isRadio)
    }

    /** Moves the player to [view] without re-preparing, so playback continues uninterrupted. */
    fun attach(view: PlayerView, fullScreen: Boolean = false) {
        Log.i(TAG, "attach ${view.hashCode()} (was ${this.view?.hashCode()}, window ${view.isAttachedToWindow})")
        if (this.view === view) return
        resetFreezeWindow()
        view.videoSurfaceView?.addOnLayoutChangeListener { surface, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                surface.post { surface.invalidate() }
            }
        }
        if (this.fullScreen || sharedTsIngest != null) this.view?.setKeepContentOnPlayerReset(false)
        this.fullScreen = fullScreen
        if (fullScreen || sharedTsIngest != null) view.setKeepContentOnPlayerReset(mainLive && url != null)
        attachedAt = android.os.SystemClock.elapsedRealtime()
        PlayerView.switchTargetView(player, this.view, view)
        this.view?.keepScreenOn = false
        this.view = view
        _fullScreenBound.value = fullScreen
        updateVodWork()
        view.keepScreenOn = player.isPlaying || timeshift != null
    }

    /** Presentation changes on the same surface must not switch or detach the player. */
    fun setFullScreen(view: PlayerView, fullScreen: Boolean) {
        if (this.view !== view || this.fullScreen == fullScreen) return
        this.fullScreen = fullScreen
        _fullScreenBound.value = fullScreen
        updateVodWork()
    }

    fun detach(view: PlayerView) {
        Log.i(TAG, "detach ${view.hashCode()} (current ${this.view?.hashCode()})")
        if (this.view !== view) return
        resetFreezeWindow()
        if (fullScreen || sharedTsIngest != null) view.setKeepContentOnPlayerReset(false)
        fullScreen = false
        _fullScreenBound.value = false
        updateVodWork()
        view.player = null
        view.keepScreenOn = false
        this.view = null
    }

    /** Stops the TV screensaver (which would also stop playback via onStop) only while video plays. */
    fun onPlayingChanged(isPlaying: Boolean) { view?.keepScreenOn = isPlaying || timeshift != null; updateTimeshiftState() }

    /** The stream playing now, or the one [toForeground] will resume. */
    val currentUrl: String? get() = url ?: resume?.url

    /** An existing live session, including initial buffering; not a guarantee of network progress. */
    fun isLiveStreamHealthy(): Boolean = purpose == PlaybackPurpose.NORMAL && !vod &&
        currentContentKind == PlaybackContentKind.LIVE && playingUrl.value != null &&
        player.playerError == null &&
        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

    fun currentStreamRequest(): org.imdtv.iptvtv.data.source.StreamRequest? =
        agentRequest ?: currentUrl?.let { org.imdtv.iptvtv.data.source.streamRequest(it, userAgent, login) }

    private data class Resume(val url: String, val userAgent: String?, val login: Login?, val positionMs: Long?, val vod: Boolean, val drm: Drm?, val providerId: Long?, val contentKind: PlaybackContentKind, val isRadio: Boolean)
    private var login: Login? = null
    private var drm: Drm? = null
    private var resume: Resume? = null
    private var sportsPreviewPlayback = false

    fun promoteSportsPreview() { sportsPreviewPlayback = false }
    fun markSportsPreview() { sportsPreviewPlayback = true; resume = null }

    /** Releases the provider connection (accounts allow only 1Ã¢â‚¬â€œ2) when the app leaves the screen. */
    fun toBackground() {
        if (sportsPreviewPlayback) { resume = null; stop(); return }
        if (previewSession != null) { previewSession?.let(::stopVodPreview); resume = null; return }
        val u = url ?: return
        val vod = this.vod && player.isCurrentMediaItemSeekable && player.duration != C.TIME_UNSET
        resume = Resume(u, userAgent, login, if (vod) player.currentPosition else null, this.vod, drm, playbackOwner.value?.providerId, currentContentKind, isRadio)
        stop()
    }

    /** Live restarts at the live edge; VOD continues where it was. */
    fun toForeground(allowLive: Boolean = true, allowVod: Boolean = true) {
        val r = resume ?: return
        if (sportsPreviewPlayback || (if (r.vod) !allowVod else !allowLive)) {
            resume = null
            return
        }
        resume = null
        reload(r.url, r.userAgent, r.login, r.vod, r.drm, r.positionMs, r.providerId, r.contentKind, r.isRadio)
    }

    fun forgetResume() {
        resume = null
    }

    /** Called before every stop (Back, the app leaving the screen, a tab change) while the stream is still loaded. */
    var beforeStop: () -> Unit = {}

    fun release() {
        stop()
        scope.cancel()
        player.release()
    }
    var beforePreview: () -> Unit = {}

    /** UI gates only; no series policy lives in PlayerManager. */
    var seriesPromptsBlocked: Boolean = false
    val playerWindowFocused: Boolean get() = view?.hasWindowFocus() == true

    fun stop() {
        skippedVideoDecoders = null
        startingVideoDecoder = null
        firstVideoStartMs = 0L
        sportsPreviewPlayback = false
        formatProbe?.cancel(); formatProbe = null
        cancelTimeshiftRecovery()
        onPlaybackStopped?.invoke()
        _icyTitle.value = null
        _audioOnly.value = false
        _isPlaying.value = false

        // Also close the persistent guide host for stop, PIN and sleep.
        view?.setKeepContentOnPlayerReset(false)
        view?.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = android.view.View.VISIBLE
        mainLive = false
        _renderedFirstFrame.value = false
        playbackGeneration++
        _frameRateSession.value = null
        activeSharedTsRequest = null
        clearOnlineSubtitle()
        fallback = null; clipMs = 0
        beforeStop()
        val preview = previewSession
        disposePreviewConnections()
        previewEpoch++; previewSession = null; previewPermit = null
        _playbackOwner.value = null
        _previewStatus.value = null
        handler.removeCallbacks(retry)
        handler.removeCallbacks(watchdog)
        resolving?.cancel()
        cancelPhpRedirect()
        retries = 0
        url = null
        _formats.value = StreamFormats.UNKNOWN
        player.stop()
        player.clearMediaItems()
        _icyTitle.value = null
        _audioOnly.value = false
        _isPlaying.value = false
        disposeTimeshift()
        applyDecoder()
        player.volume = 1f
        if (preview != null) releasePreview(preview)
        view?.keepScreenOn = false
    }

    private companion object {
        const val FIREFOX_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:83.0) Gecko/20100101 Firefox/83.0"
        val IPTV_AGENT_PROFILES = linkedMapOf(
            "firefox" to FIREFOX_AGENT,
            "tivimate" to "TiviMate/4.7.0 (Linux; Android 11)",
            "vlc" to "VLC/3.0.20 LibVLC/3.0.20",
            "smarters" to "IPTVSmartersPro",
            "lavf" to "Lavf/60.16.100",
            "exoplayer" to "ExoPlayerLib/2.19.1",
        )
        val IPTV_AGENTS = IPTV_AGENT_PROFILES.values.toList()
        val PHP_REDIRECT_HTTP by lazy {
            okhttp3.OkHttpClient.Builder().followRedirects(true).followSslRedirects(true)
                .connectTimeout(3_500, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(3_500, java.util.concurrent.TimeUnit.MILLISECONDS)
                .callTimeout(3_500, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
        }
        val AGENT_RESPONSE_CODES = setOf(401, 452, 403, 406, 451)
        const val ONLINE_LABEL = "AstraGlass2-online-subtitle"
        const val MAX_RETRIES = 3
        /** Longer than the gaps of providers that send in bursts, short enough that a dead stream is retried within the buffer. */
        const val READ_TIMEOUT_MS = 20_000
        const val WATCH_MS = 2_000L
        /** A stream that played and froze; longer than a normal live rebuffer. */
        const val STALL_MS = 5_000L
        /** A stream that never started: longer than a slow provider's connect. */
        const val START_STALL_MS = 12_000L
        const val TAG = "IptvPlayer"
        /** Last path segment only: Xtream URLs carry the username and password. */
        fun tail(url: String?) = url?.let { "[stream]" } // Never expose URL credentials, query tokens or path tokens.
    }
}

/**
 * Subtitle track selection for the Subtitles setting: on Ã¢â€ â€™ only a track in [language]; off Ã¢â€ â€™ none. Either way a track
 * the file flags default is not picked by itself (it may be any language), forced tracks still are, and the last
 * title's subtitles-button choice is dropped.
 */
fun subtitleParams(base: TrackSelectionParameters, on: Boolean, language: String): TrackSelectionParameters =
    base.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .setSelectUndeterminedTextLanguage(false)
        .setPreferredTextLanguage(if (on) language else null)
        .build()

/** Live with "Subtitles on live TV": the subtitle language, also taking tracks with no language (live CEA-608 is often "und"). */
fun liveSubtitleParams(base: TrackSelectionParameters, language: String): TrackSelectionParameters =
    subtitleParams(base, true, language).buildUpon().setSelectUndeterminedTextLanguage(true).build()

/** Live with "Subtitles on live TV" off: no text track at all. Media3's defaults still picked TV-language, forced and
 *  caption-setting tracks (users saw subtitles with the setting off, 2026-11-18). */
fun liveOffParams(base: TrackSelectionParameters): TrackSelectionParameters =
    base.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()

/** True once the playback position hasn't moved for [startMs] (before it first moves) or [playingMs] (after); then it
 *  starts counting again. */
class StallClock(private val startMs: Long, private val playingMs: Long) {
    private var pos = Long.MIN_VALUE
    private var since = 0L
    private var played = false
    fun reset() { pos = Long.MIN_VALUE; played = false }
    fun update(positionMs: Long, nowMs: Long): Boolean {
        if (positionMs != pos) { played = pos != Long.MIN_VALUE; pos = positionMs; since = nowMs; return false }
        if (nowMs - since < if (played) playingMs else startMs) return false
        since = nowMs
        return true
    }
}

/** A start failure with a message meant for the user (bad DRM data, a portal link that couldn't be fetched). */
class StreamProblem(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The text the player shows for [e]. */
fun playErrorText(context: Context, e: PlaybackException): String = (e.cause as? StreamProblem)?.message ?: when (e.errorCode) {
    in 6000..6999 -> context.getString(R.string.live_err_drm, e.errorCodeName)
    else -> e.errorCodeName
}

/**
 * Media3's video renderer with the stream's pixel aspect ratio kept. On Android 11+ Media3 takes the decoder's
 * sar-width/sar-height over the stream's; decoders on some boxes (Thomson 140, Kickpi KP1, issue #1) report 1:1 for
 * anamorphic SD, so 16:9 SD at 720x576 showed as ~5:4 with bars.
 */
@OptIn(UnstableApi::class)
private class StreamAspectVideoRenderer(
    context: Context, adapters: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.Factory, selector: MediaCodecSelector,
    joiningMs: Long, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener,
) : androidx.media3.exoplayer.video.MediaCodecVideoRenderer(context, adapters, selector, joiningMs, fallback, handler, listener,
    DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {
    override fun onOutputFormatChanged(format: Format, mediaFormat: android.media.MediaFormat?) {
        if (mediaFormat != null && android.os.Build.VERSION.SDK_INT >= 29 && decoderSarIsSquare(mediaFormat) && format.pixelWidthHeightRatio != 1f) {
            mediaFormat.removeKey(SAR_W); mediaFormat.removeKey(SAR_H)
        }
        super.onOutputFormatChanged(format, mediaFormat)
    }
    private fun decoderSarIsSquare(m: android.media.MediaFormat) =
        m.containsKey(SAR_W) && m.containsKey(SAR_H) && m.getInteger(SAR_W) == m.getInteger(SAR_H)
    private companion object { const val SAR_W = "sar-width"; const val SAR_H = "sar-height" }
}


/** Pure gate shared by playback and API-25 tests; stop and every accepted new play invalidate old results. */
internal fun subtitleGenerationMatches(current: Long, context: Long?, result: Long): Boolean = context != null && current == context && result == current
