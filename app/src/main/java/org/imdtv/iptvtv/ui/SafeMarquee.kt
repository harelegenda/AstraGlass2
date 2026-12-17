package org.imdtv.iptvtv.ui

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalMarqueeEnabled = staticCompositionLocalOf { true }

internal val marqueeSupported: Boolean
    @Composable get() = LocalMarqueeEnabled.current

/** Remove the marquee node on focus loss and bound runs to avoid continuous layer redraws. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.safeMarquee(
    iterations: Int = 3,
    initialDelayMillis: Int = 1200,
    velocity: Dp = 30.dp,
    enabled: Boolean = true,
): Modifier = if (enabled && LocalMarqueeEnabled.current) basicMarquee(
    iterations = iterations.coerceIn(1, 3), initialDelayMillis = initialDelayMillis, velocity = velocity,
) else this
