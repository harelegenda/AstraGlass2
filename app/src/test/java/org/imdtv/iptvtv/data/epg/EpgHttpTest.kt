package org.imdtv.iptvtv.data.epg

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.StreamFormat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EpgHttpTest {
    private fun provider(url: String, agent: String?) = ProviderEntity(
        name = "Test", type = ProviderType.XTREAM, url = url, username = "login", password = "secret",
        userAgent = agent, streamFormat = StreamFormat.TS, epgOverrideUrls = emptyList(), lastSync = null)

    @Test fun downloadsWithoutConfiguredAgentUseOkHttpDefault() {
        val server = MockWebServer()
        server.start()
        try {
            val client = OkHttpClient()
            for ((path, agent, expected) in listOf(
                Triple("/xmltv.php", "MyPlayer/1", "MyPlayer/1"),
                Triple("/custom.xml", null, "okhttp/4.12.0"),
                Triple("/epgshare01/", null, "okhttp/4.12.0"),
                Triple("/epgshare01/epg_ripper_DE1.xml.gz", null, "okhttp/4.12.0"))) {
                server.enqueue(MockResponse().setBody("<tv/>"))
                val p = if (path.startsWith("/epgshare")) null else provider(server.url("/").toString(), agent)
                client.newCall(epgRequest(server.url(path).toString(), p)).execute().use { assertTrue(it.isSuccessful) }
                assertEquals(expected, server.takeRequest().getHeader("User-Agent"))
            }
        } finally { server.shutdown() }
    }

    @Test fun forbiddenDiagnosticOmitsCredentialsAndPath() {
        org.robolectric.shadows.ShadowLog.clear()
        val request = epgRequest("https://feed.test/private/secret.xml?password=hidden")
        val response = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
            .code(403).message("Forbidden").build()
        logEpgForbidden(response)
        val message = org.robolectric.shadows.ShadowLog.getLogsForTag(EpgImporter.TAG).last().msg
        assertTrue(message.contains("host=feed.test"))
        assertTrue(message.contains("userAgent="))
        assertTrue(message.contains("HTTP 403"))
        assertFalse(message.contains("hidden"))
        assertFalse(message.contains("secret.xml"))
    }

    @Test fun configuredAgentAppliesToProviderAndCustomHosts() {
        val p = provider("https://panel.test/", "Custom")
        val own = epgRequest("https://panel.test/xmltv.php", p)
        assertEquals("Custom", own.header("User-Agent"))
        assertEquals("Custom", epgRequest("https://myepg.top/guide", p).header("User-Agent"))
    }

    @Test fun compatibleAgentIsExclusiveToOpenSourceHost() {
        for (scheme in listOf("http", "https")) {
            for (path in listOf("/epgshare01/", "/epgshare01/epg_ripper_DE1.xml.gz")) {
                assertEquals(EPG_USER_AGENT, epgRequest("$scheme://epgshare01.online$path").header("User-Agent"))
                assertEquals(EPG_USER_AGENT, epgRequest("$scheme://epgshare01.online$path",
                    provider("https://panel.test/", "Custom")).header("User-Agent"))
            }
        }
        for (host in listOf("panel.test", "myepg.top", "epgshare01.online.example.com")) {
            for (agent in listOf(null, "", "   ")) {
                assertNull(epgRequest("https://$host/guide", provider("https://panel.test/", agent)).header("User-Agent"))
            }
            assertNull(epgRequest("https://$host/guide").header("User-Agent"))
        }
    }
}
