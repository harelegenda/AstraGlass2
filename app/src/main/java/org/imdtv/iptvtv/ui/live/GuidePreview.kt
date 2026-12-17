package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.theme.opaque
import org.imdtv.iptvtv.ui.safeMarquee
import org.imdtv.iptvtv.ui.marqueeSupported
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import androidx.compose.ui.graphics.drawscope.clipPath
import org.imdtv.iptvtv.ui.theme.LocalGlassBackdrop
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.ThemeColors

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.settings.HeaderSize
import org.imdtv.iptvtv.ui.ChannelLogo
import kotlinx.coroutines.flow.first
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.ui.clockTime
import org.imdtv.iptvtv.ui.duration
import org.imdtv.iptvtv.ui.hasCatchUp

/** Draws the guide background as it appears at [origin] of a [screen]-sized backdrop, into a bitmap of [size]. */
internal fun backgroundBitmap(colors: ThemeColors, density: androidx.compose.ui.unit.Density, size: Size, origin: Offset, screenSize: Size): ImageBitmap {
    val screen = if (screenSize.width > 0f && screenSize.height > 0f) screenSize else size // not measured yet on the first frame
    val img = ImageBitmap(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
    CanvasDrawScope().draw(density, androidx.compose.ui.unit.LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(img), size) {
        translate(-origin.x, -origin.y) {
            drawRect(Brush.linearGradient(colors.bg, end = Offset(screen.width, screen.height)), size = screen)
            if (!colors.autumn) {
                drawRect(Brush.radialGradient(listOf(Color(0x5978A0FF), Color.Transparent), center = Offset(screen.width * .85f, screen.height * .1f), radius = screen.width * .68f), size = screen)
            }
        }
    }
    return img
}

/** FADE blends the picture into the background (Glass); NONE is a plain box (Plus); RIM a glass edge (Liquid Glass). */
enum class PreviewEdge { FADE, NONE, RIM }

@Composable
fun Preview(vm: LiveViewModel, visible: Boolean, screen: Size, modifier: Modifier, edge: PreviewEdge = PreviewEdge.FADE) {
    val sharedVideo = LocalSharedVideoLayout.current
    val sleepTimerStopped by vm.sleepTimerStopped.collectAsState()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val colors = LocalTheme.current.colors
    Box(modifier.then(if (edge == PreviewEdge.FADE) Modifier.size(640.dp, 360.dp) else Modifier.size(530.dp, 300.dp))
        .onGloballyPositioned {
            origin = it.positionInRoot()
            sharedVideo?.previewBounds = Rect(origin, Size(it.size.width.toFloat(), it.size.height.toFloat()))
        }.then(if (sharedVideo != null && visible && !sleepTimerStopped) Modifier.drawWithCache {
            // Reveal the common SurfaceView through the guide's offscreen UI layer.
            onDrawBehind { drawRect(Color.Transparent, blendMode = BlendMode.Clear) }
        } else Modifier)) {
        // SurfaceView (PlayerView default): video goes to a hardware overlay, so playing it doesn't redraw the UI.
        if (sharedVideo == null && visible && !sleepTimerStopped) {
            AndroidView(
                factory = { ctx -> PlayerView(ctx).apply {
                    useController = false
                    setKeepContentOnPlayerReset(true)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT // the video surface isn't clipped to the box: zoom would spill a 4:3 picture outside it
                    // stop() closes this shutter even with frame hold, including before a PIN dialog.
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    vm.player.attach(this)
                } },
                onRelease = { vm.player.detach(it) },
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Fade the picture into the background (mockup: left and bottom edges) by drawing the matching patch of
        // background over it with a transparency gradient. Static, so it's rasterised once.
        // RIM: the video surface can't be clipped, so the backdrop is painted over the four corners outside the
        // rounded frame (one cached bitmap), then the glass edge. Celestial Glass (no backdrop) paints its gradient there.
        val backdrop = LocalGlassBackdrop.current
        if (edge == PreviewEdge.RIM) Box(Modifier.fillMaxSize().drawWithCache {
            val bg = if (backdrop == null) backgroundBitmap(colors, this, size, origin, screen) else null
            val r = 16.dp.toPx()
            val frame = androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, r, r)) }
            val corners = ImageBitmap(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(corners), size) {
                clipPath(frame, androidx.compose.ui.graphics.ClipOp.Difference) {
                    if (bg != null) drawImage(bg) else translate(-origin.x, -origin.y) { drawImage(backdrop!!.sharp) }
                }
            }
            onDrawBehind { drawImage(corners) }
        }.border(1.dp, Brush.linearGradient(listOf(Color(0xB3FFFFFF), Color(0x26FFFFFF))), RoundedCornerShape(16.dp)))
        if (edge == PreviewEdge.FADE) Box(Modifier.fillMaxSize().drawWithCache {
            val bg = backgroundBitmap(colors, this, size, origin, screen)
            val fadeScale = if (colors.autumn) .5f else 1f
            val masks = listOf(
                Brush.horizontalGradient(
                    0f to Color.Black, .15f to Color.Black.copy(alpha = .9f * fadeScale),
                    .35f to Color.Black.copy(alpha = .35f * fadeScale), .55f to Color.Transparent,
                ),
                // At 120% preview height, 85% is fully opaque before the grid in every header size.
                Brush.verticalGradient(
                    .68f to Color.Transparent, .72f to Color.Black.copy(alpha = .15f * fadeScale),
                    .765f to Color.Black.copy(alpha = .5f * fadeScale), .81f to Color.Black.copy(alpha = .85f * fadeScale),
                    .85f to Color.Black,
                ),
            )
            val overlay = ImageBitmap(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(overlay), size) {
                val canvas = drawContext.canvas
                val paint = Paint()
                for (mask in masks) {
                    // Mask each background copy independently, then SrcOver their union into one cached bitmap.
                    // Multiplying both masks on one layer would expose the left edge above the bottom fade.
                    canvas.saveLayer(Rect(Offset.Zero, size), paint)
                    drawImage(bg)
                    drawRect(mask, blendMode = BlendMode.DstIn)
                    canvas.restore()
                }
            }
            onDrawBehind { drawImage(overlay) }
        })
    }
}

/** A header title too long for its space scrolls, at most [MARQUEE_TIMES] times (#61), so the screen doesn't keep redrawing.
 *  Keyed on the text: each new title gets its own scrolls. */
@Composable
private fun HeaderTitle(text: String, fontSize: androidx.compose.ui.unit.TextUnit, modifier: Modifier, fontWeight: FontWeight? = null) = androidx.compose.runtime.key(text) {
    Text(text, fontSize = fontSize, fontWeight = fontWeight, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, maxLines = 1,
        overflow = if (marqueeSupported) androidx.compose.ui.text.style.TextOverflow.Clip else androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = modifier.safeMarquee(MARQUEE_TIMES))
}

@Composable
fun Hero(ch: ChannelEntity?, name: String, progs: List<GuideProgramme>, now: Long, logoSource: List<LogoKind>, badges: List<String>, modifier: Modifier,
         size: HeaderSize = HeaderSize.LARGE, /** The highlighted programme's time (a later one after Right). */ at: Long = now,
         /** Celestial Glass: title, meta line and description stacked across the hero's width (Sky Glass style). */ sky: Boolean = false,
         /** The channel name beside a logo that stands alone (#20); small headers already have the title there. */ showName: Boolean = false) {
    if (ch == null) return
    val colors = LocalTheme.current.colors
    val cur = progs.firstOrNull { it.start <= at && at < it.stop }
    val later = cur != null && cur.start > now
    val aired = cur != null && cur.stop <= now // catch-up: a past programme highlighted
    val replayAvailable = cur?.let {
        aired && ch.hasCatchUp && it.start > 0 && it.start >= now - (ch.archiveDays ?: 0) * 86_400_000L
    } == true
    // Medium/Small: the description sits to the right of the title instead of under it, where it wouldn't fit.
    val beside = size != HeaderSize.LARGE && !sky
    // The header's title follows Header size (Large header = large title); Title size scales the rows.
    val ts = org.imdtv.iptvtv.data.settings.TitleSize.valueOf(size.name).scale
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(24.dp)) { Column(if (beside) Modifier.width(300.dp) else Modifier) {
        // Sky, Small: a smaller logo so logo row, meta line and one description line fit the small header.
        val logo = @Composable {
            Box(if (sky && size == HeaderSize.SMALL) Modifier.size(50.dp, 36.dp) else Modifier.size(60.dp, 43.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
                ChannelLogo(ch, logoSource, Modifier.fillMaxSize().padding(4.dp))
            }
        }
        // Small header: logo beside a smaller title, so the hero fits in ~75dp.
        // Sky, Medium: the same, so the description fits under the meta line.
        if (size == HeaderSize.SMALL || sky && size == HeaderSize.MEDIUM) Row(verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = if (sky && size == HeaderSize.SMALL) 2.dp else 5.dp)) {
            logo()
            HeaderTitle(cur?.title ?: name, fontSize = 31.sp * ts, modifier = Modifier.padding(start = 12.dp))
        } else {
            if (showName) Row(verticalAlignment = Alignment.CenterVertically) {
                logo()
                HeaderTitle(name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
            } else logo()
            HeaderTitle(cur?.title ?: name, fontSize = 31.sp * ts, modifier = Modifier.padding(top = 9.dp, bottom = 5.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (cur != null) {
                Text(duration(cur.stop - cur.start).let { dur ->
                    val at = clockTime(cur.start)
                    if (later) stringResource(R.string.live_hero_starts_at, dur, at) else if (aired) stringResource(R.string.live_hero_aired_at, dur, at) else stringResource(R.string.live_hero_started_at, dur, at)
                } +
                    (if (aired && org.imdtv.iptvtv.ui.dayDate(cur.start) != org.imdtv.iptvtv.ui.dayDate(now)) " · ${org.imdtv.iptvtv.ui.dayDate(cur.start)}" else "") + if (badges.isNotEmpty()) " ·" else "",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White)
            } else {
                // One line: a long name must not wrap "No guide information" down over the timeline.
                Text(name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Text(stringResource(R.string.live_no_guide_info), fontSize = 13.sp, color = LocalTheme.current.colors.muted, maxLines = 1, softWrap = false)
            }
            badges.forEach { b ->
                Text(b, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White,
                    modifier = Modifier.border(1.dp, if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.outline else Color(0xB3FFFFFF), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
            }
            if (replayAvailable) {
                Text(stringResource(R.string.live_catchup_play_hint), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = colors.onFocus,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(colors.accent).padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        if (size == HeaderSize.LARGE || sky) cur?.desc?.let {
            Text(it, fontSize = 14.sp, lineHeight = 19.sp, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.muted else Color(0xFFEAF0FF),
                maxLines = if (!sky) 3 else if (size == HeaderSize.SMALL) 1 else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = if (sky && size != HeaderSize.LARGE) 2.dp else 7.dp))
        }
        if (cur != null && !later && !aired && size != HeaderSize.SMALL) {
            val f = ((now - cur.start).toFloat() / (cur.stop - cur.start)).coerceIn(0f, 1f)
            Box(Modifier.padding(top = 9.dp).size(210.dp, 2.5.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x24FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(if (LocalTheme.current.colors.opaque) LocalTheme.current.colors.accent else Color.White))
            }
        }
    }
        if (beside) cur?.desc?.let {
            Text(it, fontSize = 14.sp, lineHeight = 19.sp, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.muted else Color(0xFFEAF0FF), maxLines = if (size == HeaderSize.SMALL) 3 else 6,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(top = 4.dp))
        }
    }
}
