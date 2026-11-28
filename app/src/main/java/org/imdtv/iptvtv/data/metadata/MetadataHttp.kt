package org.imdtv.iptvtv.data.metadata

import kotlinx.coroutines.*
import okhttp3.*
import kotlin.coroutines.CoroutineContext

class WikimediaUserAgent(private val agent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        return chain.proceed(if (request.url.host == "upload.wikimedia.org")
            request.newBuilder().header("User-Agent", agent).build() else request)
    }
}

@OptIn(InternalCoroutinesApi::class)
internal fun Call.executeCancellable(context: CoroutineContext?): Response {
    val handle = context?.get(Job)?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
        if (it != null) cancel()
    }
    return try {
        val response = execute()
        // Keep cancellation attached until the caller has consumed and closed the body.
        response.newBuilder().body(response.body?.let { body -> object : ResponseBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source() = body.source()
            override fun close() { try { body.close() } finally { handle?.dispose() } }
        } }).build()
    } catch (e: Exception) {
        handle?.dispose()
        context?.ensureActive()
        throw e
    }
}

internal class CacheMiss : RuntimeException()
