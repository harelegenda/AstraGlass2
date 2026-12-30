package org.imdtv.iptvtv.data.sync

import org.imdtv.iptvtv.R
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.imdtv.iptvtv.data.backup.BackupRepository
import org.imdtv.iptvtv.data.security.Secrets
import org.imdtv.iptvtv.data.support.lanAddress
import kotlin.coroutines.resume

enum class SyncRole { OFF, MASTER, FOLLOWER }

/** [key] is the hex key, encrypted with [Secrets]. */
@Serializable
data class FollowerBox(val id: String, val name: String, val key: String, val lastSynced: Long? = null)

@Serializable
data class MasterBox(val name: String, val host: String, val port: Int, val followerId: String, val key: String,
                     val lastSynced: Long? = null, val lastHash: String? = null, val masterIdentity: String = "", val revision: Long = 0, val blocked: Boolean = false)

/** This box's sync role and pairings. Per box: never in a backup or a snapshot. */
@Serializable
data class SyncState(val role: SyncRole = SyncRole.OFF, val followers: List<FollowerBox> = emptyList(), val master: MasterBox? = null, val via: SyncVia = SyncVia.LOCAL)

/** A master found on the network. */
data class FoundBox(val name: String, val host: String, val port: Int)

private const val TAG = "IptvSync"
/** Android 14's advertiser wants names unique across service types, and a TV's own services already use its name. */
private const val SERVICE_SUFFIX = " (AstraGlass2 IPTV)"
private val stateJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/**
 * LAN settings sync (plan 2026-11-17): a master serves its backup + logins, sealed per follower; followers pull it and
 * mirror it on start, on return to the app and every 6 h.
 */
class SyncManager(
    private val context: Context,
    private val prefs: DataStore<Preferences>,
    private val backup: BackupRepository,
    private val afterMirror: suspend (org.imdtv.iptvtv.data.backup.MirrorResult) -> Unit,
    private val scope: CoroutineScope,
    private val drive: () -> SyncStore? = { null },
) {
    private val stateKey = stringPreferencesKey("sync_state")
    val state: StateFlow<SyncState> = prefs.data.map { stored(it) }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, SyncState())

    /** Master: the pairing whose code is on screen. */
    val pairing = MutableStateFlow<Pairing?>(null)
    /** Follower: the last pull's problem, null when it went fine. */
    val problem = MutableStateFlow<String?>(null)
    val pulling = MutableStateFlow(false)

    private var server: Server? = null
    private val pullLock = Mutex()
    private val nsd get() = context.getSystemService(NsdManager::class.java)
    val boxName: String get() = android.provider.Settings.Global.getString(context.contentResolver, "device_name")
        ?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL

    private fun stored(p: Preferences) = p[stateKey]?.let { runCatching { stateJson.decodeFromString(SyncState.serializer(), it) }.getOrNull() } ?: SyncState()
    private suspend fun current() = stored(prefs.data.first())
    private suspend fun edit(f: (SyncState) -> SyncState) = prefs.edit { p -> p[stateKey] = stateJson.encodeToString(SyncState.serializer(), f(stored(p))) }

    /** Once per process: the master's server follows the role, as does the follower's 6 h worker. */
    fun start() {
        scope.launch {
            // The stored role, not [state]'s placeholder Off first (that would cancel the follower's worker).
            prefs.data.map { stored(it).let { s -> s.role to s.via } }.distinctUntilChanged().collect { (role, via) ->
                if (role == SyncRole.MASTER && via.local) startServer() else stopServer()
                // runCatching: JVM tests boot the app without WorkManager.
                runCatching { if (role == SyncRole.FOLLOWER || role == SyncRole.MASTER && via.drive) org.imdtv.iptvtv.work.SyncWorker.schedule(context) else org.imdtv.iptvtv.work.SyncWorker.cancel(context) }
                    .onFailure { Log.w(TAG, "Sync worker not (un)scheduled", it) }
            }
        }
    }

    /** The app came to the front: a master re-advertises if its address changed; a follower pulls. */
    fun onForeground() {
        scope.launch {
            when (current().role) {
                SyncRole.MASTER -> { if (current().via.local && server?.addr != lanAddress()) { stopServer(); startServer() }; syncNow() }
                SyncRole.FOLLOWER -> pull()
                SyncRole.OFF -> Unit
            }
        }
    }

    /** A new role forgets the old pairings. */
    suspend fun setRole(r: SyncRole) = pullLock.withLock {
        val old = current()
        if (old.role != r) {
            edit { SyncState(role = r, via = it.via) }
            clearFiles(old.followers.flatMap { listOf(masterFile(it.id), boxFile(it.id)) }.toSet() + listOfNotNull(old.master?.let { boxFile(it.followerId) }))
        }
    }

    suspend fun withRemoteImportAllowed(block: suspend () -> Unit): Boolean = pullLock.withLock {
        if (current().role == SyncRole.FOLLOWER) false else { block(); true }
    }
    suspend fun removeFollower(id: String) = pullLock.withLock {
        edit { s -> s.copy(followers = s.followers.filter { it.id != id }) }
        clearFiles(setOf(masterFile(id), boxFile(id)))
    }
    suspend fun forgetMaster() = pullLock.withLock {
        val old = current().master
        edit { it.copy(master = null) }
        old?.let { clearFiles(setOf(boxFile(it.followerId))) }
    }
    private suspend fun clearFiles(names: Set<String>) {
        try { drive()?.let { store -> store.syncFiles().filter { it.name in names }.forEach { store.deleteSync(it.id) } } }
        catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    private val revisionLock = Mutex()
    private val identityKey = stringPreferencesKey("sync_master_identity")
    private val revisionKey = androidx.datastore.preferences.core.longPreferencesKey("sync_master_revision")
    private val hashKey = stringPreferencesKey("sync_master_content_hash")
    private suspend fun stampedSnapshot(): SyncSnapshot = revisionLock.withLock {
        val snapshot = backup.syncSnapshot()
        val hash = sha256(encodeSnapshot(snapshot).toByteArray(Charsets.UTF_8))
        val p = prefs.edit { v ->
            if (v[identityKey] == null) v[identityKey] = java.util.UUID.randomUUID().toString()
            if (v[hashKey] != hash) {
                v[revisionKey] = Math.addExact(v[revisionKey] ?: 0L, 1L)
                v[hashKey] = hash
            }
        }
        snapshot.copy(masterIdentity = p[identityKey]!!, revision = p[revisionKey] ?: 1)
    }
    private fun validateSnapshot(m: MasterBox, s: SyncSnapshot) {
        require(m.masterIdentity.isBlank() || s.masterIdentity == m.masterIdentity) { "Master identity changed" }
        require(s.revision >= m.revision) { "Older sync revision" }
        require(m.masterIdentity.isBlank() || s.revision > 0) { "Unversioned sync" }
    }
    suspend fun setVia(via: SyncVia) = pullLock.withLock { edit { it.copy(via = via) } }
    suspend fun syncNow(force: Boolean = false) {
        if (current().role == SyncRole.MASTER) publishDrive() else pull(force)
    }
    fun onBackground(saving: kotlinx.coroutines.Job? = null) { scope.launch { saving?.join(); syncNow() } }
    suspend fun addByCode(): String {
        val code = newSyncKey().hex()
        pullLock.withLock { edit { it.copy(followers = it.followers + FollowerBox(codeId(code), context.getString(R.string.set_b_a_box), Secrets.encryptRequired(code))) } }
        publishDrive()
        return code.chunked(8).joinToString("-")
    }
    suspend fun pairByCode(typed: String): Boolean = withContext(Dispatchers.Default) {
        val code = syncCode(typed) ?: return@withContext false
        val store = drive() ?: return@withContext false
        val id = codeId(code)
        val file = store.syncFiles().find { it.name == masterFile(id) } ?: return@withContext false
        val packet = openPacket(code.unhex(), store.readSync(file.id))
        if (packet.pairing != id || packet.snapshot == null) return@withContext false
        pullLock.withLock { edit { state ->
            val previous = state.master
            state.copy(master = if (previous?.followerId == id) previous else
                MasterBox(cleanName(packet.name, context.getString(R.string.set_b_master)), "", 0, id, Secrets.encryptRequired(code), masterIdentity = packet.snapshot.masterIdentity))
        } }
        return@withContext true
    }
    private suspend fun publishDrive(): Unit = withContext(Dispatchers.Default) { pullLock.withLock {
        val s = current()
        if (s.role != SyncRole.MASTER || !s.via.drive || s.followers.isEmpty()) return@withLock
        val store = drive() ?: return@withLock run { problem.value = context.getString(R.string.w3_sync_error) }
        pulling.value = true
        try {
            val files = store.syncFiles()
            for (f in s.followers) {
                val key = Secrets.decrypt(f.key)?.unhex() ?: continue
                files.find { it.name == boxFile(f.id) }?.let { file ->
                    val packet = openPacket(key, store.readSync(file.id))
                    require(packet.pairing == f.id && packet.snapshot == null)
                    mergeHistory(packet.history, f.id)
                    edit { state -> state.copy(followers = state.followers.map { if (it.id == f.id) it.copy(name = cleanName(packet.name, it.name), lastSynced = System.currentTimeMillis()) else it }) }
                }
            }
            val snapshot = stampedSnapshot()
            for (f in s.followers) {
                if (current().followers.none { it.id == f.id }) continue
                val key = Secrets.decrypt(f.key)?.unhex() ?: continue
                store.writeSync(masterFile(f.id), sealPacket(key, DrivePacket(f.id, snapshot, name = boxName)), files.find { it.name == masterFile(f.id) }?.id)
            }
            problem.value = null
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            problem.value = context.getString(R.string.w3_sync_error)
        } finally { pulling.value = false }
    } }
    private suspend fun pullDrive(m: MasterBox, key: ByteArray, force: Boolean) {
        require(!m.blocked)
        val store = drive() ?: throw IOException("Google Drive is not connected")
        val files = store.syncFiles()
        // Leave this box's progress before any mirror replaces settings.
        store.writeSync(boxFile(m.followerId), sealPacket(key, DrivePacket(m.followerId, history = backup.history(), name = boxName)), files.find { it.name == boxFile(m.followerId) }?.id)
        val file = files.find { it.name == masterFile(m.followerId) } ?: throw IOException("No cloud snapshot")
        val packet = openPacket(key, store.readSync(file.id))
        require(packet.pairing == m.followerId)
        val snapshot = packet.snapshot ?: throw IOException("No master snapshot")
        validateSnapshot(m, snapshot)
        val hash = sha256(encodeSnapshot(snapshot).toByteArray(Charsets.UTF_8))
        if (snapshot.revision == m.revision && m.lastHash != null && hash != m.lastHash) throw IOException("Revision conflict")
        var language: org.imdtv.iptvtv.data.backup.BSettings? = null
        if (force || hash != m.lastHash) {
            val result = backup.mirror(snapshot) {}
            afterMirror(result)
            mergeHistory(snapshotHistory(snapshot), m.followerId)
            problem.value = if (result.failed.isEmpty()) null else context.getString(R.string.set_b_not_copied, result.failed.joinToString())
            if (result.failed.isEmpty()) language = snapshot.backup.settings
        }
        edit { if (it.master?.followerId == m.followerId) it.copy(master = m.copy(lastHash = hash,
            revision = snapshot.revision, masterIdentity = snapshot.masterIdentity, lastSynced = System.currentTimeMillis())) else it }
        language?.let(backup::finishLanguage)
    }
    private fun snapshotHistory(snapshot: SyncSnapshot) = snapshot.backup.playlists.map {
        SyncHistory(it.type, it.url, it.name, it.progress)
    }
    private val historyLock = Mutex()
    private suspend fun mergeHistory(history: List<SyncHistory>, id: String) = historyLock.withLock {
        val key = stringPreferencesKey("sync_seen_$id")
        val old = prefs.data.first()[key].orEmpty().lineSequence().filter { it.isNotBlank() }.toSet()
        require(old.size <= 32768)
        val known = backup.mergeHistory(history, old)
        // Retain a bounded history of imported versions, keeping ordinary history within a small heap budget.
        prefs.edit { it[key] = known.toList().takeLast(32768).joinToString("\n") }
    }
    private suspend fun exchangeHistory(m: MasterBox, key: ByteArray) {
        try {
            val text = sealPacket(key, DrivePacket(m.followerId, history = backup.history(), name = boxName)).toByteArray(Charsets.UTF_8)
            val (status, answer) = request(m.host, m.port, SyncPath.HISTORY, mapOf("X-Follower" to m.followerId), text)
            if (status == 403) {
                edit { state -> if (state.master?.followerId == m.followerId) state.copy(master = state.master.copy(blocked = true)) else state }
                throw IOException("Pairing no longer allowed")
            }
            if (status == 200) {
                val packet = openPacket(key, answer.first.toString(Charsets.UTF_8))
                require(packet.pairing == m.followerId && packet.snapshot == null)
                mergeHistory(packet.history, m.followerId)
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { problem.value = context.getString(R.string.w3_sync_error) }
    }

    // --- Master ---

    @Synchronized private fun startServer() {
        if (server != null) return
        val addr = lanAddress() ?: return Log.w(TAG, "No LAN address; not serving").let { }
        server = runCatching { Server(addr) }.onFailure { Log.w(TAG, "Sync server failed", it) }.getOrNull()
    }

    private fun stopServer() { server?.stop(); server = null; pairing.value = null }

    private inner class Server(val addr: InetAddress) {
        private val socket = ServerSocket(0, 4, addr)
        private val reg = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Log.i(TAG, "Advertised as ${info.serviceName}").let { }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = Log.w(TAG, "NSD register failed $code").let { }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }

        init {
            Thread({ loop() }, "sync-server").apply { isDaemon = true }.start()
            nsd.registerService(NsdServiceInfo().apply { serviceName = boxName + SERVICE_SUFFIX; serviceType = SYNC_SERVICE; port = socket.localPort },
                NsdManager.PROTOCOL_DNS_SD, reg)
        }

        fun stop() { runCatching { nsd.unregisterService(reg) }; runCatching { socket.close() } }

        private fun loop() {
            while (!socket.isClosed) {
                try { socket.accept().use { handle(it) } } catch (e: IOException) { /* closed, or a client went away */ }
                catch (e: Exception) { Log.w(TAG, "Sync request failed", e) }
            }
        }

        private fun handle(c: Socket) {
            c.soTimeout = 5000
            val inp = c.getInputStream()
            val head = StringBuilder()
            while (head.length < 8192 && !head.endsWith("\r\n\r\n")) { val b = inp.read(); if (b < 0) break; head.append(b.toChar()) }
            val out = c.getOutputStream()
            fun reply(code: String, body: ByteArray = ByteArray(0), extra: String = "") {
                out.write("HTTP/1.1 $code\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n$extra\r\n".toByteArray())
                out.write(body); out.flush()
            }
            val r = parseSyncRequest(head.toString()) ?: return reply("404 Not Found")
            when (r.path) {
                SyncPath.HELLO -> {
                    pairing.value = Pairing(cleanName(runCatching { java.net.URLDecoder.decode(r.headers["x-name"].orEmpty(), "UTF-8") }.getOrNull(), context.getString(R.string.set_b_a_box)))
                    reply("200 OK")
                }
                SyncPath.PAIR -> {
                    val p = pairing.value
                    if (p == null || !p.tryCode(r.headers["x-code"].orEmpty())) {
                        if (p != null && !p.open) pairing.value = null
                        return reply("403 Forbidden")
                    }
                    pairing.value = null
                    val id = newFollowerId()
                    val key = newSyncKey().hex()
                    runBlocking { edit { s -> s.copy(followers = s.followers + FollowerBox(id, p.followerName, Secrets.encryptRequired(key))) } }
                    reply("200 OK", "$id $key".toByteArray())
                }
                SyncPath.HISTORY -> {
                    val f = runBlocking { current() }.followers.find { it.id == r.headers["x-follower"] } ?: return reply("403 Forbidden")
                    val key = Secrets.decrypt(f.key)?.unhex() ?: return reply("403 Forbidden")
                    val size = r.headers["content-length"]?.toIntOrNull()?.takeIf { it in 28..MAX_SYNC_BYTES } ?: return reply("400 Bad Request")
                    val bytes = ByteArray(size).also { java.io.DataInputStream(inp).readFully(it) }
                    val packet = openPacket(key, bytes.toString(Charsets.UTF_8))
                    if (packet.pairing != f.id || packet.snapshot != null) return reply("403 Forbidden")
                    runBlocking { mergeHistory(packet.history, f.id) }
                    val answer = runBlocking { sealPacket(key, DrivePacket(f.id, history = backup.history(), name = boxName)) }.toByteArray(Charsets.UTF_8)
                    reply("200 OK", answer)
                }
                SyncPath.SNAPSHOT -> {
                    val f = runBlocking { current() }.followers.find { it.id == r.headers["x-follower"] } ?: return reply("403 Forbidden")
                    val key = Secrets.decrypt(f.key)?.unhex() ?: return reply("403 Forbidden")
                    val json = runBlocking { encodeSnapshot(stampedSnapshot()) }.toByteArray()
                    require(json.size <= MAX_SYNC_BYTES)
                    val hash = sha256(json)
                    runBlocking { edit { s -> s.copy(followers = s.followers.map { if (it.id == f.id) it.copy(lastSynced = System.currentTimeMillis()) else it }) } }
                    if (hash == r.headers["x-hash"]) reply("304 Not Modified")
                    else reply("200 OK", seal(key, json), "Content-Type: application/octet-stream\r\nX-Hash: $hash\r\n")
                }
            }
        }
    }

    // --- Follower ---

    /** Masters advertising on the network, resolved one at a time (older Android allows one resolve at once). */
    fun browse(): Flow<List<FoundBox>> = callbackFlow {
        val found = linkedMapOf<String, FoundBox>()
        val queue = kotlinx.coroutines.channels.Channel<NsdServiceInfo>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val resolver = launch {
            for (info in queue) resolve(info)?.let { if (it.name != boxName) synchronized(found) { found[it.name] = it; trySend(found.values.toList()) } }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { queue.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) = synchronized(found) { if (found.remove(info.serviceName.removeSuffix(SERVICE_SUFFIX)) != null) trySend(found.values.toList()) }.let { }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "NSD discovery failed $code"); close() }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        trySend(emptyList())
        nsd.discoverServices(SYNC_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { resolver.cancel(); runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION") // resolveService: the replacement needs API 34
    private suspend fun resolve(info: NsdServiceInfo): FoundBox? = withTimeoutOrNull(5000) {
        suspendCancellableCoroutine { k ->
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { if (k.isActive) k.resume(null) }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val host = i.host?.hostAddress
                    if (k.isActive) k.resume(host?.let { FoundBox(i.serviceName.removeSuffix(SERVICE_SUFFIX), it, i.port) })
                }
            })
        }
    }

    private suspend fun request(host: String, port: Int, path: SyncPath, headers: Map<String, String>, data: ByteArray = ByteArray(0)): Pair<Int, Pair<ByteArray, String?>> =
        withContext(Dispatchers.IO) {
            val c = URL("http", host, port, path.path).openConnection() as HttpURLConnection
            try {
                c.requestMethod = path.method; c.connectTimeout = 5000; c.readTimeout = 30_000; c.useCaches = false
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                if (path.method == "POST") { c.doOutput = true; c.setFixedLengthStreamingMode(data.size); c.outputStream.use { it.write(data) } }
                val code = c.responseCode
                code to ((if (code == 200) c.inputStream.use { readSyncLimited(it) } else ByteArray(0)) to c.getHeaderField("X-Hash"))
            } finally { c.disconnect() }
        }

    /** Asks [m] to show a pairing code. */
    suspend fun hello(m: FoundBox): Boolean = runCatching { request(m.host, m.port, SyncPath.HELLO, mapOf("X-Name" to java.net.URLEncoder.encode(boxName, "UTF-8"))).first == 200 }.getOrDefault(false)

    /** Sends the code typed in; on success [m] becomes this box's master and a first pull runs. */
    suspend fun pair(m: FoundBox, code: String): Boolean {
        val (status, body) = runCatching { request(m.host, m.port, SyncPath.PAIR, mapOf("X-Name" to boxName, "X-Code" to code)) }.getOrNull() ?: return false
        if (status != 200) return false
        val (id, key) = String(body.first).split(' ').takeIf { it.size == 2 } ?: return false
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || !key.matches(Regex("[a-fA-F0-9]{64}"))) return false
        pullLock.withLock { edit { it.copy(master = MasterBox(m.name, m.host, m.port, id, Secrets.encryptRequired(key))) } }
        problem.value = null
        scope.launch { pull() }
        return true
    }

    /** Pulls and mirrors the master's snapshot; quiet when the master can't be reached (the problem shows on its row). [force]: even if unchanged. */
    suspend fun pull(force: Boolean = false): Unit = withContext(Dispatchers.Default) { pullLock.withLock {
        val m = current().master?.takeIf { current().role == SyncRole.FOLLOWER } ?: return@withLock
        if (m.blocked) { problem.value = context.getString(R.string.set_b_no_longer_allows, m.name); return@withLock }
        val key = Secrets.decrypt(m.key)?.unhex() ?: return@withLock run { problem.value = context.getString(R.string.set_b_pair_again) }
        pulling.value = true
        try {
            val t0 = System.currentTimeMillis()
            val headers = mapOf("X-Follower" to m.followerId, "X-Hash" to (m.lastHash?.takeIf { !force } ?: ""))
            var at = m
            var notCopied: String? = null
            var language: org.imdtv.iptvtv.data.backup.BSettings? = null
            val res = if (!current().via.local || m.host.isBlank()) null else {
                try { request(m.host, m.port, SyncPath.SNAPSHOT, headers) }
                catch (e: CancellationException) { throw e }
                catch (_: IOException) {
                    val found = withTimeoutOrNull(8000) { browse().first { boxes -> boxes.any { it.name == m.name } }.first { it.name == m.name } }
                    if (found == null) null else {
                        at = m.copy(host = found.host, port = found.port)
                        try { request(found.host, found.port, SyncPath.SNAPSHOT, headers) }
                        catch (e: CancellationException) { throw e } catch (_: IOException) { null }
                    }
                }
            }
            if (res == null) {
                if (!current().via.drive) { problem.value = context.getString(R.string.set_b_unreachable, m.name); return@withLock }
                pullDrive(m, key, force)
                return@withLock
            }
            val (status, body) = res
            when (status) {
                304 -> Unit
                200 -> {
                    val t1 = System.currentTimeMillis()
                    require(body.first.size in 28..MAX_SYNC_BYTES)
                    val snap = decodeSnapshot(open(key, body.first).toString(Charsets.UTF_8))
                    if (snap.revision == m.revision && m.lastHash != null && body.second != m.lastHash) throw IOException("Revision conflict")
                    validateSnapshot(m, snap)
                    val r = backup.mirror(snap) {}
                    val t2 = System.currentTimeMillis()
                    afterMirror(r)
                    mergeHistory(snapshotHistory(snap), m.followerId)
                    Log.i(TAG, "Pull ${body.first.size} B: fetch ${t1 - t0} ms, apply ${t2 - t1} ms, after ${System.currentTimeMillis() - t2} ms (guide changed: ${r.guideChanged})")
                    // A playlist left out is tried again when the master changes or on Sync now (a forced pull).
                    at = at.copy(lastHash = body.second, masterIdentity = snap.masterIdentity.ifBlank { at.masterIdentity }, revision = maxOf(at.revision, snap.revision))
                    if (r.failed.isEmpty()) language = snap.backup.settings
                    if (r.failed.isNotEmpty()) notCopied = context.getString(R.string.set_b_not_copied, r.failed.joinToString())
                }
                403 -> return@withLock run {
                    edit { if (it.master?.followerId == m.followerId) it.copy(master = m.copy(blocked = true)) else it }
                    problem.value = context.getString(R.string.set_b_no_longer_allows, m.name)
                }
                else -> return@withLock run { problem.value = context.getString(R.string.set_b_sync_failed_status, m.name, status) }
            }
            problem.value = notCopied
            exchangeHistory(at, key)
            val done = at.copy(lastSynced = System.currentTimeMillis())
            edit { s -> if (s.master?.followerId == m.followerId) s.copy(master = done.copy(blocked = s.master.blocked)) else s }
            language?.let(backup::finishLanguage)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Sync pull failed (${e::class.simpleName})")
            problem.value = context.getString(R.string.w3_sync_error)
        } finally {
            pulling.value = false
        }
    } }
}

/** Shown on the master's screen: printable, one line, short. */
internal fun cleanName(s: String?, fallback: String = "A box") = s.orEmpty().filter { !it.isISOControl() }.trim().take(40).ifEmpty { fallback }
