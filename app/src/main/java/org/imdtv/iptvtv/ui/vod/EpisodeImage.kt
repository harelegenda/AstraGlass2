package org.imdtv.iptvtv.ui.vod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.painter.Painter
import coil.compose.AsyncImage

internal fun episodeImageCandidates(thumb: String?, backdrop: String?, poster: String?, cataloguePoster: String?): List<String> =
    listOfNotNull(thumb, backdrop, poster, cataloguePoster).map(String::trim).filter(String::isNotEmpty).distinct()

/** Immutable state also ignores late errors from an image that has already been replaced. */
internal data class EpisodeImageFallback(val candidates: List<String>, val index: Int = 0) {
    val current: String? get() = candidates.getOrNull(index)
    fun failed(url: String): EpisodeImageFallback = if (current == url) copy(index = index + 1) else this
}

@Composable
internal fun EpisodeImage(
    thumb: String?, backdrop: String?, poster: String?, cataloguePoster: String?,
    modifier: Modifier = Modifier, onThumbError: ((String) -> Unit)? = null,
) {
    val candidates = episodeImageCandidates(thumb, backdrop, poster, cataloguePoster)
    var fallback by remember(candidates) { mutableStateOf(EpisodeImageFallback(candidates)) }
    // Keep the provider image visible while a newly enriched thumbnail is loading.
    var displayed by remember { mutableStateOf<Painter?>(null) }
    fallback.current?.let { url ->
        AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop,
            placeholder = displayed, error = displayed, onSuccess = { displayed = it.painter },
            modifier = modifier, onError = {
                if (url == thumb?.trim()) onThumbError?.invoke(url)
                fallback = fallback.failed(url)
            })
    }
}
