package org.imdtv.iptvtv.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.imdtv.iptvtv.R

val LocalOpeningVisible = staticCompositionLocalOf { false }

/** Process-cold opening only. The activity consumes the complete gesture used to skip it. */
class Opening(play: Boolean) {
    enum class Phase { PLAYING, COVERING, GONE }
    var phase by mutableStateOf(if (play) Phase.PLAYING else Phase.GONE)
        private set
    val visible get() = phase != Phase.GONE
    val playing get() = phase == Phase.PLAYING
    fun finish() { if (playing) phase = Phase.COVERING }
    fun skip() { phase = Phase.GONE }
    fun covered() { phase = Phase.GONE }
}

/** Allows data preparation during the animation without building the player or focus tree. */
fun ComponentActivity.setContentAfterLogo(
    opening: Opening,
    prepare: suspend () -> Unit,
    content: @Composable () -> Unit,
) = setContent {
    Box(Modifier.fillMaxSize()) {
        if (!opening.playing) CompositionLocalProvider(LocalOpeningVisible provides opening.visible) { content() }
        if (opening.visible) {
            val reveal = remember { Animatable(0f) }
            val opacity = remember { Animatable(1f) }
            LaunchedEffect(opening.playing) {
                if (!opening.playing) return@LaunchedEffect
                launch { reveal.animateTo(1f, tween(900)) }
                // Preparation has a deadline even when a provider is unavailable.
                withTimeoutOrNull(2_750L) {
                    coroutineScope {
                        launch {
                            try { prepare() }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: Exception) { android.util.Log.w("Opening", "Home preparation unavailable", error) }
                        }
                        delay(1_850L)
                    }
                }
                opening.finish()
            }
            LaunchedEffect(opening.phase) {
                if (opening.phase != Opening.Phase.COVERING) return@LaunchedEffect
                // Let the first layout draw under the finished logo before fading it away.
                withFrameNanos { }
                withFrameNanos { }
                opacity.animateTo(0f, tween(250))
                opening.covered()
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = opacity.value }
                    .background(Brush.radialGradient(listOf(Color(0xFF092438), Color(0xFF02060D)))),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painterResource(R.drawable.logo), stringResource(R.string.app_name),
                    Modifier.size(190.dp).graphicsLayer {
                        alpha = reveal.value
                        scaleX = .96f + .04f * reveal.value
                        scaleY = scaleX
                    },
                )
            }
        }
    }
}
