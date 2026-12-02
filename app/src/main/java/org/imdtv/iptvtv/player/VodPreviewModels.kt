package org.imdtv.iptvtv.player

import org.imdtv.iptvtv.data.security.Login

enum class PlaybackPurpose { NORMAL, VOD_PREVIEW }

@JvmInline
value class PreviewSessionId(val value: Long)

data class PlaybackOwner(val providerId: Long?, val purpose: PlaybackPurpose)

data class VodPreviewRequest(
    val sessionId: PreviewSessionId,
    val providerId: Long,
    val url: String,
    val userAgent: String?,
    val login: Login?,
    val startMs: Long,
    val muted: Boolean,
    val episodeRemoteId: String? = null,
)

sealed interface PreviewStartResult {
    data object Started : PreviewStartResult
    data object Skipped : PreviewStartResult
    data object Cancelled : PreviewStartResult
    data class Failed(val cause: Throwable) : PreviewStartResult
}

enum class PreviewPlaybackState { Loading, Playing, Ended, Failed }
data class VodPreviewStatus(val sessionId: PreviewSessionId, val state: PreviewPlaybackState)

/** A reservation, invalidated before PVR waits for the player's stop acknowledgement. */
class PreviewPermit internal constructor(val providerId: Long, val sessionId: PreviewSessionId) {
    @Volatile var isValid: Boolean = true
        internal set
}
