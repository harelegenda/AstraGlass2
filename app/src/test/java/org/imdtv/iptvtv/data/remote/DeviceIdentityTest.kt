package org.imdtv.iptvtv.data.remote

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceIdentityTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun identityIsAtomicPersistentAndKeepsLeadingZero() = runTest {
        val file = tmp.newFile("identity.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        var generated = 0
        fun repo() = DeviceIdentityRepository(store, { "sealed:$it" }, { it.removePrefix("sealed:") },
            uuid = { generated++; "bdbb4fbd-4fbc-48bf-adf4-9f69fa85beb0" }, nextKey = { "001234" })
        val r = repo()
        val first = async { r.identity() }
        val second = async { repo().identity() }
        assertEquals(first.await(), second.await())
        assertEquals("001234", r.identity().key)
        assertTrue(r.identity().id.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")))
        assertEquals(1, generated)
        assertTrue(r.fetchOnStart())
        r.setAutomatic(false)
        assertFalse(repo().fetchOnStart())
        assertEquals(r.identity(), repo().identity())
    }

    @Test fun encryptionFailureDoesNotPersistPartialIdentity() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFile("fail.preferences_pb") }
        val broken = DeviceIdentityRepository(store, { throw IOException("keystore") }, { null })
        try { broken.identity(); fail() } catch (_: IOException) { }
        val recovered = DeviceIdentityRepository(store, { "sealed:$it" }, { it.removePrefix("sealed:") }, nextKey = { "000001" })
        assertEquals("000001", recovered.identity().key)
        val unreadable = DeviceIdentityRepository(store, { error("must not rotate") }, { null })
        try { unreadable.identity(); fail() } catch (_: IllegalArgumentException) { }
    }
}
