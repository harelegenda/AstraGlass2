package org.imdtv.iptvtv.ui.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester

/** Parks focus on a persistent node before changing a lazy row's position, then scrolls and
 * restores by ID after composition. Stable item keys alone cannot focus an off-screen row. */
internal class ReorderFocus {
    val park = FocusRequester()
    var target by mutableStateOf<Long?>(null)
        private set
    private val rows = mutableMapOf<Long, FocusRequester>()
    val parking get() = target != null
    fun row(id: Long) = rows.getOrPut(id) { FocusRequester() }
    fun preserve(id: Long, change: () -> Unit) {
        target = id
        park.requestFocus()
        change()
    }
    fun restored() { target = null }
    fun retain(ids: List<Long>) { rows.keys.retainAll(ids.toSet()) }
}

@Composable
internal fun ReorderFocusHost(focus: ReorderFocus, ids: List<Long>, list: LazyListState, offset: Int, fallback: FocusRequester) {
    Box(Modifier.focusRequester(focus.park).focusProperties { canFocus = focus.parking }.focusable())
    SideEffect { focus.retain(ids) }
    LaunchedEffect(focus.target, ids) {
        val id = focus.target ?: return@LaunchedEffect
        withFrameNanos { }
        val index = ids.indexOf(id)
        if (index >= 0) {
            list.scrollToItem(index + offset)
            withFrameNanos { }
            focus.row(id).requestFocus()
        } else {
            list.scrollToItem(0)
            withFrameNanos { }
            fallback.requestFocus()
        }
        focus.restored()
    }
}
