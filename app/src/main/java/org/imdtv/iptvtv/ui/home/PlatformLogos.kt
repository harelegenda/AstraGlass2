package org.imdtv.iptvtv.ui.home

import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.imdtv.iptvtv.data.repo.VodPlatform
import org.imdtv.iptvtv.ui.theme.LocalTheme

// Glyph outlines and symbols are local vector paths; no bitmap or network assets.
private fun wordmark(text: String, x: Float, y: Float, width: Float, height: Float,
                     family: String = "sans-serif", italic: Boolean = false): Path {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 100f
        typeface = Typeface.create(family, if (italic) Typeface.BOLD_ITALIC else Typeface.BOLD)
    }
    val path = android.graphics.Path()
    paint.getTextPath(text, 0, text.length, 0f, 0f, path)
    val bounds = android.graphics.RectF()
    path.computeBounds(bounds, true)
    val matrix = android.graphics.Matrix()
    matrix.setRectToRect(bounds, android.graphics.RectF(x, y, x + width, y + height), android.graphics.Matrix.ScaleToFit.FILL)
    path.transform(matrix)
    return path.asComposePath()
}

@Composable
fun PlatformLogo(platform: VodPlatform, modifier: Modifier = Modifier, darkBackground: Boolean = false) {
    val colors = LocalTheme.current.colors
    val ink = if (darkBackground) Color.White else colors.text
    val brand = Color(platform.accent)
    val words = remember(platform) {
        when (platform) {
            VodPlatform.NETFLIX -> listOf(wordmark("NETFLIX", 49f, 16f, 84f, 21f, "sans-serif-condensed"))
            VodPlatform.HBO -> listOf(wordmark("HBO", 2f, 14f, 60f, 25f), wordmark("max", 73f, 16f, 61f, 23f))
            VodPlatform.PARAMOUNT -> listOf(wordmark("Paramount+", 21f, 33f, 95f, 13f, "serif", true))
            VodPlatform.DISNEY -> listOf(wordmark("Disney", 14f, 18f, 95f, 25f, "cursive", true), wordmark("+", 112f, 20f, 16f, 16f))
            VodPlatform.PRIME -> listOf(wordmark("prime video", 6f, 9f, 124f, 23f))
            VodPlatform.APPLE -> listOf(wordmark("tv+", 57f, 11f, 69f, 30f))
            VodPlatform.SKY -> listOf(wordmark("sky", 1f, 9f, 47f, 28f, italic = true), wordmark("peacock", 57f, 18f, 78f, 17f))
            VodPlatform.HULU -> listOf(wordmark("hulu", 17f, 9f, 102f, 31f))
        }
    }
    Canvas(modifier.semantics { contentDescription = platform.label }) {
        val factor = minOf(size.width / 136f, size.height / 48f)
        withTransform({
            translate((size.width - 136f * factor) / 2f, (size.height - 48f * factor) / 2f)
            scale(factor, factor, Offset.Zero)
        }) {
            words.forEach { drawPath(it, if (platform == VodPlatform.APPLE || platform == VodPlatform.SKY) ink else brand) }
            when (platform) {
                VodPlatform.NETFLIX -> {
                    drawPath(Path().apply { moveTo(8f, 4f); lineTo(17f, 4f); lineTo(17f, 44f); lineTo(8f, 46f); close() }, Color(0xFFB20710))
                    drawPath(Path().apply { moveTo(31f, 4f); lineTo(40f, 4f); lineTo(40f, 46f); lineTo(31f, 44f); close() }, Color(0xFFB20710))
                    drawPath(Path().apply { moveTo(8f, 4f); lineTo(18f, 4f); lineTo(40f, 46f); lineTo(29f, 44f); close() }, brand)
                }
                VodPlatform.HBO -> {
                    drawCircle(brand, 6f, Offset(49f, 26f), style = Stroke(2f))
                    drawCircle(brand, 2.5f, Offset(49f, 26f))
                }
                VodPlatform.PARAMOUNT -> {
                    drawPath(Path().apply { moveTo(45f, 29f); lineTo(65f, 6f); lineTo(73f, 16f); lineTo(78f, 13f); lineTo(94f, 29f); lineTo(74f, 25f); lineTo(65f, 12f); lineTo(60f, 25f); close() }, brand)
                    for (i in 0..12) {
                        val angle = Math.PI * (1.08 + i * .84 / 12)
                        val x = 69f + 32f * kotlin.math.cos(angle).toFloat()
                        val y = 31f + 29f * kotlin.math.sin(angle).toFloat()
                        drawPath(Path().apply {
                            for (n in 0..9) {
                                val a = -Math.PI / 2 + n * Math.PI / 5
                                val r = if (n % 2 == 0) 2f else .85f
                                val px = x + r * kotlin.math.cos(a).toFloat()
                                val py = y + r * kotlin.math.sin(a).toFloat()
                                if (n == 0) moveTo(px, py) else lineTo(px, py)
                            }
                            close()
                        }, brand)
                    }
                }
                VodPlatform.DISNEY -> drawPath(Path().apply { moveTo(16f, 15f); cubicTo(43f, -2f, 104f, -1f, 122f, 17f) }, brand, style = Stroke(2f))
                VodPlatform.PRIME -> {
                    drawPath(Path().apply { moveTo(35f, 37f); cubicTo(61f, 48f, 92f, 44f, 109f, 35f) }, brand, style = Stroke(2.7f))
                    drawPath(Path().apply { moveTo(101f, 34f); lineTo(111f, 33f); lineTo(108f, 42f) }, brand, style = Stroke(2.5f))
                }
                VodPlatform.APPLE -> {
                    drawPath(Path().apply {
                        moveTo(34f, 17f); cubicTo(17f, 5f, 10f, 30f, 24f, 42f)
                        cubicTo(28f, 46f, 31f, 40f, 35f, 42f); cubicTo(41f, 46f, 47f, 38f, 49f, 33f)
                        cubicTo(40f, 29f, 41f, 21f, 48f, 18f); cubicTo(43f, 12f, 38f, 15f, 34f, 17f); close()
                        moveTo(33f, 13f); cubicTo(33f, 5f, 39f, 2f, 43f, 2f); cubicTo(43f, 9f, 39f, 13f, 33f, 13f); close()
                    }, ink)
                }
                VodPlatform.SKY -> listOf(0xFFFCCC12, 0xFFF7931E, 0xFFEF3340, 0xFF9B51E0, 0xFF2196F3, 0xFF20B76A).forEachIndexed { i, c ->
                    drawCircle(Color(c), 2f, Offset(76f + i * 7f, 9f))
                }
                VodPlatform.HULU -> Unit
            }
        }
    }
}

/** Stable logo plate: brand colours stay legible independently of the surrounding app theme. */
@Composable
fun PlatformLogoPlate(platform: VodPlatform, modifier: Modifier = Modifier, focused: Boolean = false) {
    val colors = LocalTheme.current.colors
    val brand = Color(platform.accent)
    val base = Color(0xFF12151C)
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.clip(shape)
        .background(Brush.linearGradient(listOf(brand.copy(alpha = if (focused) .22f else .12f).compositeOver(base), base)))
        .border(if (focused) 1.5.dp else 1.dp,
            if (focused) colors.focusBorder else brand.copy(alpha = .38f), shape)
        .padding(12.dp), contentAlignment = Alignment.Center) {
        PlatformLogo(platform, Modifier.size(136.dp, 48.dp), darkBackground = true)
    }
}

/** Non-interactive header; no extra D-pad target or change to platform navigation. */
@Composable
fun PlatformHeader(platform: VodPlatform, subtitle: String? = null) {
    val colors = LocalTheme.current.colors
    val brand = Color(platform.accent)
    Row(Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(12.dp))
        .background(Brush.horizontalGradient(listOf(brand.copy(alpha = .13f).compositeOver(colors.vodBg), colors.vodBg)))
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        PlatformLogoPlate(platform, Modifier.size(136.dp, 56.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(platform.label, color = colors.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, color = colors.muted, fontSize = 15.sp)
        }
    }
}
