package org.imdtv.iptvtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.ui.live.LiveViewModel
import org.imdtv.iptvtv.ui.theme.LocalTheme

@Composable
fun MultiWatchScreen(
    channels: List<ChannelEntity>,
    live: LiveViewModel,
    pip: Boolean,
    onPip: (Boolean) -> Unit,
    onMain: (ChannelEntity) -> Unit,
    onFull: (ChannelEntity) -> Unit,
    onRemove: (ChannelEntity) -> Unit,
    onAdd: () -> Unit,
) {
    val strip by live.strip.collectAsState()
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val onScreen = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    var focusedId by remember { mutableStateOf<Long?>(null) }
    var menuFor by remember { mutableStateOf<ChannelEntity?>(null) }
    var hint by remember { mutableStateOf(true) }
    val first = remember { FocusRequester() }
    val colors = LocalTheme.current.colors

    Box(Modifier.fillMaxSize().background(colors.panel)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val of = remember {
                HashMap<Long, FocusRequester>().let { all ->
                    { ch: ChannelEntity? -> ch?.let { all.getOrPut(it.id) { FocusRequester() } } ?: FocusRequester.Default }
                }
            }
            channels.forEachIndexed { i, ch ->
                key(ch.id) {
                    val rect = multiRect(i, channels.size, pip, maxWidth.value, maxHeight.value)
                    Tile(
                        ch = ch,
                        name = ch.displayName(strip),
                        live = live,
                        onScreen = onScreen,
                        sound = focusedId == ch.id,
                        modifier = Modifier.offset(rect.x.dp, rect.y.dp)
                            .size(rect.w.dp, rect.h.dp)
                            .focusRequester(of(ch))
                            .then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                            .then(if (pip) cornerKeys(i, channels, of) else Modifier),
                        onFocused = { focusedId = ch.id },
                        over = pip && i > 0,
                        bare = pip && i == 0,
                    ) { menuFor = ch }
                }
            }
        }
        LaunchedEffect(channels.size) {
            hint = true
            kotlinx.coroutines.delay(6_000)
            hint = false
        }
        if (hint && channels.size < MULTI_MAX) {
            Text(
                stringResource(R.string.multi_hint),
                fontSize = 11.sp,
                color = colors.text,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                    .clip(RoundedCornerShape(10.dp)).background(colors.cell.copy(alpha = .96f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }

    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        first.requestFocus()
    }
    menuFor?.let { ch ->
        ContextMenu(
            ch.displayName(strip),
            listOf(stringResource(R.string.sports_watch_full) to { menuFor = null; onFull(ch) }) +
                (if (pip && ch.id != channels.firstOrNull()?.id) {
                    listOf(stringResource(R.string.multi_make_main) to { menuFor = null; onMain(ch) })
                } else emptyList()) + listOf(
                    stringResource(if (pip) R.string.multi_layout_grid else R.string.multi_layout_pip) to {
                        menuFor = null
                        onPip(!pip)
                    },
                    stringResource(R.string.multi_remove) to { menuFor = null; onRemove(ch) },
                ) + (if (channels.size < MULTI_MAX) {
                    listOf(stringResource(R.string.multi_add_channel) to { menuFor = null; onAdd() })
                } else emptyList()),
        ) { menuFor = null }
    }
}

private fun cornerKeys(i: Int, channels: List<ChannelEntity>, of: (ChannelEntity?) -> FocusRequester): Modifier =
    Modifier.focusProperties {
        if (i == 0) {
            right = of(channels.getOrNull(1))
            down = of(channels.getOrNull(1))
        } else {
            left = of(channels.firstOrNull())
            up = of(channels.getOrNull(i + 1))
            down = of(channels.getOrNull(i - 1))
        }
    }

internal class MultiRect(val x: Float, val y: Float, val w: Float, val h: Float)

internal fun multiRect(i: Int, n: Int, pip: Boolean, w: Float, h: Float): MultiRect {
    val gap = 8f
    if (pip) return if (i == 0) MultiRect(0f, 0f, w, h) else {
        val tileWidth = w / 4
        val tileHeight = tileWidth * 9 / 16
        MultiRect(w - tileWidth - 24, h - 24 - tileHeight * i - gap * (i - 1), tileWidth, tileHeight)
    }
    val cols = if (n == 1) 1 else 2
    val rows = if (n <= 2) 1 else 2
    val tileWidth = (w - gap * (cols + 1)) / cols
    val tileHeight = (h - gap * (rows + 1)) / rows
    return MultiRect(gap + i % cols * (tileWidth + gap), gap + i / cols * (tileHeight + gap), tileWidth, tileHeight)
}

@Composable
private fun Tile(
    ch: ChannelEntity,
    name: String,
    live: LiveViewModel,
    onScreen: Boolean,
    sound: Boolean,
    modifier: Modifier,
    onFocused: () -> Unit,
    over: Boolean,
    bare: Boolean,
    onClick: () -> Unit,
) {
    val player = remember { live.tilePlayer() }
    val colors = LocalTheme.current.colors
    DisposableEffect(player) { onDispose { player.release() } }
    var problem by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(onScreen) {
        if (!onScreen) return@LaunchedEffect player.stop()
        problem = null
        if (!live.playInTile(player, ch)) problem = context.getString(R.string.multi_locked)
    }
    LaunchedEffect(player) {
        player.errors.collect {
            problem = org.imdtv.iptvtv.player.playErrorText(context, it)
        }
    }
    LaunchedEffect(sound) { player.setVolume(if (sound) 1f else 0f) }
    val buffering by player.buffering.collectAsState()

    FocusBox(onClick, modifier, onFocused) { focused ->
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(if (bare) 0.dp else 10.dp))
                .background(colors.cell),
        ) {
            key(over) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).also {
                            if (over) (it.videoSurfaceView as? android.view.SurfaceView)?.setZOrderMediaOverlay(true)
                            it.useController = false
                            it.isFocusable = false
                            it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            player.attach(it)
                        }
                    },
                    onRelease = { player.detach(it) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (buffering && problem == null) Spinner(Modifier.align(Alignment.Center), 28.dp, colors.accent)
            problem?.let {
                Text(
                    it,
                    fontSize = 12.sp,
                    color = colors.muted,
                    modifier = Modifier.align(Alignment.Center).padding(12.dp)
                        .clip(RoundedCornerShape(8.dp)).background(colors.panel.copy(alpha = .92f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            if (!bare) {
                Text(
                    (if (sound) "🔊 " else "") + name,
                    fontSize = 12.sp,
                    color = if (sound) colors.onFocus else colors.text,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background((if (sound) colors.focus else colors.panel).copy(alpha = .96f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            if (focused && !bare) {
                Box(
                    Modifier.fillMaxSize()
                        .border(3.dp, colors.focusBorder, RoundedCornerShape(10.dp)),
                )
            }
        }
    }
}
