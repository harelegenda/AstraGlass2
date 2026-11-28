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

    @Test fun downloadsUseProviderOrCompatibleAgent() {
        val server = MockWebServer()
        server.start()
        try {
            val client = OkHttpClient()
            for ((path, agent, expected) in listOf(
                Triple("/xmltv.php", "MyPlayer/1", "MyPlayer/1"),
                Triple("/custom.xml", null, EPG_USER_AGENT),
                Triple("/epgshare01/", null, EPG_USER_AGENT),
                Triple("/epgshare01/epg_ripper_DE1.xml.gz", null, EPG_USER_AGENT))) {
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
        assertTrue(message.contains(EPG_USER_AGENT))
        assertTrue(message.contains("HTTP 403"))
        assertFalse(message.contains("hidden"))
        assertFalse(message.contains("secret.xml"))
    }

    @Test fun loginAndProviderAgentStayOnProviderHost() {
        val p = provider("https://panel.test/", "Custom")
        val own = epgRequest("https://panel.test/xmltv.php?username=~iptvu~&password=~iptvp~", p)
        assertEquals("secret", own.url.queryParameter("password"))
        assertEquals("Custom", own.header("User-Agent"))
        val foreign = epgRequest("https://external.test/guide?password=~iptvp~", p)
        assertFalse(foreign.url.toString().contains("secret"))
        assertEquals(EPG_USER_AGENT, foreign.header("User-Agent"))
    }
}
