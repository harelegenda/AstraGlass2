package org.imdtv.iptvtv.data.sync

import kotlinx.serialization.json.encodeToStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** NSD service type the master advertises; the service name is the box's name. */
const val SYNC_SERVICE = "_imdtv-sync._tcp"
const val PAIR_TRIES = 5
const val PAIR_MS = 120_000L

private val random = SecureRandom()

fun newSyncKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }
fun newFollowerId(): String = ByteArray(12).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
fun newPairCode(): String = "%06d".format(random.nextInt(1_000_000))

/** AES-256-GCM: 12-byte IV then ciphertext+tag. */
fun seal(key: ByteArray, plain: ByteArray): ByteArray {
    val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
    return c.iv + c.doFinal(plain)
}

/** Throws (AEADBadTagException) for a wrong key or a changed message. */
fun open(key: ByteArray, sealed: ByteArray): ByteArray {
    val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12)) }
    return c.doFinal(sealed, 12, sealed.size - 12)
}

fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

enum class SyncPath(val method: String, val path: String) {
    /** Follower asks to pair; header X-Name. The master shows a code. */
    HELLO("POST", "/imd-tv/sync/v1/hello"),
    /** Follower sends X-Code (+ X-Name); the answer body is "<followerId> <key hex>". */
    PAIR("POST", "/imd-tv/sync/v1/pair"),
    /** Follower sends X-Follower and X-Hash (its last); 304 when unchanged, else the sealed snapshot. */
    SNAPSHOT("GET", "/imd-tv/sync/v1/snapshot"),
    HISTORY("POST", "/imd-tv/sync/v1/history"),
}

/** [headers] keys are lower case. */
data class SyncRequest(val path: SyncPath, val headers: Map<String, String>)

/** Exact request line match (no query string), like logRequestMatches; null for anything else. */
fun parseSyncRequest(head: String): SyncRequest? {
    val lines = head.split("\r\n")
    val p = lines.first().split(' ')
    if (p.size != 3 || !p[2].startsWith("HTTP/1.")) return null
    val path = SyncPath.entries.find { it.method == p[0] && it.path == p[1] } ?: return null
    val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
    return SyncRequest(path, headers)
}

/** One pairing on the master: the code shown on screen, at most [PAIR_TRIES] guesses, for [PAIR_MS]. */
class Pairing(val followerName: String, val code: String = newPairCode(), private val startedAt: Long = System.currentTimeMillis()) {
    private var tries = 0
    val open get() = tries < PAIR_TRIES && System.currentTimeMillis() - startedAt < PAIR_MS

    @Synchronized fun tryCode(guess: String): Boolean {
        if (!open) return false
        tries++
        return MessageDigest.isEqual(guess.toByteArray(), code.toByteArray()).also { if (it) tries = PAIR_TRIES }
    }
}

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

// Bounds include encrypted transport, decompressed JSON and LAN snapshots.
const val MAX_SYNC_BYTES = 2 * 1024 * 1024
class SyncSizeException : IllegalArgumentException("Sync exceeds size limit")
fun readSyncLimited(input: java.io.InputStream): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (out.size() + n > MAX_SYNC_BYTES) throw SyncSizeException()
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
enum class SyncVia(val local: Boolean, val drive: Boolean) { LOCAL(true, false), DRIVE(false, true), BOTH(true, true) }
interface SyncStore {
    suspend fun syncFiles(): List<SyncFile>
    suspend fun readSync(id: String): String
    suspend fun writeSync(name: String, text: String, id: String?)
    suspend fun deleteSync(id: String)
}
data class SyncFile(val name: String, val id: String, val changed: String)
@kotlinx.serialization.Serializable
data class DrivePacket(val pairing: String, val snapshot: SyncSnapshot? = null, val history: List<SyncHistory> = emptyList(), val name: String = "")
private val packetJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
fun sealPacket(key: ByteArray, packet: DrivePacket): String {
    val json = encodeSyncBounded(DrivePacket.serializer(), packet, packetJson)
    require(json.size <= MAX_SYNC_BYTES)
    val out = java.io.ByteArrayOutputStream()
    java.util.zip.GZIPOutputStream(out).use { it.write(json) }
    val encoded = android.util.Base64.encodeToString(seal(key, out.toByteArray()), android.util.Base64.NO_WRAP)
    require(encoded.length <= MAX_SYNC_BYTES)
    return encoded
}
fun openPacket(key: ByteArray, text: String): DrivePacket {
    require(text.length <= MAX_SYNC_BYTES)
    val bytes = android.util.Base64.decode(text, android.util.Base64.NO_WRAP)
    require(bytes.size in 28..MAX_SYNC_BYTES)
    val plain = java.util.zip.GZIPInputStream(open(key, bytes).inputStream()).use { readSyncLimited(it) }
    return packetJson.decodeFromString(DrivePacket.serializer(), plain.toString(Charsets.UTF_8))
}
fun syncCode(typed: String): String? = typed.filterNot { it.isWhitespace() || it == '-' }.lowercase(java.util.Locale.ROOT)
    .takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
fun codeId(code: String): String = sha256(code.toByteArray(Charsets.UTF_8)).take(24)
fun masterFile(id: String) = "astra-sync-$id-master"
fun boxFile(id: String) = "astra-sync-$id-box"

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
internal fun <T> encodeSyncBounded(serializer: kotlinx.serialization.SerializationStrategy<T>, value: T,
    json: kotlinx.serialization.json.Json): ByteArray {
    val out = object : java.io.ByteArrayOutputStream() {
        override fun write(value: Int) {
            if (size() >= MAX_SYNC_BYTES) throw SyncSizeException()
            super.write(value)
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (size().toLong() + length > MAX_SYNC_BYTES) throw SyncSizeException()
            super.write(bytes, offset, length)
        }
    }
    json.encodeToStream(serializer, value, out)
    return out.toByteArray()
}
