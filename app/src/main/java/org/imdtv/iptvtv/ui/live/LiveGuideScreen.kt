package org.imdtv.iptvtv.ui.live

import org.imdtv.iptvtv.ui.topNavContent
import org.imdtv.iptvtv.ui.topNavBoundary
import org.imdtv.iptvtv.ui.LocalTopNavState
import org.imdtv.iptvtv.ui.TopNavSlot
import org.imdtv.iptvtv.ui.theme.opaque
import org.imdtv.iptvtv.ui.onTouchTap
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R

import org.imdtv.iptvtv.ui.theme.glass
import org.imdtv.iptvtv.ui.theme.LocalGlassBackdrop
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import org.imdtv.iptvtv.ui.theme.LocalTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.drawWithCache
import androidx.tv.material3.Text
import org.imdtv.iptvtv.ui.Spinner
import org.imdtv.iptvtv.data.catalogue.displayName
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.settings.HeaderSize
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.tv.material3.ProvideTextStyle
import androidx.compose.ui.platform.LocalDensity

@Composable
fun LiveGuideScreen(vm: LiveViewModel, nav: @Composable () -> Unit, onFullScreen: (ChannelEntity) -> Unit, menuFocus: androidx.compose.ui.focus.FocusRequester, onSearchWatch: (ChannelEntity) -> Unit) {
    val navInset = org.imdtv.iptvtv.ui.topNavInset()
    val state = rememberGuideState(vm)
    val sleepTimerStopped by vm.sleepTimerStopped.collectAsState()
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var searching by remember { mutableStateOf(false) }
    val returnToGuide = {
        state.heldFocus = null
        state.refocus()
    }
    androidx.compose.runtime.LaunchedEffect(vm.openRail) { if (vm.openRail) { vm.openRail = false; state.railOpen = true } }
    val rail by vm.rail.collectAsState()
    val entry by vm.entry.collectAsState()
    val updating by vm.guideUpdating.collectAsState()
    val settings = vm.settings.collectAsState().value
    // Header size: everything below the nav moves up by [shift]; the grid gains rows of about the same height.
    val shift = org.imdtv.iptvtv.data.settings.headerShiftDp(settings.headerSize).dp

    var screen by remember { mutableStateOf(Size.Zero) }
    val colors = LocalTheme.current.colors // read here so a theme change re-rasterises the cached background
    val backdrop = LocalGlassBackdrop.current // Liquid Glass: same layout, glass panels over its backdrop
    val inset = if (backdrop != null) 12.dp else 0.dp
    // Liquid's fixed hero panel ends at 312dp - shift (plus its 6dp shadow): the "◀ category" line sits below that.
    val gridTop = -navInset + (if (backdrop != null) 334.dp else 306.dp) - shift
    val rows = settings.guideRows // already counts the header size (AppSettings.withHeader)
    // Liquid's framed preview, also Glass's when Preview fade is off: 16:9, as tall as the hero panel.
    val boxed = backdrop != null || !settings.previewFade
    val boxH = 232.dp - shift
    val fadeH = (300.dp - shift) * 1.2f
    val fadeW = fadeH * 16 / 9
    Box(Modifier.fillMaxSize().onSizeChanged { screen = Size(it.width.toFloat(), it.height.toFloat()) }.drawWithCache {
        // The Chromecast GPU is the bottleneck: rasterise the full-screen gradients once, then just blit them.
        val img = backdrop?.sharp ?: backgroundBitmap(colors, this, size, Offset.Zero, size)
        onDrawBehind { drawImage(img) }
    }) {
        Preview(vm, visible = state.previewing && !sleepTimerStopped, screen = screen,
            edge = if (boxed) PreviewEdge.RIM else PreviewEdge.FADE, // rounded like the rest of the glass themes
            // Boxed: a smaller framed preview clear of the description panel; top and height match the hero panel,
            // so the nav pill never overlaps it. Fade: full corner preview, shrunk with the header.
            modifier = Modifier.align(Alignment.TopEnd).then(
                if (boxed) Modifier.padding(top = 80.dp - navInset, end = 30.dp).size(boxH * 16 / 9, boxH)
                else Modifier.size(fadeW, fadeH)))
        Box(Modifier.padding(start = 24.dp, top = 22.dp)) { nav() }
        // Medium/Small: the hero runs up to the preview, so the description fits beside the title.
        val previewW = if (boxed) boxH * 16 / 9 + 30.dp else fadeW
        // Celestial Glass with the faded preview: Sky Glass style, text across ~60% of the screen over the faded video.
        val sky = backdrop == null && !boxed
        GuideHero(vm, Modifier.padding(start = 24.dp, top = 80.dp - navInset)
            .then(if (sky) Modifier.width(575.dp) else if (settings.headerSize == HeaderSize.LARGE) Modifier.width(450.dp) else Modifier.padding(end = previewW + 24.dp).fillMaxWidth())
            // Keep the hero's layout, but leave the video unobstructed in every theme.
            .then(if (backdrop != null) Modifier.height(232.dp - shift) else Modifier)
            .padding(inset), settings.headerSize, sky)

        if (rail?.isEmpty() == true) {
            Text(stringResource(R.string.live_all_hidden), fontSize = 16.sp,
                color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, modifier = Modifier.padding(start = 24.dp, top = 380.dp))
        }
        // Touch: a tap on the "◀ category" line opens the rail (a remote presses Left).
        Row(Modifier.padding(start = 24.dp, top = gridTop - 24.dp).fillMaxWidth().padding(end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "◀ ${entry?.titleText().orEmpty()}", fontSize = 11.sp, color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White, maxLines = 1,
                modifier = Modifier.onTouchTap { state.railOpen = true }.clip(RoundedCornerShape(10.dp)).background(colors.cellDim).padding(horizontal = 7.dp, vertical = 2.dp),
            )
            Text(stringResource(R.string.live_press_left), fontSize = 11.sp, color = colors.muted, modifier = Modifier.onTouchTap { state.railOpen = true })
            if (updating) {
                Spacer(Modifier.width(16.dp)); Spinner(size = 11.dp, color = colors.muted)
                Text(stringResource(R.string.live_updating_guide), fontSize = 11.sp, color = colors.muted)
            }
        }

        // Glass and Liquid: the grid runs off the right edge and stops 12dp above the bottom, so the last row's border shows; GuideGrid splits it into 5–9 whole rows.
        val grid = (if (backdrop != null) LIQUID_GRID else GLASS_GRID).copy(
            gap = if (rows > 5) 2.dp else 4.dp,
            focusedProgramme = if (colors.contrastAware) colors.focus else if (backdrop != null) LIQUID_GRID.focusedProgramme else GLASS_GRID.focusedProgramme,
            focusedProgrammeText = if (colors.contrastAware) colors.onFocus else GLASS_GRID.focusedProgrammeText)
        GuideGrid(vm, state, grid, onFullScreen, onLeftAtStart = { state.railOpen = true }, rows = rows,
            onSearch = { state.heldFocus = searchFocus; searching = true }, searchFocus = searchFocus,
            onUpAtTop = { state.heldFocus = searchFocus; searchFocus.requestFocus() },
            modifier = Modifier.topNavContent().backOpensRail(vm, state).padding(start = 24.dp, top = gridTop, bottom = 12.dp).fillMaxSize().glass(blur = false).padding(inset)) // no backdrop patch on the grid: the performance gate (ledger)
        if (state.railOpen) CategoryRail(vm, state, menuFocus)
        GuideMenus(vm, state)
        if (searching) GuideSearchDialog(vm, onDismiss = {
            searching = false
            returnToGuide()
        }, onPick = { hit ->
            val now = System.currentTimeMillis()
            when {
                hit.p.stop <= now -> vm.refreshGuideSearch()
                hit.p.start > now -> {
                    searching = false
                    state.heldFocus = null
                    state.menu = GuideMenu.Programme(hit.ch, hit.p)
                }
                else -> {
                    searching = false
                    state.heldFocus = null
                    onSearchWatch(hit.ch)
                }
            }
        })
    }
}

/** The hero reads focus, guide and stream format itself, so a key press recomposes only it and the rows, not the screen. */
@Composable
private fun GuideHero(vm: LiveViewModel, modifier: Modifier, size: HeaderSize, sky: Boolean) {
    val channels by vm.channels.collectAsState()
    val programmes by vm.programmes.collectAsState()
    val now by vm.now.collectAsState()
    val focused by vm.focused.collectAsState()
    val strip by vm.strip.collectAsState()
    val logoSource by vm.logoSource.collectAsState()
    val previewingId by vm.previewingId.collectAsState()
    val formats by vm.player.formats.collectAsState()
    val cursor by vm.cursor.collectAsState()
    val hero = channels.find { it.id == focused?.id } ?: focused // the list has the renamed copy
    val density = LocalDensity.current
    val textShadow = remember(density) {
        with(density) {
            Shadow(color = Color.Black.copy(alpha = .85f), offset = Offset(0f, 1.dp.toPx()), blurRadius = 3.dp.toPx())
        }
    }
    // Only the programme info inherits this shadow; the grid and navigation keep their own styles.
    ProvideTextStyle(TextStyle(shadow = textShadow)) {
        Hero(hero, hero?.displayName(strip).orEmpty(), programmes[focused?.id].orEmpty(), now, logoSource, heroBadges(focused?.id, previewingId, formats), modifier, size,
            at = Timeline.cursorAt(cursor, now, vm.inPast.collectAsState().value), sky = sky,
            showName = vm.settings.collectAsState().value.wideGuideNames)
    }
}
