package org.imdtv.iptvtv.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.imdtv.iptvtv.data.update.*
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class UpdaterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val url = "https://github.com/harelegenda/AstraGlass2/releases/download/v0.9.1/app-release.apk"
    private fun release(tag: String = "v0.9.1", asset: String = url) = """{"tag_name":"$tag","body":"## Notes","assets":[{"name":"app-release.apk","browser_download_url":"$asset"}]}"""
    @Test fun versions() {
        assertTrue(isNewer("v0.10.0", "0.9.0"))
        for (tag in listOf("v0.9.0", "v0.8.0", "v0.9.1-beta", "junk", "v01.2.3")) assertFalse(isNewer(tag, "0.9.0"))
    }
    @Test fun parsing() {
        assertEquals(url, parseRelease(release(), Json).apkUrl)
        assertEquals(url, parseRelease("""{"tag_name":"v0.9.1","assets":[]}""", Json).apkUrl)
        for (text in listOf(release("../evil"), release(asset = "https://evil.com/a.apk"), """{"tag_name":"v0.9.1","prerelease":true}""")) {
            assertTrue(runCatching { parseRelease(text, Json) }.isFailure)
        }
    }
    @Test fun hosts() {
        for (host in listOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")) assertTrue(safeDownload("https://$host/a".toHttpUrl()))
        for (bad in listOf("http://github.com/a", "https://github.com.evil.com/a", "https://evil.com/a", "https://user@github.com/a", "https://github.com:444/a")) assertFalse(safeDownload(bad.toHttpUrl()))
    }
    @Test fun downloadRedirectsAndAtomicRollback() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { java.io.File(tmp.root, "download.preferences_pb") }
        var mode = 0
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val r = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("test")
            when (mode) {
                1 -> r.code(302).header("Location", "https://evil.com/a").body("".toResponseBody()).build()
                2 -> r.code(302).header("Location", url).body("".toResponseBody()).build()
                3 -> r.code(200).body("".toResponseBody()).build()
                4 -> r.code(404).body("missing".toResponseBody()).build()
                else -> r.code(200).body("apk bytes".toResponseBody()).build()
            }
        }.build()
        val updater = Updater(context, http, Json, prefs)
        val file = updater.download(Update("v0.9.1", url))
        assertEquals("apk bytes", file.readText())
        for (m in 1..4) {
            mode = m; calls = 0
            assertTrue(runCatching { updater.download(Update("v0.9.1", url)) }.isFailure)
            assertEquals(1, calls)
            assertEquals("apk bytes", file.readText())
        }
    }
    @Test fun etagAndManualFailureAreDistinct() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { java.io.File(tmp.root, "etag.preferences_pb") }
        var mode = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val builder = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("test")
            when (mode) {
                1 -> {
                    assertEquals("tag", chain.request().header("If-None-Match"))
                    builder.code(304).body("".toResponseBody()).build()
                }
                2 -> builder.code(403).body("rate limited".toResponseBody()).build()
                else -> builder.code(200).header("ETag", "tag").body(release("v0.9.0", url.replace("v0.9.1", "v0.9.0")).toResponseBody()).build()
            }
        }.build()
        val updater = Updater(context, http, Json, prefs)
        assertFalse(updater.check(manual = true))
        assertEquals(context.getString(org.imdtv.iptvtv.R.string.set_b_latest), updater.status.value)
        prefs.edit { it.remove(longPreferencesKey("update_latest_attempted")) }
        mode = 1
        assertFalse(updater.check(manual = true))
        assertEquals(context.getString(org.imdtv.iptvtv.R.string.set_b_latest), updater.status.value)
        prefs.edit { it.remove(longPreferencesKey("update_latest_attempted")) }
        mode = 2
        assertFalse(updater.check(manual = true))
        assertEquals(context.getString(org.imdtv.iptvtv.R.string.set_b_check_failed), updater.status.value)
    }
    @Test @Config(sdk = [35]) fun installationPermissionIsGuarded() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { java.io.File(tmp.root, "permission.preferences_pb") }
        val http = OkHttpClient.Builder().addInterceptor { error("No download without permission") }.build()
        val updater = Updater(context, http, Json, prefs)
        updater.install(Update("v0.9.1", url))
        assertTrue(updater.needsPermission.value)
        updater.openInstallSettings()
        val intent = org.robolectric.Shadows.shadowOf(context as Application).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
    }
    @Test fun notesPersistAndCache() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { java.io.File(tmp.root, "notes.preferences_pb") }
        val settings = SettingsRepository(prefs)
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val tag = if (chain.request().url.encodedPath.endsWith("latest")) "v0.9.1" else "v0.9.0"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("ETag", "test").body(release(tag, url.replace("v0.9.1", tag)).toResponseBody()).build()
        }.build()
        val updater = Updater(context, http, Json, prefs, settings)
        assertTrue(updater.check()); assertTrue(updater.check()); assertEquals(1, calls)
        updater.checkWhatsNew()
        assertEquals("Notes", updater.whatsNew.value)
        assertEquals(org.imdtv.iptvtv.BuildConfig.VERSION_NAME, settings.lastWhatsNewVersion.first())
        updater.closeWhatsNew(); updater.checkWhatsNew(); assertNull(updater.whatsNew.value)
        val long = (1..100).joinToString("\n") { "change $it" }
        assertEquals(long, plainNotes(long, Int.MAX_VALUE))
    }
}
