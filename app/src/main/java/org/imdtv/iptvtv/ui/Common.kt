package org.imdtv.iptvtv.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import org.imdtv.iptvtv.ui.theme.opaque
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.withTimeoutOrNull
import org.imdtv.iptvtv.ui.theme.LocalTheme

import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Icon
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun keepOrFirst(current: org.imdtv.iptvtv.data.db.CategoryEntity?, list: List<org.imdtv.iptvtv.data.db.CategoryEntity>, preferId: Long? = null) =
    list.firstOrNull { it.id == current?.id } ?: list.firstOrNull { it.id == preferId } ?: list.firstOrNull()

enum class Tab(val label: String, @androidx.annotation.DrawableRes val icon: Int, @androidx.annotation.StringRes val labelRes: Int) {
    HOME("Home", R.drawable.ic_tab_home, R.string.home_tab), SEARCH("Search", R.drawable.ic_tab_search, R.string.live_tab_search), LIVE("Live", R.drawable.ic_tab_live, R.string.live_tab_live), MOVIES("Movies", R.drawable.ic_tab_movies, R.string.live_tab_movies),
    SERIES("Series", R.drawable.ic_tab_series, R.string.live_tab_series), RECORDINGS("Recordings", R.drawable.ic_tab_recordings, R.string.live_tab_recordings),
    SPORTS("SportsHub", R.drawable.ic_tab_sports, R.string.live_tab_sports), SETTINGS("Settings", R.drawable.ic_tab_settings, R.string.live_tab_settings),
}

/** The main menu's entries: Recordings only while recording is switched on, SportsHub unless hidden in its settings. */
fun visibleTabs(recordingOn: Boolean, sportsOn: Boolean = false): List<Tab> =
    listOf(Tab.HOME, Tab.LIVE, Tab.SPORTS, Tab.MOVIES, Tab.SERIES, Tab.RECORDINGS, Tab.SEARCH, Tab.SETTINGS)
        .filter { (it != Tab.RECORDINGS || recordingOn) && (it != Tab.SPORTS || sportsOn) }

/** One coordinator per tab host. Dialogs are deliberately outside its content group. */
class TopNavState {
    var expanded by mutableStateOf(true)
    var focused by mutableStateOf(false)
    var placed by mutableStateOf(false)
    var request by mutableStateOf(1)
    var completed by mutableStateOf(0)
    val selectedFocus = FocusRequester()
    fun revealAndFocusTopNav() { expanded = true; request++ }
    fun enteredContent() { if (!focused && request == completed && PromptVisibility.modalCount == 0) expanded = false }
}
val LocalTopNavState = androidx.compose.runtime.staticCompositionLocalOf<TopNavState?> { null }
fun Modifier.topNavContent(): Modifier = composed {
    val state = LocalTopNavState.current
    this.onFocusChanged { if (it.hasFocus) state?.enteredContent() }
}
fun Modifier.topNavBoundary(): Modifier = composed {
    val state = LocalTopNavState.current
    this.onPreviewKeyEvent {
        if (state != null && it.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN &&
            it.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) {
            state.revealAndFocusTopNav(); true
        } else false
    }
}
@Composable
fun topNavInset(): androidx.compose.ui.unit.Dp {
    val state = LocalTopNavState.current
    val inset by androidx.compose.animation.core.animateDpAsState(
        if (state?.expanded == false) 34.dp else 0.dp,
        androidx.compose.animation.core.tween(180), label = "navInset")
    return inset
}
@Composable
fun TopNavSlot(collapseSpace: Boolean = false, content: @Composable () -> Unit) {
    val expanded = !collapseSpace || LocalTopNavState.current?.expanded != false
    androidx.compose.ui.layout.Layout(content = content) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val width = placeables.maxOfOrNull { it.width } ?: constraints.minWidth
        val height = if (expanded) placeables.maxOfOrNull { it.height } ?: 0 else 0
        layout(width, height) { placeables.forEach { it.placeRelative(0, 0) } }
    }
}

/** A D-pad focusable, OK-clickable box that tells its content whether it has focus. */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    showFocusBorder: Boolean = true,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    // Touch (#29): a tap doesn't move focus, so take it first, as OK would find it (a no-op on a TV, where OK comes from focus).
    // In touch mode Compose 1.7's clickable can't take focus at all, so a tap that left focus elsewhere still runs onFocused:
    // focus-driven lists (Settings sections) follow the tap.
    val self = remember { FocusRequester() }
    Box(
        modifier
            .then(if (focused && showFocusBorder && LocalTheme.current.colors.opaque) Modifier.border(2.dp, LocalTheme.current.colors.focusBorder, RoundedCornerShape(10.dp)) else Modifier)
            .focusRequester(self)
            .onFocusChanged { if (it.isFocused != focused) { focused = it.isFocused; if (focused) onFocused() } }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = { runCatching { self.requestFocus() }; if (!focused) onFocused(); onClick() }),
    ) { content(focused) }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TopNav(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier, selectedFocus: FocusRequester? = null, showClock: Boolean = true,
           showDate: Boolean = false, pingMs: Int? = null, tabs: List<Tab> = visibleTabs(false), onOpenApps: (() -> Unit)? = null,
           appsFocus: FocusRequester? = null, onDown: (() -> Unit)? = null) {
    val colors = LocalTheme.current.colors
    val state = LocalTopNavState.current
    val slide = androidx.compose.animation.core.animateFloatAsState(
        if (state?.expanded != false) 1f else 0f,
        androidx.compose.animation.core.tween(if (state?.expanded != false) 0 else 180), label = "navSlide")
    androidx.compose.runtime.DisposableEffect(state) { onDispose { state?.placed = false } }
    androidx.compose.runtime.LaunchedEffect(state, state?.request, state?.placed, selected, PromptVisibility.modalCount) {
        if (state == null || !state.placed || state.request == state.completed) return@LaunchedEffect
        val ticket = state.request
        // Effects run after composition applies focus properties; placement is confirmed above.
        repeat(12) {
            if (PromptVisibility.modalCount == 0 && runCatching { selectedFocus?.requestFocus() == true }.getOrDefault(false)) {
                state.completed = ticket
                return@LaunchedEffect
            }
            androidx.compose.runtime.withFrameNanos { }
        }
        // Leave unsuccessful requests pending; a new placement/reveal can retry them.
    }
    val textShadow = Shadow(Color.Black.copy(alpha = 0.65f), Offset(0f, 1.5f), blurRadius = 4f)
    // Entering the menu from below lands on the current tab, not the nearest one.
    Row(
        modifier.onGloballyPositioned { state?.placed = it.isAttached }
        .graphicsLayer { translationY = -(1f - slide.value) * (size.height + 80.dp.toPx()); alpha = slide.value }
        .onFocusChanged {
            state?.focused = it.hasFocus
            if (it.hasFocus) state?.expanded = true
        }.onPreviewKeyEvent { event ->
            if (onDown != null && event.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN &&
                event.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                onDown(); true
            } else false
        }.focusProperties { enter = { selectedFocus ?: FocusRequester.Default } }.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { t ->
            val compact = t == Tab.SEARCH || t == Tab.SETTINGS
            val label = stringResource(t.labelRes)
            FocusBox(onClick = { onSelect(t) }, modifier = (if (t == selected && selectedFocus != null) Modifier.focusRequester(selectedFocus) else Modifier)
                .then(if (compact) Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 34.dp).semantics { contentDescription = label } else Modifier)) { f ->
                val active = (LocalTheme.current.colors.opaque || LocalTheme.current.colors.contrastAware) && t == selected
                val fg = when { LocalTheme.current.colors.contrastAware && (f || active) -> LocalTheme.current.colors.onFocus; LocalTheme.current.colors.contrastAware && t == selected -> LocalTheme.current.colors.text; f || active -> Color.Black; t == selected -> Color.White; !colors.contrastAware -> Color.White.copy(alpha = 0.92f); else -> colors.muted }
                Row(
                    Modifier.then(if (compact) Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 34.dp) else Modifier.defaultMinSize(minHeight = 34.dp)).then(if (compact && f) Modifier.border(2.dp, colors.focusBorder, RoundedCornerShape(15.dp)) else Modifier).clip(RoundedCornerShape(15.dp))
                        .background(when { LocalTheme.current.colors.contrastAware && (f || active) -> LocalTheme.current.colors.focus; f || active -> Color.White; t == selected -> Color(0x1FFFFFFF); else -> Color.Transparent })
                        .padding(horizontal = 13.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(painterResource(t.icon), contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                    if (!compact) Text("  " + stringResource(t.labelRes), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = fg,
                        style = TextStyle(shadow = if (!colors.contrastAware && !f && !active) textShadow else null))
                }
            }
            if (t == Tab.SERIES && onOpenApps != null) {
                FocusBox(onClick = onOpenApps, modifier = if (appsFocus != null) Modifier.focusRequester(appsFocus) else Modifier) { focused ->
                    val colors = LocalTheme.current.colors
                    val fg = if (focused) colors.onFocus else colors.text
                    Row(Modifier.defaultMinSize(minHeight = 34.dp).clip(RoundedCornerShape(15.dp))
                        .background(if (focused) colors.focus else Color.Transparent)
                        .padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Apps, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                        Text(stringResource(R.string.apps_nav_button), color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        if (showClock || showDate) NavClock(showClock, showDate)
        pingMs?.let { Text(pingLabel(it), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = LocalTheme.current.colors.muted, modifier = Modifier.padding(start = 14.dp)) }
    }
}

/** Its own composable, so the minute tick recomposes only this Text, not the nav. */
@Composable
private fun NavClock(showClock: Boolean, showDate: Boolean) {
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(60_000 - System.currentTimeMillis() % 60_000); value = System.currentTimeMillis() }
    }
    Text(listOfNotNull(clockTime(now).takeIf { showClock }, dayDate(now).takeIf { showDate }).joinToString(" "), fontSize = 12.sp, fontWeight = FontWeight.Medium,
        color = if (LocalTheme.current.colors.contrastAware) LocalTheme.current.colors.text else Color.White,
        style = TextStyle(shadow = if (!LocalTheme.current.colors.contrastAware) Shadow(Color.Black.copy(alpha = 0.65f), Offset(0f, 1.5f), blurRadius = 4f) else null),
        modifier = Modifier.padding(start = 14.dp))
}

// shortcut: global, not state; screens pick it up on their next recomposition (clock ticks each minute)
@Volatile var use24Hour = true

private val clock = DateTimeFormatter.ofPattern("h.mma", Locale.UK)
private val clock24 = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
fun clockTime(t: Long): String =
    (if (use24Hour) clock24 else clock).format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())).lowercase()

private val day = DateTimeFormatter.ofPattern("EEE d/M", Locale.UK)

/** Day and month names in the app's language (English keeps the UK forms). MainActivity sets it on every (re)start. */
var namesLocale: Locale = Locale.UK
/** "Fri 13/11". */
fun dayDate(t: Long): String = day.withLocale(namesLocale).format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()))

/** "12 ms", or "offline" when the last check failed (-1). */
@Composable
fun pingLabel(ms: Int): String = if (ms < 0) stringResource(R.string.live_ping_offline) else stringResource(R.string.live_ping_ms, ms)

fun duration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

private val OK_KEYS = setOf(android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)

/** OK held: the first auto-repeat (or a long-press flagged event) of an OK key going down. */
fun isLongOk(e: android.view.KeyEvent): Boolean =
    e.keyCode in OK_KEYS && e.action == android.view.KeyEvent.ACTION_DOWN && (e.repeatCount == 1 || e.isLongPress)

/** Long OK runs [action] and swallows the rest of that press (repeats and key-up), so the normal click doesn't fire too. */
fun Modifier.onLongOk(press: LongOkPress? = null, action: () -> Unit): Modifier = composed {
    var swallowing by remember { mutableStateOf(false) }
    val latest by androidx.compose.runtime.rememberUpdatedState(action)
    // Touch (#29): a long press is hold OK. Initial pass, so its lift is consumed before the click inside sees it.
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // Lifted, or moved (a scroll), before the timeout: not a long press.
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var e: androidx.compose.ui.input.pointer.PointerEvent
                do { e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial) }
                while (e.changes.any { it.pressed && (it.position - down.position).getDistance() < viewConfiguration.touchSlop })
                e
            }
            if (up == null) {
                latest()
                do {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            }
        }
    }.onPreviewKeyEvent { k ->
        val e = k.nativeKeyEvent
        when {
            isLongOk(e) -> { if (press == null) swallowing = true else press.begin(); action(); true }
            swallowing && e.keyCode in OK_KEYS -> { if (e.action == android.view.KeyEvent.ACTION_UP) swallowing = false; true }
            else -> false
        }
    }
}

/** Owned by a persistent container, so lazy row disposal cannot lose the held OK press. */
class LongOkPress {
    private var swallowing = false
    fun begin() { swallowing = true }
    fun consume(event: android.view.KeyEvent): Boolean {
        if (event.keyCode !in OK_KEYS || !swallowing) return false
        // A fresh down starts a different press (also recovers if a device lost the previous up).
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isLongPress) {
            swallowing = false
            return false
        }
        if (event.action == android.view.KeyEvent.ACTION_UP) swallowing = false
        return true
    }
}

fun Modifier.consumeLongOk(press: LongOkPress): Modifier = onPreviewKeyEvent { press.consume(it.nativeKeyEvent) }

/** A touch tap (a still finger lifted), for what a remote reaches by a key with no click of its own. Not consumed. */
fun Modifier.onTouchTap(action: (Offset) -> Unit): Modifier = composed {
    val act by androidx.compose.runtime.rememberUpdatedState(action)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                if (!c.pressed) { act(c.position); return@awaitEachGesture }
            }
        }
    }
}

/**
 * Touch stand-in for the D-pad: every 48dp of drag along an allowed axis calls [onStep] with the finger's direction
 * (dx or dy is -1/1). Once locked to an axis it consumes the touch, so it never also clicks or scrolls; a drag along
 * a disallowed axis is left alone (a list under it still scrolls).
 */
fun Modifier.onSwipe(horizontal: Boolean = true, vertical: Boolean = true, onStep: (dx: Int, dy: Int) -> Unit): Modifier = composed {
    val step by androidx.compose.runtime.rememberUpdatedState(onStep)
    pointerInput(horizontal, vertical) {
        val stepPx = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var total = Offset.Zero
            var axis = 0 // 0 undecided, 1 horizontal, 2 vertical
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!c.pressed) return@awaitEachGesture
                total += c.positionChange()
                if (axis == 0 && total.getDistance() > viewConfiguration.touchSlop) {
                    axis = if (kotlin.math.abs(total.x) > kotlin.math.abs(total.y)) 1 else 2
                    if (if (axis == 1) !horizontal else !vertical) return@awaitEachGesture
                }
                if (axis == 0) continue
                c.consume()
                val along = if (axis == 1) total.x else total.y
                if (kotlin.math.abs(along) >= stepPx) {
                    val d = if (along > 0) 1 else -1
                    if (axis == 1) step(d, 0) else step(0, d)
                    total = if (axis == 1) total.copy(x = along - d * stepPx) else total.copy(y = along - d * stepPx)
                }
            }
        }
    }
}

/** Touch never sends OK: a tap on a read-only-until-OK text field (one using [interaction]) opens it as OK does. */
@Composable
fun OpenOnTap(interaction: androidx.compose.foundation.interaction.InteractionSource, open: () -> Unit) {
    val o by androidx.compose.runtime.rememberUpdatedState(open)
    androidx.compose.runtime.LaunchedEffect(interaction) {
        interaction.interactions.collect { if (it is androidx.compose.foundation.interaction.PressInteraction.Release) o() }
    }
}

@Composable
fun AppLogo(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.logo), contentDescription = null, modifier = modifier)
}

/** The small bottom information bar ("Press ↩ to exit application", "5 channels hidden"); the caller places and times it. */
@Composable
fun InfoBar(text: AnnotatedString, modifier: Modifier = Modifier) = Text(text, fontSize = 14.sp, color = LocalTheme.current.colors.text,
    modifier = modifier.background(LocalTheme.current.colors.panel.copy(alpha = .96f), RoundedCornerShape(20.dp)).padding(horizontal = 20.dp, vertical = 9.dp))

@Composable
fun InfoBar(text: String, modifier: Modifier = Modifier) = InfoBar(AnnotatedString(text), modifier)
