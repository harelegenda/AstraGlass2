package org.imdtv.iptvtv.data

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.imdtv.iptvtv.data.update.Update
import org.imdtv.iptvtv.data.update.Updater
import org.imdtv.iptvtv.data.update.reopenMarker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UpdaterDisabledTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun automaticManualNotesAndInstallNeverContactUpstream() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val http = OkHttpClient.Builder().addInterceptor {
            throw AssertionError("Disabled updater attempted a network request: ${it.request().url}")
        }.build()
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            java.io.File(tmp.root, "updater.preferences_pb")
        }
        val updater = Updater(context, http, Json, prefs)
        assertFalse(updater.check())
        assertFalse(updater.check(manual = true))
        updater.checkWhatsNew()
        updater.install(Update("999.0", "https://example.invalid/incompatible.apk"))
        assertNull(updater.available.value)
        assertNull(updater.whatsNew.value)
        assertNull(updater.progress.value)
        assertNull(updater.error.value)
        assertFalse(updater.prompt.value)
        assertFalse(reopenMarker(context).exists())
        assertFalse(java.io.File(context.cacheDir, "imd-tv.apk").exists())
    }
}
