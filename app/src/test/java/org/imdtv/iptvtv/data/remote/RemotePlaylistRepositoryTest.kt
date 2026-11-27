package org.imdtv.iptvtv.data.remote

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.imdtv.iptvtv.data.db.*
import org.imdtv.iptvtv.data.model.*
import org.imdtv.iptvtv.data.repo.*
import org.imdtv.iptvtv.data.source.PlaylistSource
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RemotePlaylistRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: AppDatabase
    @Before fun setup() { db = inMemoryDb() }
    @After fun close() { db.close() }
    private val remoteId = "6bc172a4-4f54-43a1-9ef3-7fcd734f578c"
    private fun config(revision: Long = 1, type: String = "m3u") = RemotePlaylist(remoteId, revision,
        "2026-11-27T12:00:00.123456Z", type, "Remote", "https://provider.test/list.m3u?token=abc",
        if (type == "xtream") "u" else null, if (type == "xtream") "p" else null)
    private fun source(name: String = "News") = FakeSource(liveCats = listOf(live("5", "Live")), channels = listOf(channel("1", name)))
    private fun TestScope.providers(source: (ProviderEntity) -> PlaylistSource = { source() }) = ProviderRepository(db, CatalogueSync(db), source,
        PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFile("${System.nanoTime()}.preferences_pb") })
    private fun TestScope.remote(providers: ProviderRepository, source: (ProviderEntity) -> PlaylistSource = { source() },
        allowed: Boolean = true, fetch: suspend (DeviceIdentity) -> RemoteResponse): RemotePlaylistRepository {
        val identity = DeviceIdentityRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) {
            tmp.newFile("${System.nanoTime()}.preferences_pb") }, { "sealed:$it" }, { it.removePrefix("sealed:") })
        return RemotePlaylistRepository(identity, fetch, db, providers, source, tmp.newFolder(), { block -> if (allowed) { block(); true } else false })
    }

    @Test fun revisionsAreScopedToIdAndOnlyIncrease() {
        val binding = RemotePlaylistBinding(remoteId, 1, 3, "2026-11-27T12:00:00Z")
        assertTrue(needsRemoteUpdate(config(4), binding))
        assertFalse(needsRemoteUpdate(config(3), binding))
        assertFalse(needsRemoteUpdate(config(2), binding))
        assertTrue(needsRemoteUpdate(config(), null))
    }

    @Test fun importAndUpdatePreserveLocalPlaylistActiveSelectionAndFavourites() = runTest {
        val providers = providers()
        val local = providers.add(config().copy(id = java.util.UUID.randomUUID().toString()).provider(null).copy(name = "Local"))
        var version = config()
        var title = "News"
        var downloads = 0
        val remote = remote(providers, { downloads++; source(title) }) { RemoteResponse(1, "configured", version) }
        remote.refresh()
        assertEquals(RemoteStatus.APPLIED, remote.state.value.status)
        assertEquals(2, db.providerDao().all().size)
        assertEquals(local, providers.activeProviderId.first())
        val binding = db.remotePlaylistBindingDao().get(remoteId)!!
        val channelId = db.channelDao().byProvider(binding.providerId!!).first().id
        db.favouriteDao().add(FavouriteEntity(binding.providerId, Kind.LIVE, channelId, 1))
        remote.refresh()
        assertEquals(1, downloads)
        assertEquals(RemoteStatus.UNCHANGED, remote.state.value.status)
        version = config(2); title = "Updated"
        remote.refresh()
        assertEquals(2, downloads)
        assertEquals(binding.providerId, db.remotePlaylistBindingDao().get(remoteId)!!.providerId)
        assertEquals(channelId, db.channelDao().byProvider(binding.providerId).first().id)
        assertEquals("Updated", db.channelDao().get(channelId)!!.name)
        assertEquals(2, db.providerDao().all().size)
        assertEquals(1, db.favouriteDao().list(binding.providerId, Kind.LIVE).size)
    }

    @Test fun failuresAndFollowerLeaveDatabaseUntouched() = runTest {
        val providers = providers()
        val unauthorized = remote(providers) { throw RemoteHttpException(401) }
        unauthorized.refresh(); assertEquals(RemoteStatus.AUTH_ERROR, unauthorized.state.value.status)
        val offline = remote(providers) { throw IOException("offline") }
        offline.refresh(); assertEquals(RemoteStatus.OFFLINE, offline.state.value.status)
        val follower = remote(providers, allowed = false) { error("must not call server") }
        follower.refresh(); assertEquals(RemoteStatus.FOLLOWER, follower.state.value.status)
        val broken = remote(providers, { object : PlaylistSource by source() { override suspend fun series(): List<Series> = throw IOException("failed") } }) {
            RemoteResponse(1, "configured", config())
        }
        broken.refresh(); assertEquals(RemoteStatus.OFFLINE, broken.state.value.status)
        assertTrue(db.providerDao().all().isEmpty())
        assertNull(db.remotePlaylistBindingDao().get(remoteId))
    }

    @Test fun safeFailureDetailsSurviveAndAreClearedAfterSuccess() = runTest {
        val providers = providers()
        var failure: Exception? = RemoteHttpException(400, "invalid_request")
        val remote = remote(providers) { failure?.let { throw it }; RemoteResponse(1, "not_configured") }
        remote.refresh()
        assertEquals(400, remote.state.value.httpStatus)
        assertEquals("invalid_request", remote.state.value.errorCode)
        failure = RemoteHttpException(401, "invalid_device_credentials")
        remote.refresh()
        assertEquals(RemoteStatus.AUTH_ERROR, remote.state.value.status)
        assertEquals("invalid_device_credentials", remote.state.value.errorCode)
        failure = java.net.SocketTimeoutException("secret URL")
        remote.refresh()
        assertEquals(RemoteFailure.TIMEOUT, remote.state.value.failure)
        assertFalse(remote.state.value.toString().contains("secret URL"))
        failure = RemoteResponseException()
        remote.refresh()
        assertEquals(RemoteFailure.INVALID_RESPONSE, remote.state.value.failure)
        failure = null
        remote.refresh()
        assertEquals(RemoteState(RemoteStatus.NOT_CONFIGURED), remote.state.value)
    }

    @Test fun importPreservesHttpHttpsAndDefaultsBareProviderUrlsToHttp() = runTest {
        val providers = providers()
        for (url in listOf("http://provider.test:8080/list/?token=a%2Fb+z", "https://provider.test:8443/list/", "provider.test:8080/list/")) {
            val p = config().copy(id = java.util.UUID.randomUUID().toString(), url = url)
            val remote = remote(providers) { RemoteResponse(1, "configured", p) }
            remote.refresh()
            assertEquals(RemoteStatus.APPLIED, remote.state.value.status)
            assertEquals(if ("://" in url) url else "http://$url", db.providerDao().get(remote.state.value.providerId!!)!!.url)
        }
    }

    @Test fun transactionRollsBackEarlierKindsCredentialsAndRevisionWhenLaterKindFails() = runTest {
        val providers = providers()
        val original = config().provider(null)
        val id = providers.add(original)
        providers.syncNow(id)
        val old = db.providerDao().get(id)!!
        val binding = RemotePlaylistBinding(remoteId, id, 1, config().updatedAt)
        db.remotePlaylistBindingDao().put(binding)
        val broken = object : PlaylistSource by source("Replaced") {
            override suspend fun series(): List<Series> = throw IOException("disk failure")
        }
        try { providers.applyRemote(old.copy(url = "https://changed.test"), broken, binding.copy(appliedRevision = 2), binding, old); fail() }
        catch (_: IOException) { }
        assertEquals(old, db.providerDao().get(id))
        assertEquals("News", db.channelDao().byProvider(id).first().name)
        assertEquals(binding, db.remotePlaylistBindingDao().get(remoteId))
    }

    @Test fun deletingRemotePlaylistSuppressesSameRevisionButNewRevisionCanRestoreIt() = runTest {
        val providers = providers()
        var version = config(type = "xtream")
        val remote = remote(providers) { RemoteResponse(1, "configured", version) }
        remote.refresh()
        val id = db.remotePlaylistBindingDao().get(remoteId)!!.providerId!!
        assertEquals(ProviderType.XTREAM, db.providerDao().get(id)!!.type)
        providers.remove(id)
        assertNull(db.remotePlaylistBindingDao().get(remoteId)!!.providerId)
        remote.refresh(); assertTrue(db.providerDao().all().isEmpty())
        version = version.copy(revision = 2)
        remote.refresh(); assertEquals(1, db.providerDao().all().size)
    }

    @Test fun updateKeepsEpgSourceIdentityAndUserAddedSources() = runTest {
        val providers = providers()
        var version = config().copy(epgUrls = listOf("https://guide.test/old.xml"))
        val remote = remote(providers) { RemoteResponse(1, "configured", version) }
        remote.refresh()
        val id = db.remotePlaylistBindingDao().get(remoteId)!!.providerId!!
        val own = db.epgDao().sources(id).single()
        providers.addEpgSource(id, "https://custom.test/guide.xml", "Custom")
        version = version.copy(revision = 2, epgUrls = listOf("https://guide.test/new.xml"))
        remote.refresh()
        assertEquals(RemoteStatus.APPLIED, remote.state.value.status)
        val sources = db.epgDao().sources(id)
        assertEquals(2, sources.size)
        assertEquals("https://guide.test/new.xml", sources.first { it.id == own.id }.url)
        assertTrue(sources.any { it.name == "Custom" })
    }

    @Test fun catalogueWorkerDuringPreparationDoesNotBlockNewRemoteRevision() = runTest {
        val providers = providers()
        val first = remote(providers) { RemoteResponse(1, "configured", config()) }
        first.refresh()
        val id = db.remotePlaylistBindingDao().get(remoteId)!!.providerId!!
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val update = remote(providers, { object : PlaylistSource by source("Updated") {
            override suspend fun liveCategories(): List<Category> {
                started.complete(Unit); release.await(); return source().liveCategories()
            }
        } }) { RemoteResponse(1, "configured", config(2)) }
        val job = async { update.refresh() }; started.await()
        providers.syncNow(id)
        release.complete(Unit); job.await()
        assertEquals(RemoteStatus.APPLIED, update.state.value.status)
        assertEquals(2L, db.remotePlaylistBindingDao().get(remoteId)!!.appliedRevision)
    }

    @Test fun localEditDuringPreparationIsNotOverwritten() = runTest {
        val providers = providers()
        val first = remote(providers) { RemoteResponse(1, "configured", config()) }
        first.refresh()
        val id = db.remotePlaylistBindingDao().get(remoteId)!!.providerId!!
        val original = db.providerDao().get(id)!!
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val update = remote(providers, { object : PlaylistSource by source("Updated") {
            override suspend fun liveCategories(): List<Category> {
                started.complete(Unit); release.await(); return source().liveCategories()
            }
        } }) { RemoteResponse(1, "configured", config(2)) }
        val job = async { update.refresh() }; started.await()
        providers.update(original.copy(name = "Local edit"))
        release.complete(Unit); job.await()
        assertEquals(RemoteStatus.ERROR, update.state.value.status)
        assertEquals("Local edit", db.providerDao().get(id)!!.name)
        assertEquals(1L, db.remotePlaylistBindingDao().get(remoteId)!!.appliedRevision)
    }

    @Test fun duplicateRequestsAreCoalesced() = runTest {
        val providers = providers()
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var calls = 0
        val remote = remote(providers) { calls++; started.complete(Unit); release.await(); RemoteResponse(1, "configured", config()) }
        val first = async { remote.refresh() }; started.await()
        val second = async { remote.refresh() }; second.await()
        release.complete(Unit); first.await()
        assertEquals(1, calls)
        assertEquals(1, db.providerDao().all().size)
    }
    @Test fun sharedNormalizationIsUsedAndFieldErrorsAreSafeAndResetAfterSuccess() = runTest {
        val providers = providers()
        var version = config().copy(url = "  http://user:secret@192.0.2.1:8080/list?token=a%26b  ",
            name = "", username = "", password = "", userAgent = "", epgUrls = listOf(" guide.test/a,guide.test/b "))
        val remote = remote(providers) { RemoteResponse(1, "configured", version) }
        remote.refresh()
        assertEquals(RemoteStatus.APPLIED, remote.state.value.status)
        val saved = db.providerDao().get(remote.state.value.providerId!!)!!
        val manual = normalizeProvider(ProviderType.M3U, version.url, "", "", "", "", version.epgUrls)
        assertEquals(manual, saved.copy(id = 0, lastSync = null))
        version = version.copy(revision = 2, url = "http://")
        remote.refresh()
        assertEquals(org.imdtv.iptvtv.data.repo.ConfigurationError("playlist.url",
            org.imdtv.iptvtv.data.repo.ConfigurationErrorReason.MISSING_HOST), remote.state.value.validationError)
        assertNotNull(remote.lastFailure)
        assertFalse(remote.state.value.toString().contains("secret"))
        version = version.copy(url = "http://192.0.2.1/list")
        remote.refresh()
        assertEquals(RemoteStatus.APPLIED, remote.state.value.status)
        assertNull(remote.state.value.validationError); assertNull(remote.lastFailure)
    }

}

