package org.imdtv.iptvtv.data.repo

import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.StreamFormat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProviderInputTest {
    @Test fun editingPreservesLocalSettingsAndDoesNotTrimPassword() {
        val old = normalizeProvider(ProviderType.XTREAM, "http://provider.test", "user", "pass", null,
            epgUrls = listOf("http://guide.test"), streamFormat = StreamFormat.HLS)
            .copy(id = 42, nameStrip = "local", enabled = false, lastSync = 123)
        val edited = normalizeProvider(ProviderType.XTREAM, "  https://192.0.2.1:8443/path/?a=%26+z  ",
            "  user  ", " p@ss &+#% ", "  Agent  ", "  ", old = old)
        assertEquals("https://192.0.2.1:8443/path/?a=%26+z", edited.url)
        assertEquals("192.0.2.1", edited.name)
        assertEquals("user", edited.username); assertEquals(" p@ss &+#% ", edited.password)
        assertEquals("Agent", edited.userAgent)
        assertEquals(old.copy(name = edited.name, url = edited.url, username = edited.username,
            password = edited.password, userAgent = edited.userAgent), edited)
    }

    @Test fun hostCheckDoesNotIntroduceSchemePortOrCharacterRestrictions() {
        for (url in listOf("http://user:pass@192.0.2.1:8080/list?pw=a%26b+z",
            "https://[2001:db8::1]:8443/list", "provider.test:8080/path/", "http://provider.test:invalid/path",
            "ftp://provider.test/path")) {
            val p = normalizeProvider(ProviderType.M3U, "  $url  ", "", "", "")
            assertEquals(if ("://" in url) url else "http://$url", p.url)
            assertNull(p.username); assertNull(p.password); assertNull(p.userAgent)
        }
    }
}
