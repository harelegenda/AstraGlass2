package org.imdtv.iptvtv

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Reddit/#69: the app crashed at start on phones and non-TV boxes. Robolectric's default UI mode is not TV. */
@RunWith(RobolectricTestRunner::class)
class StartPhoneTest {
    // Robolectric doesn't run App Startup's provider, which initialises WorkManager on a device.
    @org.junit.Before fun work() { runCatching { androidx.work.WorkManager.initialize(androidx.test.core.app.ApplicationProvider.getApplicationContext(), androidx.work.Configuration.Builder().build()) } }

    private fun start() {
        // Exercise the real AstraGlass2 Application/AppViewModel initialization, including remote setup.
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            org.junit.Assert.assertTrue((controller.get().application as IptvApp).container ===
                (androidx.test.core.app.ApplicationProvider.getApplicationContext<IptvApp>()).container)
            org.junit.Assert.assertFalse(controller.get().isFinishing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [34], qualifiers = "w411dp-h914dp-port-xxhdpi")
    fun startsOnAPhone() { start() }

    @Test @Config(sdk = [34], qualifiers = "w960dp-h540dp-land-mdpi")
    fun startsOnANonTvBox() { start() }

    @Test @Config(sdk = [25], qualifiers = "w960dp-h540dp-land-mdpi")
    fun startsOnAndroid7Box() { start() }

    @Test @Config(sdk = [28], qualifiers = "w960dp-h540dp-land-xhdpi")
    fun startsOnAndroid9Box() { start() }

    @Test @Config(sdk = [30], qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun startsOnATv() { start() }
}
