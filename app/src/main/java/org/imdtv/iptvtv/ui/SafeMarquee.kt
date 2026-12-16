package org.imdtv.iptvtv.ui

import android.os.Build
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val marqueeSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

/** Android 9 and older can crash in Compose's ViewLayer after scrolling text leaves the screen. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.safeMarquee(
    iterations: Int = 3,
    initialDelayMillis: Int = 1200,
    velocity: Dp = 30.dp,
): Modifier = if (marqueeSupported) basicMarquee(
    iterations = iterations, initialDelayMillis = initialDelayMillis, velocity = velocity,
) else this
