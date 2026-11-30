package org.imdtv.iptvtv.player

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException

/** Stops new opens immediately; acknowledges disposal only after every in-flight source has closed. */
internal class PreviewConnections {
    private val lock = Any()
    private var stopped = false
    private var opened = 0
    private val released = CompletableDeferred<Unit>()

    fun stop() = synchronized(lock) {
        stopped = true
        if (opened == 0) released.complete(Unit)
        Unit
    }

    suspend fun awaitReleased() = released.await()

    fun wrap(factory: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        val upstream = factory.createDataSource()
        object : DataSource {
            private var registered = false
            override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
            override fun getUri(): Uri? = upstream.uri
            override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)
            override fun open(dataSpec: DataSpec): Long {
                synchronized(lock) {
                    if (stopped) throw IOException("Preview session stopped")
                    opened++
                    registered = true
                }
                return try { upstream.open(dataSpec) } catch (e: Exception) {
                    try { close() } catch (closing: Exception) { e.addSuppressed(closing) }
                    throw e
                }
            }
            override fun close() {
                try { upstream.close() } finally {
                    synchronized(lock) {
                        if (registered) {
                            registered = false
                            opened--
                            if (stopped && opened == 0) released.complete(Unit)
                        }
                    }
                }
            }
        }
    }
}
