package org.imdtv.iptvtv.recording

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import java.io.Closeable
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import android.net.Uri

internal object SmbNetworkBinder {
    @Volatile private var connectivityManager: ConnectivityManager? = null

    fun init(context: Context) {
        connectivityManager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    }

    fun isPrivateHomeHost(host: String): Boolean {
        if (host.endsWith(".local", ignoreCase = true) || host.endsWith(".fritz.box", ignoreCase = true)) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part ->
            if (part.isEmpty() || part.any { it !in '0'..'9' }) return false
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        return octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 172 && octets[1] in 16..31)
    }

    fun resolveLocalNetwork(host: String): Network? {
        if (!isPrivateHomeHost(host)) return null
        val cm = connectivityManager ?: return null
        return runCatching {
            cm.allNetworks.mapNotNull { network ->
                val capabilities = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                when {
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> network to 0
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> network to 1
                    else -> null
                }
            }.minByOrNull { it.second }?.first
        }.getOrNull()
    }
}

private class LocalNetworkSocketFactory(
    private val network: Network,
    private val connectTimeoutMs: Int = 15_000
) : javax.net.SocketFactory() {
    override fun createSocket(): Socket {
        val socket = Socket()
        try {
            network.bindSocket(socket)
            return socket
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw IOException("SMB-Socket konnte nicht an LAN/WLAN gebunden werden. Ein aktives VPN blockiert möglicherweise den lokalen LAN-Zugriff.", e)
        }
    }

    private fun connect(port: Int, localAddress: InetAddress?, localPort: Int?, address: () -> InetAddress): Socket {
        val socket = createSocket()
        try {
            if (localPort != null) socket.bind(InetSocketAddress(localAddress, localPort))
            socket.connect(InetSocketAddress(address(), port), connectTimeoutMs)
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    override fun createSocket(host: String, port: Int): Socket =
        connect(port, null, null) { network.getByName(host) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connect(port, localHost, localPort) { network.getByName(host) }

    override fun createSocket(host: InetAddress, port: Int): Socket =
        connect(port, null, null) { host }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connect(port, localAddress, localPort) { address }
}

/** Settings › Recording › Network share. [folder] is inside the share ("" = its top). */
data class SmbSettings(val server: String, val share: String, val folder: String, val user: String, val password: String) {
    val complete get() = server.isNotBlank() && share.isNotBlank()
}

fun smbLocation(server: String, share: String, path: String) = "smb://$server/$share/$path"

internal data class ParsedSmbHost(val host: String, val port: Int?)

internal fun parseSmbHost(rawServer: String, rawShare: String = ""): Pair<ParsedSmbHost, String> {
    val server = rawServer.trim().replace(Regex("^smb:", RegexOption.IGNORE_CASE), "")
        .replace('\\', '/').trim('/').split('/').map { it.trim() }
    val authority = server.first()
    val share = rawShare.trim().trim('/', '\\').trim().ifEmpty { server.getOrNull(1).orEmpty() }
    // Brackets distinguish an IPv6 literal from the optional port separator.
    val bracketed = authority.startsWith("[")
    val host = if (bracketed) authority.substringAfter('[').substringBefore(']')
        else if (authority.count { it == ':' } == 1) authority.substringBefore(':').trim() else authority
    val portText = if (bracketed) {
        require(']' in authority) { "Ungültige SMB-Serveradresse" }
        authority.substringAfter(']').also { require(it.isEmpty() || it.startsWith(':')) { "Ungültige SMB-Serveradresse" } }
            .takeIf { it.isNotEmpty() }?.removePrefix(":")
    } else if (authority.count { it == ':' } == 1) authority.substringAfter(':') else null
    val port = portText?.let {
        it.trim().toIntOrNull()?.takeIf { value -> value in 1..65535 }
            ?: throw IllegalArgumentException("Ungültiger SMB-Port (1–65535 erwartet)")
    }
    return ParsedSmbHost(host, port) to share
}

/** (server, share, path inside the share) of an smb:// location; null if it isn't one. */
fun parseSmbLocation(location: String): Triple<String, String, String>? {
    if (!location.startsWith("smb://")) return null
    val parts = location.removePrefix("smb://").split('/', limit = 3)
    if (parts.size < 3 || parts.any { it.isEmpty() }) return null
    return Triple(parts[0], parts[1], parts[2])
}

/** An open share; closing it closes the session, connection and client. */
internal class Connected(val share: DiskShare, private val closers: List<AutoCloseable>) : Closeable {
    override fun close() = closers.asReversed().forEach { runCatching { it.close() } }
}

private fun buildSmbClient(multiProtocol: Boolean, network: Network?): SMBClient =
    SMBClient(
        SmbConfig.builder()
            .withMultiProtocolNegotiate(multiProtocol)
            .withTimeout(60, TimeUnit.SECONDS)
            .withSoTimeout(90, TimeUnit.SECONDS)
            .withSocketFactory(if (network != null) LocalNetworkSocketFactory(network, 15_000)
                else com.hierynomus.protocol.commons.socket.ProxySocketFactory(15_000))
            .build()
    )

/** Also used by the share as a playlist (data/source/SmbSource.kt). */
internal fun connectShare(s: SmbSettings, server: String = s.server, shareName: String = s.share): Connected {
    val (parsed, cleanShare) = parseSmbHost(server, shareName)
    val (cleanHost, port) = parsed
    require(cleanHost.isNotBlank()) { "SMB-Server fehlt" }
    require(cleanShare.isNotBlank()) { "SMB-Freigabe (Share) fehlt" }
    val localNetwork = SmbNetworkBinder.resolveLocalNetwork(cleanHost)
    var client = buildSmbClient(multiProtocol = false, network = localNetwork)
    try {
        val auth = if (s.user.isBlank()) AuthenticationContext.guest() else {
            // "DOMAIN\user" logins are common on Windows shares.
            val (domain, user) = if ('\\' in s.user) s.user.substringBefore('\\') to s.user.substringAfter('\\') else "" to s.user
            AuthenticationContext(user, s.password.toCharArray(), domain)
        }
        fun connectAndAuthenticate(): Pair<com.hierynomus.smbj.connection.Connection, com.hierynomus.smbj.session.Session> {
            val conn = if (port != null) client.connect(cleanHost, port) else client.connect(cleanHost)
            return conn to conn.authenticate(auth)
        }
        val (conn, session) = try {
            connectAndAuthenticate()
        } catch (e: Exception) {
            val causes = generateSequence<Throwable>(e) { it.cause }.take(16).toList()
            val authFailure = causes.filterIsInstance<com.hierynomus.mssmb2.SMBApiException>()
                .any { it.statusCode == 0xC000006DL || it.statusCode == 0xC0000022L }
            val canRetry = causes.any {
                it is com.hierynomus.protocol.transport.TransportException || it is com.hierynomus.mssmb2.SMBApiException
            }
            if (causes.any { it is kotlinx.coroutines.CancellationException } || authFailure || !canRetry) throw e
            runCatching { client.close() }
            client = buildSmbClient(multiProtocol = true, network = localNetwork)
            connectAndAuthenticate()
        }
        val share = session.connectShare(cleanShare) as? DiskShare ?: throw IOException("Freigabe '$cleanShare' ist keine Dateifreigabe")
        return Connected(share, listOf(client, conn, session, share))
    } catch (e: Exception) {
        runCatching { client.close() }
        if (e is kotlinx.coroutines.CancellationException) throw e
        val causes = generateSequence<Throwable>(e) { it.cause }.take(16).toList()
        val statuses = causes.filterIsInstance<com.hierynomus.mssmb2.SMBApiException>().map { it.statusCode }
        val message = when {
            causes.any { it is UnknownHostException } -> "Server '$cleanHost' nicht gefunden"
            causes.any { it is ConnectException } ->
                "Verbindung zu $cleanHost:${port ?: 445} abgelehnt"
            causes.any { it is SocketTimeoutException } ->
                "Server $cleanHost:${port ?: 445} nicht erreichbar (Zeitüberschreitung)"
            statuses.any { it == 0xC000006DL || it == 0xC0000022L } ->
                "Anmeldung fehlgeschlagen (Benutzername/Passwort prüfen)"
            0xC00000CCL in statuses -> "Freigabe (Share) '$cleanShare' nicht gefunden"
            else -> null
        }
        throw if (message != null) IOException(message, e) else e
    }
}

fun normalizeSmbFolder(folder: String): String {
    val parts = folder.replace('/', '\\').split('\\').filter { it.isNotEmpty() && it != "." }
    require(parts.none { it == ".." || it.any { c -> c < ' ' || c in ":*?\"<>|" } }) { "Invalid SMB folder" }
    return parts.joinToString("\\")
}
private fun pathIn(folder: String, name: String) = normalizeSmbFolder(folder).let { if (it.isEmpty()) name else "$it\\$name" }
private fun DiskShare.makeFolders(folder: String) {
    var path = ""
    normalizeSmbFolder(folder).split('\\').filter { it.isNotEmpty() }.forEach { part ->
        path = pathIn(path, part)
        if (!folderExists(path)) mkdir(path)
    }
}
internal fun storageFailure(error: Exception): CaptureEnd {
    if (error is kotlinx.coroutines.CancellationException) throw error
    PvrDiagnostics.failure(error)
    val full = generateSequence<Throwable>(error) { it.cause }.take(16).any {
        (it is com.hierynomus.mssmb2.SMBApiException && it.statusCode == 0xC000007FL) ||
            it.message.orEmpty().let { m -> m.contains("ENOSPC", true) || m.contains("No space", true) }
    }
    return if (full) CaptureEnd.StorageFull else CaptureEnd.WriteError(PvrDiagnostics.describe(error))
}
internal inline fun storageIo(action: () -> Unit) {
    try { action() }
    catch (e: IOException) { throw StorageFailure(storageFailure(e)) }
    catch (e: com.hierynomus.smbj.common.SMBRuntimeException) { throw StorageFailure(storageFailure(e)) }
}
internal class StorageFailure(val end: CaptureEnd) : Exception()
internal data class SmbFolderEntry(val name: String, val directory: Boolean)
internal fun childFolders(folder: String, list: (String) -> List<SmbFolderEntry>): List<String> {
    val path = normalizeSmbFolder(folder)
    return list(path).filter { it.directory && it.name != "." && it.name != ".." }
        .map { require(it.name.isNotEmpty() && '/' !in it.name && '\\' !in it.name); pathIn(path, it.name) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
}

private fun DiskShare.create(path: String): SmbFile = openFile(path, setOf(AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL,
    SMB2CreateDisposition.FILE_CREATE, setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE))

/** Recordings written straight to a network share (SMB 2/3). */
class SmbStore(private val s: SmbSettings) : RecordingStore {
    override val kind = RecStorage.SMB

    override fun create(fileName: String): Pair<String, OutputStream> {
        normalizeSmbFolder(s.folder)
        val c = connectShare(s)
        try {
            c.share.makeFolders(s.folder)
            val name = uniqueName(fileName) {
                c.share.fileExists(pathIn(s.folder, it)) ||
                    c.share.fileExists(pathIn(s.folder, it.removeSuffix(".ts") + ".json"))
            }
            val path = pathIn(s.folder, name)
            val file = c.share.create(path)
            val out = object : FilterOutputStream(file.outputStream) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun flush() { out.flush(); file.flush() }
                override fun close() { try { file.use { out.close() } } finally { c.close() } }
            }
            return smbLocation(s.server, s.share, path.replace('\\', '/')) to out
        } catch (e: Exception) {
            c.close()
            throw e
        }
    }

    internal fun resumeChecked(location: String, expected: Long): OutputStream {
        val (server, share, path) = parseSmbLocation(location) ?: throw IOException("Invalid SMB location")
        connectShare(s, server, share).use { c ->
            c.share.openFile(path.replace('/', '\\'), setOf(AccessMask.GENERIC_READ), null,
                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null).use { f ->
                val actual = f.fileInformation.standardInformation.endOfFile
                PvrDiagnostics.event("phase=offset expected=$expected actual=$actual")
                if (actual != expected) throw SmbOffsetMismatch()
            }
        }
        return append(location)
    }
    internal fun resilient(location: String, initial: OutputStream, offset: Long, checkpoint: (Long) -> Unit): OutputStream = object : OutputStream() {
        private var sink: OutputStream? = initial
        private var confirmed = offset
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            var start = off
            while (start < off + len) {
                val count = minOf(256 * 1024, off + len - start)
                val deadline = android.os.SystemClock.elapsedRealtime() + 90_000L
                var pause = 1_000L
                while (true) {
                    try {
                        val output = sink ?: resumeChecked(location, confirmed).also { sink = it }
                        output.write(b, start, count); output.flush()
                        confirmed += count
                        break
                    } catch (e: Exception) {
                        PvrDiagnostics.failure(e)
                        runCatching { sink?.close() }; sink = null
                        if (e is SmbOffsetMismatch || storageFailure(e) == CaptureEnd.StorageFull ||
                            android.os.SystemClock.elapsedRealtime() >= deadline) throw SmbRecoveryRequired(e)
                        Thread.sleep(minOf(pause, (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1)))
                        pause = (pause * 2).coerceAtMost(8_000)
                        PvrDiagnostics.event("phase=smb_reconnect offset=$confirmed")
                    }
                }
                checkpoint(confirmed)
                start += count
            }
        }
        override fun flush() { sink?.flush() }
        override fun close() { val old = sink; sink = null; old?.close() }
    }

    fun listBackups(): List<org.imdtv.iptvtv.data.files.SharedFile> = connectShare(s).use { c ->
        c.share.list(normalizeSmbFolder(s.folder)).filter {
            it.fileAttributes and com.hierynomus.msfscc.FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value == 0L &&
                org.imdtv.iptvtv.data.backup.isBackupName(it.fileName)
        }.map { entry ->
            org.imdtv.iptvtv.data.files.SharedFile(entry.fileName,
                Uri.parse(smbLocation(s.server, s.share, pathIn(s.folder, entry.fileName).replace('\\', '/'))),
                s.share, entry.endOfFile, entry.lastWriteTime.toEpochMillis())
        }.sortedByDescending { it.modified }
    }
    fun readBackup(location: String): String {
        val (server, share, path) = parseSmbLocation(location) ?: throw IOException("Invalid backup location")
        require(server == s.server && share == s.share && normalizeSmbFolder(path).substringBeforeLast('\\', "") == normalizeSmbFolder(s.folder))
        return connectShare(s).use { c ->
            c.share.openFile(path.replace('/', '\\'), setOf(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)).use { f ->
                f.inputStream.use { org.imdtv.iptvtv.data.backup.readLimitedBackup(it) }
            }
        }
    }
    fun writeBackup(name: String, json: String): org.imdtv.iptvtv.data.files.SharedFile = connectShare(s).use { c ->
        c.share.makeFolders(s.folder)
        val temp = pathIn(s.folder, ".backup-${java.util.UUID.randomUUID()}.tmp")
        try {
            c.share.create(temp).use { f -> f.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) } }
            val target = generateSequence(0) { it + 1 }.map { if (it == 0) name else name.removeSuffix(".json") + " ($it).json" }
                .first { !c.share.fileExists(pathIn(s.folder, it)) }
            c.share.openFile(temp, setOf(AccessMask.DELETE), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null).use {
                it.rename(pathIn(s.folder, target), false)
            }
            org.imdtv.iptvtv.data.files.SharedFile(target, Uri.parse(smbLocation(s.server, s.share, pathIn(s.folder, target).replace('\\', '/'))), s.share, json.toByteArray(Charsets.UTF_8).size.toLong())
        } finally { runCatching { if (c.share.fileExists(temp)) c.share.rm(temp) } }
    }

    fun listFolders(folder: String = s.folder): List<String> {
        val path = normalizeSmbFolder(folder)
        return connectShare(s).use { c -> childFolders(path) { dir ->
            c.share.list(dir).map { SmbFolderEntry(it.fileName,
                it.fileAttributes and com.hierynomus.msfscc.FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L) }
        } }
    }
    fun createFolder(folder: String) {
        val path = normalizeSmbFolder(folder)
        require(path.isNotEmpty())
        connectShare(s).use { it.share.makeFolders(path) }
    }

    override fun append(location: String): OutputStream {
        val (server, share, path) = parseSmbLocation(location) ?: throw IOException("not a network share file")
        val c = connectShare(s, server, share)
        try {
            val file = c.share.openFile(path.replace('/', '\\'), setOf(AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE))
            return object : FilterOutputStream(file.getOutputStream(true)) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun flush() { out.flush(); file.flush() }
                override fun close() { try { super.close() } finally { runCatching { file.close() }; c.close() } }
            }
        } catch (e: Exception) {
            c.close()
            throw e
        }
    }

    override fun delete(location: String) {
        val (server, share, path) = parseSmbLocation(location) ?: throw IOException("Invalid SMB recording location")
        // Connect outside missing-path handling: missing shares and login failures are real errors.
        connectShare(s, server, share).use { c ->
            deleteSmbRecordingFile { c.share.rm(path.replace('/', '\\')) }
            val sidecar = path.replace('/', '\\').substringBeforeLast('.') + ".json"
            deleteSmbRecordingFile { c.share.rm(sidecar) }
        }
    }

    override fun freeBytes(): Long? = try { connectShare(s).use { it.share.shareInformation.freeSpace } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

    override fun listRecordings(): List<RecordingFile> = connectShare(s).use { c ->
        val folder = normalizeSmbFolder(s.folder)
        c.share.list(folder).filter {
            it.fileAttributes and com.hierynomus.msfscc.FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value == 0L &&
                it.fileName.endsWith(".ts", ignoreCase = true)
        }.map {
            RecordingFile(
                smbLocation(s.server, s.share, pathIn(folder, it.fileName).replace('\\', '/')),
                it.fileName, it.endOfFile, it.lastWriteTime.toEpochMillis(),
            )
        }
    }

    override fun readSidecar(location: String): RecordingSidecar? {
        val (_, sidecar) = sidecarPaths(location)
        return connectShare(s).use { c ->
            c.readSidecar(sidecar)
        }
    }

    override fun readSidecars(files: List<RecordingFile>): Map<String, RecordingSidecar?> {
        if (files.isEmpty()) return emptyMap()
        return connectShare(s).use { c ->
            files.associate { file ->
                file.location to try {
                    val (_, sidecar) = sidecarPaths(file.location)
                    c.readSidecar(sidecar)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    android.util.Log.w("SmbStore", "couldn't read recording sidecar: $e")
                    null
                }
            }
        }
    }

    override fun writeSidecar(location: String, sidecar: RecordingSidecar) {
        val (target, destination) = sidecarPaths(location)
        connectShare(s).use { c ->
            if (!c.share.fileExists(target)) throw IOException("Recording TS file is unavailable")
            c.share.makeFolders(s.folder)
            val temp = pathIn(s.folder, ".${destination.substringAfterLast('\\')}.${java.util.UUID.randomUUID()}.tmp")
            try {
                c.share.create(temp).use { f -> f.outputStream.use { it.write(sidecar.toJson().toByteArray(Charsets.UTF_8)) } }
                c.share.openFile(temp, setOf(AccessMask.DELETE), null, SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN, null).use { it.rename(destination, true) }
            } finally {
                runCatching { if (c.share.fileExists(temp)) c.share.rm(temp) }
            }
        }
    }

    private fun sidecarPaths(location: String): Pair<String, String> {
        val (server, share, rawPath) = parseSmbLocation(location) ?: throw IOException("Invalid SMB recording location")
        if (server != s.server || share != s.share) throw IOException("Recording is outside the configured SMB share")
        val path = normalizeSmbFolder(rawPath)
        val folder = normalizeSmbFolder(s.folder)
        val name = path.substringAfterLast('\\')
        if (path.substringBeforeLast('\\', "") != folder || !name.endsWith(".ts", ignoreCase = true))
            throw IOException("Recording is outside the configured SMB folder")
        val sidecar = pathIn(folder, name.substringBeforeLast('.') + ".json")
        return path to sidecar
    }

    private fun Connected.readSidecar(path: String): RecordingSidecar? {
        if (!share.fileExists(path)) return null
        return share.openFile(path, setOf(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, setOf(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)).use { f ->
            if (f.fileInformation.standardInformation.endOfFile > MAX_RECORDING_SIDECAR_BYTES)
                throw IOException("Recording sidecar is too large")
            f.inputStream.use { input -> RecordingSidecar.fromJson(input.readBytes().toString(Charsets.UTF_8)) }
        }
    }
}

/** Settings › Test: writes and removes a small file. Null = it worked; else what went wrong. */
fun testShare(s: SmbSettings): String? {
    var location: String? = null
    val store = SmbStore(s)
    return try {
        val (path, stream) = store.create(".astraglass-test-${java.util.UUID.randomUUID()}.ts")
        location = path
        stream.use { out ->
            val block = ByteArray(64 * 1024) { 0x5a.toByte() }
            repeat(32) { out.write(block) }
            out.flush()
        }
        store.delete(path)
        location = null
        null
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) {
        when (val failure = storageFailure(e)) {
            CaptureEnd.StorageFull -> "STATUS_DISK_FULL (0xC000007F)"
            is CaptureEnd.WriteError -> failure.message
            else -> error("Unexpected storage result")
        }
    } finally {
        location?.let { try { store.delete(it) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { /* Preserve original error. */ } }
    }
}

/** Plays smb:// recordings: reads at any offset, so seeking works. */
@OptIn(UnstableApi::class)
class SmbDataSource(private val settings: () -> SmbSettings) : BaseDataSource(true) {
    private var c: Connected? = null
    private var file: SmbFile? = null
    private var uri: Uri? = null
    private var position = 0L // file offset of the next fetch
    private var remaining = 0L
    // One SMB round trip per extractor read (often a few KB) starved playback: fetch big chunks and serve reads from them.
    private val chunk = ByteArray(512 * 1024)
    private var chunkPos = 0
    private var chunkLen = 0

    override fun open(dataSpec: DataSpec): Long {
        val (server, share, path) = parseSmbLocation(dataSpec.uri.toString()) ?: throw IOException("Not a network share address")
        transferInitializing(dataSpec)
        val conn = connectShare(settings(), server, share).also { c = it }
        val f = conn.share.openFile(path.replace('/', '\\'), setOf(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, null).also { file = it }
        uri = dataSpec.uri
        val size = f.fileInformation.standardInformation.endOfFile
        position = dataSpec.position
        chunkPos = 0; chunkLen = 0
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - position
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (chunkPos == chunkLen) {
            val got = file!!.read(chunk, position, 0, minOf(chunk.size.toLong(), remaining).toInt())
            if (got <= 0) return C.RESULT_END_OF_INPUT
            position += got; chunkPos = 0; chunkLen = got
        }
        val n = minOf(length, chunkLen - chunkPos)
        System.arraycopy(chunk, chunkPos, buffer, offset, n)
        chunkPos += n; remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        runCatching { file?.close() }; file = null
        c?.close(); c = null
        if (uri != null) { uri = null; transferEnded() }
    }
}

/** Only a missing file or subpath is an idempotent success, never a connection/share error. */
internal fun deleteSmbRecordingFile(remove: () -> Unit) {
    try { remove() }
    catch (e: com.hierynomus.mssmb2.SMBApiException) {
        if (e.statusCode !in setOf(0xC000000FL, 0xC0000034L, 0xC000003AL)) throw e
    }
}

/** Owned by one timeshift engine; file handles never own the shared connection. */
internal interface TimeshiftSmbIo : Closeable {
    fun output(name: String): OutputStream
    fun input(name: String, offset: Long): java.io.InputStream
    fun freeBytes(): Long
    fun delete(name: String)
    fun cleanupOrphans()
}
internal class TimeshiftSmbSession(settings: SmbSettings, sessionId: String) : TimeshiftSmbIo {
    private val connection = run {
        require(sessionId.matches(Regex("[a-f0-9-]{36}")))
        connectShare(settings)
    }
    private val root = pathIn(settings.folder, "timeshift")
    private val directory: String
    init {
        require(sessionId.matches(Regex("[a-f0-9-]{36}")))
        directory = pathIn(root, sessionId)
        try { connection.share.makeFolders(directory) } catch (e: Exception) { connection.close(); throw e }
    }
    private fun path(name: String): String {
        require(name.matches(Regex("[0-9]+\\.ts")))
        return pathIn(directory, name)
    }
    override fun output(name: String): OutputStream {
        val f = connection.share.create(path(name))
        return object : FilterOutputStream(f.outputStream) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() { try { out.close() } finally { f.close() } }
        }
    }
    override fun input(name: String, offset: Long): java.io.InputStream {
        val f = connection.share.openFile(path(name), setOf(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
        return object : java.io.InputStream() {
            private val buffer = ByteArray(512 * 1024)
            private var next = offset
            private var pos = 0
            private var end = 0
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (pos == end) {
                    end = f.read(buffer, next, 0, buffer.size); pos = 0
                    if (end <= 0) return -1
                    next += end
                }
                val n = minOf(len, end - pos)
                System.arraycopy(buffer, pos, b, off, n); pos += n
                return n
            }
            override fun close() = f.close()
        }
    }
    override fun freeBytes(): Long = connection.share.shareInformation.freeSpace
    override fun delete(name: String) = deleteSmbRecordingFile { connection.share.rm(path(name)) }
    override fun cleanupOrphans() {
        connection.share.list(root).filter { it.fileName != directory.substringAfterLast('\\') &&
            it.fileName.matches(Regex("[a-f0-9-]{36}")) }.forEach {
            connection.share.rmdir(pathIn(root, it.fileName), true)
        }
    }
    override fun close() {
        try { connection.share.rmdir(directory, true) } finally { connection.close() }
    }
}

internal class SmbOffsetMismatch : IOException("SMB offset mismatch")

internal class SmbRecoveryRequired(cause: Throwable) : IOException("SMB recovery required", cause)
