package org.imdtv.iptvtv.ui.live

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.imdtv.iptvtv.data.settings.VideoAspect
import org.imdtv.iptvtv.player.PlayerManager
import kotlin.math.roundToInt

/** Geometry only: the Android view stays at this composition site across guide/player navigation. */
class SharedVideoLayout {
    var previewBounds by mutableStateOf(Rect.Zero)
}

val LocalSharedVideoLayout = staticCompositionLocalOf<SharedVideoLayout?> { null }

@Composable
fun SharedVideoHost(player: PlayerManager, layout: SharedVideoLayout, fullScreen: Boolean, aspect: VideoAspect) {
    val density = LocalDensity.current
    val bounds = layout.previewBounds
    Box(Modifier.fillMaxSize()) {
        val ratio = when (aspect) { VideoAspect.WIDE -> 16f / 9; VideoAspect.STANDARD -> 4f / 3; else -> null }
        val placement = when {
            fullScreen && ratio != null -> Modifier.align(Alignment.Center).fillMaxHeight()
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
            // First guide entry after a fullscreen launch: keep video visible until its bounds are measured.
            fullScreen || bounds == Rect.Zero -> Modifier.fillMaxSize()
            else -> with(density) {
                Modifier.offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
                    .size(bounds.width.toDp(), bounds.height.toDp())
            }
        }
        AndroidView(
            factory = { context -> PlayerView(context).apply {
                useController = false
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                setKeepContentOnPlayerReset(true)
                player.attach(this, fullScreen)
            } },
            update = { view ->
                player.setFullScreen(view, fullScreen)
                view.resizeMode = if (!fullScreen) AspectRatioFrameLayout.RESIZE_MODE_FIT else when (aspect) {
                    VideoAspect.AUTO -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    VideoAspect.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            },
            onRelease = { player.detach(it) },
            modifier = placement,
        )
    }
}
