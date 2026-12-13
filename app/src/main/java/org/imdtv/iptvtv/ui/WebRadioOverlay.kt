package org.imdtv.iptvtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radio
import androidx.tv.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import androidx.compose.ui.res.stringResource
import org.imdtv.iptvtv.R
import androidx.compose.ui.platform.LocalContext
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import org.imdtv.iptvtv.data.radio.*
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.source.xtreamJson
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.glass

private val webRadioJson = xtreamJson()

enum class RadioQueueSource { FAVORITES, CURRENT }

internal fun favoriteStations(settings: AppSettings): List<WebRadioStation> =
    runCatching { webRadioJson.decodeFromString<List<WebRadioStation>>(settings.favoriteWebRadiosJson) }
        .getOrDefault(emptyList()).distinctBy { it.id }

/** A separate focus window keeps the underlying guide and playback mounted. */
@Composable
fun WebRadioOverlay(
    client: WebRadioClient,
    settings: AppSettings,
    updateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onPlay: (station: WebRadioStation, queue: List<WebRadioStation>, currentList: List<WebRadioStation>, source: RadioQueueSource) -> Unit,
    onDismiss: () -> Unit,
    selectedCountry: String = prioritizedCountriesForLocale(LocalConfiguration.current.locales[0] ?: Locale.getDefault()).firstOrNull()?.first.orEmpty(),
    onSelectCountry: (String) -> Unit = {},
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    initialFocusStationId: String? = null,
) {
    TrackModalPrompt()
    val colors = LocalTheme.current.colors
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val visibleCountries = remember(locale, settings.hiddenWebRadioCountries) {
        allWebRadioCountriesForLocale(locale).filterNot { it.first.uppercase() in settings.hiddenWebRadioCountries }
    }
    val preferredCodes = remember(locale) { prioritizedCountriesForLocale(locale).map { it.first }.toSet() }
    // Local fallbacks keep callers without state callbacks interactive.
    var country by remember(selectedCountry) { mutableStateOf(selectedCountry.takeIf { it.isNotEmpty() }) }
    var query by remember(searchQuery) { mutableStateOf(searchQuery) }
    val selectCountry: (String) -> Unit = { country = it.takeIf { code -> code.isNotEmpty() }; onSelectCountry(it) }
    LaunchedEffect(country, visibleCountries) {
        if (!country.isNullOrEmpty() && visibleCountries.none { it.first == country }) {
            selectCountry(visibleCountries.firstOrNull()?.first.orEmpty())
        }
    }
    val changeQuery: (String) -> Unit = { query = it; onSearchQueryChange(it) }
    var stations by remember { mutableStateOf(emptyList<WebRadioStation>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val favorites = remember(settings.favoriteWebRadiosJson) { favoriteStations(settings) }
    val favoriteIds = favorites.map { it.id }.toSet()
    val press = remember { LongOkPress() }
    val closeFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val stationFocus = remember { mutableMapOf<String, FocusRequester>() }
    val listedStations = stations.filterNot { it.id in favoriteIds }
    val toggle: (WebRadioStation) -> Unit = { station ->
        updateSettings { current ->
            val saved = favoriteStations(current)
            current.copy(favoriteWebRadiosJson = webRadioJson.encodeToString(
                if (saved.any { it.id == station.id }) saved.filterNot { it.id == station.id } else saved + station))
        }
    }
    LaunchedEffect(client, country, query, retry) {
        loading = true
        error = null
        stations = emptyList()
        try {
            if (query.isNotBlank()) delay(350)
            stations = when {
                query.isNotBlank() -> client.search(query, country)
                country != null -> client.topByCountry(country!!)
                else -> client.topGlobal()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = context.getString(R.string.webradio_load_error)
        }
        loading = false
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LaunchedEffect(stations, initialFocusStationId) {
            val station = stations.firstOrNull { it.id == initialFocusStationId }
            if (station == null) {
                withFrameNanos { }
                closeFocus.requestFocus()
            } else {
                val favoriteIndex = favorites.indexOfFirst { it.id == station.id }
                val index = if (favoriteIndex >= 0) favoriteIndex + 1
                    else (if (favorites.isNotEmpty()) favorites.size + 1 else 0) + 1 + listedStations.indexOfFirst { it.id == station.id }
                val requester = stationFocus.getOrPut(station.id) { FocusRequester() }
                gridState.scrollToItem(index)
                snapshotFlow { gridState.layoutInfo.visibleItemsInfo.any { it.index == index } }.first { it }
                withFrameNanos { }
                requester.requestFocus()
            }
        }
        val shape = RoundedCornerShape(22.dp)
        Column(Modifier.fillMaxWidth(.94f).fillMaxHeight(.94f).clip(shape)
            .background(colors.vodBg)
            .then(if (LocalTheme.current.id == ThemeId.LIQUID_GLASS) Modifier.glass(shape, smoked = true) else Modifier)
            .consumeLongOk(press).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.webradio_title), color = colors.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                RadioChip(stringResource(R.string.apps_close), false, Modifier.focusRequester(closeFocus), onDismiss)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(3.dp)) {
                items(visibleCountries.filter { it.first in preferredCodes }, key = { it.first }) { (code, name) ->
                    RadioChip(name, country == code) { selectCountry(code) }
                }
                item(key = "global") { RadioChip(stringResource(R.string.webradio_top_global), country == null) { selectCountry("") } }
                items(visibleCountries.filterNot { it.first in preferredCodes }, key = { it.first }) { (code, name) ->
                    RadioChip(name, country == code) { selectCountry(code) }
                }
            }
            org.imdtv.iptvtv.ui.search.SearchBar(query, changeQuery, stringResource(R.string.webradio_search_hint), Modifier.fillMaxWidth(),
                color = colors.text, background = colors.cell)
            Text(stringResource(R.string.webradio_hint), color = colors.muted, fontSize = 12.sp)
            LazyVerticalGrid(columns = GridCells.Adaptive(230.dp), state = gridState, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (favorites.isNotEmpty()) {
                    item(key = "favorites-heading", span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.webradio_favorites), color = colors.text, fontSize = 20.sp)
                    }
                    items(favorites, key = { "favorite:${it.id}" }) { station ->
                        RadioStationTile(station, true, locale, press, { toggle(station) },
                            Modifier.focusRequester(stationFocus.getOrPut(station.id) { FocusRequester() })) { onPlay(station, favorites, stations, RadioQueueSource.FAVORITES) }
                    }
                }
                item(key = "stations-heading", span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (country == null) stringResource(R.string.webradio_top_global) else visibleCountries.firstOrNull { it.first == country }?.second.orEmpty(),
                        color = colors.text, fontSize = 20.sp)
                }
                if (loading || error != null || stations.isEmpty()) item(key = "status", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (loading) stringResource(R.string.webradio_loading) else error ?: stringResource(R.string.webradio_empty), color = colors.muted)
                        if (error != null) RadioChip(stringResource(R.string.webradio_retry), false) { retry++ }
                    }
                }
                items(listedStations, key = { "station:${it.id}" }) { station ->
                    RadioStationTile(station, false, locale, press, { toggle(station) },
                        Modifier.focusRequester(stationFocus.getOrPut(station.id) { FocusRequester() })) { onPlay(station, stations, stations, RadioQueueSource.CURRENT) }
                }
            }
        }
    }
}

@Composable
private fun RadioChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalTheme.current.colors
    FocusBox(onClick, modifier) { focused ->
        Text(label, color = if (focused) colors.onFocus else colors.text, fontSize = 14.sp,
            modifier = Modifier.background(if (focused) colors.focus else colors.cell, RoundedCornerShape(12.dp))
                .border(1.dp, if (selected) colors.accent else colors.outline, RoundedCornerShape(12.dp)).padding(12.dp))
    }
}

@Composable
private fun RadioStationTile(station: WebRadioStation, favorite: Boolean, locale: Locale, press: LongOkPress,
                             onToggle: () -> Unit, modifier: Modifier = Modifier, onPlay: () -> Unit) {
    val colors = LocalTheme.current.colors
    FocusBox(onPlay, modifier.onLongOk(press, onToggle).onPreviewKeyEvent {
        if (it.key == Key.Menu) {
            if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) onToggle()
            true
        } else false
    }) { focused ->
        val text = if (focused) colors.onFocus else colors.text
        Row(Modifier.fillMaxWidth().height(96.dp).background(if (focused) colors.focus else colors.cell, RoundedCornerShape(12.dp))
            .padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WebRadioLogo(station.logoUrl, Modifier.size(56.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(station.name, color = text, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val country = station.countryCode.takeIf { it.isNotBlank() }?.let { Locale("", it).getDisplayCountry(locale) }
                    ?: station.countryName
                Text(listOf(country, station.tags, if (station.bitrate > 0) "${station.bitrate} kbps" else "")
                    .filter { it.isNotBlank() }.joinToString(" · "), color = text.copy(alpha = .75f), fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(if (favorite) "★" else "☆", color = if (favorite) colors.accent else text, fontSize = 24.sp)
        }
    }
}

@Composable
internal fun WebRadioLogo(logoUrl: String?, modifier: Modifier = Modifier) {
    val colors = LocalTheme.current.colors
    var loaded by remember(logoUrl) { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!loaded) Icon(Icons.Rounded.Radio, contentDescription = null, tint = colors.accent, modifier = Modifier.fillMaxSize(.65f))
        AsyncImage(model = logoUrl, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(), onSuccess = { loaded = true }, onError = { loaded = false })
    }
}
