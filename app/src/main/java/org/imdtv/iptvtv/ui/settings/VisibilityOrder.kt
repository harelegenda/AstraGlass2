package org.imdtv.iptvtv.ui.settings

/** A visit's ID snapshot, never a copy of the entities or their persisted order.
 * null means loading; an emitted empty list is a loaded, empty catalogue.
 * New IDs append in stable visible/hidden order; existing IDs never jump on a toggle.
 */
internal class VisibilityOrder {
    private var ids: List<Long>? = null

    fun reset() { ids = null }

    fun <T> rows(loaded: List<T>?, id: (T) -> Long, hidden: (T) -> Boolean): List<T> {
        if (loaded == null) return emptyList()
        val current = loaded.associateBy(id)
        val kept = ids.orEmpty().filter { it in current }
        val known = kept.toHashSet()
        val added = loaded.filter { id(it) !in known }
        val (shown, concealed) = added.partition { !hidden(it) }
        ids = kept + (shown + concealed).map(id)
        return ids.orEmpty().mapNotNull(current::get)
    }
}

/** A sync may add/remove IDs between a completed move and its Room emission. */
internal fun sameSurvivingOrder(live: List<Long>?, saved: List<Long>): Boolean {
    if (live == null) return false
    val savedIds = saved.toHashSet()
    val liveIds = live.toHashSet()
    return live.filter { it in savedIds } == saved.filter { it in liveIds }
}
