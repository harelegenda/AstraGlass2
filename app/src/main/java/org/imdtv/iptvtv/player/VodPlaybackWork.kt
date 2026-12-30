package org.imdtv.iptvtv.player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
/** Gate for optional work only; never wait inside a database transaction. */
object VodPlaybackWork {
 private val blocked = MutableStateFlow(false)
 val active = blocked.asStateFlow()
 private val owners = mutableSetOf<Any>()
 @Synchronized internal fun update(owner: Any, value: Boolean) {
     if (value) owners.add(owner) else owners.remove(owner)
     blocked.value = owners.isNotEmpty()
 }
 suspend fun awaitIdle() { blocked.first { !it } }
}

internal object AutomaticCatalogueWork : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    object Key : kotlin.coroutines.CoroutineContext.Key<AutomaticCatalogueWork>
}
