package org.imdtv.iptvtv.data.radio

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class WebRadioStation(
    val id: String,
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val countryCode: String = "",
    val countryName: String = "",
    val tags: String = "",
    val bitrate: Int = 0,
)

class WebRadioClient(private val http: OkHttpClient, private val json: Json) {
    suspend fun topByCountry(countryCode: String): List<WebRadioStation> =
        stations(listOf("stations", "bycountrycodeexact", countryCode.uppercase(Locale.ROOT)))

    suspend fun topGlobal(): List<WebRadioStation> = stations(listOf("stations", "topclick", "60"))

    suspend fun search(query: String, countryCode: String? = null): List<WebRadioStation> =
        stations(listOf("stations", "search"), buildMap {
            put("name", query.trim())
            countryCode?.takeIf { it.isNotBlank() }?.let { put("countrycode", it.uppercase(Locale.ROOT)) }
        })

    private suspend fun stations(path: List<String>, parameters: Map<String, String> = emptyMap()): List<WebRadioStation> = withContext(Dispatchers.IO) {
        var failure: Exception = IOException("Radio-Browser nicht erreichbar")
        for (host in listOf("de1", "fi1", "at1")) {
            currentCoroutineContext().ensureActive()
            try {
                val url = "https://$host.api.radio-browser.info/json/".toHttpUrl().newBuilder().apply {
                    path.forEach { addPathSegment(it) }
                    addQueryParameter("hidebroken", "true")
                    addQueryParameter("order", "clickcount")
                    addQueryParameter("reverse", "true")
                    addQueryParameter("limit", "60")
                    parameters.forEach { (key, value) -> addQueryParameter(key, value) }
                }.build()
                val result = http.newCall(Request.Builder().url(url).header("User-Agent", "AstraFlow/1.0").build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Radio-Browser: HTTP ${response.code}")
                    val body = response.body?.string() ?: throw IOException("Leere Radio-Browser-Antwort")
                    json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
                        val station = element as? JsonObject ?: return@mapNotNull null
                        fun field(key: String) = (station[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                        val stream = sequenceOf(field("url_resolved"), field("url"))
                            .firstOrNull { it.toHttpUrlOrNull() != null } ?: return@mapNotNull null
                        val id = field("stationuuid").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        WebRadioStation(id, field("name"), stream,
                            field("favicon").takeIf { it.toHttpUrlOrNull() != null },
                            field("countrycode"), field("country"), field("tags"), field("bitrate").toIntOrNull() ?: 0)
                    }.distinctBy { it.id }
                }
                currentCoroutineContext().ensureActive()
                return@withContext result
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                failure = e
            }
        }
        throw failure
    }
}

fun allWebRadioCountriesForLocale(locale: Locale): List<Pair<String, String>> {
    val preferred = prioritizedCountriesForLocale(locale)
    return preferred + (Locale.getISOCountries().toList() + "XK").distinct()
        .filter { code -> preferred.none { it.first == code } }
        .map { it to Locale("", it).getDisplayCountry(locale) }
        .filter { it.second.isNotEmpty() }
        .sortedBy { it.second }
}

fun prioritizedCountriesForLocale(locale: Locale): List<Pair<String, String>> {
    val country = locale.country.uppercase(Locale.ROOT).takeIf { it.length == 2 }
    val preferred = when (locale.language.lowercase(Locale.ROOT)) {
        "bs" -> listOf("BA", "HR", "RS", "ME", "SI", "DE", "AT", "CH", "GB", "US")
        "hr" -> listOf("HR", "BA", "RS", "SI", "DE", "AT", "CH", "GB", "US")
        "sr" -> listOf("RS", "BA", "ME", "HR", "SI", "DE", "AT", "CH", "GB", "US")
        "sl" -> listOf("SI", "HR", "AT", "DE", "GB", "US")
        "de" -> listOf("DE", "AT", "CH", "BA", "HR", "RS", "GB", "US")
        "en" -> listOf("GB", "US", "CA", "AU", "IE", "DE", "BA")
        "tr" -> listOf("TR", "DE", "AT", "CH", "BA", "GB")
        "sq" -> listOf("AL", "XK", "MK", "CH", "DE", "AT")
        else -> listOfNotNull(country, "DE", "AT", "CH", "BA", "HR", "RS", "GB", "US")
    }
    return (listOfNotNull(country) + preferred).distinct().map { code ->
        code to Locale("", code).getDisplayCountry(locale)
    }
}
