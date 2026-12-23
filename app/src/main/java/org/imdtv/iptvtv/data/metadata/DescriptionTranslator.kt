package org.imdtv.iptvtv.data.metadata

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl

@Serializable internal data class TranslationEntry(val expires: Long, val text: String)
@Serializable internal data class TranslationBackoff(val until: Long = 0, val failures: Int = 0)

/** Only invoked by explicitly authorized detail requests; unknown source languages use auto detection. */
internal class DescriptionTranslator(private val directory: File, private val client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val endpoint: String = "https://translate.googleapis.com/translate_a/single",
    private val cache: MetadataCacheController? = null) {
    private val memory = object : LinkedHashMap<String, TranslationEntry>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TranslationEntry>?) = size > 128
    }
    private var memoryGeneration: Long? = null
    private var memoryBackoff = TranslationBackoff()
    private val json = Json { ignoreUnknownKeys = true }
    // A fixed-size lock set also protects different repository instances sharing a directory.
    private val lock get() = locks[(directory.absolutePath.hashCode() and Int.MAX_VALUE) % locks.size]
    companion object {
        private val locks = Array(16) { Mutex() }
        internal fun targetCode(language: String): String? = Locale.forLanguageTag(language).language
            .lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z]{2}")) }
        internal fun parse(body: String): String {
            val root = Json.parseToJsonElement(body) as? JsonArray ?: throw IOException("Invalid translation")
            val segments = root.getOrNull(0) as? JsonArray ?: throw IOException("Missing segments")
            val text = StringBuilder()
            for (segment in segments) {
                val value = (segment as? JsonArray)?.getOrNull(0) as? JsonPrimitive
                    ?: throw IOException("Invalid segment")
                if (!value.isString) throw IOException("Invalid segment text")
                text.append(value.content)
            }
            return text.toString().takeIf { it.isNotBlank() } ?: throw IOException("Empty translation")
        }
    }
    private inline fun <reified T> read(file: File): T? = try {
        val read = { AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { json.decodeFromString<T>(it.readText()) } }
        if (cache == null) read() else cache.read(read)
    } catch (_: Exception) { null }
    private inline fun <reified T> write(file: File, value: T) {
        directory.mkdirs()
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(json.encodeToString(value).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (e: Exception) { atomic.failWrite(output); throw e }
    }
    private fun trim() {
        var bytes = 0L
        directory.listFiles()?.filter { it.name.endsWith(".json") && it.name != "backoff.json" }
            ?.sortedByDescending { it.lastModified() }?.forEachIndexed { index, file ->
                if (index >= 1000 || bytes + file.length() > 8L * 1024 * 1024) AtomicFile(file).delete()
                else bytes += file.length()
            }
    }
    suspend fun translate(result: MetadataResult, language: String): MetadataResult = withContext(Dispatchers.IO) {
        val target = targetCode(language) ?: return@withContext result.copy(plot = null)
        if (result.plotLanguage?.let(::targetCode) == target) return@withContext result
        val unavailable = result.copy(plot = null)
        val original = result.plot?.takeIf { it.isNotBlank() && it.length <= 4000 }
            ?: return@withContext unavailable
        lock.withLock {
            val token = cache?.token()
            if (token != memoryGeneration) { memory.clear(); memoryGeneration = token }
            val key = MessageDigest.getInstance("SHA-256").digest(
                "v1|google-gtx|$target|$original".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            val file = File(directory, "$key.json")
            (memory[key] ?: read<TranslationEntry>(file))?.takeIf { it.expires > now() }?.let {
                return@withLock result.copy(plot = it.text, plotLanguage = target, translated = true)
            }
            val backoffFile = File(directory, "backoff.json")
            val backoff = read<TranslationBackoff>(backoffFile) ?: memoryBackoff
            if (backoff.until > now()) return@withLock unavailable
            var retryAfter = 0L
            try {
                val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("client", "gtx")
                    .addQueryParameter("sl", "auto").addQueryParameter("tl", target)
                    .addQueryParameter("dt", "t").addQueryParameter("q", original).build()
                val text = client.newCall(Request.Builder().url(url).build())
                    .executeCancellable(currentCoroutineContext()).use { response ->
                        if (response.code == 429) {
                            val header = response.header("Retry-After")
                            retryAfter = header?.toLongOrNull()?.coerceIn(0, 3600)?.times(1000) ?: run {
                                val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                                format.timeZone = TimeZone.getTimeZone("GMT")
                                try { (format.parse(header.orEmpty())!!.time - now()).coerceIn(0, 3600000) }
                                catch (_: Exception) { 0L }
                            }
                        }
                        if (!response.isSuccessful) throw IOException("Translation HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Empty translation")
                        // Bound even chunked responses before constructing a JSON tree.
                        val source = body.source()
                        if (source.request(128L * 1024 + 1)) throw IOException("Translation too large")
                        parse(source.readUtf8())
                    }
                currentCoroutineContext().ensureActive()
                val entry = TranslationEntry(now() + TimeUnit.DAYS.toMillis(30), text)
                memory[key] = entry
                memoryBackoff = TranslationBackoff()
                val save = { write(file, entry); trim(); write(backoffFile, memoryBackoff) }
                runCatching { if (cache == null) save() else cache.write(token!!, save) }
                result.copy(plot = text, plotLanguage = target, translated = true)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                val failures = (backoff.failures + 1).coerceAtMost(7)
                val delay = maxOf(retryAfter, (60000L * (1L shl (failures - 1))).coerceAtMost(3600000))
                memoryBackoff = TranslationBackoff(now() + delay, failures)
                runCatching { if (cache == null) write(backoffFile, memoryBackoff) else cache.write(token!!) { write(backoffFile, memoryBackoff) } }
                unavailable
            }
        }
    }
}
