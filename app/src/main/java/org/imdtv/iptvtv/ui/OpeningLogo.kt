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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
            val flow = remember { Animatable(0f) }
            val opacity = remember { Animatable(1f) }
            LaunchedEffect(opening.playing) {
                if (!opening.playing) return@LaunchedEffect
                launch { reveal.animateTo(1f, tween(900)) }
                launch { flow.animateTo(1f, tween(1_350, delayMillis = 150)) }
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
                    .background(Brush.radialGradient(listOf(Color(0xFF1A526B), Color(0xFF0A2039), Color(0xFF050D20)))),
                contentAlignment = Alignment.Center,
            ) {
                OpeningLight { flow.value }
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

/** Small vector-only light field: no decoded images, blur layers or repeating animation. */
@Composable
private fun OpeningLight(progress: () -> Float) {
    Box(Modifier.size(320.dp).drawWithCache {
        val centre = Offset(size.width * .5f, size.height * .5f)
        val halo = Brush.radialGradient(
            listOf(Color(0xFF7EEBFF).copy(alpha = .27f), Color(0xFF30BDE0).copy(alpha = .12f), Color.Transparent),
            center = centre, radius = size.minDimension * .49f,
        )
        val orbit = Path().apply {
            moveTo(size.width * .10f, size.height * .68f)
            cubicTo(size.width * -.02f, size.height * .49f,
                size.width * .68f, size.height * .06f, size.width * .88f, size.height * .29f)
            cubicTo(size.width * 1.04f, size.height * .48f,
                size.width * .38f, size.height * .89f, size.width * .12f, size.height * .73f)
        }
        val measure = PathMeasure().apply { setPath(orbit, false) }
        val trail = Path()
        val light = Brush.linearGradient(
            listOf(Color(0xFF47D9F0), Color(0xFFE4FCFF), Color(0xFF78BFFF)),
            start = Offset(size.width * .1f, size.height * .7f),
            end = Offset(size.width * .9f, size.height * .3f),
        )
        val outer = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round)
        val inner = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
        val core = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
        onDrawBehind {
            drawCircle(halo, radius = size.minDimension * .49f, center = centre)
            val p = progress().coerceIn(0f, 1f)
            val alpha = (p / .12f).coerceIn(0f, 1f) * ((1f - p) / .22f).coerceIn(0f, 1f)
            if (alpha > 0f) {
                trail.reset()
                measure.getSegment((p - .42f).coerceAtLeast(0f) * measure.length, p * measure.length, trail)
                drawPath(trail, light, alpha = alpha * .06f, style = outer)
                drawPath(trail, light, alpha = alpha * .2f, style = inner)
                drawPath(trail, light, alpha = alpha, style = core)
            }
        }
    })
}
