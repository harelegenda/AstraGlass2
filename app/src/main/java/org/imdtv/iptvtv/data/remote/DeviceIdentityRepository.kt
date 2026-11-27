package org.imdtv.iptvtv.data.remote

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.imdtv.iptvtv.data.security.Secrets

data class DeviceIdentity(val id: String, val key: String)

/** Dedicated, device-local store: never part of BSettings, Backup or SyncSnapshot. */
class DeviceIdentityRepository(
    private val prefs: DataStore<Preferences>,
    private val seal: (String) -> String = Secrets::encryptRequired,
    private val open: (String) -> String? = Secrets::decrypt,
    private val uuid: () -> String = { UUID.randomUUID().toString() },
    private val nextKey: () -> String = { String.format(Locale.ROOT, "%06d", SecureRandom().nextInt(1_000_000)) },
) {
    private val uuidKey = stringPreferencesKey("installation_uuid")
    private val idKey = stringPreferencesKey("device_id")
    private val keyKey = stringPreferencesKey("device_key_sealed")
    private val automaticKey = booleanPreferencesKey("fetch_on_start")
    val automatic = prefs.data.map { it[automaticKey] ?: true }

    suspend fun identity(): DeviceIdentity {
        var identity: DeviceIdentity? = null
        prefs.edit { p ->
            val installation = p[uuidKey] ?: uuid().also { p[uuidKey] = it }
            val id = p[idKey] ?: readableDeviceId(installation).also { p[idKey] = it }
            val stored = p[keyKey]
            // Never silently rotate a previously provisioned device's key after a keystore failure.
            val key = if (stored != null) requireNotNull(open(stored)) { "Device key unavailable" }
                else nextKey().also { require(it.matches(Regex("[0-9]{6}"))); p[keyKey] = seal(it) }
            identity = DeviceIdentity(id, key)
        }
        return requireNotNull(identity)
    }

    suspend fun fetchOnStart() = automatic.first()
    suspend fun setAutomatic(on: Boolean) { prefs.edit { it[automaticKey] = on } }
}

internal fun readableDeviceId(uuid: String): String = MessageDigest.getInstance("SHA-256")
    .digest(uuid.toByteArray(Charsets.UTF_8)).take(6)
    .joinToString(":") { String.format(Locale.ROOT, "%02X", it.toInt() and 255) }
